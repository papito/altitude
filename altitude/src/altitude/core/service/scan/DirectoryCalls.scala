package altitude.core.service.scan

import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

import altitude.core.util.DaemonThreads

/**
 * Shares one in-flight call per path. The deadline measures time since the call's last progress, so later callers also
 * get an immediate timeout for a stalled call. Callers using file paths check [[hanging]] before starting more work.
 */
class DirectoryCalls[Answer](named: String, limit: FiniteDuration, threads: Option[ThreadFactory] = None):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  class Call(directory: Path):
    val began: Deadline = Deadline.now
    @volatile private var gotOn = began
    private val answer = CompletableFuture[Option[Answer]]()
    private[DirectoryCalls] val isLate = AtomicBoolean(false)

    def getOn(): Unit = gotOn = Deadline.now

    /** Returns None after a stall or a failed call. */
    @tailrec final def result: Option[Answer] =
      try answer.get((gotOn + limit).timeLeft.toNanos.max(0), TimeUnit.NANOSECONDS)
      catch
        case _: TimeoutException =>
          if (gotOn + limit).hasTimeLeft() then result
          else
            // Once for a call, however many go on without it
            if isLate.compareAndSet(false, true) then
              logger.warn(s"$directory did not answer within $limit, and is not waited for until it does")
            None

    private[DirectoryCalls] def run(ask: => Answer): Unit =
      var answered = Option.empty[Answer]
      try answered = Some(ask)
      finally end(answered)

    private[DirectoryCalls] def end(answered: Option[Answer]): Unit =
      // Before the answer is told, so whoever asks after it asks anew
      underway.remove(directory): Unit
      answer.complete(answered): Unit
      if isLate.get && answered.isDefined then logger.info(s"$directory answers again")

  private val underway = ConcurrentHashMap[Path, Call]()

  /** The directories whose calls somebody has gone on without, and which have not answered since */
  def hanging: Set[Path] = underway.asScala.collect { case (directory, call) if call.isLate.get => directory }.toSet

  // As many threads as there are directories being asked: with fewer, those that hang would keep the others from being asked
  private val pool: ExecutorService = Executors.newCachedThreadPool(threads.getOrElse(DaemonThreads.named(named)))

  /**
   * Start calls for all directories before awaiting results so their stall budgets run concurrently.
   */
  def to(directory: Path)(ask: Call => Answer): Call =
    val call = Call(directory)
    Option(underway.putIfAbsent(directory, call)).getOrElse {
      try pool.execute(() => call.run(ask(call)))
      catch
        case failure: OutOfMemoryError =>
          logger.error(s"There is no thread to ask $directory on", failure)
          call.end(None)
      call
    }
