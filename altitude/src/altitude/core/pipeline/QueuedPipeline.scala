package altitude.core.pipeline

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.apache.pekko.NotUsed
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.event.Logging
import org.apache.pekko.stream.ActorAttributes
import org.apache.pekko.stream.KillSwitches
import org.apache.pekko.stream.OverflowStrategy
import org.apache.pekko.stream.QueueOfferResult
import org.apache.pekko.stream.RestartSettings
import org.apache.pekko.stream.Supervision
import org.apache.pekko.stream.scaladsl.Flow
import org.apache.pekko.stream.scaladsl.Keep
import org.apache.pekko.stream.scaladsl.RestartSource
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.stream.scaladsl.SourceQueueWithComplete
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.TimeoutException
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

import altitude.core.QueueRefusedException

class QueuedPipeline[In](
    name: String,
    flow: Flow[In, ?, NotUsed],
    describe: In => String,
    bufferSize: Int,
    shutdownTimeout: () => FiniteDuration,
    restartOnFailure: Boolean,
    whenFailed: () => Unit = () => ())(using system: ActorSystem[?]):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private given ExecutionContext = system.executionContext

  private val resumeOnFailure: Supervision.Decider = {
    ex =>
      logger.error(s"An element failed outside a stage of the $name queue and was dropped", ex)
      Supervision.Resume
  }

  private val currentQueue = AtomicReference[SourceQueueWithComplete[In]]()

  private val stopping = AtomicBoolean(false)

  // Pekko's `Source.queue` fails an offer made while `maxConcurrentOffers` others wait, so each offer waits here for the last
  private val lastOffer = AtomicReference[Future[Unit]](Future.unit)

  private def start(): Source[Any, NotUsed] =
    logger.info(s"Starting the $name queue")
    val (queue, source) = Source
      .queue[In](bufferSize = bufferSize, overflowStrategy = OverflowStrategy.backpressure, maxConcurrentOffers = 1)
      .preMaterialize()
    currentQueue.set(queue)
    source.via(flow).addAttributes(ActorAttributes.supervisionStrategy(resumeOnFailure)).mapError {
      failure =>
        try whenFailed()
        catch case NonFatal(e) => logger.error(s"whenFailed of the $name queue threw", e)
        failure
    }

  private val (killSwitch, done) = {
    val first = start()
    val stream =
      if !restartOnFailure then first
      else
        val starts = Iterator(first) ++ Iterator.continually(if stopping.get then Source.empty else start())
        RestartSource.onFailuresWithBackoff(QueuedPipeline.RESTART_SETTINGS)(() => starts.next())

    val (killSwitch, done) = stream.viaMat(KillSwitches.single)(Keep.right).toMat(Sink.ignore)(Keep.both).run()

    done.onComplete {
      case Success(_) => logger.info(s"The $name queue has finished")
      case Failure(e) => logger.error(s"The $name queue failed", e)
    }

    (killSwitch, done)
  }

  def offer(element: In): Future[Unit] = inTurn(offerNow(element))

  def offerAll(elements: Seq[In], left: String): Future[Int] =
    def next(rest: List[In]): Future[Int] =
      rest match
        case Nil => Future.successful(0)
        case element :: others =>
          offerNow(element).transformWith {
            case Success(_) => next(others)
            case Failure(_) =>
              logger.warn(s"${rest.size} of ${elements.size} offered to the $name queue are not queued: $left")
              Future.successful(rest.size)
          }
    inTurn(next(elements.toList))

  private def inTurn[T](offers: => Future[T]): Future[T] =
    val turnOver = Promise[Unit]()
    val answered = lastOffer.getAndSet(turnOver.future).flatMap {
      _ =>
        try offers
        catch case NonFatal(e) => Future.failed(e)
    }
    answered.onComplete(_ => turnOver.success(()))
    answered

  private def offerNow(element: In): Future[Unit] =
    val offered =
      try currentQueue.get.offer(element)
      catch case NonFatal(e) => Future.failed(e)
    offered.transform {
      case Success(QueueOfferResult.Enqueued) => Success(())
      case Success(QueueOfferResult.Failure(cause)) => Failure(refused(element, cause.toString, cause))
      case Success(result) => Failure(refused(element, result.toString, null))
      case Failure(cause) => Failure(refused(element, cause.toString, cause))
    }

  private def refused(element: In, reason: String, cause: Throwable | Null): QueueRefusedException =
    val refusal = QueueRefusedException(s"The $name queue refused ${describe(element)}: $reason")
    refusal.initCause(cause)
    logger.warn(refusal.getMessage)
    refusal

  def shutdown(): Unit =
    val timeout = shutdownTimeout()
    logger.info(s"Draining the $name queue, for at most $timeout")
    stopping.set(true)

    val queue = currentQueue.get
    // During a RestartSource backoff the queue is the failed stream's, and completing it would not end the wait for a restart
    if queue.watchCompletion().isCompleted then killSwitch.shutdown() else queue.complete()

    try Await.ready(done, timeout)
    catch case _: TimeoutException => logger.warn(s"The $name queue did not finish within $timeout; it is left as it is")

  def stop(): Unit =
    val timeout = shutdownTimeout()
    logger.info(s"Stopping the $name queue, leaving what it holds for the next start")
    stopping.set(true)
    killSwitch.shutdown()
    try Await.ready(done, timeout)
    catch case _: TimeoutException => logger.warn(s"The $name queue did not stop within $timeout")

object QueuedPipeline:

  private val RESTART_SETTINGS = RestartSettings(minBackoff = 1.second, maxBackoff = 30.seconds, randomFactor = 0.2)
    .withLogSettings(RestartSettings.LogSettings(Logging.ErrorLevel))
