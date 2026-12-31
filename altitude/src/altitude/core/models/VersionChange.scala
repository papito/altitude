package altitude.core.models

case class SeenVersion(version: Int, fileKey: String)

object SeenVersion:
  def of(asset: Asset): SeenVersion = SeenVersion(asset.version, asset.fileKey)

enum VersionChange:
  def former: Asset

  def nextVersion: Int = this match
    case delete: DeleteLatest => delete.before
    case _ => former.version + 1

  case Edit(former: Asset, recipe: EditRecipe)

  case Upload(former: Asset, comment: Option[String])

  case MakeLatest(former: Asset, restoredFrom: Int)

  case DeleteLatest(former: Asset, before: Int)
