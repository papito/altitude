package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.StorageException
import altitude.core.models.Asset
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils.withContext

private[flows] object PurgeStage:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(settled: TAssetWithContext => Unit)(work: Asset => Boolean): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext].mapConcat {
      case element @ (asset, ctx) =>
        val stays = s"Asset ${asset.persistedId} stays marked for purging and is tried again daily and at the next start"
        val goesOn =
          try withContext(ctx)(work(asset))
          catch
            case failure: StorageException =>
              logger.warn(s"$stays. ${failure.msg}")
              false
            case ex: Exception =>
              logger.error(stays, ex)
              false
        if goesOn then List(element)
        else
          settled(element)
          Nil
    }
