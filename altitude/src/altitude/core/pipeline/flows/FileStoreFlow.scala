package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import scala.concurrent.ExecutionContext

import altitude.core.Altitude
import altitude.core.models.AssetRefresh
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.storingStage

object FileStoreFlow:
  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    storingStage(app, "File storage", app.importParallelism) {
      dataAsset =>
        val isToStore = dataAsset.refresh match
          case Some(AssetRefresh.OfVersion(_, isStored, _)) => !isStored
          case _ => dataAsset.ownFile.isDefined
        if isToStore then
          debugInfo(s"\tStoring asset ${dataAsset.asset.fileName}")
          app.service.fileStore.addAsset(dataAsset)
        Left(dataAsset)
    }
