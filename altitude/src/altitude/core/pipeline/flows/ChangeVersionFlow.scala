package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow

import altitude.core.Altitude
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.pipeline.sinks.AssetErrorLoggingSink

object ChangeVersionFlow:
  def apply(app: Altitude): Flow[TDataAssetWithContext, TAssetOrInvalidWithContext, NotUsed] =
    Flow[TDataAssetWithContext]
      .via(CheckMediaTypeFlow(app))
      .via(ExtractMetadataFlow(app))
      .via(CompareVersionFlow(app))
      .via(DetectFacesFlow(app))
      .via(MeasureImageFlow(app))
      .via(AddPreviewFlow(app))
      .via(FileStoreFlow(app))
      .via(CompleteRefreshFlow(app, app.service.version.complete(_)))
      .via(StripBinaryDataFlow())
      .alsoTo(AssetErrorLoggingSink())
