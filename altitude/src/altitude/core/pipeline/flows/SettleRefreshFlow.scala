package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.ImportOrigin
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.withContext

object SettleRefreshFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(app: Altitude, settled: ImportOrigin.Source.External => Unit)
      : Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    Flow[TDataAssetOrInvalidWithContext].mapAsync(1) {
      element =>
        val (ended, ctx) = element
        val (asset, refresh, cause) =
          ended.fold(done => (done.asset, done.refresh, None), dropped => (dropped.payload, dropped.refresh, Some(dropped.cause)))
        val file = refresh.flatMap(_.external)
        Future {
          try withContext(ctx)(file.foreach(settle(app, asset, _, cause)))
          finally file.foreach(settled)
          element
        }
    }

  private def settle(app: Altitude, asset: Asset, file: ImportOrigin.Source.External, cause: Option[DropCause]): Unit =
    try
      if cause.isDefined then app.service.asset.discardImages(asset.persistedId, AssetImage.uneditedAt(asset.fileKey))
      app.service.externalFolder.refreshEnded(file, asset, cause)
    catch case NonFatal(e) => logger.error(s"Recording what came of the refresh of ${asset.fileName} failed", e)
