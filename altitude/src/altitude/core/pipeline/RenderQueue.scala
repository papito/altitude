package altitude.core.pipeline

import java.util.concurrent.ConcurrentHashMap
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.ExecutionContextExecutor
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.TimeoutException
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters._

import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils.withContext

/** The few threads that all render queues share, and how each such queue stops and recovers */
final class RenderPool(
    val system: ActorSystem[?],
    val dispatcher: ExecutionContextExecutor,
    val parallelism: Int,
    val shutdownTimeout: () => FiniteDuration,
    val restartOnFailure: Boolean)

/**
 * A queue of assets, by their IDs, whose images `work` makes in the context that each was offered with. All such queues share the
 * few threads of the [[RenderPool]], as each work decodes a whole original. `work` handles its own failures but the fatal ones,
 * `describe` names what it makes of an asset in the log, and `whenFailed` is [[QueuedPipeline]]'s.
 */
class RenderQueue(
    pool: RenderPool,
    name: String,
    describe: String => String,
    work: String => Unit,
    whenFailed: () => Unit = () => ()):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private given system: ActorSystem[?] = pool.system

  // The work under way, which `stop` waits for
  private val underWay = ConcurrentHashMap.newKeySet[Future[Unit]]()

  private val queue = QueuedPipeline[(String, PipelineContext)](
    name,
    Flow[(String, PipelineContext)].mapAsyncUnordered(pool.parallelism) {
      (assetId, context) =>
        val done = onDispatcher(assetId, context)
        underWay.add(done)
        done.onComplete(_ => underWay.remove(done))(using ExecutionContext.parasitic)
        done
    },
    describe = (assetId, _) => describe(assetId),
    // What the queue holds is dropped at shutdown and found again at startup, so it need hold no more than is worked on at once
    bufferSize = pool.parallelism,
    shutdownTimeout = pool.shutdownTimeout,
    restartOnFailure = pool.restartOnFailure,
    whenFailed = whenFailed
  )

  export queue.{ offer, offerAll }

  /** Drops what is queued and waits up to the shutdown timeout for the work under way */
  def stop(): Unit =
    queue.stop()
    val timeout = pool.shutdownTimeout()
    try Await.ready(Future.sequence(underWay.asScala.toList)(using implicitly, system.executionContext), timeout): Unit
    catch case _: TimeoutException => logger.warn(s"Work of the $name queue still under way after $timeout is left as it is")

  /**
   * Runs the work on the dispatcher, returning a future that completes whatever it throws. Under `Future.apply` a fatal error (an
   * `OutOfMemoryError` decoding a huge original) would leave the future pending, losing the queue's slot for good, and Pekko's
   * handler of an uncaught fatal error would stop the JVM. So any `Throwable` is logged and the asset left for the next startup.
   */
  private def onDispatcher(assetId: String, context: PipelineContext): Future[Unit] =
    val done = Promise[Unit]()
    pool.dispatcher.execute {
      () =>
        try withContext(context)(work(assetId))
        catch
          case fatal: Throwable =>
            if fatal.isInstanceOf[InterruptedException] then Thread.currentThread.interrupt()
            logger.error(
              s"The $name queue failed on ${describe(assetId)}: a fatal error; it is tried again at the next start",
              fatal)
        finally done.success(())
    }
    done.future
