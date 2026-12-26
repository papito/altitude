package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import scala.concurrent.ExecutionContext

import altitude.core.Altitude
import altitude.core.models.Feature
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.stage

object DetectFacesFlow:
  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    stage("Face detection", app.importParallelism) {
      dataAsset =>
        def marked(isFaceScanned: Boolean) = dataAsset.asset.copy(isFaceScanned = Some(isFaceScanned))

        if dataAsset.refresh.exists(_.keptFaces.isDefined) then Left(dataAsset)
        else if !app.settings.library.has(Feature.People) then Left(dataAsset.copy(asset = marked(false)))
        else
          debugInfo(s"\tDetecting faces ${dataAsset.asset.fileName}")
          Left(dataAsset.copy(asset = marked(true), detectedFaces = Some(app.service.faceRecognition.detect(dataAsset))))
    }
