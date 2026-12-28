package altitude.core.service.backup

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.util.Try

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BackupFormat
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.BackupSpec
import altitude.core.models.SettingType
import altitude.core.service.scan.PathRules

object BackupForm:
  private val KEEP_COUNT = SettingType.Integer(min = 1, max = Api.Constraints.MAX_BACKUPS_KEPT)

  // The default resolver reads 24:00 as 00:00
  private val HOUR_AND_MINUTE = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT)

private[backup] class BackupForm(app: Altitude, destinations: DestinationCheck):
  import BackupForm.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val dao = app.DAO.backup
  private val txManager = app.txManager
  private val F = FieldConst.Backup
  private val E = Const.Msg.Err

  private lazy val newMarkerId = BaseDao.genId

  def save(spec: BackupSpec): Unit = synchronized(checkAndStore(spec))

  @tailrec private def checkAndStore(spec: BackupSpec): Unit =
    val state = txManager.asReadOnly(dao.get)
    val markerId = state.markerId.filterNot(_ => state.isRestored).getOrElse(newMarkerId)
    val refused = ValidationException()

    def valid[T](field: String, entered: Either[String, T]): Option[T] =
      entered.left.foreach(error => refused.errors += field -> error)
      entered.toOption

    def scheduled[T](field: String, entered: Option[T], counts: Boolean, stored: T, error: String): T =
      if entered.isEmpty && counts then refused.errors += field -> error
      entered.getOrElse(stored)

    val format = valid(F.FORMAT, BackupFormat.values.find(_.dbValue == spec.format).toRight(E.CHOICE_UNKNOWN))
    val kind = valid(F.SCHEDULE_KIND, BackupScheduleKind.values.find(_.dbValue == spec.scheduleKind).toRight(E.CHOICE_UNKNOWN))
    val weekday = scheduled(
      F.SCHEDULE_WEEKDAY,
      DayOfWeek.values.find(_.getValue.toString == spec.weekday),
      counts = kind.contains(BackupScheduleKind.Weekly),
      state.schedule.weekday,
      E.CHOICE_UNKNOWN
    )
    val time = scheduled(
      F.SCHEDULE_MINUTE,
      Try(LocalTime.parse(spec.time, HOUR_AND_MINUTE)).toOption,
      counts = kind.exists(_ != BackupScheduleKind.Off),
      state.schedule.time,
      E.TIME_INVALID
    )
    val keepCount = valid(F.KEEP_COUNT, KEEP_COUNT.error(spec.keepCount).toLeft(spec.keepCount.toInt))

    val typed = valid(F.DESTINATION, PathRules.parsed(spec.destination))
    val isTurnedOff = kind.contains(BackupScheduleKind.Off) && state.schedule.kind != BackupScheduleKind.Off &&
      typed.map(_.toString) == state.destination
    val checked = typed.filterNot(_ => isTurnedOff).map(destinations.check(_, markerId, inUse))
    checked.flatMap(_.error).foreach(error => refused.errors += F.DESTINATION -> error)
    refused.trigger()

    val destination = typed.get
    val claimed = checked.flatMap(_ => valid(F.DESTINATION, destinations.claim(destination, markerId)))
    refused.trigger()

    var isStored = false
    try
      isStored = txManager.withTransaction {
        app.DAO.watchFolder.lockPaths()
        val isStillValid = checked.forall(_.inUse == inUse)
        if isStillValid then
          dao.save(
            destination.toString,
            markerId,
            format.get,
            spec.leavesOutPreviews,
            spec.includesJsonCopy,
            BackupSchedule(kind.get, weekday, time),
            keepCount.get)
        isStillValid
      }
    finally if !isStored && claimed.contains(true) then destinations.release(destination)
    if isStored then
      logger.info(
        s"Saved the System Backups page: ${format.get} into $destination, Previews left out: ${spec.leavesOutPreviews}, " +
          s"JSON copy included: ${spec.includesJsonCopy}, schedule ${kind.get}, ${keepCount.get} to keep")
    else checkAndStore(spec)

  private def inUse: List[PathRules.InUse] =
    RequestContext.repository.withValue(None)(app.service.watchFolder.inUse())
