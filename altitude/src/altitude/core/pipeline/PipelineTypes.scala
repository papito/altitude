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
  case class PipelineContext(repository: Repository, account: Option[User], permissions: Permissions = Permissions.none)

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
