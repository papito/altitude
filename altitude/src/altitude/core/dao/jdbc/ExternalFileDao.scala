package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.ExternalFileRow
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState

abstract class ExternalFileDao(override val config: Config)
  extends BaseDao[ExternalFile]
  with ScannedFileDao[ExternalFile]
  with altitude.core.dao.ExternalFileDao:

  final override val tableName = "external_file"

  final override type Row[T[_]] = ExternalFileRow[T]
  final override protected def table: Table[Row] = ExternalFileRow

  private val F = FieldConst.ExternalFile

  override protected def directoryColumn: String = F.EXTERNAL_FOLDER_ID
  override protected def seenColumn: String = F.FOUND_AT
  override protected def retryState: String = ExternalFileState.Retry.dbValue
  override protected def parkedState: String = ExternalFileState.Parked.dbValue

  // An asset's original stays one, with the checksum of the content the asset was made from; any other file is a new one. The
  // row says which it is: a completion may have linked it since the scan read the memory
  override protected def changedFile: String = s"""
    ${F.STATE} = CASE WHEN ${F.ASSET_ID} IS NULL THEN '${ExternalFileState.Seen.dbValue}'
                      ELSE '${ExternalFileState.Changed.dbValue}' END,
    ${F.CHECKSUM} = CASE WHEN ${F.ASSET_ID} IS NULL THEN NULL ELSE ${F.CHECKSUM} END
  """

  override protected def toModel(row: ExternalFileRow[Sc]): ExternalFile =
    ExternalFile(
      id = Option(row.id),
      externalFolderId = row.externalFolderId,
      relPath = row.relPath,
      sizeBytes = row.sizeBytes,
      modifiedAt = row.modifiedAt,
      foundAt = Some(toLocalDateTime(row.foundAt)),
      checksum = row.checksum,
      state = ExternalFileState.fromDbValue(row.state),
      attempts = row.attempts,
      assetId = row.assetId,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): ExternalFile =
    ExternalFile(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      externalFolderId = rec(F.EXTERNAL_FOLDER_ID).asInstanceOf[String],
      relPath = rec(F.REL_PATH).asInstanceOf[String],
      sizeBytes = getLongField(rec(F.SIZE_BYTES)).get,
      modifiedAt = getLongField(rec(F.MODIFIED_AT)).get,
      foundAt = getDateTimeField(rec.get(F.FOUND_AT)),
      checksum = Option(rec(F.CHECKSUM)).map(_.toString),
      state = ExternalFileState.fromDbValue(rec(F.STATE).asInstanceOf[String]),
      attempts = getIntField(rec(F.ATTEMPTS)),
      assetId = Option(rec(F.ASSET_ID)).map(_.toString),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  // By `external_file_02`
  override def ofAsset(assetId: String): Option[ExternalFile] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${F.ASSET_ID} = ?"
    manyBySqlQuery(sql, List(repositoryId, assetId)).headOption.map(makeModel)

  override def hasOriginals(externalFolderId: String): Boolean =
    val sql = s"""
      SELECT 1
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.ASSET_ID} IS NOT NULL
       LIMIT 1
    """

    manyBySqlQuery(sql, List(repositoryId, externalFolderId)).nonEmpty

  override def setIndexed(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?, ${F.ATTEMPTS} = 0, ${F.CHECKSUM} = ?, ${F.ASSET_ID} = ?
      $asIs
         AND ${F.ASSET_ID} IS NULL
    """

    updateByBySql(
      sql,
      List(ExternalFileState.Indexed.dbValue, checksum, assetId)
        ++ valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt))

  override def setState(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      state: ExternalFileState,
      checksum: Option[String]): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?, ${F.ATTEMPTS} = 0, ${F.CHECKSUM} = ?
      $asIs
         AND ${F.ASSET_ID} IS NULL
    """

    updateByBySql(sql, List(state.dbValue, checksum.orNull) ++ valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt))

  // Streamed straight into the set, as `memoryOf` is into its map
  override def pathsOf(externalFolderId: String): Set[String] =
    val sql = s"SELECT ${F.REL_PATH} FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${F.EXTERNAL_FOLDER_ID} = ?"
    val paths = Set.newBuilder[String]
    foreachBySqlQuery(sql, List(repositoryId, externalFolderId))(rec => paths += rec(F.REL_PATH).toString): Unit
    paths.result()

  // By `external_file_04`, and `asset_01` for each duplicate
  override def rereadFreed(externalFolderId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.STATE} = ?
         AND ${F.STATE} <> '${ExternalFileState.Indexed.dbValue}'
         AND NOT EXISTS (
               SELECT 1
                 FROM asset a
                WHERE a.${FieldConst.REPO_ID} = $tableName.${FieldConst.REPO_ID}
                  AND a.${FieldConst.Asset.CHECKSUM} = $tableName.${F.CHECKSUM}
                  AND a.${FieldConst.Asset.IS_RECYCLED} = FALSE)
    """

    updateByBySql(sql, List(ExternalFileState.Seen.dbValue, repositoryId, externalFolderId, ExternalFileState.Duplicate.dbValue))

  // The paths bound as one set parameter, as a set of IDs is (`inIdSet`), however many a scan finds gone
  override def forget(externalFolderId: String, relPaths: Seq[String]): Int =
    if relPaths.isEmpty then return 0

    val sql = s"""
      DELETE FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.REL_PATH} $inIdSet
         AND ${F.ASSET_ID} IS NULL
    """

    updateByBySql(sql, List(repositoryId, externalFolderId, idSet(relPaths.toSet)))
