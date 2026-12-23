package altitude.core.pipeline

import java.nio.file.Path

import altitude.core.models.Asset
import altitude.core.models.AssetRefresh
import altitude.core.models.AssetWithData
import altitude.core.models.ImportOrigin
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.User

object PipelineTypes:
  /**
   * What a pipeline element's work runs in. `account` is the one that queued it: an import always has one, the startup's requeue
   * of purge-pending assets does not. `permissions` are that account's when it queued the work.
   */
  case class PipelineContext(repository: Repository, account: Option[User], permissions: Permissions = Permissions.none)

  /**
   * An asset the pipeline dropped and why, judged once as the drop is made, with its staged file for the pipeline's end to
   * discard, none for a file of an External folder, and its Import file to settle, or the refresh that it was
   */
  case class InvalidAsset(
      payload: Asset,
      cause: DropCause,
      stagedFile: Option[Path] = None,
      origin: Option[ImportOrigin] = None,
      refresh: Option[AssetRefresh] = None)

  object InvalidAsset:
    def apply(dataAsset: AssetWithData, failure: Throwable): InvalidAsset =
      InvalidAsset(dataAsset.asset, DropCause.of(failure), dataAsset.ownFile, dataAsset.origin, dataAsset.refresh)

  type TAssetOrInvalid = Either[Asset, InvalidAsset]
  type TDataAssetOrInvalid = Either[AssetWithData, InvalidAsset]
  type TDataAssetOrInvalidWithContext = (TDataAssetOrInvalid, PipelineContext)
  type TDataAssetWithContext = (AssetWithData, PipelineContext)
  type TAssetOrInvalidWithContext = (TAssetOrInvalid, PipelineContext)
  type TAssetWithContext = (Asset, PipelineContext)
