package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class ExternalFileRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    externalFolderId: T[String],
    relPath: T[String],
    sizeBytes: T[Long],
    modifiedAt: T[Long],
    foundAt: T[OffsetDateTime],
    checksum: T[Option[String]],
    state: T[String],
    attempts: T[Int],
    assetId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object ExternalFileRow extends Table[ExternalFileRow]:
  override def tableName: String = "external_file"
