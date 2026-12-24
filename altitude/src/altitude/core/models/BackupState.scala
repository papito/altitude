package altitude.core.models

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/** The form a Backup is written in. Persist `dbValue`, never the enum name. */
enum BackupFormat(val dbValue: String):
  case Incremental extends BackupFormat("incremental")
  case Archive extends BackupFormat("archive")

object BackupFormat:
  def fromDbValue(value: String): BackupFormat =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown Backup format: $value"))

/** How often a backup runs by itself. Persist `dbValue`, never the enum name. */
enum BackupScheduleKind(val dbValue: String):
  case Off extends BackupScheduleKind("off")
  case Daily extends BackupScheduleKind("daily")
  case Weekly extends BackupScheduleKind("weekly")

object BackupScheduleKind:
  def fromDbValue(value: String): BackupScheduleKind =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown backup schedule: $value"))

/** How a backup run ended. Persist `dbValue`, never the enum name. */
enum BackupOutcome(val dbValue: String):
  /** A Backup was made, though originals may have been missing (`BackupRun.missingFiles`) */
  case Succeeded extends BackupOutcome("succeeded")
  case Failed extends BackupOutcome("failed")

object BackupOutcome:
  def fromDbValue(value: String): BackupOutcome =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown backup outcome: $value"))

/** `time` is in the server's time zone. `weekday` counts only when weekly, and `time` unless off. */
case class BackupSchedule(kind: BackupScheduleKind, weekday: DayOfWeek, time: LocalTime)

/**
 * The last backup run. One under way has neither `endedAt` nor `outcome`, `error` is there exactly when it failed, and
 * `missingFiles`, how many originals it did not find whole on the disk, exactly when it succeeded. The Backup may still have some
 * of those, from an earlier one.
 */
case class BackupRun(
    startedAt: LocalDateTime,
    endedAt: Option[LocalDateTime],
    outcome: Option[BackupOutcome],
    error: Option[String],
    missingFiles: Option[Int])

/**
 * What the server keeps of its backups. `destination` is the directory on the server that they go to and `markerId` the ID in its
 * marker file; neither is there until an Admin saves the Backup page, nor is `scheduleSavedAt`. `keepCount` is how many Backups
 * stay. `isRestored` is whether a Server restore turned the schedule off and no Admin has saved it since.
 */
case class BackupState(
    destination: Option[String],
    markerId: Option[String],
    format: BackupFormat,
    schedule: BackupSchedule,
    keepCount: Int,
    scheduleSavedAt: Option[LocalDateTime],
    isRestored: Boolean,
    lastRun: Option[BackupRun])
  extends BaseModel
  with NoId
  with NoDates
