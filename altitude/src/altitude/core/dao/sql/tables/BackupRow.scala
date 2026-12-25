package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

/** The `backup` table: exactly one row, whose ID is an integer rather than a UUID string. */
case class BackupRow[T[_]](
    id: T[Int],
    destination: T[Option[String]],
    markerId: T[Option[String]],
    format: T[String],
    leavesOutPreviews: T[Boolean],
    includesJsonCopy: T[Boolean],
    scheduleKind: T[String],
    scheduleWeekday: T[Int],
    scheduleMinute: T[Int],
    keepCount: T[Int],
    scheduleSavedAt: T[Option[OffsetDateTime]],
    isRestored: T[Boolean],
    lastStartedAt: T[Option[OffsetDateTime]],
    lastEndedAt: T[Option[OffsetDateTime]],
    lastOutcome: T[Option[String]],
    lastError: T[Option[String]],
    lastMissingFiles: T[Option[Int]])

object BackupRow extends Table[BackupRow]:
  override def tableName: String = "backup"
