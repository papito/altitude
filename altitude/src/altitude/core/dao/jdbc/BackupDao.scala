package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.temporal.ChronoField
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.BackupRow
import altitude.core.models.BackupFormat
import altitude.core.models.BackupOutcome
import altitude.core.models.BackupRun
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.BackupState
import altitude.core.util.Query
import altitude.core.util.Util

abstract class BackupDao(override val config: Config) extends BaseDao[BackupState] with altitude.core.dao.BackupDao:

  override val tableName = "backup"

  // The table has no repository_id
  final override protected val repositoryScoped = false

  final override type Row[T[_]] = BackupRow[T]
  final override protected def table: Table[Row] = BackupRow

  override protected def toModel(row: BackupRow[Sc]): BackupState =
    BackupState(
      destination = row.destination,
      markerId = row.markerId,
      format = BackupFormat.fromDbValue(row.format),
      leavesOutPreviews = row.leavesOutPreviews,
      includesJsonCopy = row.includesJsonCopy,
      schedule = scheduleOf(row.scheduleKind, row.scheduleWeekday, row.scheduleMinute),
      keepCount = row.keepCount,
      scheduleSavedAt = row.scheduleSavedAt.map(toLocalDateTime),
      isRestored = row.isRestored,
      lastRun = row.lastStartedAt.map {
        startedAt =>
          BackupRun(
            startedAt = toLocalDateTime(startedAt),
            endedAt = row.lastEndedAt.map(toLocalDateTime),
            outcome = row.lastOutcome.map(BackupOutcome.fromDbValue),
            error = row.lastError,
            missingFiles = row.lastMissingFiles
          )
      }
    )

  override protected def makeModel(rec: Map[String, AnyRef]): BackupState =
    def text(field: String): Option[String] = Option(rec(field)).map(_.toString)

    BackupState(
      destination = text(FieldConst.Backup.DESTINATION),
      markerId = text(FieldConst.Backup.MARKER_ID),
      format = BackupFormat.fromDbValue(rec(FieldConst.Backup.FORMAT).toString),
      leavesOutPreviews = getBooleanField(rec(FieldConst.Backup.LEAVES_OUT_PREVIEWS)),
      includesJsonCopy = getBooleanField(rec(FieldConst.Backup.INCLUDES_JSON_COPY)),
      schedule = scheduleOf(
        rec(FieldConst.Backup.SCHEDULE_KIND).toString,
        getIntField(rec(FieldConst.Backup.SCHEDULE_WEEKDAY)),
        getIntField(rec(FieldConst.Backup.SCHEDULE_MINUTE))
      ),
      keepCount = getIntField(rec(FieldConst.Backup.KEEP_COUNT)),
      scheduleSavedAt = getDateTimeField(rec.get(FieldConst.Backup.SCHEDULE_SAVED_AT)),
      isRestored = getBooleanField(rec(FieldConst.Backup.IS_RESTORED)),
      lastRun = getDateTimeField(rec.get(FieldConst.Backup.LAST_STARTED_AT)).map {
        startedAt =>
          BackupRun(
            startedAt = startedAt,
            endedAt = getDateTimeField(rec.get(FieldConst.Backup.LAST_ENDED_AT)),
            outcome = text(FieldConst.Backup.LAST_OUTCOME).map(BackupOutcome.fromDbValue),
            error = text(FieldConst.Backup.LAST_ERROR),
            missingFiles = Option(rec(FieldConst.Backup.LAST_MISSING_FILES)).map(getIntField)
          )
      }
    )

  private def scheduleOf(kind: String, weekday: Int, minute: Int): BackupSchedule =
    BackupSchedule(BackupScheduleKind.fromDbValue(kind), DayOfWeek.of(weekday), LocalTime.MIDNIGHT.plusMinutes(minute))

  // The table's one row
  override def get: BackupState = getOneByQuery(new Query())

  override def save(
      destination: String,
      markerId: String,
      format: BackupFormat,
      leavesOutPreviews: Boolean,
      includesJsonCopy: Boolean,
      schedule: BackupSchedule,
      keepCount: Int): Unit =
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Backup.DESTINATION} = ?,
             ${FieldConst.Backup.MARKER_ID} = ?,
             ${FieldConst.Backup.FORMAT} = ?,
             ${FieldConst.Backup.LEAVES_OUT_PREVIEWS} = ?,
             ${FieldConst.Backup.INCLUDES_JSON_COPY} = ?,
             ${FieldConst.Backup.SCHEDULE_KIND} = ?,
             ${FieldConst.Backup.SCHEDULE_WEEKDAY} = ?,
             ${FieldConst.Backup.SCHEDULE_MINUTE} = ?,
             ${FieldConst.Backup.KEEP_COUNT} = ?,
             ${FieldConst.Backup.SCHEDULE_SAVED_AT} = ?,
             ${FieldConst.Backup.IS_RESTORED} = ?
    """

    updateByBySql(
      sql,
      List(
        destination,
        markerId,
        format.dbValue,
        nativeBool(leavesOutPreviews),
        nativeBool(includesJsonCopy),
        schedule.kind.dbValue,
        schedule.weekday.getValue,
        schedule.time.get(ChronoField.MINUTE_OF_DAY),
        keepCount,
        nativeUtcTimestamp(Util.utcNow),
        nativeBool(false)
      )
    ): Unit

  override def startRun(): Unit =
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Backup.LAST_STARTED_AT} = ?,
             ${FieldConst.Backup.LAST_ENDED_AT} = NULL,
             ${FieldConst.Backup.LAST_OUTCOME} = NULL,
             ${FieldConst.Backup.LAST_ERROR} = NULL,
             ${FieldConst.Backup.LAST_MISSING_FILES} = NULL
    """

    updateByBySql(sql, List(nativeUtcTimestamp(Util.utcNow))): Unit

  override def finishRun(missingFiles: Int): Boolean =
    endRun(BackupOutcome.Succeeded, FieldConst.Backup.LAST_MISSING_FILES, missingFiles)

  override def failRun(error: String): Boolean = endRun(BackupOutcome.Failed, FieldConst.Backup.LAST_ERROR, error)

  /** Ends the run under way, if there is one, with what its outcome tells in `column` */
  private def endRun(outcome: BackupOutcome, column: String, value: Any): Boolean =
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Backup.LAST_ENDED_AT} = ?,
             ${FieldConst.Backup.LAST_OUTCOME} = ?,
             $column = ?
       WHERE ${FieldConst.Backup.LAST_STARTED_AT} IS NOT NULL
         AND ${FieldConst.Backup.LAST_ENDED_AT} IS NULL
    """

    updateByBySql(sql, List(nativeUtcTimestamp(Util.utcNow), outcome.dbValue, value)) == 1
