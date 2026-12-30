package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import scala.concurrent.ExecutionContext

import altitude.core.Altitude
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.storingStage

object CompleteRefreshFlow:
  def apply(
      app: Altitude,
      complete: AssetWithData => Asset): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    storingStage(app, "Refresh completion", parallelism = 1, discard = app.service.faceRecognition.discardDetected) {
      dataAsset =>
        debugInfo(s"\tCompleting the refresh of ${dataAsset.asset.fileName}")
        Left(dataAsset.copy(asset = complete(dataAsset)))
    }
