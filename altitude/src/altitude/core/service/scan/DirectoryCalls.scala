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
 * Calls that ask something of a directory which may be on a mount whose server is gone. Such a call may never return, and cannot
 * be interrupted (a hard NFS mount). So each is on a thread of this class's own, named `named`, with one call to a directory at a
 * time, and nobody waits for one that has got no further for the `limit`: one that hangs holds one thread for as long as it does,
 * and those who ask its directory for the limit once, not once each time. One that dies, as for want of memory, or has no thread
 * to run on has no answer, and the next who ask its directory ask anew.
 *
 * A file can be asked as a directory is. There are more of those, so whoever asks them looks at [[hanging]] first.
 */
class DirectoryCalls[Answer](named: String, limit: FiniteDuration, threads: Option[ThreadFactory] = None):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** A call to a directory, which gets on by beginning, and with each [[getOn]] */
  class Call(directory: Path):
    val began: Deadline = Deadline.now
    @volatile private var gotOn = began
    private val answer = CompletableFuture[Option[Answer]]()
    // Whether someone has gone on without its answer
    private[DirectoryCalls] val isLate = AtomicBoolean(false)

    def getOn(): Unit = gotOn = Deadline.now

    /** What it answered, or none once it has got no further for the limit, or where it ended with no answer */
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
   * The call to the directory that is under way, or a new one, which `ask` answers, whatever fails. Ask every directory before
   * the first is waited for, and one limit is the longest wait for them all.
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
