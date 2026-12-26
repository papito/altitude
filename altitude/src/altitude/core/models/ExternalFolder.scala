package altitude.core.models

import java.time.LocalDateTime

import altitude.core.Const

case class ExternalFolder(
    id: Option[String] = None,
    folderId: String,
    path: String,
    isPathUnproven: Boolean = false,
    isPaused: Boolean = false,
    accountId: String,
    statusReason: Option[String] = None,
    lastScanAt: Option[LocalDateTime] = None,
    scanNote: Option[String] = None,
    heldUpTo: Option[LocalDateTime] = None,
    isRemoved: Boolean = false,
    removedAt: Option[LocalDateTime] = None,
    isPurged: Boolean = false,
    createdAt: Option[LocalDateTime] = None,
    updatedAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedDirectory:

  def isUnavailable: Boolean = !isPaused && statusReason.isDefined

  def holds(file: ExternalFile): Boolean = heldUpTo.zip(file.goneAt).exists((upTo, goneAt) => !goneAt.isAfter(upTo))

case class UnreadableOriginals(gone: Set[String] = Set.empty, unavailable: Set[String] = Set.empty):
  def isGone(asset: Asset): Boolean = gone.contains(asset.persistedId)

  def isFolderUnavailable(asset: Asset): Boolean = asset.externalFolderId.exists(unavailable.contains)

  def has(asset: Asset): Boolean = has(asset.persistedId, asset.externalFolderId)

  def has(assetId: String, externalFolderId: Option[String]): Boolean =
    gone.contains(assetId) || externalFolderId.exists(unavailable.contains)

case class ExternalFolderSpec(name: String, path: String)

enum ExternalFileState(val dbValue: String):
  case Seen extends ExternalFileState("seen")

  case Indexed extends ExternalFileState("indexed")

  case Changed extends ExternalFileState("changed")

  case Duplicate extends ExternalFileState("duplicate")

  case Final extends ExternalFileState("final")

  case Retry extends ExternalFileState("retry")

  case Parked extends ExternalFileState("parked")

  case Gone extends ExternalFileState("gone")

object ExternalFileState:
  def fromDbValue(value: String): ExternalFileState =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown External folder file state: $value"))

case class ExternalFile(
    id: Option[String] = None,
    externalFolderId: String,
    relPath: String,
    sizeBytes: Long,
    modifiedAt: Long,
    foundAt: Option[LocalDateTime] = None,
    goneAt: Option[LocalDateTime] = None,
    maybeSeenAt: Option[LocalDateTime] = None,
    changedAt: Option[LocalDateTime] = None,
    volume: Option[String] = None,
    checksum: Option[String] = None,
    newChecksum: Option[String] = None,
    isSamePicture: Option[Boolean] = None,
    acceptedChecksum: Option[String] = None,
    state: ExternalFileState = ExternalFileState.Seen,
    attempts: Int = 0,
    assetId: Option[String] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedFile:

  override def directoryId: String = externalFolderId

  def isOriginal: Boolean = assetId.isDefined

  def content: Option[String] = if state == ExternalFileState.Changed then newChecksum else checksum

  def isRewritten: Boolean = isOriginal && goneAt.isEmpty && content.exists(!checksum.contains(_))

  def isGivenUp: Boolean = state == ExternalFileState.Changed && attempts >= Const.ExternalFolder.MAX_ATTEMPTS

  def isTold: Boolean = isSamePicture.contains(true) || isAccepted

  def isAccepted: Boolean = newChecksum.exists(acceptedChecksum.contains)

  def isInQuestion: Boolean = isRewritten && !isTold && !isGivenUp

  def isUndecided: Boolean = goneAt.isDefined || state == ExternalFileState.Changed && !isTold && !isGivenUp

  def lostAt: Option[LocalDateTime] = changedAt.orElse(goneAt)

  def missedSince: Option[LocalDateTime] = goneAt.map(gone => maybeSeenAt.filter(_.isAfter(gone)).getOrElse(gone))

  def isOfLater(now: LocalDateTime): Boolean = List(foundAt, goneAt, maybeSeenAt, changedAt).flatten.exists(_.isAfter(now))

enum ExternalFolderStatus(val jsonValue: String, val label: String):
  case Available extends ExternalFolderStatus("available", "Available")

  case Scanning extends ExternalFolderStatus("scanning", "Scanning now")
  case Paused extends ExternalFolderStatus("paused", "Paused")

  case Unavailable extends ExternalFolderStatus("unavailable", "Unavailable")

  case OnHold extends ExternalFolderStatus("on_hold", "On hold")

case class RemovalHold(
    assets: Int,
    otherFiles: Int,
    changed: Int,
    copies: Int,
    firstGone: List[String],
    firstChanged: List[String],
    bound: String)

enum HoldReason:
  case AtLimit(removedLately: Int)

  case MostFiles(removedLately: Int)

  case MostOriginals(removedLately: Int)

  case PathUnproven

  case VolumeAway(directory: String)

  case VolumeOver(directory: String)

  case InDoubt

  case MayBeMany(others: Int)

  case Undecided

  case Unknown

case class HoldInDetail(hold: RemovalHold, reasons: List[HoldReason], limit: Int, changedWork: AssetWork)

case class AssetWork(assets: Int, inAlbums: Int, atLocations: Int, edited: Int, people: Int):
  def isNone: Boolean = inAlbums + atLocations + edited + people == 0

case class ExternalFileCounts(byState: Map[ExternalFileState, Int]):
  private def of(states: ExternalFileState*): Int = states.map(byState.getOrElse(_, 0)).sum

  def indexed: Int = of(ExternalFileState.Indexed)

  def changed: Int = of(ExternalFileState.Changed)

  def unread: Int = of(ExternalFileState.Seen)
  def inLibrary: Int = of(ExternalFileState.Duplicate)
  def unsupported: Int = of(ExternalFileState.Final)
  def failed: Int = of(ExternalFileState.Retry, ExternalFileState.Parked)
  def gone: Int = of(ExternalFileState.Gone)

enum WatchProblem:
  case AtLimit

  case PartlyAtLimit

  case Partly

  case Slow

  case Other

case class ExternalFolderOverview(
    externalFolder: ExternalFolder,
    name: String,
    status: ExternalFolderStatus,
    files: ExternalFileCounts,
    unreadable: List[String],
    hold: Option[HoldInDetail],
    window: RecoveryWindow,
    watchProblem: Option[WatchProblem] = None)

case class RemovedGone(removed: Int, kept: Int, firstKept: List[KeptFile])

case class ExternalRestore(restored: Set[String], contentTaken: Map[String, String], relPaths: Map[String, String] = Map.empty)

case class ToRestore(externalFolder: ExternalFolder, name: String, assets: Int, isPaused: Boolean, refusal: Option[String])

case class KeptFile(relPath: String, reason: String)

case class Removals(assets: Int = 0, files: Int = 0, lostSince: Option[LocalDateTime] = None)

case class ClosedDirectory(relPath: String, look: Long, foundAt: LocalDateTime):
  def mayHave(file: ExternalFile): Boolean = file.goneAt.isDefined && file.lostAt.exists(!foundAt.isBefore(_))

object ClosedDirectory:
  def mayHave(directories: Iterable[ClosedDirectory], gone: Iterable[ExternalFile]): ExternalFile => Boolean =
    directories.maxByOption(_.foundAt) match
      case None => _ => false
      case Some(last) =>
        val contents = gone.filter(last.mayHave).flatMap(_.content).toSet
        file => last.mayHave(file) || file.checksum.exists(contents.contains)

  def foundBy(closed: Map[String, Long], known: List[ClosedDirectory], now: LocalDateTime): List[ClosedDirectory] =
    val before = known.map(directory => (directory.relPath, directory.look) -> directory).toMap
    closed.toList.map((relPath, look) => before.getOrElse((relPath, look), ClosedDirectory(relPath, look, now)))

case class RecoveryWindow(days: Int):
  def endOf(removedAt: LocalDateTime): LocalDateTime = removedAt.plusDays(days)

  def latestEnded(now: LocalDateTime): LocalDateTime = now.minusDays(days)

object RecoveryWindow:
  def of(settings: ServerSettings): RecoveryWindow = RecoveryWindow(settings.externalFolderRecoveryDays)

enum WindowOpen:
  case Paused

  case Unavailable

  case OnHold

  case PathUnproven

  case NotWalkedSince

  case VolumeAway

  case InClosedDirectory

  case ToBeReadAgain

  case Unread

enum PurgeNowTarget:
  def externalFolderId: String

  case Assets(externalFolderId: String, assetIds: Set[String])

  case Deleted(externalFolderId: String)

  case Entry(externalFolderId: String, entryId: String)

object PurgeNowTarget:
  type Resolved = Assets | Deleted

case class ToPurgeNow(work: AssetWork, until: Option[LocalDateTime], bound: String)
