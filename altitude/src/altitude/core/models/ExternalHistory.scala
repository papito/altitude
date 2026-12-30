package altitude.core.models

import java.time.LocalDateTime
import java.time.ZoneId

import altitude.core.Const
import altitude.core.util.DateRange
import altitude.core.util.JsonCodec

enum ExternalHistoryKind(val dbValue: String):
  case Removed extends ExternalHistoryKind("removed")

  case RemovedGone extends ExternalHistoryKind("removed_gone")

  case HoldBegun extends ExternalHistoryKind("hold_begun")

  case HoldEnded extends ExternalHistoryKind("hold_ended")

  case ChangesAccepted extends ExternalHistoryKind("changes_accepted")

  case PathEdited extends ExternalHistoryKind("path_edited")

  case PathProven extends ExternalHistoryKind("path_proven")

  case Paused extends ExternalHistoryKind("paused")

  case Resumed extends ExternalHistoryKind("resumed")

  case Unavailable extends ExternalHistoryKind("unavailable")

  case Available extends ExternalHistoryKind("available")

  case Deleted extends ExternalHistoryKind("deleted")

  case Restored extends ExternalHistoryKind("restored")

  case PurgedNow extends ExternalHistoryKind("purged_now")

  case Returned extends ExternalHistoryKind("returned")

  case WindowEnded extends ExternalHistoryKind("window_ended")

object ExternalHistoryKind:
  val EVERY: Set[ExternalHistoryKind] = values.toSet

  def fromDbValue(value: String): ExternalHistoryKind =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown External folder history kind: $value"))

enum ExternalHistoryGroup(val label: String, val kinds: List[ExternalHistoryKind]):
  def isIn(kept: Set[ExternalHistoryKind]): Boolean = kinds.forall(kept.contains)

  case Removals extends ExternalHistoryGroup("Removals", List(ExternalHistoryKind.Removed, ExternalHistoryKind.RemovedGone))
  case RemovalHolds
    extends ExternalHistoryGroup(
      "Removal holds",
      List(ExternalHistoryKind.HoldBegun, ExternalHistoryKind.HoldEnded, ExternalHistoryKind.ChangesAccepted))
  case PathEdits extends ExternalHistoryGroup("Path edits", List(ExternalHistoryKind.PathEdited, ExternalHistoryKind.PathProven))
  case Pauses extends ExternalHistoryGroup("Pauses", List(ExternalHistoryKind.Paused, ExternalHistoryKind.Resumed))
  case Availability
    extends ExternalHistoryGroup("Availability", List(ExternalHistoryKind.Unavailable, ExternalHistoryKind.Available))
  case Deletions extends ExternalHistoryGroup("Deletions", List(ExternalHistoryKind.Deleted, ExternalHistoryKind.Restored))
  case Returns extends ExternalHistoryGroup("Returns", List(ExternalHistoryKind.Returned))
  case Purges extends ExternalHistoryGroup("Purges", List(ExternalHistoryKind.PurgedNow, ExternalHistoryKind.WindowEnded))

object ExternalHistoryGroup:
  require(
    ExternalHistoryKind.values.forall(kind => values.count(_.kinds.contains(kind)) == 1),
    "Every External folder history kind is in exactly one group of ExternalHistoryGroup"
  )

case class ExternalHistoryReason(code: String, params: ujson.Obj = ujson.Obj()):
  def all: List[ExternalHistoryReason] =
    val others = param(ExternalHistoryReason.ALSO).flatMap(_.arrOpt).toList.flatten.flatMap {
      other =>
        for
          fields <- other.objOpt
          code <- fields.get("code").flatMap(_.strOpt)
        yield ExternalHistoryReason(code, fields.get("params").flatMap(_.objOpt).fold(ujson.Obj())(ujson.Obj(_)))
    }
    copy(params = ujson.Obj.from(params.value.filterNot(_._1 == ExternalHistoryReason.ALSO))) :: others

  def text(name: String): Option[String] = param(name).flatMap(_.strOpt)

  def number(name: String): Option[Long] = param(name).flatMap(_.numOpt).filter(_.isWhole).map(_.toLong)

  def flag(name: String): Option[Boolean] = param(name).flatMap(_.boolOpt)

  def time(name: String): Option[LocalDateTime] = text(name).flatMap(at => scala.util.Try(LocalDateTime.parse(at)).toOption)

  def texts(name: String): Option[List[String]] =
    param(name).flatMap(_.arrOpt).flatMap {
      values =>
        val read = values.toList.flatMap(_.strOpt)
        Option.when(read.size == values.size)(read)
    }

  def account(name: String): Option[AccountSnapshot] =
    param(name).flatMap(value => scala.util.Try(JsonCodec.read[AccountSnapshot](value)).toOption)

  private def param(name: String): Option[ujson.Value] = params.value.get(name).filterNot(_.isNull)

