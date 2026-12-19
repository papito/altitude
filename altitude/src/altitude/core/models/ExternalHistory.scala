package altitude.core.models

import java.time.LocalDateTime

import altitude.core.Const
import altitude.core.util.DateRange
import altitude.core.util.JsonCodec

/**
 * What a change of an External folder that the External folder history records was. Persist `dbValue`, never the enum name. Who
 * did it is the entry's: an Admin, or none for a scan and the daily job.
 */
enum ExternalHistoryKind(val dbValue: String):
  /**
   * A scan removed the assets of files that were gone, with no Admin asked: the file of each asset, with why it was taken for
   * gone (`ExternalHistoryCause.Missed`)
   */
  case Removed extends ExternalHistoryKind("removed")

  /**
   * An Admin removed the assets of the files that a Removal hold held (`ExternalRemovals.removeGone`): the file of each asset
   * removed, and each file that stays on hold, with why (`Losses.Kept`). Its reason says whether it ended the hold and proved the
   * path that an edit led to (`ExternalHistoryCause.HoldDecided`), which are no entries of their own then
   */
  case RemovedGone extends ExternalHistoryKind("removed_gone")

  /** A scan put it on a Removal hold, for its reasons (`HoldReason`) */
  case HoldBegun extends ExternalHistoryKind("hold_begun")

  /**
   * Its Removal hold ended by itself, as nothing that it held is gone any more: a scan found so, or the files were back by the
   * time an Admin decided. By no one. One that an Admin's decision ends is said by the entry of that decision
   */
  case HoldEnded extends ExternalHistoryKind("hold_ended")

  /**
   * An Admin had the changed originals that a Removal hold held taken as they are (`ExternalRemovals.acceptChanges`): each with
   * its asset. Its reason says whether it ended the hold and proved the path that an edit led to
   * (`ExternalHistoryCause.HoldDecided`), which are no entries of their own then
   */
  case ChangesAccepted extends ExternalHistoryKind("changes_accepted")

  /** An Admin led it to another directory, from the one it was at (`ExternalHistoryCause.MovedFrom`) */
  case PathEdited extends ExternalHistoryKind("path_edited")

  /**
   * Its edited path proved to be the right one, as a scan found every original there. By no one. One that an Admin's decision on
   * what it lacks proves is said by the entry of that decision
   */
  case PathProven extends ExternalHistoryKind("path_proven")

  /**
   * Paused by an Admin; or for its owner, who was deactivated or is no Admin any more, by the Admin who changed the account or by
   * a scan (`ExternalHistoryCause.OwnerDeactivated`, `OwnerDemoted`)
   */
  case Paused extends ExternalHistoryKind("paused")

  /** An Admin resumed it */
  case Resumed extends ExternalHistoryKind("resumed")

  /** A scan found its directory unavailable, as it was not before, for its reason (`ExternalHistoryCause.Problem`) */
  case Unavailable extends ExternalHistoryKind("unavailable")

  /** A scan found its directory available again */
  case Available extends ExternalHistoryKind("available")

  /**
   * An Admin deleted it, and its assets are Recoverable assets. It lists no files of its own, and counts its assets: while its
   * Recovery window runs, the files that the deleted External folder remembers are its files
   */
  case Deleted extends ExternalHistoryKind("deleted")

  /**
   * An Admin restored it after its deletion. It counts the assets that came back, as a deletion counts its own, and lists those
   * that stay Recoverable assets, as other assets have their contents, each with the one that has it (`ExternalReturns.Why`)
   */
  case Restored extends ExternalHistoryKind("restored")

  /**
   * An Admin purged Recoverable assets of it now (`ExternalFolderService.purgeNow`): the file of each, as its removal kept it,
   * for the target's kind (`PurgeNowTarget`)
   */
  case PurgedNow extends ExternalHistoryKind("purged_now")

  /**
   * The files of one scan that Recoverable assets came back with, by their content or their picture (`ExternalReturns.Match`),
   * and those that brought none back, with why (`ExternalReturns.Why`). Opened by the first of them, and each of them is added in
   * a transaction of its own
   */
  case Returned extends ExternalHistoryKind("returned")

  /**
   * The daily job purged Recoverable assets of it whose Recovery window had ended (`ExternalPurges.endWindows`): the file of
   * each, as its removal kept it
   */
  case WindowEnded extends ExternalHistoryKind("window_ended")

object ExternalHistoryKind:
  def fromDbValue(value: String): ExternalHistoryKind =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown External folder history kind: $value"))

/**
 * A group of kinds of change, of which the History dialog's Changes chips are made: a chip of each group, named by `label`, which
 * keeps the group's `kinds` while it is on. The groups are the UI's alone, as a read of the history takes kinds. Every
 * [[ExternalHistoryKind]] is in exactly one group, which the companion requires as it loads: a new kind needs its group here, or
 * no History dialog renders, nor any controller test that opens one.
 */
