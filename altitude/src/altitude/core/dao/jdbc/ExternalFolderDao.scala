package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.ExternalFolderRow
import altitude.core.models.ExternalFolder

abstract class ExternalFolderDao(override val config: Config)
  extends BaseDao[ExternalFolder]
  with ScannedDirectoryDao[ExternalFolder]
  with altitude.core.dao.ExternalFolderDao:

  final override val tableName = "external_folder"

  final override type Row[T[_]] = ExternalFolderRow[T]
  final override protected def table: Table[Row] = ExternalFolderRow

  private val F = FieldConst.ExternalFolder

  // Its top folder has the name
  override protected def nameSql: String =
    s"(SELECT f.${FieldConst.Folder.NAME} FROM folder f WHERE f.${FieldConst.ID} = d.${F.FOLDER_ID})"

  override protected def toModel(row: ExternalFolderRow[Sc]): ExternalFolder =
    ExternalFolder(
      id = Option(row.id),
      folderId = row.folderId,
      path = row.path,
      isPaused = row.isPaused,
      accountId = row.accountId,
      statusReason = row.statusReason,
      lastScanAt = row.lastScanAt.map(toLocalDateTime),
      scanNote = row.scanNote,
      createdAt = row.createdAt.map(toLocalDateTime),
      updatedAt = row.updatedAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): ExternalFolder =
    ExternalFolder(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      folderId = rec(F.FOLDER_ID).asInstanceOf[String],
      path = rec(F.PATH).asInstanceOf[String],
      isPaused = getBooleanField(rec(F.IS_PAUSED)),
      accountId = rec(F.ACCOUNT_ID).asInstanceOf[String],
      statusReason = Option(rec(F.STATUS_REASON)).map(_.toString),
      lastScanAt = getDateTimeField(rec.get(F.LAST_SCAN_AT)),
      scanNote = Option(rec(F.SCAN_NOTE)).map(_.toString),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT)),
      updatedAt = getDateTimeField(rec.get(FieldConst.UPDATED_AT))
    )

  override def add(model: ExternalFolder): ExternalFolder =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${F.FOLDER_ID}, ${F.PATH}, ${F.IS_PAUSED}, ${F.ACCOUNT_ID})
             VALUES (?, ?, ?, ?, ?, ?)
    """

    val id = model.id.getOrElse(BaseDao.genId)
    addRecord(sql, List(id, repositoryId, model.folderId, model.path, nativeBool(model.isPaused), model.accountId))
    model.copy(id = Some(id))

  override def all(): List[ExternalFolder] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? ORDER BY ${F.PATH}"
    manyBySqlQuery(sql, List(repositoryId)).map(makeModel)

  override def update(externalFolder: ExternalFolder): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.PATH} = ?, ${F.ACCOUNT_ID} = ?, ${F.STATUS_REASON} = NULL, ${F.SCAN_NOTE} = NULL
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
    """

    updateByBySql(sql, List(externalFolder.path, externalFolder.accountId, externalFolder.persistedId, repositoryId))

  override def setScanNote(id: String, note: Option[String]): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.SCAN_NOTE} = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${F.SCAN_NOTE} IS DISTINCT FROM ?
    """

    updateByBySql(sql, List(note.orNull, id, repositoryId, note.orNull))
