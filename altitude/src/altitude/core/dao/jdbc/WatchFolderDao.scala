package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.WatchFolderRow
import altitude.core.models.WatchFolder
import altitude.core.util.SortKey

abstract class WatchFolderDao(override val config: Config)
  extends BaseDao[WatchFolder]
  with ScannedDirectoryDao[WatchFolder]
  with altitude.core.dao.WatchFolderDao:

  final override val tableName = "import_watch_folder"

  final override type Row[T[_]] = WatchFolderRow[T]
  final override protected def table: Table[Row] = WatchFolderRow

  private val F = FieldConst.WatchFolder

  override protected val sortKeyColumns: Map[String, String] = Map(F.NAME -> F.NAME_SORT)

  override protected def nameSql: String = s"d.${F.NAME}"

  override protected def toModel(row: WatchFolderRow[Sc]): WatchFolder =
    WatchFolder(
      id = Option(row.id),
      name = row.name,
      path = row.path,
      destFolderId = row.destFolderId,
      deletesImported = row.deletesImported,
      isPaused = row.isPaused,
      accountId = row.accountId,
      statusReason = row.statusReason,
      lastScanAt = row.lastScanAt.map(toLocalDateTime),
      createdAt = row.createdAt.map(toLocalDateTime),
      updatedAt = row.updatedAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): WatchFolder =
    def text(field: String): Option[String] = Option(rec(field)).map(_.toString)

    WatchFolder(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      name = rec(F.NAME).asInstanceOf[String],
      path = rec(F.PATH).asInstanceOf[String],
      destFolderId = text(F.DEST_FOLDER_ID),
      deletesImported = getBooleanField(rec(F.DELETES_IMPORTED)),
      isPaused = getBooleanField(rec(F.IS_PAUSED)),
      accountId = rec(F.ACCOUNT_ID).asInstanceOf[String],
      statusReason = text(F.STATUS_REASON),
      lastScanAt = getDateTimeField(rec.get(F.LAST_SCAN_AT)),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT)),
      updatedAt = getDateTimeField(rec.get(FieldConst.UPDATED_AT))
    )

  override def add(model: WatchFolder): WatchFolder =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${F.NAME}, ${F.NAME_SORT}, ${F.PATH},
                                ${F.DEST_FOLDER_ID}, ${F.DELETES_IMPORTED}, ${F.IS_PAUSED}, ${F.ACCOUNT_ID})
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
    """

    val id = model.id.getOrElse(BaseDao.genId)
    addRecord(
      sql,
      List(
        id,
        repositoryId,
        model.name,
        SortKey.of(model.name).bytes,
        model.path,
        model.destFolderId.orNull,
        nativeBool(model.deletesImported),
        nativeBool(model.isPaused),
        model.accountId
      )
    )
    model.copy(id = Some(id))

  override def lockPaths(): Unit = advisoryLock(tableName)

  override def freePaths(): Int =
    val sql = s"UPDATE $tableName SET ${F.PATH} = ${FieldConst.ID} WHERE ${FieldConst.REPO_ID} = ?"
    updateByBySql(sql, List(repositoryId))

  override def all(): List[WatchFolder] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? ORDER BY ${F.NAME_SORT}, ${FieldConst.ID}"
    manyBySqlQuery(sql, List(repositoryId)).map(makeModel)

  override def targeting(folderIds: Set[String]): List[WatchFolder] =
    if folderIds.isEmpty then return Nil

    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.DEST_FOLDER_ID} $inIdSet
       ORDER BY ${F.NAME_SORT}, ${FieldConst.ID}
    """

    manyBySqlQuery(sql, List(repositoryId, idSet(folderIds))).map(makeModel)

  override def update(watchFolder: WatchFolder): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.NAME} = ?, ${F.NAME_SORT} = ?, ${F.PATH} = ?, ${F.DEST_FOLDER_ID} = ?, ${F.DELETES_IMPORTED} = ?,
             ${F.ACCOUNT_ID} = ?, ${F.STATUS_REASON} = NULL
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
    """

    updateByBySql(
      sql,
      List(
        watchFolder.name,
        SortKey.of(watchFolder.name).bytes,
        watchFolder.path,
        watchFolder.destFolderId.orNull,
        nativeBool(watchFolder.deletesImported),
        watchFolder.accountId,
        watchFolder.persistedId,
        repositoryId
      )
    )