enum ExternalHistoryGroup(val label: String, val kinds: List[ExternalHistoryKind]):
  /** Whether a read that keeps the kinds `kept` keeps every kind of the group, as its chip is on then */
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

/**
 * Why, in the External folder history: a code, the name of the case of the enum that its writer decided by (`HoldReason`,
 * `Losses.Kept`, `ExternalReturns.Why`, [[ExternalHistoryCause]], …), with its fields as `params`, by their names in snake case
 * ([[ExternalHistoryReason.of]]). The kind of the entry tells the enum. Stored as a JSON object, as the parameters differ from
 * one code to the next and are only ever shown: none for a code that has none. A change of several reasons, as a Removal hold may
 * have, is the first, with the others under [[ExternalHistoryReason.ALSO]] ([[ExternalHistoryReason.ofAll]]).
 */
case class ExternalHistoryReason(code: String, params: ujson.Obj = ujson.Obj()):
  /**
   * This reason and the others of the same change, in their order, each with its own parameters alone: a reason read as it was
   * stored, of a change of one reason or of several ([[ExternalHistoryReason.ofAll]]). One of the others that is not as `ofAll`
   * writes it is left out, as it says nothing that can be read.
   */
  def all: List[ExternalHistoryReason] =
    val others = param(ExternalHistoryReason.ALSO).flatMap(_.arrOpt).toList.flatten.flatMap {
      other =>
        for
          fields <- other.objOpt
          code <- fields.get("code").flatMap(_.strOpt)
        yield ExternalHistoryReason(code, fields.get("params").flatMap(_.objOpt).fold(ujson.Obj())(ujson.Obj(_)))
    }
    copy(params = ujson.Obj.from(params.value.filterNot(_._1 == ExternalHistoryReason.ALSO))) :: others

  // Each reads a parameter as `ExternalHistoryReason.of` writes a field of its kind, by its name in snake case; none where it is
  // missing, null or of another kind, as where the case it was written by has changed since

  /** A text */
  def text(name: String): Option[String] = param(name).flatMap(_.strOpt)

  /** A number */
  def number(name: String): Option[Long] = param(name).flatMap(_.numOpt).filter(_.isWhole).map(_.toLong)

  /** A flag */
  def flag(name: String): Option[Boolean] = param(name).flatMap(_.boolOpt)

  /** A time, in UTC */
  def time(name: String): Option[LocalDateTime] = text(name).flatMap(at => scala.util.Try(LocalDateTime.parse(at)).toOption)

  /** A list of texts, none where any of it is no text */
  def texts(name: String): Option[List[String]] =
    param(name).flatMap(_.arrOpt).flatMap {
      values =>
        val read = values.toList.flatMap(_.strOpt)
        Option.when(read.size == values.size)(read)
    }

  /** An account as it was */
  def account(name: String): Option[AccountSnapshot] =
    param(name).flatMap(value => scala.util.Try(JsonCodec.read[AccountSnapshot](value)).toOption)

  private def param(name: String): Option[ujson.Value] = params.value.get(name).filterNot(_.isNull)

object ExternalHistoryReason:
  /**
   * The key of the parameters of the first reason of a change of several, under which the others are: each an object of its
   * `code` and `params`
   */
  val ALSO = "also"

  /**
   * The reason that a case of an enum stands for: its name as the code, its fields as the parameters. A field is a text, a
   * number, a flag, a time, an account as it was (`AccountSnapshot`), an option of one or a list of them: anything else is a
   * mistake of the writer's, and an `IllegalArgumentException`.
   */
  def of(cause: Product): ExternalHistoryReason =
    val params = ujson.Obj()
    cause.productElementNames.zip(cause.productIterator).foreach {
      (name, value) => params(JsonCodec.camelToSnake(name)) = jsonOf(value)
    }
    ExternalHistoryReason(cause.productPrefix, params)

  /** The reasons of a change, each as [[of]] has it: the first, with the others under [[ALSO]]; none for none */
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

/**
 * Why, in the External folder history, where no enum of the change's own says it: each case is the code of an
 * [[ExternalHistoryReason]], its fields the parameters ([[ExternalHistoryReason.of]]).
 */
