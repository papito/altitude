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

/**
 * Refreshes the External assets whose originals were rewritten: the stages of the import pipeline that read the file, over the
 * file where it is, and then one transaction that has the asset be what they made of it (`ExternalAssetService.completeRefresh`).
 * No stage before that writes anything of the asset, so a refresh that is dropped, or that a stop cuts off, leaves it as it was,
 * and none of the stages that undo an import is here. The import dispatcher's threads bound it and every import together.
 *
 * A refresh is no file of an Import. One that a stop cuts off is offered again by the first scan after the next start, since the
 * External folder remembers the file as one that changed until its refresh is complete.
 */
class RefreshPipelineService(app: Altitude):
  implicit val system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  /**
   * Keyed by External folder ID (**A refresh**, `docs/progress.md`). Whoever calls `addToQueue` calls `taken` first, and `lost`
   * if the queue refuses the asset; `SettleRefreshFlow` settles each one queued. Lazy: `app.service` cannot be read while it is
   * being built.
   */
  lazy val tally: QueueTally = QueueTally(app.service.progress, TaskClass.ExternalFolder, TaskPhase.Refreshing)

  private val flow: Flow[TDataAssetWithContext, TAssetOrInvalidWithContext, NotUsed] = Flow[TDataAssetWithContext]
    .groupBy(Int.MaxValue, _._2.repository.id)
    .via(CheckMediaTypeFlow(app))
    .via(ExtractMetadataFlow(app))
    .via(DetectFacesFlow(app))
    .via(MeasureImageFlow(app))
    .via(AddPreviewFlow(app))
    .via(CompleteRefreshFlow(app))
    .via(SettleRefreshFlow(app, refresh => tally.settled(refresh.file.externalFolderId)))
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

  /** Offers an asset with its file, and the refresh it is to have (`AssetWithData.refresh`), waiting while the queue is full */
  def addToQueue(asset: TDataAssetWithContext): Future[Unit] = queue.offer(asset)

  def shutdown(): Unit = queue.shutdown()
