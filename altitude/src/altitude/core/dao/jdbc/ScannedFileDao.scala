package altitude.core.dao.jdbc

import java.time.OffsetDateTime

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.ScannedFile
import altitude.core.util.ServerPath

object ScannedFileDao:
  // How many rows one statement inserts: 7 values a row, well within what either engine binds
  private val CHUNK = 500

/** The statements every kind of scanned directory's files share, written once over the table of each */
trait ScannedFileDao[File <: ScannedFile] extends BaseDao[File] with altitude.core.dao.ScannedFileDao[File]:
  private val C = FieldConst.ScannedFile

  /** The column of the Watch folder or the External folder the file is of */
  protected def directoryColumn: String

  /** The column of when a scan saw the file as it is remembered, which a file found changed or for the first time is stamped in */
  protected def seenColumn: String

  /** What else a file found changed becomes, its state with it, as SQL assignments that bind no value */
  protected def changedFile: String

  /** The states of a file whose import failed: to be read again, and out of attempts */
  protected def retryState: String
  protected def parkedState: String

  protected def repositoryId: String = RequestContext.getRepository.persistedId

  /** A file only as it is remembered, with this size and modified time: its values are [[valuesOfAsIs]] */
  protected def asIs: String = s"""
       WHERE ${FieldConst.REPO_ID} = ?
         AND $directoryColumn = ?
         AND ${C.REL_PATH} = ?
         AND ${C.SIZE_BYTES} = ?
         AND ${C.MODIFIED_AT} = ?
  """

  protected def valuesOfAsIs(directoryId: String, relPath: String, sizeBytes: Long, modifiedAt: Long): List[Any] =
    List(repositoryId, directoryId, relPath, sizeBytes, modifiedAt)

  // Streamed, each row straight into the map, so a memory of many files is never also held as a list of rows
  override def memoryOf(directoryId: String): Map[String, File] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND $directoryColumn = ?"
    val memory = Map.newBuilder[String, File]
    foreachBySqlQuery(sql, List(repositoryId, directoryId)) {
      rec =>
        val file = makeModel(rec)
        memory += file.relPath -> file
    }: Unit
    memory.result()

  // A new file is `seen` and never tried, by the columns' defaults; several rows a statement, since a first scan may find many
  override def addAll(files: Seq[File], seenAt: OffsetDateTime): Unit =
    // A scan skips such a file (`DirectoryWalk.walk`); PostgreSQL's index would refuse the whole statement
    require(!files.exists(file => ServerPath.isTooLong(file.relPath)), "A file path too long for the memory")
    files.grouped(ScannedFileDao.CHUNK).foreach {
      chunk =>
        val sql = s"""
          INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, $directoryColumn, ${C.REL_PATH}, ${C.SIZE_BYTES},
                                  ${C.MODIFIED_AT}, $seenColumn)
               VALUES ${chunk.map(_ => "(?, ?, ?, ?, ?, ?, ?)").mkString(", ")}
        """

        val seen = nativeUtcTimestamp(seenAt)
        addRecord(
          sql,
          chunk.toList.flatMap {
            file =>
              List(
                file.id.getOrElse(BaseDao.genId),
                repositoryId,
                file.directoryId,
                file.relPath,
                file.sizeBytes,
                file.modifiedAt,
                seen)
          }
        )
    }

  override def changed(directoryId: String, files: Seq[File], seenAt: OffsetDateTime): Unit =
    val sql = s"""
      UPDATE $tableName
         SET ${C.SIZE_BYTES} = ?, ${C.MODIFIED_AT} = ?, $changedFile, ${C.ATTEMPTS} = 0, $seenColumn = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND $directoryColumn = ?
         AND ${C.REL_PATH} = ?
    """

    val seen = nativeUtcTimestamp(seenAt)
    batchBySql(sql, files.map(file => List(file.sizeBytes, file.modifiedAt, seen, repositoryId, directoryId, file.relPath))): Unit

  // The right-hand sides read the row as it is before this update, so the file that failed `maxAttempts - 1` times is parked
  override def failed(directoryId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, maxAttempts: Int): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.ATTEMPTS} = ${C.ATTEMPTS} + 1,
             ${C.STATE} = CASE WHEN ${C.ATTEMPTS} + 1 >= ? THEN ? ELSE ? END
      $asIs
    """

    updateByBySql(sql, List(maxAttempts, parkedState, retryState) ++ valuesOfAsIs(directoryId, relPath, sizeBytes, modifiedAt))
