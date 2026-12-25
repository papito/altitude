package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import scala.concurrent.ExecutionContext

import altitude.core.Altitude
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.storingStage

/** Completes the refresh of an External asset, one at a time and in their order, as an import's faces are recognized */
object CompleteRefreshFlow:
  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    storingStage(app, "Refresh completion", parallelism = 1, discard = app.service.faceRecognition.discardDetected) {
      dataAsset =>
        debugInfo(s"\tCompleting the refresh of ${dataAsset.asset.fileName}")
        Left(dataAsset.copy(asset = app.service.externalAsset.completeRefresh(dataAsset)))
    }
