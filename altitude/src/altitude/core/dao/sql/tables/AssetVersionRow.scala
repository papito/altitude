package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class AssetVersionRow[T[_]](
    repositoryId: T[String],
    assetId: T[String],
    version: T[Int],
    fileKey: T[String],
    checksum: T[String],
    mediaType: T[String],
    mediaSubtype: T[String],
    mimeType: T[String],
    filename: T[String],
    sizeBytes: T[Long],
    width: T[Int],
    height: T[Int],
    source: T[String],
    restoredFrom: T[Option[Int]],
    comment: T[Option[String]],
    createdByAccountId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object AssetVersionRow extends Table[AssetVersionRow]:
  override def tableName: String = "asset_version"
