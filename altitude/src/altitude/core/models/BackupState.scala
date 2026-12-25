package altitude.core.models

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

import altitude.core.util.Util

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
case class BackupSchedule(kind: BackupScheduleKind, weekday: DayOfWeek, time: LocalTime):

  /**
   * The first scheduled moment after `moment`, by the clock of `zone`; none when off. A time that a clock change skips is as much
   * later as the clock is put forward, and one that it repeats is the first of the two.
   */
  def firstAfter(moment: Instant, zone: ZoneId): Option[Instant] =
    // A clock change near midnight can put off the time of the day before to this day
    val yesterday = moment.atZone(zone).toLocalDate.minusDays(1)
    val days = kind match
      case BackupScheduleKind.Off => Iterator.empty
      case BackupScheduleKind.Daily => Iterator.iterate(yesterday)(_.plusDays(1))
      case BackupScheduleKind.Weekly =>
        Iterator.iterate(yesterday.`with`(TemporalAdjusters.nextOrSame(weekday)))(_.plusWeeks(1))
    days.map(_.atTime(time).atZone(zone).toInstant).find(_.isAfter(moment))

/**
 * What an Admin enters on the Backup page, as text but for the checkboxes: a choice by its `dbValue`, a weekday as 1 to 7, a time
 * as HH:mm
 */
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
  /** The form over what is stored; the destination is empty until an Admin saves the page */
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

  /**
   * The first scheduled moment after the schedule's save, the start and the end of the last run, and `passedOver`, the moment up
   * to which the caller has dealt with the schedule. It is due once `now` has reached it. A time after `now`, as from before the
   * clock was set back, does not count, or no backup would start until then. If none counts, a caller that asks again and again
   * has to take `passedOver` from [[passedOverAt]], or the answer would always be after `now`.
   */
  def nextRun(now: Instant, zone: ZoneId, passedOver: Option[Instant] = None): Option[Instant] =
    schedule.firstAfter(latest(now, passedOver).getOrElse(now), zone)

  /** `passedOver` for [[nextRun]] from `now` on: `now` itself if no time counts */
  def passedOverAt(now: Instant, passedOver: Option[Instant]): Option[Instant] =
    if latest(now, passedOver).isEmpty then Some(now) else passedOver

  private def latest(now: Instant, passedOver: Option[Instant]): Option[Instant] =
    val stored = List(scheduleSavedAt, lastRun.map(_.startedAt), lastRun.flatMap(_.endedAt)).flatten.map(Util.instantOf)
    (stored ++ passedOver).filterNot(_.isAfter(now)).maxOption
