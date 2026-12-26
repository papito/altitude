package altitude.core.models

trait ScannedDirectory extends BaseModel:
  def path: String
  def isPaused: Boolean

  def accountId: String

  def statusReason: Option[String]

trait ScannedFile extends BaseModel:
  def directoryId: String
  def relPath: String
  def sizeBytes: Long
  def modifiedAt: Long