enum ExternalHistoryCause:
  /**
   * A scan took the file for gone, and removed its asset unasked: the scans had missed it from `since` on, with no gap in them,
   * for longer than `Const.ExternalFolder.GONE_REST_SECONDS`, and no file there may be it (`Losses.decision`)
   */
  case Missed(since: LocalDateTime)

  /** An edit led it from the directory at `path`, where it was until then */
  case MovedFrom(path: String)

  /** Its directory cannot be scanned, as its status reason says (`ExternalFolder.statusReason`) */
  case Problem(statusReason: String)

  /** Paused for its owner, as they were deactivated: `owner` as the account was then */
  case OwnerDeactivated(owner: AccountSnapshot)

  /** Paused for its owner, as they are no Admin any more: `owner` as the account was then */
  case OwnerDemoted(owner: AccountSnapshot)

  /**
   * What an Admin's decision on a Removal hold settled beside what it decided on: whether it ended the hold, as nothing was left
   * on it, and whether it proved the path that an edit led to, as nothing was left to decide on there
   */
  case HoldDecided(endedHold: Boolean, provedPath: Boolean)

object ExternalHistoryCause:
  /** Why one is paused for its owner, by the status reason that it is paused with (`Const.ScannedDirectory`) */
  def pausedFor(statusReason: String, owner: AccountSnapshot): ExternalHistoryCause = statusReason match
    case Const.ScannedDirectory.OWNER_DEACTIVATED => OwnerDeactivated(owner)
    case Const.ScannedDirectory.OWNER_DEMOTED => OwnerDemoted(owner)
    case other => throw IllegalArgumentException(s"No pause for an owner is of the reason \"$other\"")

/**
 * An entry of the External folder history: one change of an External folder, written in the transaction of that change and never
 * again. It keeps the External folder's `name` and `path` as they were then, as it outlives the External folder and every asset
 * and account it names. `actor` is the Admin who made the change, as the account was then, none for a scan and the daily job.
 * `assets` counts the assets of a change that are not among its files: those that a deletion took, and those that a Restore
 * brought back. One that lists its assets as files is counted as it is read. `createdAt` is when the change was made. Its files
 * are [[ExternalHistoryFile]]s.
 */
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
  extends BaseModel

/**
 * A file of an entry of the External folder history, by its path under the External folder's directory: one that the change took,
 * left or brought back. `assetId` is the asset that it was, or that was taken for it, none where it was none's or several
 * Recoverable assets may be it, which its reason then names. `reason` is why, none where the entry's kind says it. What became of
 * the file since is read from its asset and the entries after its own.
 */
