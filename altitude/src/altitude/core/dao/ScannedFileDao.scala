package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.models.ScannedFile

trait ScannedFileDao[File <: ScannedFile]:
  def memoryOf(directoryId: String): Map[String, File]

  def addAll(files: Seq[File], seenAt: OffsetDateTime): Unit

  def changed(directoryId: String, files: Seq[File], seenAt: OffsetDateTime): Unit

  def failed(directoryId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, maxAttempts: Int): Int
