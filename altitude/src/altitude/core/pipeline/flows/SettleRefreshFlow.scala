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
import altitude.core.models.AssetRefresh
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.withContext

/**
 * The last stage of a refresh: the External folder is told what came of it. One that was dropped leaves the asset as it was, so
 * all there is to undo is the Preview that was made for it. It then calls `settled` for every refresh, dropped or not.
 */
object SettleRefreshFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(
      app: Altitude,
      settled: AssetRefresh => Unit): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    Flow[TDataAssetOrInvalidWithContext].mapAsync(1) {
      element =>
        val (ended, ctx) = element
        val (asset, refresh, cause) =
          ended.fold(done => (done.asset, done.refresh, None), dropped => (dropped.payload, dropped.refresh, Some(dropped.cause)))
        Future {
          // Not under the guard: the drop is reported with its own cause
          try withContext(ctx)(refresh.foreach(settle(app, asset, _, cause)))
          finally refresh.foreach(settled)
          element
        }
    }

  private def settle(app: Altitude, asset: Asset, refresh: AssetRefresh, cause: Option[DropCause]): Unit =
    try
      // First: once the refresh has ended, another may write a Preview of the same content
      if cause.isDefined then
        val preview = AssetImage.Preview(Some(Asset.contentKeyOf(asset.checksum)))
        app.service.asset.discardImages(asset.persistedId, List(preview))
      app.service.externalFolder.refreshEnded(refresh.file, asset, cause)
    // What is remembered of the file stays as it was, so a later scan has the asset refreshed again
    catch case NonFatal(e) => logger.error(s"Recording what came of the refresh of ${asset.fileName} failed", e)