case class ExternalHistoryFile(
    id: Option[String] = None,
    entryId: String,
    relPath: String,
    assetId: Option[String] = None,
    reason: Option[ExternalHistoryReason] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel

/**
 * How many files an entry of the External folder history lists, by the codes of their reasons ([[ExternalHistoryReason]]), none
 * for the files whose reason the entry's kind says: counted as the entry is read, as none is stored where an entry lists its
 * files. So a removal by an Admin counts the files it removed under none and those it kept under their reasons, and the returns
 * of a scan count each way that the files came back and each why that they did not. A code that the code no longer knows, as
 * where a case was renamed since, is counted as stored.
 */
case class ExternalHistoryCounts(byReason: Map[Option[String], Int] = Map.empty):
  /** How many files the entry lists */
  def total: Int = byReason.values.sum

  /** How many of them have the reason of this code, or none */
  def of(code: Option[String]): Int = byReason.getOrElse(code, 0)

/**
 * A deletion of an External folder that stands, as its entry of the External folder history offers it to an Admin: the External
 * folder is deleted still, by that deletion. `until` is when its Recovery window ends, until which a Restore brings it back, and
 * `isPurged` whether an Admin purged it now, after which nothing does.
 */
case class ExternalDeletion(until: LocalDateTime, isPurged: Boolean):
  /** Whether its window runs at `now` and it was not purged now: a Restore may bring it back, and its entry lists its files */
  def isOpen(now: LocalDateTime): Boolean = !isPurged && until.isAfter(now)

/**
 * An entry as the External folder history shows it: with how many files it lists ([[ExternalHistoryCounts]]), for the entry of a
 * deletion that stands, the deleted External folder as an Admin may restore it or purge it now (`deletion`), and whether its
 * External folder is deleted now, its row being there still or gone (`isFolderDeleted`)
 */
case class ExternalHistoryShown(
    entry: ExternalHistoryEntry,
    files: ExternalHistoryCounts,
    deletion: Option[ExternalDeletion],
    isFolderDeleted: Boolean = false):
  /**
   * Whether it has files to show at `now`: those it lists, or for the entry of a deletion that stands with its window running,
   * those that the deleted External folder remembers ([[ExternalHistoryFiles]])
   */
  def listsFiles(now: LocalDateTime): Boolean = files.total > 0 || deletion.exists(_.isOpen(now))

/**
 * Which entries of the External folder history a read keeps. `externalFolderId` narrows them to one External folder's, by its ID,
 * so those from before a rename or a path edit are among them; none keeps the whole Library's, deleted External folders included.
 * `kinds` narrows them to those of its kinds: never none, and every kind narrows nothing ([[narrowsKinds]]). `days` narrows them
 * to those made on a day of the range, by the server's time zone, as Date Imported is; none keeps those of any day.
 */
case class ExternalHistoryFilter(externalFolderId: Option[String], kinds: Set[ExternalHistoryKind], days: Option[DateRange]):
  require(kinds.nonEmpty, "An External folder history filter keeps one kind or more")

  /** Whether it narrows by kind, as it does with fewer than every kind: a read of one that does not has no clause of kinds */
  def narrowsKinds: Boolean = kinds != ExternalHistoryFilter.EVERY_KIND

object ExternalHistoryFilter:
  private val EVERY_KIND: Set[ExternalHistoryKind] = ExternalHistoryKind.values.toSet

  /** Every entry of the External folder, or of the whole Library where none is given: of every kind, on any day */
  def all(externalFolderId: Option[String]): ExternalHistoryFilter = ExternalHistoryFilter(externalFolderId, EVERY_KIND, None)

/**
 * The newest entries of the External folder history, of one External folder or of a whole Library, deleted External folders
 * included, newest first, as many as were asked for. `next` is where the page after it begins, none where no earlier entry
 * follows.
 */
case class ExternalHistoryPage(entries: List[ExternalHistoryShown], next: Option[ExternalHistoryPage.Before]):
  /** Whether the entry of this ID is among those shown */
  def shows(entryId: String): Boolean = entries.exists(_.entry.id.contains(entryId))

object ExternalHistoryPage:
  /**
   * Where a page of the entries begins, newest first: before the entry of this time and ID, the last of the page before it, by
   * the order of the history's indexes (`created_at`, then the ID), so that no page reads those of the pages before it, however
   * many they are. `createdAt` is the entry's own, as stored: UTC, to the microsecond.
   */
  case class Before(createdAt: LocalDateTime, entryId: String)

/**
 * What became of the file of an entry of the External folder history since that entry, as it is read: from its asset as it is
 * now, and the first entry after its own that names the asset and changed it. A file that a later entry names without changing
 * its asset, as one that did not bring it back, says nothing of it here, and nor does one of a reason that the code no longer
 * knows.
 */
enum ExternalHistoryFate:
  /** It names no asset: none was its, or several Recoverable assets may have been, which its reason names */
  case NoAsset

  /** Its asset is in the Library */
  case InLibrary

  /** It, or another file with its asset's content or picture, came back, and the asset with it, by this later entry: a scan's */
  case CameBack(by: ExternalHistoryEntry)

  /** Its asset was removed by this later entry, a scan's or an Admin's, as its file was gone after all */
  case Removed(by: ExternalHistoryEntry)

  /** Its asset was purged now by this later entry, an Admin's */
  case PurgedNow(by: ExternalHistoryEntry)

  /** Its asset was purged at the end of its Recovery window by this later entry, the daily job's */
  case WindowEnded(by: ExternalHistoryEntry)

  /**
   * Its asset is purged, or marked for purging, and no entry after its own says when: the one that does was pruned, or it is the
   * entry that purged it
   */
  case Purged

  /** Its asset is a Recoverable asset, which can come back until `until`, when its Recovery window ends */
  case Recoverable(until: LocalDateTime)

  /**
   * Its asset is a Recoverable asset still, though its Recovery window `ended`: while what `heldBy` says may still bring it back
   * (`WindowOpen`), or, with none, until the daily job's next run purges it
   */
  case HeldOpen(ended: LocalDateTime, heldBy: Option[WindowOpen])

  /** Whether its asset is a Recoverable asset, which Purge now of the entry takes (`PurgeNowTarget.Entry`) */
  def isRecoverable: Boolean = this match
    case Recoverable(_) | HeldOpen(_, _) => true
    case _ => false

/** A file of an entry of the External folder history, with what became of it since ([[ExternalHistoryFate]]) */
case class ExternalHistoryFileShown(file: ExternalHistoryFile, fate: ExternalHistoryFate)

/**
 * A page of the files of an entry of the External folder history, by their paths in byte order, each with what became of it
 * since: as many as `Const.ExternalHistory.FILES_PAGE`, from the first one after where it was asked to begin. `next` is where the
 * page after it begins, none for the last. The entry of a deletion, which lists no files of its own, has those that the deleted
 * External folder remembers as the originals of its assets, while its deletion stands and its Recovery window runs
 * ([[ExternalDeletion.isOpen]]), and none after that.
 */
case class ExternalHistoryFiles(
    entry: ExternalHistoryEntry,
    files: List[ExternalHistoryFileShown],
    next: Option[ExternalHistoryFiles.After])

object ExternalHistoryFiles:
  /**
   * Where a page of the files of an entry begins: after the file of this path and ID, the last of the page before it, so that no
   * page reads those before it, however many they are
   */
  case class After(relPath: String, fileId: String)
