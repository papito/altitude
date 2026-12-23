package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import altitude.core.Altitude
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo

object DeleteAssetFilesFlow:
  def apply(app: Altitude, settled: TAssetWithContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    PurgeStage(settled) {
      asset =>
        debugInfo(s"\tRemoving files for ${asset.persistedId}")
        app.service.fileStore.purgeAssetById(asset.persistedId)
        true
    }
