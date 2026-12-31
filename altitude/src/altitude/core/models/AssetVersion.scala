package altitude.core.models

import java.time.LocalDateTime

enum VersionSource(val dbValue: String):
  case Import extends VersionSource("import")
  case Edit extends VersionSource("edit")
  case Upload extends VersionSource("upload")
  case Restored extends VersionSource("restored")

object VersionSource:
  def fromDbValue(value: String): VersionSource =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown version source: $value"))

object AssetVersion:
  def of(asset: Asset, source: VersionSource, createdByAccountId: Option[String]): AssetVersion =
    AssetVersion(
      assetId = asset.persistedId,
      version = asset.version,
      fileKey = asset.fileKey,
      checksum = asset.checksum,
      assetType = asset.assetType,
      fileName = asset.fileName,
      sizeBytes = asset.sizeBytes,
      width = asset.width,
      height = asset.height,
      source = source,
      createdByAccountId = createdByAccountId
    )

case class AssetVersion(
    assetId: String,
    version: Int,
    fileKey: String,
    checksum: String,
    assetType: AssetType,
    fileName: String,
    sizeBytes: Long,
    width: Int,
    height: Int,
    source: VersionSource,
    restoredFrom: Option[Int] = None,
    comment: Option[String] = None,
    createdByAccountId: Option[String] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
  with NoId
  with OriginalFile

case class ListedVersion(version: AssetVersion, createdBy: Option[String])
