package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import scala.concurrent.ExecutionContext

import altitude.core.Altitude
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.stage

/** Makes the Preview of an asset being refreshed, beside the one it has until the refresh completes */
object StagePreviewFlow:
  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    stage("Preview", app.importParallelism) {
      dataAsset =>
        debugInfo(s"\tGenerating the new preview of ${dataAsset.asset.fileName}")
        app.service.asset.stagePreview(dataAsset)
        Left(dataAsset)
    }
