package altitude.core.models

import java.time.LocalDateTime

/**
 * An External folder (`CONTEXT.md`): the directory on the server (`path`, absolute) that its top folder, `folderId`, shows as it
 * is. The top folder has its name. `accountId`, the Admin who added or last edited it, owns the assets its scans add. `isPaused`
 * is an Admin's pause, or a forced one when the owner was deactivated or is no Admin any more, which `statusReason` then says;
 * otherwise `statusReason` is why the last scan found the directory unavailable. `scanNote` is what the last scan that walked the
 * directory went past in it: directories it could not read and files it skipped, which leave it available.
 */
case class ExternalFolder(
    id: Option[String] = None,
    folderId: String,
    path: String,
    isPaused: Boolean = false,
    accountId: String,
    statusReason: Option[String] = None,
    lastScanAt: Option[LocalDateTime] = None,
    scanNote: Option[String] = None,
    createdAt: Option[LocalDateTime] = None,
    updatedAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedDirectory

/** What an Admin enters to add or edit an External folder: the name is its top folder's */
case class ExternalFolderSpec(name: String, path: String)

/** What an External folder's memory holds of a file. Persist `dbValue`, never the enum name. */
enum ExternalFileState(val dbValue: String):
  /** Not read yet, or changed since: read once a scan finds the size and modified time a scan found a rest period before */
  case Seen extends ExternalFileState("seen")

  /** An asset's original */
  case Indexed extends ExternalFileState("indexed")

  /** An asset's original whose size or modified time is another than was read: to be read again */
  case Changed extends ExternalFileState("changed")

  /** Its content is another asset's, already in the Library: read again once no asset out of the Trash has that content */
  case Duplicate extends ExternalFileState("duplicate")

  /** Of an unsupported type, or an image or video that cannot be decoded: not read again until the file changes */
  case Final extends ExternalFileState("final")

  /** Failed, with attempts left: read again by a later scan */
  case Retry extends ExternalFileState("retry")

  /** Out of attempts: left alone until the file changes or an Admin retries the failed files */
  case Parked extends ExternalFileState("parked")

  /** An asset's original that a scan no longer finds, kept under a Removal hold (`CONTEXT.md`) */
  case Gone extends ExternalFileState("gone")

object ExternalFileState:
  def fromDbValue(value: String): ExternalFileState =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown External folder file state: $value"))

/**
 * An External folder's memory of one file of its directory. `relPath` is "/"-separated; `modifiedAt` is epoch milliseconds as the
 * last scan saw it, and `foundAt` when a scan first found it so; `checksum` is of the file as it was last read, none until it has
 * been. `assetId` is the asset it is the original of.
 */
case class ExternalFile(
    id: Option[String] = None,
    externalFolderId: String,
    relPath: String,
    sizeBytes: Long,
    modifiedAt: Long,
    foundAt: Option[LocalDateTime] = None,
    checksum: Option[String] = None,
    state: ExternalFileState = ExternalFileState.Seen,
    attempts: Int = 0,
    assetId: Option[String] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedFile:

  override def directoryId: String = externalFolderId

/**
 * What an External folder is doing, as everyone who sees the Library is told; its reason is an Admin's to see
 * (`ExternalFolder.statusReason`). `jsonValue` names it in the folder tree's JSON.
 */
enum ExternalFolderStatus(val jsonValue: String):
  case Available extends ExternalFolderStatus("available")

  /** Available, with a scan of it under way */
  case Scanning extends ExternalFolderStatus("scanning")
  case Paused extends ExternalFolderStatus("paused")

  /** Its directory cannot be read (`CONTEXT.md`) */
  case Unavailable extends ExternalFolderStatus("unavailable")
