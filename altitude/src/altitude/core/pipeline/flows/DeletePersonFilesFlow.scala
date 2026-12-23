package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.withContext

object DeletePersonFilesFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Moves every cover off the asset's Faces, then deletes their files. As the purge's first stage it drops a Recoverable asset
   * before any of that: no caller is to hand one to the queue, and the last stage, which refuses its row
   * (`LibraryService.deletePurgedAsset`), would come after its Preview, edited images and face images were gone. A removal makes
   * recoverable only assets that are not marked for purging yet, so one that passes here is not made recoverable before its row
   * goes. An asset whose covers cannot be moved stops here too, still purge-pending for the startup job: deleting its row would
   * drop a cover through its key without a repick and lose the cover Face's files.
   *
   * It calls `settled` for each asset that it drops, because the last stage never sees those.
   */
  def apply(app: Altitude, settled: PipelineContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext].mapConcat {
      case (asset, ctx) =>
        withContext(ctx) {
          debugInfo(s"\tRemoving PERSON files for asset ${asset.persistedId}")

          val goesOn =
            try
              if app.service.asset.isRecoverable(asset.persistedId) then
                logger.warn(s"Asset ${asset.persistedId} is a Recoverable asset, which is not purged; it is left as it is")
                false
              else
                app.service.person.moveCoversOff(Set(asset.persistedId))
                true
            catch
              case ex: Exception =>
                logger.error(
                  s"Error moving the covers off the faces of asset ${asset.persistedId}, or reading whether it is a Recoverable " +
                    "asset; it stays purge-pending",
                  ex)
                false

          if goesOn then
            try app.service.person.purgeFaceFiles(app.service.person.getAllAssetFaces(asset.persistedId))
            catch
              case ex: Exception =>
                logger.error(s"Error purging PERSON file data for asset ${asset.persistedId}", ex)
            List((asset, ctx))
          else
            settled(ctx)
            Nil
        }
    }
