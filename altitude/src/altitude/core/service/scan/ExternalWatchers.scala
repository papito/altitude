package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import altitude.core.models.Repository
import altitude.core.models.WatchProblem
import altitude.core.util.DaemonThreads
import altitude.core.util.ServerPath
import altitude.core.util.Util

object ExternalWatchers:
  /** How long the directories may take to be registered before the External folder counts as one that is not watched */
  val SLOW: FiniteDuration = 1.minute

  /**
   * How long after a watch could not be had, or not for every directory, the next scan tries again. Each try takes what watches
   * the system has left
   */
  val TRY_AGAIN: FiniteDuration = 1.hour

  /**
   * How long after it began a watch is begun anew that does not follow the volumes mounted in its directory
   * (`DirectoryWatch.followsMounts`). One that was unmounted and mounted again between two scans looks to them as if nothing had
   * been, and the system says nothing. To register the directories anew lists each of them twice, and one more scan follows:
   * beside the rounds of an hour that is little. Until then the rounds find what changes on such a volume.
   */
  val MOUNTS_ANEW: FiniteDuration = 1.hour

  /**
   * How long a watch has for itself to have its directories registered, before another may begin with its own ([[takeTurn]]). On
   * a local disk that is enough for a million
   */
  val TURN: FiniteDuration = 10.seconds

  /** How long a stop waits for the watches to end, all of them together, and how long one may take before it counts as hanging */
  val CLOSE_LIMIT: FiniteDuration = 2.seconds

  /**
   * The directory that a watch is of, as the walk of a scan found it: `root`, its real path, and what the file system knows it
   * by; the directories in it that another volume is mounted on (`mounts`), and those that could not be looked into (`closed`).
   * Where one of these is another than before, there may be directories that the watch does not see. On Linux a watch is of the
   * directory and not of its path: it goes on where the directory is renamed or moved away, and knows nothing of a volume that is
   * mounted over it.
   */
  case class Extent(root: Path, key: Option[AnyRef], mounts: Set[String], closed: Set[String])

  private enum State:
    /** Its directories are being registered */
    case Starting

    /** So they are, for longer than [[SLOW]] */
    case Slow
    case Watching(since: Deadline)

    /** Directories that came may not be watched */
    case Incomplete

    /** Over, as the directory is no longer there, or is another one */
    case Ended

    /** Over, or never begun, for the reason */
    case Failed(problem: WatchProblem, at: Deadline)

/**
 * Has the directories of the External folders watched, so that a change in one starts a scan of it early. Each External folder
 * has a watch of its own (`open`), also where two Libraries show one directory. What a watch tells is only a hint: it starts the
 * same scan of the whole directory that the rounds do, at most as often as [[ScanPace]] says, and where it tells nothing, or
 * there is none, the rounds find what changed.
 *
 * **A watch follows the scans.** One that has walked the directory has it watched from there on ([[follow]]), or watched anew
 * where the walk found another directory than the watch sees, and one that could not look ends it ([[drop]]). So does what keeps
 * the External folder from being scanned: a pause, an edit of the path, a removal.
 *
 * **Nothing here waits for a disk**, so a request may call it, but for what a scan calls once it has walked the directory
 * ([[follow]]): that asks the directory once more where it is. A watch is begun and ended on threads of its own, two at most and
 * those that the system's watch has, since both ask something of a directory which may hang, and cannot be interrupted then. One
 * that hangs keeps its threads, and what the system holds for it, for as long as it does, and no other is begun of the External
 * folder's directory meanwhile.
 *
 * `look` starts a scan, and those that follow one which was asked for. It is called on the threads of the rounds. `now` is the
 * time by which changes wait for their turn and watches are tried again, and `closeLimit` is for threads ([[CLOSE_LIMIT]]).
 */
