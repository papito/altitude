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
