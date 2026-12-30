package altitude.core.service

import org.apache.pekko.NotUsed
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Flow

import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.AltitudeActorSystem
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.pipeline.QueuedPipeline
import altitude.core.pipeline.QueueTally
import altitude.core.pipeline.flows.AddPreviewFlow
import altitude.core.pipeline.flows.CheckMediaTypeFlow
import altitude.core.pipeline.flows.CompleteRefreshFlow
import altitude.core.pipeline.flows.DetectFacesFlow
import altitude.core.pipeline.flows.ExtractMetadataFlow
import altitude.core.pipeline.flows.MeasureImageFlow
import altitude.core.pipeline.flows.SettleRefreshFlow
import altitude.core.pipeline.flows.StripBinaryDataFlow
import altitude.core.pipeline.sinks.AssetErrorLoggingSink

class RefreshPipelineService(app: Altitude):
  implicit val system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  lazy val tally: QueueTally = QueueTally(app.service.progress, TaskClass.ExternalFolder, TaskPhase.Refreshing)

  private val flow: Flow[TDataAssetWithContext, TAssetOrInvalidWithContext, NotUsed] = Flow[TDataAssetWithContext]
    .groupBy(Int.MaxValue, _._2.repository.id)
    .via(CheckMediaTypeFlow(app))
    .via(ExtractMetadataFlow(app))
    .via(DetectFacesFlow(app))
    .via(MeasureImageFlow(app))
    .via(AddPreviewFlow(app))
    .via(CompleteRefreshFlow(app, app.service.externalAsset.completeRefresh(_)))
    .via(SettleRefreshFlow(app, file => tally.settled(file.externalFolderId)))
    .via(StripBinaryDataFlow())
    .mergeSubstreams
    .alsoTo(AssetErrorLoggingSink())

  private val queue = QueuedPipeline[TDataAssetWithContext](
    "refresh",
    flow,
    describe = _._1.asset.fileName,
    bufferSize = app.parallelism * 2,
    shutdownTimeout = () => app.settings.server.pipelineShutdownTimeout.seconds,
    restartOnFailure = app.isPipelineRestartEnabled,
    whenFailed = () => tally.failAll()
  )

  def addToQueue(asset: TDataAssetWithContext): Future[Unit] = queue.offer(asset)

  def shutdown(): Unit = queue.shutdown()
