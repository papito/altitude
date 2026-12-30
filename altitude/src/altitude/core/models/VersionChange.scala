package altitude.core.models

case class SeenVersion(version: Int, fileKey: String)

object SeenVersion:
  def of(asset: Asset): SeenVersion = SeenVersion(asset.version, asset.fileKey)

enum VersionChange:
  def former: Asset

  def nextVersion: Int = this match
    case add: Add => add.former.version + 1
    case delete: DeleteLatest => delete.before

  case Add(former: Asset, source: VersionSource, restoredFrom: Option[Int] = None, comment: Option[String] = None)

  case DeleteLatest(former: Asset, before: Int)
