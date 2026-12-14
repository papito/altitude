package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.models.ScannedFile

/**
 * What the DAO of the files of every kind of scanned directory holds, a Watch folder's and an External folder's: the statements
 * over the columns their memories share (`FieldConst.ScannedFile`), in the context repository. `directoryId` is the Watch folder
 * or the External folder.
 */
trait ScannedFileDao[File <: ScannedFile]:
  /** Its whole memory, by path */
  def memoryOf(directoryId: String): Map[String, File]

  /** Files a scan saw for the first time, at `seenAt` */
  def addAll(files: Seq[File], seenAt: OffsetDateTime): Unit

  /** Files a scan found changed, each with its new size and modified time, never tried as it is now: one batch */
  def changed(directoryId: String, files: Seq[File], seenAt: OffsetDateTime): Unit

  /**
   * Counts a failed import while the file is remembered with that size and modified time: read again, or parked after
   * `maxAttempts` failures. How many rows changed.
   */
  def failed(directoryId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, maxAttempts: Int): Int
