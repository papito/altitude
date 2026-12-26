package altitude.core.dao.jdbc

import java.time.OffsetDateTime

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.ScannedFile
import altitude.core.util.ServerPath

object ScannedFileDao:
  // PostgreSQL takes at most 65,535 bound values in a statement, and a row binds up to 9.
  private val CHUNK = 500

trait ScannedFileDao[File <: ScannedFile] extends BaseDao[File] with altitude.core.dao.ScannedFileDao[File]:
  private val C = FieldConst.ScannedFile

  protected def directoryColumn: String

  protected def seenColumn: String

  protected def ownColumns: List[(String, File => Any)] = Nil

  protected def changedFile: String

  protected def changedValues(file: File, seen: Any): List[Any] = Nil

  protected def retryState: String
  protected def parkedState: String

  protected def repositoryId: String = RequestContext.getRepository.persistedId

  protected def asIs: String = s"""
       WHERE ${FieldConst.REPO_ID} = ?
         AND $directoryColumn = ?
         AND ${C.REL_PATH} = ?
         AND ${C.SIZE_BYTES} = ?
         AND ${C.MODIFIED_AT} = ?
  """

  protected def valuesOfAsIs(directoryId: String, relPath: String, sizeBytes: Long, modifiedAt: Long): List[Any] =
    List(repositoryId, directoryId, relPath, sizeBytes, modifiedAt)

  override def memoryOf(directoryId: String): Map[String, File] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND $directoryColumn = ?"
    val memory = Map.newBuilder[String, File]
    foreachBySqlQuery(sql, List(repositoryId, directoryId)) {
      rec =>
        val file = makeModel(rec)
        memory += file.relPath -> file
    }: Unit
    memory.result()

  override def addAll(files: Seq[File], seenAt: OffsetDateTime): Unit =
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

  override def failed(directoryId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, maxAttempts: Int): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.ATTEMPTS} = ${C.ATTEMPTS} + 1,
             ${C.STATE} = CASE WHEN ${C.ATTEMPTS} + 1 >= ? THEN ? ELSE ? END
      $asIs
    """

    updateByBySql(sql, List(maxAttempts, parkedState, retryState) ++ valuesOfAsIs(directoryId, relPath, sizeBytes, modifiedAt))
