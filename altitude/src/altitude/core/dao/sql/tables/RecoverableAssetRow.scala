package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class RecoverableAssetRow[T[_]](
    repositoryId: T[String],
    assetId: T[String],
    externalFolderId: T[String],
    relPath: T[String],
    sizeBytes: T[Long],
    volume: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object RecoverableAssetRow extends Table[RecoverableAssetRow]:
  override def tableName: String = "recoverable_asset"
