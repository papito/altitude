package altitude.core.models

/** What a Watch folder and an External folder have alike: a directory on the server that the app scans, at `path` */
trait ScannedDirectory extends BaseModel:
  def path: String
  def isPaused: Boolean

  /** The Admin whose the assets of its scans are */
  def accountId: String

  /** Why it is paused for its owner, while it is paused; otherwise why its last scan found it unavailable */
  def statusReason: Option[String]

/**
 * What the memory of either holds of a file of the directory: its path below it, "/"-separated, and its size and modified time,
 * in epoch milliseconds, as a scan found it. A file of another size or modified time is not the one that is remembered.
 */
trait ScannedFile extends BaseModel:
  /** The Watch folder's or the External folder's ID */
  def directoryId: String
  def relPath: String
  def sizeBytes: Long
  def modifiedAt: Long
