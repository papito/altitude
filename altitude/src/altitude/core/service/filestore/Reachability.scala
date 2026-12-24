package altitude.core.service.filestore

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import org.apache.pekko.actor.Cancellable
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.service.filestore.StorageState.NotChecked
import altitude.core.service.filestore.StorageState.Reachable
import altitude.core.service.filestore.StorageState.Unreachable
import altitude.core.service.scan.ScanRounds
import altitude.core.util.DaemonThreads

/** Stands before the requests that an `ObjectStoreService` makes for a Library */
trait StorageGate:
  /**
   * Waits while the Library is not checked. An `ObjectStoreException` when it is Unreachable, or when too many requests wait
   * already.
   */
  def requireReachable(libraryId: String): Unit

  /** Is told of every request that has failed */
  def requestFailed(libraryId: String, reason: Reason): Unit

  /** Is told of every upload that has succeeded, each part of a large one too */
  def stored(libraryId: String): Unit

object Reachability:
  /** How long after a check that failed the next one begins */
  val INTERVAL: FiniteDuration = 30.seconds

  /** For how long a write is worth trying again: see [[Reachability.awaitReachable]] */
  val WRITE_PATIENCE: FiniteDuration = 1.minute

  /** [[INTERVAL]] in the first [[WRITE_PATIENCE]] of an outage that may pass by itself, as writes wait for its end */
  val INTERVAL_AT_FIRST: FiniteDuration = 10.seconds

  /** How long before the end of [[WRITE_PATIENCE]] the last of those checks begins, so that it has its answer in time */
  val LAST_CHECK: FiniteDuration = 5.seconds

  /** How long after the writes of a Library began to fail they are worth as much patience again, as the cause may have passed */
  val PATIENCE_RENEWED_AFTER: FiniteDuration = 5.minutes

  /** For how long a Library that is not checked has its requests wait: a little over the time limit of a check's one request */
  val CHECK_LIMIT: FiniteDuration = 15.seconds

  /**
   * How many requests may wait for the checks of one Object store. The others fail at once: most come from pages, which would
   * otherwise take every request thread, 8 a core, from the Libraries that can be reached.
   */
  val WAITERS_AT_ONCE: Int = 2 * math.max(2, Runtime.getRuntime.availableProcessors)

  /** Few, so that Libraries do not crowd an Object store that is out, and several, so that one of them does not hold up the rest */
  val CHECKS_AT_ONCE = 4

  /** How far the check of a Library is */
  private enum Check:
    case Idle, Asking

    /** It has its answer, which it may still be telling the listeners */
    case Answered

    /** A request has failed since the answer, which may be out of date: another check follows */
    case Overtaken

/**
 * The states of the Libraries on one Object store, each by a check of its own. A Library is checked when it is first asked about,
 * after a request that failed, and at intervals while it is Unreachable. One check of a Library runs at a time, and it alone
 * changes the state, so a request that fails late cannot undo what a check has found since.
 *
 * `check` throws an `ObjectStoreException` unless the Library's marker is there. `changed` is called on the thread of the check,
 * after each change. No lock is held during either.
 */
