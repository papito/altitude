package altitude.core.dao.jdbc

import java.time.OffsetDateTime

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.ScannedFile
import altitude.core.util.ServerPath

object ScannedFileDao:
  // How many rows one statement inserts: 9 values a row at most, well within what either engine binds
  private val CHUNK = 500

/** The statements every kind of scanned directory's files share, written once over the table of each */
trait ScannedFileDao[File <: ScannedFile] extends BaseDao[File] with altitude.core.dao.ScannedFileDao[File]:
  private val C = FieldConst.ScannedFile

  /** The column of the Watch folder or the External folder the file is of */
  protected def directoryColumn: String

  /** The column of when a scan saw the file as it is remembered, which a file found changed or for the first time is stamped in */
  protected def seenColumn: String

  /** The columns that a file of the kind has beside the shared ones as a scan first finds it, each with its value */
  protected def ownColumns: List[(String, File => Any)] = Nil

  /**
   * What else a file found changed becomes, its state with it, as SQL assignments, written with the rest of its row in one
   * statement: a second write of the row in the transaction would share-lock every row its foreign keys name (**Lock order**)
   */
  protected def changedFile: String

  /** The values that [[changedFile]] binds, in order, for the file as it is now and the scan's stamp `seen` */
  protected def changedValues(file: File, seen: Any): List[Any] = Nil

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

  // A new file is `seen` and never tried, by the columns' defaults; several rows a statement, since a first scan may find many.
  // The row is stamped as the file is, so that what the same scan stamps otherwise compares with it
  override def addAll(files: Seq[File], seenAt: OffsetDateTime): Unit =
    // A scan skips such a file (`DirectoryWalk.walk`); PostgreSQL's index would refuse the whole statement
    require(!files.exists(file => ServerPath.isTooLong(file.relPath)), "A file path too long for the memory")
    files.grouped(ScannedFileDao.CHUNK).foreach {
      chunk =>
        val seen = nativeUtcTimestamp(seenAt)
        val columns = List[(String, File => Any)](
          FieldConst.ID -> (_.id.getOrElse(BaseDao.genId)),
          FieldConst.REPO_ID -> (_ => repositoryId),
          directoryColumn -> (_.directoryId),
          C.REL_PATH -> (_.relPath),
          C.SIZE_BYTES -> (_.sizeBytes),
          C.MODIFIED_AT -> (_.modifiedAt),
          seenColumn -> (_ => seen),
          FieldConst.CREATED_AT -> (_ => seen)
        ) ::: ownColumns
        val row = columns.map(_ => "?").mkString("(", ", ", ")")
        val sql = s"INSERT INTO $tableName (${columns.map(_._1).mkString(", ")}) VALUES ${chunk.map(_ => row).mkString(", ")}"

        addRecord(sql, chunk.toList.flatMap(file => columns.map(_._2(file))))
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
    val values = files.map {
      file =>
        List(file.sizeBytes, file.modifiedAt) ::: changedValues(file, seen) :::
          List(seen, repositoryId, directoryId, file.relPath)
    }
    batchBySql(sql, values): Unit

  // The right-hand sides read the row as it is before this update, so the file that failed `maxAttempts - 1` times is parked
  override def failed(directoryId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, maxAttempts: Int): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.ATTEMPTS} = ${C.ATTEMPTS} + 1,
             ${C.STATE} = CASE WHEN ${C.ATTEMPTS} + 1 >= ? THEN ? ELSE ? END
      $asIs
    """

    updateByBySql(sql, List(maxAttempts, parkedState, retryState) ++ valuesOfAsIs(directoryId, relPath, sizeBytes, modifiedAt))
