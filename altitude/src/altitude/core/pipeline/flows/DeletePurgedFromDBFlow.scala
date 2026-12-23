package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Future

import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.withContext

object DeletePurgedFromDBFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /** The purge's last stage. It calls `settled` for every asset that reaches it, whether or not it deletes the asset. */
  def apply(app: Altitude, settled: PipelineContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext].mapAsync(app.parallelism) {
      case (asset, ctx) =>
        try
          withContext(ctx) {
            debugInfo(s"\tDeleting purged asset from the database ${asset.persistedId}")

            // A row that cannot be deleted stays marked for purging, for the startup job to queue again
            try app.service.library.deletePurgedAsset(asset.persistedId)
            catch
              // Gone already, as where it was queued twice; or no asset to purge, whose row is left as it is
              case _: NotFoundException =>
                logger.debug(s"Asset ${asset.persistedId} has no row to purge: it is gone, or is not one to purge")
              case ex: Exception =>
                logger.error(s"Error deleting purged asset ${asset.persistedId} from the database", ex)

            // It may have been the last that an External folder which was removed waited for
            if asset.isExternal then app.service.externalFolder.finishRemovals()
          }
        finally settled(ctx)

        Future.successful(asset, ctx)
    }
