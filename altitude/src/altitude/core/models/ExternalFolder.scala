package altitude.core.models

import java.time.LocalDateTime

/**
 * An External folder (`CONTEXT.md`): the directory on the server (`path`, absolute) that its top folder, `folderId`, shows as it
 * is. The top folder has its name. `accountId`, the Admin who added or last edited it, owns the assets its scans add. `isPaused`
 * is an Admin's pause, or a forced one when the owner was deactivated or is no Admin any more, which `statusReason` then says;
 * otherwise `statusReason` is why the last scan found the directory unavailable.
 */
case class ExternalFolder(
    id: Option[String] = None,
    folderId: String,
    path: String,
    isPaused: Boolean = false,
    accountId: String,
    statusReason: Option[String] = None,
    lastScanAt: Option[LocalDateTime] = None,
    createdAt: Option[LocalDateTime] = None,
    updatedAt: Option[LocalDateTime] = None)
  extends BaseModel

/** What an Admin enters to add or edit an External folder: the name is its top folder's */
case class ExternalFolderSpec(name: String, path: String)

/**
 * What an External folder is doing, as everyone who sees the Library is told; its reason is an Admin's to see
 * (`ExternalFolder.statusReason`). `jsonValue` names it in the folder tree's JSON.
 */
enum ExternalFolderStatus(val jsonValue: String):
  case Available extends ExternalFolderStatus("available")
  case Paused extends ExternalFolderStatus("paused")

  /** Its directory cannot be read (`CONTEXT.md`) */
  case Unavailable extends ExternalFolderStatus("unavailable")
