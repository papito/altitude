package altitude.core.models

import java.time.Instant
import java.time.LocalDateTime

/**
 * A directory on the server (`path`, absolute) scanned for one Library, importing the files that arrive. Files are sorted into
 * `destFolderId` with the directory's tree mirrored under it, or into Triage when none. `deletesImported` also deletes a file
 * found to be a duplicate. `accountId`, the Admin who added or last edited it, owns the assets it imports. `isPaused` is an
 * Admin's pause, or a forced one, which `statusReason` then says: the owner was deactivated or is no Admin any more, or the
 * server was restored from a Backup. Otherwise `statusReason` is why the last scan found the directory unavailable.
 */
case class WatchFolder(
    id: Option[String] = None,
    name: String,
    path: String,
    destFolderId: Option[String] = None,
    deletesImported: Boolean = false,
    isPaused: Boolean = false,
    accountId: String,
    statusReason: Option[String] = None,
    lastScanAt: Option[LocalDateTime] = None,
    createdAt: Option[LocalDateTime] = None,
    updatedAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedDirectory

/** What an Admin enters to add or edit a Watch folder */
case class WatchFolderSpec(name: String, path: String, destFolderId: Option[String] = None, deletesImported: Boolean = false)

enum WatchFolderStatus(val label: String, val cssClass: String):
  case Watching extends WatchFolderStatus("Watching", "watching")
  case Paused extends WatchFolderStatus("Paused", "paused")
  case Unavailable extends WatchFolderStatus("Unavailable", "unavailable")

/**
 * A Watch folder as the Import page's card shows it. `destination` is a folder path, none for Triage; `imported` and `failed`
 * count the files of its Imports in the Import history. `isKeeping` is whether it keeps for now imported files that it is to
 * delete, as it cannot be told whether an External folder has them, and `heldUpBy` the deleted External folders among those, as
 * no Library shows them any more.
 */
case class WatchFolderCard(
    watchFolder: WatchFolder,
    status: WatchFolderStatus,
    reason: Option[String],
    destination: Option[String],
    lastScanAt: Option[Instant],
    isScanning: Boolean,
    imported: Int,
    failed: Int,
    isKeeping: Boolean,
    heldUpBy: List[DeletedExternalFolder])

/**
 * A deleted External folder, of any Library, that a Watch folder keeps imported files for: its `name`, its Library's where that
 * is another one than the card's (`library`), and `restorableUntil` when its Recovery window ends, until which it can hold them
 * up unless an Admin purges it now. None once it can be restored no more, as it was purged now or its window has ended: it holds
 * them up only until its purge is done.
 */
case class DeletedExternalFolder(name: String, library: Option[String], restorableUntil: Option[LocalDateTime])

/** What a Watch folder's memory holds of a file. Persist `dbValue`, never the enum name. */
enum WatchFileState(val dbValue: String):
  /** Not read yet, or changed since: read once a scan finds the size and modified time a scan saw a rest period before */
  case Seen extends WatchFileState("seen")

  /** Imported, or a duplicate: not read again until the file changes, or the Watch folder is told to delete */
  case Handled extends WatchFileState("handled")

  /**
   * Imported, or a duplicate, and to be deleted from the directory once it is known that the store has its original whole and
   * that no External folder has it. Each scan has it looked at again until then, and before it goes whether the Library has its
   * content still
   */
  case Imported extends WatchFileState("imported")

  /**
   * Of an unsupported type, or an image or video that cannot be decoded; or a file never to be deleted, as an External folder may
   * have it, only an External asset has its content, or it is the matched asset's stored file itself. Not read again until the
   * file changes or an Admin retries the failed files
   */
  case Final extends WatchFileState("final")

  /**
   * Failed, with attempts left: read again by a later scan. One whose folder has the name of an External folder is not counted an
   * attempt, and waits for the name to be free.
   */
  case Retry extends WatchFileState("retry")

  /** Out of attempts: left alone until the file changes or an Admin retries the failed files */
  case Parked extends WatchFileState("parked")

object WatchFileState:
  def fromDbValue(value: String): WatchFileState =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown Watch folder file state: $value"))

/**
 * A Watch folder's memory of one file. `relPath` is "/"-separated; `modifiedAt` is epoch milliseconds as the last scan saw it;
 * `lastSeenAt` is when a scan last found it, to the day.
 */
case class WatchFolderFile(
    id: Option[String] = None,
    watchFolderId: String,
    relPath: String,
    sizeBytes: Long,
    modifiedAt: Long,
    state: WatchFileState = WatchFileState.Seen,
    attempts: Int = 0,
    lastSeenAt: Option[LocalDateTime] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedFile:

  override def directoryId: String = watchFolderId
