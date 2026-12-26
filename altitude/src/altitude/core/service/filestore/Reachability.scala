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

trait StorageGate:
  def requireReachable(libraryId: String): Unit

  def requestFailed(libraryId: String, reason: Reason): Unit

  def stored(libraryId: String): Unit

object Reachability:
  val INTERVAL: FiniteDuration = 30.seconds

  val WRITE_PATIENCE: FiniteDuration = 1.minute

  val INTERVAL_AT_FIRST: FiniteDuration = 10.seconds

  val LAST_CHECK: FiniteDuration = 5.seconds

  val PATIENCE_RENEWED_AFTER: FiniteDuration = 5.minutes

  val CHECK_LIMIT: FiniteDuration = 15.seconds

  val WAITERS_AT_ONCE: Int = 2 * math.max(2, Runtime.getRuntime.availableProcessors)

  val CHECKS_AT_ONCE = 4

  private enum Check:
    case Idle, Asking

    case Answered

    case Overtaken

class Reachability(
    storeName: String,
    check: String => Unit,
    changed: (String, StorageState) => Unit,
    schedule: ScanRounds.Schedule,
    now: () => Deadline)
  extends StorageGate:
  import Reachability.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private class Library(val id: String):
    val added: Deadline = now()
    @volatile var state: StorageState = NotChecked
    var check: Check = Check.Idle
    var next: Option[Cancellable] = None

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

  def requireStillReachable(libraryId: String): Unit =
    val library = libraryOf(libraryId)
    val end = now() + CHECK_LIMIT
    library.synchronized(waitWhile(library, end)(library.check != Check.Idle))
    refuseUnlessReachable(library)

  def checkAgain(libraryId: String): Unit =
    val library = libraryOf(libraryId)
    library.synchronized {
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
    if !saysNothing && library.state == Reachable then begin(library)

  override def stored(libraryId: String): Unit =
    val library = libraryOf(libraryId)
    library.synchronized(library.writesFailSince = None)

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

  private def begin(library: Library): Unit =
    library.synchronized {
      library.check match
        case Check.Idle if !isStopping =>
          library.check = Check.Asking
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
      case (Some(Reason.Throttled), Reachable) => Reachable
      case (Some(why), Unreachable(_, since)) => Unreachable(why, since)
      case (Some(why), _) => Unreachable(why, now())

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

  @tailrec
  private def waitWhile(library: Library, end: => Deadline)(condition: => Boolean): Unit =
    val left = end - now()
    if condition && !isStopping && left > Duration.Zero && !Thread.currentThread.isInterrupted then
      // `wait(0)` never times out
      try library.wait(math.max(1, left.toMillis))
      catch case _: InterruptedException => Thread.currentThread.interrupt()
      waitWhile(library, end)(condition)
