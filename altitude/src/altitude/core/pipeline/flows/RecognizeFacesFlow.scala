package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import scala.concurrent.ExecutionContext

import altitude.core.Altitude
import altitude.core.DuplicateException
import altitude.core.SamePersonDetectedTwiceException
import altitude.core.pipeline.PipelineTypes.InvalidAsset
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.storingStage

object RecognizeFacesFlow:
  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    storingStage(app, "Face recognition", parallelism = 1, discard = app.service.faceRecognition.discardDetected) {
      dataAsset =>
        try
          dataAsset.detectedFaces.foreach {
            detected =>
              debugInfo(s"\tRecognizing faces ${dataAsset.asset.fileName}")
              app.service.faceRecognition.recognizeAndStore(dataAsset.asset, detected)
          }
          Left(dataAsset)
        catch
          case e: DuplicateException =>
            val message = e.message.getOrElse(s"The same face was detected twice in ${dataAsset.asset.fileName}")
            Right(InvalidAsset(dataAsset, SamePersonDetectedTwiceException(message)))
    }
