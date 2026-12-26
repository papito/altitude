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
  val SLOW: FiniteDuration = 1.minute

  val TRY_AGAIN: FiniteDuration = 1.hour

  // On Linux, a volume that is unmounted and mounted again silently loses the watches on its directories.
  val MOUNTS_ANEW: FiniteDuration = 1.hour

  val TURN: FiniteDuration = 10.seconds

  val CLOSE_LIMIT: FiniteDuration = 2.seconds

  case class Extent(root: Path, key: Option[AnyRef], mounts: Set[String], closed: Set[String])

  private enum State:
    case Starting

    case Slow
    case Watching(since: Deadline)

    case Incomplete

    case Ended

    case Failed(problem: WatchProblem, at: Deadline)

class ExternalWatchers(
    rounds: ScanRounds,
    look: (Repository, String) => Unit,
    now: () => Deadline = () => Deadline.now,
    closeLimit: FiniteDuration = ExternalWatchers.CLOSE_LIMIT):
  import ExternalWatchers.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private var open: Option[DirectoryWatch.Open] = None
  private val followed = mutable.Map[String, Followed]()
  private val ending = mutable.Set[Watcher]()
  private var registering: Option[Watcher] = None

  private class Followed(val id: String, repository: Repository):
    @volatile var named: String = id
    private val pace = ScanPace()
    @volatile var watcher: Option[Watcher] = None
    var replaced: Option[Watcher] = None
    @volatile var told: Option[WatchProblem] = None

    def costs(time: FiniteDuration): Unit = pace.costs(time)

    // macOS starts to report changes a moment after it is asked to, so a scan without this delay could miss some.
    def lookOnce(): Unit = rounds.between(ScanPace.QUIET)(if isFollowed then look(repository, id))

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

  private class Watcher(of: Followed, val extent: Extent, isFirst: Boolean, isKeeping: Boolean, open: DirectoryWatch.Open)
    extends DirectoryWatch.Listener:
    @volatile private var directory: Option[DirectoryWatch] = None
    @volatile private var threads = List.empty[Thread]
    private var state: State = State.Starting
    private var isDropped = false
    private var partly: Option[(WatchProblem, Deadline)] = None

    def id: String = of.id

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
        // A native library that does not load throws an Error, not an Exception.
        case failure: Throwable =>
          val hadBegun = isStanding
          fail(if DirectoryWatch.isAtLimit(failure) then WatchProblem.AtLimit else WatchProblem.Other, Util.printable(failure))
          if hadBegun then of.changed("what changes there is not watched any more")

    def end(): Unit =
      synchronized { isDropped = true }
      // Closing can hang on a file system that does not answer, and Java cannot interrupt that.
      directory.foreach(watch => onThread("external-watch-end")(watch.close()))
      directory = None

    def isOver: Boolean = threads.forall(!_.isAlive)

    def await(until: Deadline): Unit = threads.foreach(thread => thread.join(until.timeLeft.toMillis.max(1)))

    def wasDropped: Boolean = synchronized(isDropped)

    def isStanding: Boolean = synchronized {
      state match
        case State.Watching(_) | State.Incomplete => true
        case _ => false
    }

    def keeps: Boolean = synchronized(isStanding || isKeeping && (state == State.Starting || state == State.Slow))

    def isOutdated(found: Extent): Boolean = synchronized(found != extent || (state match
      case State.Starting | State.Slow => false
      case State.Incomplete | State.Ended => true
      case State.Failed(_, at) => isSince(at, TRY_AGAIN)
      case State.Watching(since) =>
        partly.exists((_, at) => isSince(at, TRY_AGAIN)) || isAnyOpen(found) ||
        extent.mounts.nonEmpty && isSince(since, MOUNTS_ANEW) && directory.exists(!_.followsMounts)))

    private def isSince(at: Deadline, duration: FiniteDuration): Boolean = at + duration <= now()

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
      if isSo && isFirst then of.lookOnce()
      else if isSo then of.changed("it is watched anew")

    override def changed(path: Option[Path]): Unit =
      if !synchronized(isDropped) then
        of.changed(path.fold("many files changed at once")(at => s"${DirectoryWalk.logged(at.toString)} changed"))

    override def lost(failure: Option[Throwable]): Unit =
      failure.foreach(failed => logger.debug(s"${of.named}'s watch at ${extent.root} failed: ${Util.printable(failed)}"))
      if become(State.Incomplete) then of.changed("so many files changed at once that the system has not told of each")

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

    private def isSlow(): Unit = synchronized {
      if state == State.Starting && become(State.Slow) then tellOfNone(WatchProblem.Slow, s"it takes over $SLOW")
    }

    private def fail(problem: WatchProblem, why: String): Unit =
      val at = now()
      synchronized(if become(State.Failed(problem, at)) then tellOfNone(problem, why))

    private def become(next: State): Boolean = synchronized {
      if !isDropped then state = next
      !isDropped
    }

    private def tellOfNone(problem: WatchProblem, why: String): Unit =
      tell(problem, s"${of.named} is not watched for changes at ${extent.root}, and its scans alone find them: $why")

    private def tell(problem: WatchProblem, line: String): Unit =
      if of.told.contains(problem) then logger.debug(line) else logger.warn(line)
      of.told = Some(problem)

    private def onThread(name: String)(work: => Unit): Unit =
      val thread = DaemonThreads.named(name).newThread(() => work)
      try
        thread.start()
        threads = thread :: threads
      // The JVM throws this when the system gives it no more threads, even with memory free.
      catch case failure: OutOfMemoryError => fail(WatchProblem.Other, Util.printable(failure))

  def start(open: DirectoryWatch.Open): Unit = synchronized { this.open = Some(open) }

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

  def follow(run: ExternalRun): Unit =
    extentOf(run).foreach {
      extent =>
        follow(run.read.id, run.read.named, run.scan.repository, extent)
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
        before.foreach(watcher => if watcher.isStanding then one.replaced = Some(watcher) else end(watcher))
        one.watcher = Some(next)
        next.begin()
  }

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

  private def endThoseBefore(of: Followed, watcher: Watcher): List[Watcher] = synchronized {
    of.replaced.foreach(end)
    of.replaced = None
    ending.filter(one => one.id == of.id && one != watcher).toList
  }

  def costs(run: ExternalRun): Unit = synchronized(followed.get(run.read.id)).foreach(_.costs(run.cost))

  private def extentOf(run: ExternalRun): Option[Extent] =
    if synchronized(open.isEmpty) then None
    else
      try
        val root = Path.of(run.externalFolder.path).toRealPath()
        // inotify watches the directory itself: after a rename or a mount over it, the same path leads to one it does not watch.
        val key = Option(Files.readAttributes(root, classOf[BasicFileAttributes]).fileKey)
        Some(Extent(root, key, run.walked.mounts, run.walked.closed.keySet))
      catch
        case failure: IOException =>
          logger.debug(s"${run.read.named} is not watched, as its directory went: ${Util.printable(failure)}")
          None

  def drop(id: String): Unit = synchronized {
    followed.remove(id).foreach(one => (one.replaced ++ one.watcher).foreach(end))
  }

  private def end(watcher: Watcher): Unit =
    ending.filterInPlace(!_.isOver)
    ending += watcher
    watcher.end()
    notifyAll()

  def ids: Set[String] = synchronized(followed.keySet.toSet)

  def problemOf(id: String): Option[WatchProblem] = synchronized(followed.get(id).flatMap(_.watcher).flatMap(_.problem))
