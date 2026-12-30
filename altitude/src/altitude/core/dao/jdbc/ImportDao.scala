package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.OffsetDateTime
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.ImportRow
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.util.QueryResult
import altitude.core.util.Util

abstract class ImportDao(override val config: Config) extends BaseDao[Import] with altitude.core.dao.ImportDao:

  final override val tableName = "import"

  final override type Row[T[_]] = ImportRow[T]
  final override protected def table: Table[Row] = ImportRow

  private val TOTAL = "total"
  private val PENDING = ImportOutcome.Pending.dbValue
  private val FAILED = ImportOutcome.Failed.dbValue

  private def repositoryId: String = RequestContext.getRepository.persistedId

  override protected def toModel(row: ImportRow[Sc]): Import =
    Import(
      id = Option(row.id),
      source = ImportSource.fromDbValue(row.source),
      name = row.name,
      watchFolderId = row.watchFolderId,
      externalFolderId = row.externalFolderId,
      accountId = row.accountId,
      destFolderId = row.destFolderId,
      destPath = row.destPath,
      expectedFiles = row.expectedFiles,
      isComplete = row.isComplete,
      closedAt = row.closedAt.map(toLocalDateTime),
      pending = row.pending,
      imported = row.imported,
      duplicate = row.duplicate,
      unsupported = row.unsupported,
      failed = row.failed,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): Import =
    def text(field: String): Option[String] = Option(rec(field)).map(_.toString)
    def counter(outcome: ImportOutcome): Int = getIntField(rec(outcome.dbValue))

    Import(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      source = ImportSource.fromDbValue(rec(FieldConst.Import.SOURCE).asInstanceOf[String]),
      name = text(FieldConst.Import.NAME),
      watchFolderId = text(FieldConst.Import.WATCH_FOLDER_ID),
      externalFolderId = text(FieldConst.Import.EXTERNAL_FOLDER_ID),
      accountId = text(FieldConst.Import.ACCOUNT_ID),
      destFolderId = text(FieldConst.Import.DEST_FOLDER_ID),
      destPath = text(FieldConst.Import.DEST_PATH),
      expectedFiles = Option(rec(FieldConst.Import.EXPECTED_FILES)).map(getIntField),
      isComplete = getBooleanField(rec(FieldConst.Import.IS_COMPLETE)),
      closedAt = getDateTimeField(rec.get(FieldConst.Import.CLOSED_AT)),
      pending = counter(ImportOutcome.Pending),
      imported = counter(ImportOutcome.Imported),
      duplicate = counter(ImportOutcome.Duplicate),
      unsupported = counter(ImportOutcome.Unsupported),
      failed = counter(ImportOutcome.Failed),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def add(model: Import): Import =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${FieldConst.Import.SOURCE}, ${FieldConst.Import.NAME},
                                ${FieldConst.Import.WATCH_FOLDER_ID}, ${FieldConst.Import.EXTERNAL_FOLDER_ID},
                                ${FieldConst.Import.ACCOUNT_ID}, ${FieldConst.Import.DEST_FOLDER_ID},
                                ${FieldConst.Import.EXPECTED_FILES}, ${FieldConst.CREATED_AT})
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    """

    val id = model.id.getOrElse(BaseDao.genId)
    val createdAt = Util.utcNow

    addRecord(
      sql,
      List(
        id,
        repositoryId,
        model.source.dbValue,
        model.name.orNull,
        model.watchFolderId.orNull,
        model.externalFolderId.orNull,
        model.accountId.orNull,
        model.destFolderId.orNull,
        model.expectedFiles.map(Int.box).orNull,
        nativeUtcTimestamp(createdAt)
      )
    )
    model.copy(id = Some(id), createdAt = Some(toLocalDateTime(createdAt)))

  def listStatements(shown: Int): List[(String, List[Any])] =
    def newest(closed: String) = s"""
      SELECT *
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Import.CLOSED_AT} $closed
       ORDER BY ${FieldConst.CREATED_AT} DESC, ${FieldConst.ID}
       LIMIT ?
    """

    List(
      (newest("IS NULL"), List(repositoryId, shown)),
      (newest("IS NOT NULL"), List(repositoryId, shown)),
      (s"SELECT COUNT(*) AS $TOTAL FROM $tableName WHERE ${FieldConst.REPO_ID} = ?", List(repositoryId))
    )

  override def list(shown: Int): QueryResult[Import] =
    val List(inProgress, closed, count) = listStatements(shown).map(manyBySqlQuery(_, _)): @unchecked

    QueryResult(
      records = (inProgress ++ closed).take(shown).map(makeModel),
      total = getIntField(count.head(TOTAL))
    )

  override def addPending(importId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET $PENDING = $PENDING + 1
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Import.IS_COMPLETE} = ?
    """

    updateByBySql(sql, List(importId, repositoryId, nativeBool(false)))

  override def fileSettled(importId: String, outcome: ImportOutcome): Option[Import] =
    require(outcome != ImportOutcome.Pending, "A file settles with an outcome other than pending")
    val counter = outcome.dbValue

    val sql = s"""
      UPDATE $tableName
         SET $PENDING = $PENDING - 1,
             $counter = $counter + 1,
             ${FieldConst.Import.CLOSED_AT} =
               CASE WHEN ${FieldConst.Import.IS_COMPLETE} = ? AND $PENDING = 1 THEN ? ELSE ${FieldConst.Import.CLOSED_AT} END
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
      RETURNING *
    """

    manyBySqlQuery(sql, List(nativeBool(true), nativeUtcTimestamp(Util.utcNow), importId, repositoryId)).headOption.map(makeModel)

  override def addSettled(importId: String, outcome: ImportOutcome): Int =
    require(outcome != ImportOutcome.Pending, "A file settled has an outcome other than pending")
    val counter = outcome.dbValue

    val sql = s"""
      UPDATE $tableName
         SET $counter = $counter + 1
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Import.IS_COMPLETE} = ?
    """

    updateByBySql(sql, List(importId, repositoryId, nativeBool(false)))

  override def markComplete(importId: String): Option[Import] =
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Import.IS_COMPLETE} = ?,
             ${FieldConst.Import.CLOSED_AT} =
               CASE WHEN $PENDING = 0 THEN ? ELSE ${FieldConst.Import.CLOSED_AT} END
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Import.IS_COMPLETE} = ?
      RETURNING *
    """

    manyBySqlQuery(
      sql,
      List(nativeBool(true), nativeUtcTimestamp(Util.utcNow), importId, repositoryId, nativeBool(false))).headOption
      .map(makeModel)

  override def closeInterrupted(): List[Import] =
    val sql = s"""
      UPDATE $tableName
         SET $FAILED = $FAILED + $PENDING,
             $PENDING = 0,
             ${FieldConst.Import.IS_COMPLETE} = ?,
             ${FieldConst.Import.CLOSED_AT} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Import.CLOSED_AT} IS NULL
      RETURNING *
    """

    manyBySqlQuery(sql, List(nativeBool(true), nativeUtcTimestamp(Util.utcNow), repositoryId)).map(makeModel)

  private def lockInIdOrder(test: String, values: Any*): Set[String] =
    // Not a subquery of the write: PostgreSQL may run one again for each row when it expects only a few.
    val sql = s"SELECT ${FieldConst.ID} FROM $tableName WHERE $test ORDER BY ${FieldConst.ID} $forUpdate"
    idsOf(sql, values.toList)

  override def releaseDestinations(paths: Map[String, String]): Int =
    if paths.isEmpty then return 0

    val released = lockInIdOrder(
      s"${FieldConst.REPO_ID} = ? AND ${FieldConst.Import.DEST_FOLDER_ID} $inIdSet AND ${FieldConst.Import.CLOSED_AT} IS NOT NULL",
      repositoryId,
      idSet(paths.keySet)
    )
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Import.DEST_PATH} = $jsonFunc ->> ${FieldConst.Import.DEST_FOLDER_ID},
             ${FieldConst.Import.DEST_FOLDER_ID} = NULL
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
    """

    updateByBySql(sql, List(ujson.write(paths), repositoryId, idSet(released)))

  override def lockDeliveredBy(accountId: String): Unit =
    lockInIdOrder(s"${FieldConst.Import.ACCOUNT_ID} = ?", accountId): Unit

  override def lockOfWatchFolder(watchFolderId: String): Unit =
    lockInIdOrder(s"${FieldConst.REPO_ID} = ? AND ${FieldConst.Import.WATCH_FOLDER_ID} = ?", repositoryId, watchFolderId): Unit

  override def countsByWatchFolder(): Map[String, (Int, Int)] =
    val imported = ImportOutcome.Imported.dbValue
    val sql = s"""
      SELECT ${FieldConst.Import.WATCH_FOLDER_ID}, SUM($imported) AS $imported, SUM($FAILED) AS $FAILED
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Import.WATCH_FOLDER_ID} IS NOT NULL
       GROUP BY ${FieldConst.Import.WATCH_FOLDER_ID}
    """

    manyBySqlQuery(sql, List(repositoryId)).map {
      rec =>
        rec(FieldConst.Import.WATCH_FOLDER_ID).toString -> (
          getLongField(rec(imported)).get.toInt,
          getLongField(rec(FAILED)).get.toInt)
    }.toMap

  override def deleteClosedBefore(cutoff: OffsetDateTime): Int =
    val expired = lockInIdOrder(
      s"${FieldConst.REPO_ID} = ? AND ${FieldConst.Import.CLOSED_AT} IS NOT NULL AND ${FieldConst.CREATED_AT} < ?",
      repositoryId,
      nativeUtcTimestamp(cutoff)
    )
    val sql = s"DELETE FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet"

    updateByBySql(sql, List(repositoryId, idSet(expired)))