class ExternalWatchers(
    rounds: ScanRounds,
    look: (Repository, String) => Unit,
    now: () => Deadline = () => Deadline.now,
    closeLimit: FiniteDuration = ExternalWatchers.CLOSE_LIMIT):
  import ExternalWatchers.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // What makes a watch, from the start until the stop
  private var open: Option[DirectoryWatch.Open] = None
  private val followed = mutable.Map[String, Followed]()
  // Those that were ended and whose threads have not
  private val ending = mutable.Set[Watcher]()
  // The one whose directories are being registered ([[takeTurn]])
  private var registering: Option[Watcher] = None

  /** An External folder that is watched, or was to be, from the first scan that had it so until it is dropped */
  private class Followed(val id: String, repository: Repository):
    // What the log calls it, as the last scan read it
    @volatile var named: String = id
    private val pace = ScanPace()
    @volatile var watcher: Option[Watcher] = None
    // The one that the watcher is to take the place of, until it has its turn
    var replaced: Option[Watcher] = None
    // What was logged of it that it could not be watched for
    @volatile var told: Option[WatchProblem] = None

    def costs(time: FiniteDuration): Unit = pace.costs(time)

    /** A scan that counts for nothing in the pace. Not at once, as FSEvents begins to tell a moment later than it is asked to */
    def lookOnce(): Unit = rounds.between(ScanPace.QUIET)(if isFollowed then look(repository, id))

    /** Asks for a scan, for the reason */
    def changed(why: => String): Unit = pace.heard(now()).foreach {
      delay =>
        logger.debug(s"$named is to be scanned early: $why")
        lookAfter(delay)
    }

    private def lookAfter(delay: FiniteDuration): Unit = rounds.between(delay) {
      if isFollowed then
        pace.isDue(now()) match
          case Left(longer) => lookAfter(longer)
          case Right(()) => look(repository, id)
    }

    private def isFollowed: Boolean = ExternalWatchers.this.synchronized(followed.get(id).contains(this))

  /**
   * One watch of the directory, with its threads. `isFirst` is whether the External folder had none before it, and `isKeeping`
   * whether it takes the place of one that [[keeps]] what it has.
   *
   * Its own threads, the scans and the rounds each change its state or ask for it. So each change is made at once with what it
   * follows from, under the lock of this watch. Whoever holds that asks for no other lock, so it may be asked for under the one
   * of all watches.
   */
  private class Watcher(of: Followed, val extent: Extent, isFirst: Boolean, isKeeping: Boolean, open: DirectoryWatch.Open)
    extends DirectoryWatch.Listener:
    @volatile private var directory: Option[DirectoryWatch] = None
    @volatile private var threads = List.empty[Thread]
    private var state: State = State.Starting
    private var isDropped = false
    // Why some directories are not watched though the rest is, and since when
    private var partly: Option[(WatchProblem, Deadline)] = None

    def id: String = of.id

    /**
     * Begins it once it is its turn, and once those that the External folder had before have ended then, as two may need more
     * than the system has. Where one of the same directory hangs, it does not begin.
     */
    def begin(): Unit =
      val watch = open(extent.root)
      directory = Some(watch)
      onThread("external-watch") {
        if takeTurn(this) then
          try
            val before = endThoseBefore(of, this)
            val until = Deadline.now + closeLimit
            before.foreach(_.await(until))
            if before.forall(one => one.isOver || one.extent.root != extent.root) then run(watch)
            else fail(WatchProblem.Other, "the watch that it had before does not end")
          finally giveTurn(this)
      }
      rounds.between(SLOW)(isSlow())

    private def run(watch: DirectoryWatch): Unit =
      try
        watch.run(this)
        if become(State.Ended) then
          logger.info(s"${of.named} is not watched any more: its directory went, or another is in its place")
          of.changed("its directory went")
      catch
        // A library that does not load is an error, and no more to the server than an exception
        case failure: Throwable =>
          val hadBegun = isStanding
          fail(if DirectoryWatch.isAtLimit(failure) then WatchProblem.AtLimit else WatchProblem.Other, Util.printable(failure))
          if hadBegun then of.changed("what changes there is not watched any more")

    /** Ends it, without waiting for that */
    def end(): Unit =
      synchronized { isDropped = true }
      directory.foreach(watch => onThread("external-watch-end")(watch.close()))
      directory = None

    def isOver: Boolean = threads.forall(!_.isAlive)

    /** Waits for its threads to end until then */
    def await(until: Deadline): Unit = threads.foreach(thread => thread.join(until.timeLeft.toMillis.max(1)))

    def wasDropped: Boolean = synchronized(isDropped)

    /** Whether it watches the directory, all of it or but for some of what is in it */
    def isStanding: Boolean = synchronized {
      state match
        case State.Watching(_) | State.Incomplete => true
        case _ => false
    }

    /**
     * Whether what it has is kept at the limit of the system: it watches the directory, or is about to in the place of one that
     * did
     */
    def keeps: Boolean = synchronized(isStanding || isKeeping && (state == State.Starting || state == State.Slow))

    /** Whether another is to take its place, where a scan found this of the directory */
    def isOutdated(found: Extent): Boolean = synchronized(found != extent || (state match
      case State.Starting | State.Slow => false
      case State.Incomplete | State.Ended => true
      case State.Failed(_, at) => isSince(at, TRY_AGAIN)
      case State.Watching(since) =>
        partly.exists((_, at) => isSince(at, TRY_AGAIN)) || isAnyOpen(found) ||
        extent.mounts.nonEmpty && isSince(since, MOUNTS_ANEW) && directory.exists(!_.followsMounts)))

    private def isSince(at: Deadline, duration: FiniteDuration): Boolean = at + duration <= now()

    // Whether the scan could look into a directory that this does not see into. Of one whose path is too long it does not say
    private def isAnyOpen(found: Extent): Boolean = directory.exists {
      _.unseen.map(DirectoryWalk.relPathOf(extent.root, _)).exists(at => !found.closed.contains(at) && !ServerPath.isTooLong(at))
    }

    def problem: Option[WatchProblem] = synchronized(state match
      case State.Failed(problem, _) => Some(problem)
      case State.Slow => Some(WatchProblem.Slow)
      case _ => partly.map(_._1))

    override def isWatching(): Unit =
      val isSo = synchronized {
        val isSo = become(State.Watching(now()))
        if isSo then
          val isBack = partly.isEmpty && of.told.isDefined
          if isBack then of.told = None
          if isBack || isFirst then logger.info(s"${of.named} is watched for changes at ${extent.root}")
          else logger.debug(s"${of.named} is watched anew at ${extent.root}")
        isSo
      }
      giveTurn(this)
      // What changed since the walk and before its directory was registered, nobody told
      if isSo && isFirst then of.lookOnce()
      else if isSo then of.changed("it is watched anew")

    override def changed(path: Option[Path]): Unit =
      if !synchronized(isDropped) then
        of.changed(path.fold("many files changed at once")(at => s"${DirectoryWalk.logged(at.toString)} changed"))

    override def lost(): Unit =
      if become(State.Incomplete) then of.changed("so many files changed at once that the system has not told of each")

    /**
     * A watch that stands goes on without a directory that comes, as what it has is worth more than nothing. So does one that
     * takes the place of such a one, at the limit of the system, since it takes no more than that one gave back. One of a
     * directory that was not watched gives all back there, or it would take the last that the system has from all others.
     */
    override def goesOnWithout(failure: IOException): Boolean = synchronized {
      val isAtLimit = DirectoryWatch.isAtLimit(failure)
      val isToGoOn = keeps || !isAtLimit
      if isToGoOn && partly.isEmpty && !isDropped then
        val problem = if isAtLimit then WatchProblem.PartlyAtLimit else WatchProblem.Partly
        partly = Some(problem -> now())
        tell(
          problem,
          s"${of.named} is not watched for changes in every directory at ${extent.root}, and the scans alone find those of the " +
            s"others: ${Util.printable(failure)}"
        )
      isToGoOn
    }

    // It takes long to have every directory registered, unless that is done by now
    private def isSlow(): Unit = synchronized {
      if state == State.Starting && become(State.Slow) then tellOfNone(WatchProblem.Slow, s"it takes over $SLOW")
    }

    private def fail(problem: WatchProblem, why: String): Unit =
      val at = now()
      synchronized(if become(State.Failed(problem, at)) then tellOfNone(problem, why))

    // None once it is dropped: then another may have its place, or nobody is to hear of it any more
    private def become(next: State): Boolean = synchronized {
      if !isDropped then state = next
      !isDropped
    }

    private def tellOfNone(problem: WatchProblem, why: String): Unit =
      tell(problem, s"${of.named} is not watched for changes at ${extent.root}, and its scans alone find them: $why")

    // Once as a warning, until all of the directory is watched
    private def tell(problem: WatchProblem, line: String): Unit =
      if of.told.contains(problem) then logger.debug(line) else logger.warn(line)
      of.told = Some(problem)

    private def onThread(name: String)(work: => Unit): Unit =
      val thread = DaemonThreads.named(name).newThread(() => work)
      try
        thread.start()
        threads = thread :: threads
      // There is no thread to be had, which ends nothing but the watch
      catch case failure: OutOfMemoryError => fail(WatchProblem.Other, Util.printable(failure))

  /** From here on the directories that the scans walk are watched, each by what `open` makes of it */
  def start(open: DirectoryWatch.Open): Unit = synchronized { this.open = Some(open) }

  /** Ends every watch, and begins none from here on. It waits for them to end, but not for one that hangs */
  def stop(): Unit =
    val all = synchronized {
      open = None
      followed.keys.toList.foreach(drop)
      ending.toList
    }
    val until = Deadline.now + closeLimit
    all.foreach(_.await(until))
    val hanging = all.filterNot(_.isOver)
    if hanging.nonEmpty then
      logger.warn(s"${hanging.size} watches of directories do not end, the first at ${hanging.head.extent.root}: left behind")

  /**
   * Has the directory of the External folder watched, as a scan that has walked it found it. The one that is watched already
   * stays so, where it is what the walk found. It waits for the directory, which is asked where it is now.
   */
  def follow(run: ExternalRun): Unit =
    extentOf(run).foreach {
      extent =>
        follow(run.read.id, run.read.named, run.scan.repository, extent)
        // Paused, removed or led elsewhere since the scan read it: whoever did that may have looked before there was one to drop
        if !run.scan.asOwner(run.goesOn) then drop(run.read.id)
    }
    costs(run)

  def follow(id: String, named: String, repository: Repository, extent: Extent): Unit = synchronized {
    for open <- open do
      val one = followed.getOrElseUpdate(id, Followed(id, repository))
      one.named = named
      if one.watcher.forall(_.isOutdated(extent)) then
        val before = one.watcher
        val next = Watcher(one, extent, isFirst = before.isEmpty, isKeeping = before.exists(_.keeps), open)
        // One that watches goes on until the other begins
        before.foreach(watcher => if watcher.isStanding then one.replaced = Some(watcher) else end(watcher))
        one.watcher = Some(next)
        next.begin()
  }

  /**
   * Waits until it is the watch's turn to have its directories registered: one after another is, over all External folders, and
   * each for [[TURN]] at most, as a directory may hang. At the limit of the system two at once would take from each other what
   * either needs, and one that takes the place of another has to get what that one gives back. False where it was ended
   * meanwhile.
   */
  private def takeTurn(watcher: Watcher): Boolean =
    val isItsTurn = synchronized {
      while registering.isDefined && !watcher.wasDropped do wait()
      if !watcher.wasDropped then registering = Some(watcher)
      !watcher.wasDropped
    }
    if isItsTurn then rounds.between(TURN)(giveTurn(watcher))
    isItsTurn

  private def giveTurn(watcher: Watcher): Unit = synchronized {
    if registering.contains(watcher) then
      registering = None
      notifyAll()
  }

  // Ends the one that the watcher takes the place of, and answers all that the External folder had before and that may not be over
  private def endThoseBefore(of: Followed, watcher: Watcher): List[Watcher] = synchronized {
    of.replaced.foreach(end)
    of.replaced = None
    ending.filter(one => one.id == of.id && one != watcher).toList
  }

  /** Tells what a scan of the External folder has cost so far, by which the next ones are put off */
  def costs(run: ExternalRun): Unit = synchronized(followed.get(run.read.id)).foreach(_.costs(run.cost))

  // Where the directory is now, which the scan has just walked; none where it went since
  private def extentOf(run: ExternalRun): Option[Extent] =
    if synchronized(open.isEmpty) then None
    else
      try
        val root = Path.of(run.externalFolder.path).toRealPath()
        val key = Option(Files.readAttributes(root, classOf[BasicFileAttributes]).fileKey)
        Some(Extent(root, key, run.walked.mounts, run.walked.closed.keySet))
      catch
        case failure: IOException =>
          logger.debug(s"${run.read.named} is not watched, as its directory went: ${Util.printable(failure)}")
          None

  /** The External folder is watched no more, if it is, and nothing that its watch has told starts a scan */
  def drop(id: String): Unit = synchronized {
    followed.remove(id).foreach(one => (one.replaced ++ one.watcher).foreach(end))
  }

  private def end(watcher: Watcher): Unit =
    ending.filterInPlace(!_.isOver)
    ending += watcher
    watcher.end()
    // It may be waiting for its turn
    notifyAll()

  /** The External folders that are watched, or are to be */
  def ids: Set[String] = synchronized(followed.keySet.toSet)

  /** Why the External folder is not watched though it was to be, so that its scans alone find what changes */
  def problemOf(id: String): Option[WatchProblem] = synchronized(followed.get(id).flatMap(_.watcher).flatMap(_.problem))
