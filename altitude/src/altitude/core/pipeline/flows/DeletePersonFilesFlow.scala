package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo

object DeletePersonFilesFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Moves every cover off the asset's Faces, then deletes their files. As the purge's first stage it drops a Recoverable asset
   * before any of that: no caller is to hand one to the queue, and the last stage, which refuses its row
   * (`LibraryService.deletePurgedAsset`), would come after its Preview, edited images and face images were gone. A removal makes
   * recoverable only assets that are not marked for purging yet, so one that passes here is not made recoverable before its row
   * goes. An asset whose covers cannot be moved stops here too: deleting its row would drop a cover through its key without a
   * repick and lose the cover Face's image.
   */
  def apply(app: Altitude, settled: TAssetWithContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    PurgeStage(settled) {
      asset =>
        val assetId = asset.persistedId
        debugInfo(s"\tRemoving PERSON files for asset $assetId")
        if app.service.asset.isRecoverable(assetId) then
          logger.warn(s"Asset $assetId is a Recoverable asset, which is not purged; it is left as it is")
          false
        else
          app.service.person.moveCoversOff(Set(assetId))
          app.service.person.purgeFaceFiles(app.service.person.getAllAssetFaces(assetId))
          true
    }