object ExternalHistoryReason:
  val ALSO = "also"

  def of(cause: Product): ExternalHistoryReason =
    val params = ujson.Obj()
    cause.productElementNames.zip(cause.productIterator).foreach {
      (name, value) => params(JsonCodec.camelToSnake(name)) = jsonOf(value)
    }
    ExternalHistoryReason(cause.productPrefix, params)

  def ofAll(causes: List[Product]): Option[ExternalHistoryReason] =
    causes.map(of) match
      case Nil => None
      case first :: Nil => Some(first)
      case first :: others =>
        first.params(ALSO) = ujson.Arr.from(others.map(other => ujson.Obj("code" -> other.code, "params" -> other.params)))
        Some(first)

  private def jsonOf(value: Any): ujson.Value = value match
    case text: String => ujson.Str(text)
    case number: Int => ujson.Num(number)
    case number: Long => ujson.Num(number.toDouble)
    case flag: Boolean => ujson.Bool(flag)
    case time: LocalDateTime => ujson.Str(time.toString)
    case account: AccountSnapshot => account.toJson
    case option: Option[?] => option.fold(ujson.Null)(jsonOf)
    case values: Iterable[?] => ujson.Arr.from(values.map(jsonOf))
    case other => throw IllegalArgumentException(s"No reason of the External folder history has a ${other.getClass.getName}")

enum ExternalHistoryCause:
  case Missed(since: LocalDateTime)

  case MovedFrom(path: String)

  case Problem(statusReason: String)

  case OwnerDeactivated(owner: AccountSnapshot)

  case OwnerDemoted(owner: AccountSnapshot)

  case HoldDecided(endedHold: Boolean, provedPath: Boolean)

object ExternalHistoryCause:
  def pausedFor(statusReason: String, owner: AccountSnapshot): ExternalHistoryCause = statusReason match
    case Const.ScannedDirectory.OWNER_DEACTIVATED => OwnerDeactivated(owner)
    case Const.ScannedDirectory.OWNER_DEMOTED => OwnerDemoted(owner)
    case other => throw IllegalArgumentException(s"No pause for an owner is of the reason \"$other\"")

case class ExternalHistoryEntry(
    id: Option[String] = None,
    externalFolderId: String,
    name: String,
    path: String,
    kind: ExternalHistoryKind,
    actor: Option[AccountSnapshot] = None,
    reason: Option[ExternalHistoryReason] = None,
    assets: Option[Int] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:
  def position: HistoryPosition = HistoryPosition(createdAt.get, persistedId)

  def author: HistoryAuthor = actor match
    case Some(account) => HistoryAuthor.Account(account.id)
    case None if kind == ExternalHistoryKind.WindowEnded => HistoryAuthor.DailyJob
    case None => HistoryAuthor.Scan

case class ExternalHistoryFile(
    id: Option[String] = None,
    entryId: String,
    relPath: String,
    assetId: Option[String] = None,
    reason: Option[ExternalHistoryReason] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel

case class ExternalHistoryCounts(byReason: Map[Option[String], Int] = Map.empty):
  def total: Int = byReason.values.sum

  def of(code: Option[String]): Int = byReason.getOrElse(code, 0)

case class ExternalDeletion(until: LocalDateTime, isPurged: Boolean):
  def isOpen(now: LocalDateTime): Boolean = !isPurged && until.isAfter(now)

case class ExternalHistoryShown(
    entry: ExternalHistoryEntry,
    files: ExternalHistoryCounts,
    deletion: Option[ExternalDeletion],
    isFolderDeleted: Boolean = false):
  def listsFiles(now: LocalDateTime): Boolean = files.total > 0 || deletion.exists(_.isOpen(now))

case class ExternalHistoryFilter(externalFolderId: Option[String], kinds: Set[ExternalHistoryKind], days: Option[DateRange]):
  require(kinds.nonEmpty, "An External folder history filter keeps one kind or more")

  def search: ExternalHistorySearch =
    val (from, to) = days.map(_.boundsIn(ZoneId.systemDefault)).getOrElse((None, None))
    ExternalHistorySearch(externalFolderId, kinds, HistorySpan(from, to))

object ExternalHistoryFilter:
  def all(externalFolderId: Option[String]): ExternalHistoryFilter =
    ExternalHistoryFilter(externalFolderId, ExternalHistoryKind.EVERY, None)

/** With no authors it keeps the entries of all. The name is any part of one, in any case. */
final case class ExternalHistorySearch(
    externalFolderId: Option[String] = None,
    kinds: Set[ExternalHistoryKind] = ExternalHistoryKind.EVERY,
    span: HistorySpan = HistorySpan(),
    authors: Set[HistoryAuthor] = Set.empty,
    name: Option[String] = None)

case class ExternalHistoryPage(entries: List[ExternalHistoryShown], next: Option[HistoryPosition]):
  def shows(entryId: String): Boolean = entries.exists(_.entry.id.contains(entryId))

enum ExternalHistoryFate:
  case NoAsset

  case InLibrary

  case CameBack(by: ExternalHistoryEntry)

  case Removed(by: ExternalHistoryEntry)

  case PurgedNow(by: ExternalHistoryEntry)

  case WindowEnded(by: ExternalHistoryEntry)

  case Purged

  case Recoverable(until: LocalDateTime)

  case HeldOpen(ended: LocalDateTime, heldBy: Option[WindowOpen])

  def isRecoverable: Boolean = this match
    case Recoverable(_) | HeldOpen(_, _) => true
    case _ => false

case class ExternalHistoryFileShown(file: ExternalHistoryFile, fate: ExternalHistoryFate)

case class ExternalHistoryFiles(
    entry: ExternalHistoryEntry,
    files: List[ExternalHistoryFileShown],
    next: Option[ExternalHistoryFiles.After])

object ExternalHistoryFiles:
  case class After(relPath: String, fileId: String)
