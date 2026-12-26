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
import scala.jdk.CollectionConverters._

import altitude.core.util.DaemonThreads

class DirectoryCalls[Answer](named: String, limit: FiniteDuration, threads: Option[ThreadFactory] = None):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  class Call(directory: Path):
    val began: Deadline = Deadline.now
    @volatile private var gotOn = began
    private val answer = CompletableFuture[Option[Answer]]()
    private[DirectoryCalls] val isLate = AtomicBoolean(false)

    def getOn(): Unit = gotOn = Deadline.now

    @tailrec final def result: Option[Answer] =
      try answer.get((gotOn + limit).timeLeft.toNanos.max(0), TimeUnit.NANOSECONDS)
      catch
        case _: TimeoutException =>
          if (gotOn + limit).hasTimeLeft() then result
          else
            if isLate.compareAndSet(false, true) then
              logger.warn(s"$directory did not answer within $limit, and is not waited for until it does")
            None

    private[DirectoryCalls] def run(ask: => Answer): Unit =
      var answered = Option.empty[Answer]
      try answered = Some(ask)
      finally end(answered)

    private[DirectoryCalls] def end(answered: Option[Answer]): Unit =
      underway.remove(directory): Unit
      answer.complete(answered): Unit
      if isLate.get && answered.isDefined then logger.info(s"$directory answers again")

  private val underway = ConcurrentHashMap[Path, Call]()

  def hanging: Set[Path] = underway.asScala.collect { case (directory, call) if call.isLate.get => directory }.toSet

  private val pool: ExecutorService = Executors.newCachedThreadPool(threads.getOrElse(DaemonThreads.named(named)))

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
