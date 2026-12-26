package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Future

import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.withContext

object DeletePurgedFromDBFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(app: Altitude, settled: TAssetWithContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext].mapAsync(app.parallelism) {
      case element @ (asset, ctx) =>
        try
          withContext(ctx) {
            debugInfo(s"\tDeleting purged asset from the database ${asset.persistedId}")

            try app.service.purge.deletePurgedAsset(asset.persistedId)
            catch
              case _: NotFoundException =>
                logger.debug(s"Asset ${asset.persistedId} has no row to purge: it is gone, or is not one to purge")
              case ex: Exception =>
                logger.error(s"Error deleting purged asset ${asset.persistedId} from the database", ex)

            if asset.isExternal then app.service.externalFolder.finishRemovals()
          }
        finally settled(element)

        Future.successful(element)
    }
