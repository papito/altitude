package altitude.core.service

import org.apache.pekko.NotUsed
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Flow
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source

import scala.concurrent.Future

import altitude.core.pipeline.PipelineTypes.TAssetOrInvalid
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext

class VersionPipelineService(flow: Flow[TDataAssetWithContext, TAssetOrInvalidWithContext, NotUsed])(using ActorSystem[?]):
  def run(element: TDataAssetWithContext): Future[TAssetOrInvalid] =
    Source.single(element).via(flow).map(_._1).runWith(Sink.head)
