package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class ExternalFolderRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    folderId: T[String],
    path: T[String],
    isPathUnproven: T[Boolean],
    isPaused: T[Boolean],
    accountId: T[String],
    statusReason: T[Option[String]],
    lastScanAt: T[Option[OffsetDateTime]],
    scanNote: T[Option[String]],
    heldUpTo: T[Option[OffsetDateTime]],
    isRemoved: T[Boolean],
    removedAt: T[Option[OffsetDateTime]],
    isPurged: T[Boolean],
    createdAt: T[Option[OffsetDateTime]],
    updatedAt: T[Option[OffsetDateTime]])

object ExternalFolderRow extends Table[ExternalFolderRow]:
  override def tableName: String = "external_folder"
