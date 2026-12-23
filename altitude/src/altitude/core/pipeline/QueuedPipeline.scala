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

/**
 * Offers wait for capacity and run in order. [[shutdown]] drains accepted elements and [[stop]] drops them. The development
 * restart option opens a fresh queue after a failed stream.
 *
 * `whenFailed` is for an owner that counts its elements: a stream has failed and lost what it held. It runs once for each stream
 * that fails, restarted ones included, and never for one that [[shutdown]] or [[stop]] ends. It runs on the stream's thread, so
 * it must not block.
 */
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

  /**
   * The last resort for a failure outside a stage's work, which `PipelineUtils.guarded` does not see: the element is dropped
   * without reaching a sink, so it is neither reported nor discarded. The stages never rely on this.
   */
  private val resumeOnFailure: Supervision.Decider = {
    ex =>
      logger.error(s"An element failed outside a stage of the $name queue and was dropped", ex)
      Supervision.Resume
  }

  // The latest start's queue, which offers go to; during a restart's backoff, the failed stream's, stopped
  private val currentQueue = AtomicReference[SourceQueueWithComplete[In]]()

  // Set by shutdown, after which a restart ends the stream instead of starting it again
  private val stopping = AtomicBoolean(false)

  // Completes when the last turn's offers have their answers, which starts the next turn. A `Source.queue` fails an offer beyond
  // `maxConcurrentOffers` instead of making it wait, so the queue is handed one offer at a time.
  private val lastOffer = AtomicReference[Future[Unit]](Future.unit)

  /** One start of the stream, with a new queue that becomes the current one */
  private def start(): Source[Any, NotUsed] =
    logger.info(s"Starting the $name queue")
    val (queue, source) = Source
      // One offer at a time is all `offer` makes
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
    // The first start is made here, so an offer never finds no queue; a restart makes each one after it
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

  /**
   * Waits, without holding a thread, for its turn behind earlier offers and then for room in the queue. Fails with
   * [[QueueRefusedException]] when the queue drops the element, is closed, or its stream has stopped.
   */
  def offer(element: In): Future[Unit] = inTurn(offerNow(element))

  /**
   * Offers the elements one after another, each once the queue took the one before, so any number of them queue under
   * backpressure while the caller goes on. They keep one turn, so no offer made after the call comes between them. It ends at the
   * first that the queue refuses, as it is closed or down then (the server stopping): the refusal is logged once, with how many
   * were left unqueued and what becomes of them (`left`), not once for each.
   *
   * Answers how many it left unqueued, and never fails. They are the last of `elements`: the refused one and all after it. One
   * that was queued is not among them, whatever becomes of it.
   */
  def offerAll(elements: Seq[In], left: String): Future[Int] =
    def next(rest: List[In]): Future[Int] =
      rest match
        case Nil => Future.successful(0)
        case element :: others =>
          offerNow(element).transformWith {
            case Success(_) => next(others)
            case Failure(_) =>
              // The refusal itself is logged by `offerNow`
              logger.warn(s"${rest.size} of ${elements.size} offered to the $name queue are not queued: $left")
              Future.successful(rest.size)
          }
    inTurn(next(elements.toList))

  // Makes the offers once those before have their answers, and gives the turn on once its own have theirs, whatever they are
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

  /**
   * Takes no more elements and waits, up to the timeout, for the accepted ones to finish before the database closes under them.
   * What the timeout cuts off is left for the next startup.
   */
  def shutdown(): Unit =
    val timeout = shutdownTimeout()
    logger.info(s"Draining the $name queue, for at most $timeout")
    stopping.set(true)

    // A queue that has stopped is a failed stream's, waiting out the backoff before a restart: nothing to drain or to wait for
    val queue = currentQueue.get
    if queue.watchCompletion().isCompleted then killSwitch.shutdown() else queue.complete()

    // A stream that failed is already over, and its failure was logged
    try Await.ready(done, timeout)
    catch case _: TimeoutException => logger.warn(s"The $name queue did not finish within $timeout; it is left as it is")

  /**
   * Ends the stream at once, dropping what it has buffered: for a queue whose elements the next startup finds again by itself.
   * Work a stage has started is its owner's to wait for.
   */
  def stop(): Unit =
    val timeout = shutdownTimeout()
    logger.info(s"Stopping the $name queue, leaving what it holds for the next start")
    stopping.set(true)
    killSwitch.shutdown()
    try Await.ready(done, timeout)
    catch case _: TimeoutException => logger.warn(s"The $name queue did not stop within $timeout")

object QueuedPipeline:

  /** A failed stream restarts after a second, the wait doubling to 30 seconds while it keeps failing; each restart is an ERROR */
  private val RESTART_SETTINGS = RestartSettings(minBackoff = 1.second, maxBackoff = 30.seconds, randomFactor = 0.2)
    .withLogSettings(RestartSettings.LogSettings(Logging.ErrorLevel))
