package altitude.core.models

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

import altitude.core.util.Util

enum BackupFormat(val dbValue: String):
  case Incremental extends BackupFormat("incremental")
  case Archive extends BackupFormat("archive")

object BackupFormat:
  def fromDbValue(value: String): BackupFormat =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown Backup format: $value"))

enum BackupScheduleKind(val dbValue: String):
  case Off extends BackupScheduleKind("off")
  case Daily extends BackupScheduleKind("daily")
  case Weekly extends BackupScheduleKind("weekly")

object BackupScheduleKind:
  def fromDbValue(value: String): BackupScheduleKind =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown backup schedule: $value"))

enum BackupOutcome(val dbValue: String):
  case Succeeded extends BackupOutcome("succeeded")
  case Failed extends BackupOutcome("failed")

object BackupOutcome:
  def fromDbValue(value: String): BackupOutcome =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown backup outcome: $value"))

case class BackupSchedule(kind: BackupScheduleKind, weekday: DayOfWeek, time: LocalTime):

  def firstAfter(moment: Instant, zone: ZoneId): Option[Instant] =
    // A time that a clock change skips moves forward, which near midnight can put yesterday's run on today
    val yesterday = moment.atZone(zone).toLocalDate.minusDays(1)
    val days = kind match
      case BackupScheduleKind.Off => Iterator.empty
      case BackupScheduleKind.Daily => Iterator.iterate(yesterday)(_.plusDays(1))
      case BackupScheduleKind.Weekly =>
        Iterator.iterate(yesterday.`with`(TemporalAdjusters.nextOrSame(weekday)))(_.plusWeeks(1))
    days.map(_.atTime(time).atZone(zone).toInstant).find(_.isAfter(moment))

case class BackupSpec(
    destination: String,
    format: String,
    leavesOutPreviews: Boolean,
    includesJsonCopy: Boolean,
    scheduleKind: String,
    weekday: String,
    time: String,
    keepCount: String)

object BackupSpec:
  def of(state: BackupState): BackupSpec =
    BackupSpec(
      destination = state.destination.getOrElse(""),
      format = state.format.dbValue,
      leavesOutPreviews = state.leavesOutPreviews,
      includesJsonCopy = state.includesJsonCopy,
      scheduleKind = state.schedule.kind.dbValue,
      weekday = state.schedule.weekday.getValue.toString,
      time = state.schedule.time.toString,
      keepCount = state.keepCount.toString
    )

case class BackupRun(
    startedAt: LocalDateTime,
    endedAt: Option[LocalDateTime],
    outcome: Option[BackupOutcome],
    error: Option[String],
    missingFiles: Option[Int])

case class BackupState(
    destination: Option[String],
    markerId: Option[String],
    format: BackupFormat,
    leavesOutPreviews: Boolean,
    includesJsonCopy: Boolean,
    schedule: BackupSchedule,
    keepCount: Int,
    scheduleSavedAt: Option[LocalDateTime],
    isRestored: Boolean,
    lastRun: Option[BackupRun])
  extends BaseModel
  with NoId
  with NoDates:

  def nextRun(now: Instant, zone: ZoneId, passedOver: Option[Instant] = None): Option[Instant] =
    schedule.firstAfter(latest(now, passedOver).getOrElse(now), zone)

  def passedOverAt(now: Instant, passedOver: Option[Instant]): Option[Instant] =
    if latest(now, passedOver).isEmpty then Some(now) else passedOver

  private def latest(now: Instant, passedOver: Option[Instant]): Option[Instant] =
    val stored = List(scheduleSavedAt, lastRun.map(_.startedAt), lastRun.flatMap(_.endedAt)).flatten.map(Util.instantOf)
    // After the system clock is set back, a stored time can be in the future and would hold off every backup until then
    (stored ++ passedOver).filterNot(_.isAfter(now)).maxOption
