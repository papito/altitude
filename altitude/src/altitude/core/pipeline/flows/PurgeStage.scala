package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.StorageException
import altitude.core.models.Asset
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils.withContext

/**
 * A stage of the purge before the one that deletes the row. It passes on the assets for which `work` answers true. Where it
 * fails, as with a file that cannot be deleted, the asset stays marked for purging: its row and those of its Faces are all that
 * the next try finds the files by. It calls `settled` for each asset that it drops, because the last stage never sees those.
 */
private[flows] object PurgeStage:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(settled: TAssetWithContext => Unit)(work: Asset => Boolean): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext].mapConcat {
      case element @ (asset, ctx) =>
        val stays = s"Asset ${asset.persistedId} stays marked for purging and is tried again daily and at the next start"
        val goesOn =
          try withContext(ctx)(work(asset))
          catch
            // With no stack trace: while a store is down, every asset of a purge comes here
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
