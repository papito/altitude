package altitude.core.models

import java.time.LocalDateTime

enum ImportSource(val dbValue: String):
  case Upload extends ImportSource("upload")
  case WatchFolder extends ImportSource("watch_folder")
  case ExternalFolder extends ImportSource("external_folder")

object ImportSource:
  def fromDbValue(value: String): ImportSource =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown Import source: $value"))

case class Import(
    id: Option[String] = None,
    source: ImportSource,
    name: Option[String] = None,
    watchFolderId: Option[String] = None,
    externalFolderId: Option[String] = None,
    accountId: Option[String] = None,
    destFolderId: Option[String] = None,
    destPath: Option[String] = None,
    expectedFiles: Option[Int] = None,
    isComplete: Boolean = false,
    closedAt: Option[LocalDateTime] = None,
    pending: Int = 0,
    imported: Int = 0,
    duplicate: Int = 0,
    unsupported: Int = 0,
    failed: Int = 0,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:

  def isInProgress: Boolean = closedAt.isEmpty

  def count(outcome: ImportOutcome): Int = outcome match
    case ImportOutcome.Pending => pending
    case ImportOutcome.Imported => imported
    case ImportOutcome.Duplicate => duplicate
    case ImportOutcome.Unsupported => unsupported
    case ImportOutcome.Failed => failed

  def total: Int = ImportOutcome.values.map(count).sum

  def expectedTotal: Int = if isComplete then total else expectedFiles.fold(total)(_.max(total))

  def remaining: Int = pending + expectedTotal - total

  def progress: Long =
    total.toLong + (total - pending) + (if isComplete then 1 else 0) + (if isInProgress then 0 else 1)
