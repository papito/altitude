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

final class RenderPool(
    val system: ActorSystem[?],
    val dispatcher: ExecutionContextExecutor,
    val parallelism: Int,
    val shutdownTimeout: () => FiniteDuration,
    val restartOnFailure: Boolean)

class RenderQueue(
    pool: RenderPool,
    name: String,
    describe: String => String,
    work: String => Unit,
    whenFailed: () => Unit = () => ()):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private given system: ActorSystem[?] = pool.system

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
    bufferSize = pool.parallelism,
    shutdownTimeout = pool.shutdownTimeout,
    restartOnFailure = pool.restartOnFailure,
    whenFailed = whenFailed
  )

  export queue.{ offer, offerAll }

  def stop(): Unit =
    queue.stop()
    val timeout = pool.shutdownTimeout()
    try Await.ready(Future.sequence(underWay.asScala.toList)(using implicitly, system.executionContext), timeout): Unit
    catch case _: TimeoutException => logger.warn(s"Work of the $name queue still under way after $timeout is left as it is")

  private def onDispatcher(assetId: String, context: PipelineContext): Future[Unit] =
    // `Future.apply` never completes on a fatal error, such as an OutOfMemoryError while decoding, which would hold the queue's
    // slot for good, and Pekko's handler of an uncaught one stops the JVM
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
