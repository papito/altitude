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
    goneAt: T[Option[OffsetDateTime]],
    maybeSeenAt: T[Option[OffsetDateTime]],
    changedAt: T[Option[OffsetDateTime]],
    volume: T[Option[String]],
    checksum: T[Option[String]],
    newChecksum: T[Option[String]],
    isSamePicture: T[Option[Boolean]],
    acceptedChecksum: T[Option[String]],
    refreshBeganAt: T[Option[OffsetDateTime]],
    state: T[String],
    attempts: T[Int],
    assetId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object ExternalFileRow extends Table[ExternalFileRow]:
  override def tableName: String = "external_file"