class Reachability(
    storeName: String,
    check: String => Unit,
    changed: (String, StorageState) => Unit,
    schedule: ScanRounds.Schedule,
    now: () => Deadline)
  extends StorageGate:
  import Reachability.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** Its fields are guarded by its own monitor, which is notified when a wait may be over. The state alone is read without it. */
  private class Library(val id: String):
    val added: Deadline = now()
    @volatile var state: StorageState = NotChecked
    var check: Check = Check.Idle
    var next: Option[Cancellable] = None

    /** Since when writes have failed and none has succeeded. An outage that ends clears it. */
    var writesFailSince: Option[Deadline] = None

  private val libraries = ConcurrentHashMap[String, Library]()
  private val checks: ExecutorService = Executors.newFixedThreadPool(CHECKS_AT_ONCE, DaemonThreads.named("storage-check"))
  private val waiters = Semaphore(WAITERS_AT_ONCE)
  @volatile private var isStopping = false

  def stateOf(libraryId: String): StorageState = libraryOf(libraryId).state

  override def requireReachable(libraryId: String): Unit =
    val library = libraryOf(libraryId)
    if library.state == NotChecked && waiters.tryAcquire() then
      try library.synchronized(waitWhile(library, library.added + CHECK_LIMIT)(library.state == NotChecked))
      finally waiters.release()
    refuseUnlessReachable(library)

  /**
   * Tells an outage from one faulty file, after a read that has failed: waits for the check that is under way, if any, and throws
   * an `ObjectStoreException` unless the Library is Reachable then
   */
  def requireStillReachable(libraryId: String): Unit =
    val library = libraryOf(libraryId)
    val end = now() + CHECK_LIMIT
    library.synchronized(waitWhile(library, end)(library.check != Check.Idle))
    refuseUnlessReachable(library)

  /** Has the Library checked now, and throws an `ObjectStoreException` unless it is Reachable then */
  def checkAgain(libraryId: String): Unit =
    val library = libraryOf(libraryId)
    library.synchronized {
      // A check under way may have started before the caller's change
      waitWhile(library, now() + CHECK_LIMIT)(library.check != Check.Idle)
      begin(library)
    }
    requireStillReachable(libraryId)

  private def refuseUnlessReachable(library: Library): Unit =
    library.state match
      case Reachable => ()
      case Unreachable(why, _) => throw refusal(library.id, why)
      case NotChecked => throw refusal(library.id, Reason.Unreachable)

  override def requestFailed(libraryId: String, reason: Reason): Unit =
    val saysNothing = reason == Reason.Throttled || reason == Reason.Other
    val library = libraryOf(libraryId)
    // The checks of an Unreachable Library are under way already
    if !saysNothing && library.state == Reachable then begin(library)

  override def stored(libraryId: String): Unit =
    val library = libraryOf(libraryId)
    library.synchronized(library.writesFailSince = None)

  /**
   * For a write that has failed: waits for the check that the failure started and, where the Library is Unreachable, until it is
   * Reachable again. False when the write is not to be tried any more: the Library needs an Admin, `end` is over, the server is
   * stopping, or it is [[Reachability.WRITE_PATIENCE]] since the Library became Unreachable or since its writes began to fail. By
   * the last, many files that fail one after another do not each take as long.
   */
  def awaitReachable(libraryId: String, end: Deadline): Boolean =
    val library = libraryOf(libraryId)
    def lastTry =
      val ends = end :: library.writesFailSince.map(_ + WRITE_PATIENCE).toList
      library.state match
        case Unreachable(why, _) if why.needsAdmin => now()
        case Unreachable(_, since) => (since + WRITE_PATIENCE :: ends).min
        case _ => ends.min
    def isReachable = library.state == Reachable && library.check == Check.Idle
    library.synchronized {
      if library.writesFailSince.forall(_ + PATIENCE_RENEWED_AFTER <= now()) then library.writesFailSince = Some(now())
      waitWhile(library, lastTry)(!isReachable)
      isReachable && !isStopping && now() < lastTry
    }

  /** Ends the check under way, begins no other, and lets go of all that waits */
  def stop(): Unit =
    isStopping = true
    libraries.values.forEach {
      library =>
        library.synchronized {
          library.next.foreach(_.cancel())
          library.notifyAll()
        }
    }
    checks.shutdownNow(): Unit

  private def libraryOf(id: String): Library =
    val library = libraries.computeIfAbsent(id, Library(_))
    if library.state == NotChecked then begin(library)
    library

  /** Has the Library checked, unless a check that has no answer yet is under way */
  private def begin(library: Library): Unit =
    library.synchronized {
      library.check match
        case Check.Idle if !isStopping =>
          library.check = Check.Asking
          // It would begin a second series of checks beside the one that follows this check
          library.next.foreach(_.cancel())
          try checks.execute(() => run(library))
          catch
            case _: RejectedExecutionException => logger.debug(s"Library [${library.id}] is not checked: the server is stopping")
        case Check.Answered => library.check = Check.Overtaken
        case _ => ()
    }

  private def run(library: Library): Unit =
    try
      val problem = problemOf(library)
      library.synchronized(library.check = Check.Answered)
      settle(library, problem)
    catch case NonFatal(e) => logger.warn(s"Library [${library.id}] could not be checked", e)
    finally
      library.synchronized {
        val isOvertaken = library.check == Check.Overtaken
        library.check = Check.Idle
        library.notifyAll()
        library.state match
          case state: Unreachable if !isStopping => library.next = Some(schedule(delayIn(state), () => begin(library)))
          case Reachable if isOvertaken => begin(library)
          case _ => ()
      }

  private def delayIn(state: Unreachable): FiniteDuration =
    val untilLastCheck = state.since + WRITE_PATIENCE - LAST_CHECK - now()
    if state.why.needsAdmin || untilLastCheck <= Duration.Zero then INTERVAL else untilLastCheck.min(INTERVAL_AT_FIRST)

  private def problemOf(library: Library): Option[ObjectStoreException] =
    try
      check(library.id)
      None
    catch case problem: ObjectStoreException => Some(problem)

  private def settle(library: Library, problem: Option[ObjectStoreException]): Unit =
    val before = library.state
    val found = (problem.map(_.reason), before) match
      case (None, _) => Reachable
      // It answers, so a Library that was Reachable still is
      case (Some(Reason.Throttled), Reachable) => Reachable
      case (Some(why), Unreachable(_, since)) => Unreachable(why, since)
      case (Some(why), _) => Unreachable(why, now())

    // A check that the stop has interrupted has found nothing
    if isStopping || found == before then logger.debug(s"Library [${library.id}] is checked: $before. ${problem.fold("")(_.msg)}")
    else
      library.synchronized {
        library.state = found
        if found == Reachable then library.writesFailSince = None
        library.notifyAll()
      }
      log(library.id, before, found, problem)
      changed(library.id, found)

  private def log(id: String, before: StorageState, found: StorageState, problem: Option[ObjectStoreException]): Unit =
    (before, found) match
      case (_, Unreachable(why, _)) =>
        val next = if why.needsAdmin then "An Admin has to fix this" else "It may pass by itself"
        logger.warn(s"Library [$id] is Unreachable: ${why.cause}. $next. ${problem.fold("")(_.msg)}")
      case (Unreachable(_, since), _) =>
        logger.info(s"Library [$id] is Reachable again, after ${(now() - since).toSeconds} s")
      case _ => logger.debug(s"Library [$id] is Reachable")

  private def refusal(id: String, why: Reason): ObjectStoreException =
    ObjectStoreException(why, s"The files of Library [$id] on Object store [$storeName] cannot be reached: ${why.cause}")

  /** Under the Library's monitor, which it gives back meanwhile. `end` is asked again after each change. */
  @tailrec
  private def waitWhile(library: Library, end: => Deadline)(condition: => Boolean): Unit =
    val left = end - now()
    if condition && !isStopping && left > Duration.Zero && !Thread.currentThread.isInterrupted then
      // At least one, as a wait of 0 ms has no end
      try library.wait(math.max(1, left.toMillis))
      catch case _: InterruptedException => Thread.currentThread.interrupt()
      waitWhile(library, end)(condition)
