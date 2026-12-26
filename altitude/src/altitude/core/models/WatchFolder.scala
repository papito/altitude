package altitude.core.models

import java.time.Instant
import java.time.LocalDateTime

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

case class WatchFolderSpec(name: String, path: String, destFolderId: Option[String] = None, deletesImported: Boolean = false)

enum WatchFolderStatus(val label: String, val cssClass: String):
  case Watching extends WatchFolderStatus("Watching", "watching")
  case Paused extends WatchFolderStatus("Paused", "paused")
  case Unavailable extends WatchFolderStatus("Unavailable", "unavailable")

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

case class DeletedExternalFolder(name: String, library: Option[String], restorableUntil: Option[LocalDateTime])

enum WatchFileState(val dbValue: String):
  case Seen extends WatchFileState("seen")

  case Handled extends WatchFileState("handled")

  case Imported extends WatchFileState("imported")

  case Final extends WatchFileState("final")

  case Retry extends WatchFileState("retry")

  case Parked extends WatchFileState("parked")

object WatchFileState:
  def fromDbValue(value: String): WatchFileState =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown Watch folder file state: $value"))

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
