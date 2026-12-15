package altitude.core.service

import org.apache.pekko.NotUsed
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Flow
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.AltitudeActorSystem
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.QueuedPipeline
import altitude.core.pipeline.flows._

class PurgePipelineService(app: Altitude):
  val logger: Logger = LoggerFactory.getLogger(getClass)

  implicit val system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  private val deletePersonFilesFlow = DeletePersonFilesFlow(app)
  private val deleteAssetFilesFlow = DeleteAssetFilesFlow(app)
  private val deletePurgedFromDBFlow = DeletePurgedFromDBFlow(app)

  private val combinedFlow: Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext]
      // One substream per repository, run in parallel
      .groupBy(Int.MaxValue, _._2.repository.id)
      .via(deletePersonFilesFlow)
      .via(deleteAssetFilesFlow)
      .via(deletePurgedFromDBFlow)
      .mergeSubstreams

  private val queue = QueuedPipeline[TAssetWithContext](
    "purge",
    combinedFlow,
    describe = asset => s"asset [${asset._1.persistedId}]",
    bufferSize = app.parallelism * 2,
    shutdownTimeout = () => app.settings.current.pipelineShutdownTimeout.seconds,
    restartOnFailure = app.isPipelineRestartEnabled
  )

  def run(
      source: Source[TAssetWithContext, NotUsed],
      outputSink: Sink[TAssetWithContext, Future[Seq[TAssetWithContext]]]): Future[Seq[TAssetWithContext]] =
    source
      .via(combinedFlow)
      .runWith(outputSink)

  /**
   * Offers the assets one at a time, each once the queue took the one before, so a recycle bin of any size queues under
   * backpressure while the caller goes on (`QueuedPipeline.offerAll`). The first that the queue refuses ends it, as the server is
   * stopping then: that one and the rest stay marked for purging, for the next start to queue.
   */
  def enqueue(assets: Seq[TAssetWithContext]): Unit =
    queue.offerAll(assets, left = "they stay marked for purging, and the next start queues them")

  def shutdown(): Unit = queue.shutdown()
