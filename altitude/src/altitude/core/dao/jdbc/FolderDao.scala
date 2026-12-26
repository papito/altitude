package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.{ Const => C }
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.FolderRow
import altitude.core.models.Folder

abstract class FolderDao(override val config: Config) extends BaseDao[Folder] with altitude.core.dao.FolderDao:
  final override val tableName = "folder"

  final override type Row[T[_]] = FolderRow[T]
  final override protected def table: Table[Row] = FolderRow

  private val PATH_OF = "path_of"

  override protected def toModel(row: FolderRow[Sc]): Folder =
    Folder(
      id = Option(row.id),
      name = row.name,
      parentId = row.parentId,
      isRecycled = row.isRecycled,
      isTriaged = row.isTriaged,
      externalFolderId = row.externalFolderId
    )

  override protected def makeModel(rec: Map[String, AnyRef]): Folder =
    Folder(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      name = rec(FieldConst.Folder.NAME).asInstanceOf[String],
      parentId = rec(FieldConst.Folder.PARENT_ID).asInstanceOf[String],
      isRecycled = getBooleanField(rec(FieldConst.Folder.IS_RECYCLED)),
      isTriaged = getBooleanField(rec(FieldConst.Folder.IS_TRIAGED)),
      externalFolderId = Option(rec(FieldConst.Folder.EXTERNAL_FOLDER_ID)).map(_.toString),
      numOfChildren = rec.get(FieldConst.Folder.NUM_OF_CHILDREN).map(getIntField).getOrElse(0)
    )

  override def getById(id: String): Folder =
    val sql = """
      SELECT f.*, (
        CASE
          WHEN f.id = f.parent_id THEN (
            (SELECT COUNT(*) FROM folder sub
              WHERE sub.is_recycled = ?
                AND sub.parent_id = f.id) - 1
          )
          ELSE (
            SELECT COUNT(*) FROM folder sub
              WHERE sub.is_recycled = ?
                AND sub.parent_id = f.id
          )
        END
      ) AS num_of_children
      FROM folder f
      WHERE f.id = ?
        AND f.repository_id = ?
   """

    getOneBySql(sql, List(nativeBool(false), nativeBool(false), id, RequestContext.getRepository.persistedId))

  override def add(folder: Folder): Folder =
    val id = folder.id match
      case Some(id) => id
      case None => BaseDao.genId

    val sql = s"""
        INSERT INTO $tableName (
                      ${FieldConst.ID}, ${FieldConst.REPO_ID}, ${FieldConst.Folder.NAME}, ${FieldConst.Folder.NAME_KEY}, ${FieldConst.Folder.PARENT_ID},
                      ${FieldConst.Folder.IS_TRIAGED}, ${FieldConst.Folder.EXTERNAL_FOLDER_ID}
                    )
             VALUES (?, ?, ?, ?, ?, ?, ?)
    """

    val sqlVals: List[Any] = List(
      id,
      RequestContext.getRepository.persistedId,
      folder.name,
      folder.nameKey,
      folder.parentId,
      nativeBool(folder.isTriaged),
      folder.externalFolderId.orNull
    )

    addRecord(sql, sqlVals)
    folder.copy(id = Some(id))

  def getAncestors(folderId: String): List[Folder] = getPath(folderId).dropRight(1)

  def getPath(folderId: String): List[Folder] = getPaths(Set(folderId)).getOrElse(folderId, Nil)

  override def getPaths(folderIds: Set[String]): Map[String, List[Folder]] =
    if folderIds.isEmpty then return Map.empty

    val sql = s"""
      WITH RECURSIVE ancestors AS (
        SELECT *, id AS $PATH_OF, 0 AS level ${Acyclic.anchorColumn}
          FROM folder
         WHERE id $inIdSet
           AND repository_id = ?

        UNION ALL

        SELECT f.*, a.$PATH_OF, a.level + 1 AS level ${Acyclic.armColumn("a")}
          FROM folder f
          JOIN ancestors a
            ON f.id = a.parent_id
         WHERE f.repository_id = ?
           AND f.id <> f.parent_id
           ${Acyclic.armCondition("a")}
      ) ${Acyclic.clause}
      SELECT *
        FROM ancestors
       WHERE ${Acyclic.kept}
       ORDER BY level DESC
    """

    val repositoryId = RequestContext.getRepository.persistedId
    manyBySqlQuery(sql, List(idSet(folderIds), repositoryId, repositoryId)).groupMap(_(PATH_OF).toString)(makeModel)

  override def getChild(parentId: String, nameKey: String): Option[Folder] =
    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Folder.PARENT_ID} = ?
         AND ${FieldConst.Folder.NAME_KEY} = ?
         AND ${FieldConst.ID} <> ${FieldConst.Folder.PARENT_ID}
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, parentId, nameKey)).headOption.map(makeModel)

  override def lockName(parentId: String, nameKey: String): Unit =
    advisoryLock(s"folder-name:${RequestContext.getRepository.persistedId}:$parentId:$nameKey")

  override def lockTree(): Unit = advisoryLock(s"folder-tree:${RequestContext.getRepository.persistedId}")

  override def clearTriaged(folderIds: Set[String]): Set[String] =
    val sql = s"""
      WITH RECURSIVE entering AS (
        SELECT ${FieldConst.ID}, ${FieldConst.Folder.PARENT_ID}
          FROM $tableName
         WHERE ${FieldConst.REPO_ID} = ?
           AND ${FieldConst.ID} $inIdSet

        UNION

        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
          JOIN entering e
            ON f.${FieldConst.ID} = e.${FieldConst.Folder.PARENT_ID}
         WHERE f.${FieldConst.REPO_ID} = ?
      )
      UPDATE $tableName
         SET ${FieldConst.Folder.IS_TRIAGED} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Folder.IS_TRIAGED} = ?
         AND ${FieldConst.ID} IN (SELECT ${FieldConst.ID} FROM entering)
      RETURNING ${FieldConst.ID}
    """

    val repositoryId = RequestContext.getRepository.persistedId
    idsOf(sql, List(repositoryId, idSet(folderIds), repositoryId, nativeBool(false), repositoryId, nativeBool(true)))

  override def setTriaged(folderIds: Set[String]): Set[String] =
    val sql = s"""
      WITH RECURSIVE staying AS (
        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
         WHERE f.${FieldConst.REPO_ID} = ?
           AND f.${FieldConst.Folder.IS_TRIAGED} = ?
           AND (NOT (f.${FieldConst.ID} $inIdSet)
             OR EXISTS (
                  SELECT 1 FROM asset a
                   WHERE a.${FieldConst.Asset.FOLDER_ID} = f.${FieldConst.ID}
                     AND a.${FieldConst.Asset.IS_TRIAGED} = FALSE
                     AND a.${FieldConst.Asset.IS_PURGED} = FALSE)
             OR $isDestination)

        UNION

        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
          JOIN staying s
            ON f.${FieldConst.ID} = s.${FieldConst.Folder.PARENT_ID}
         WHERE f.${FieldConst.REPO_ID} = ?
      )
      UPDATE $tableName
         SET ${FieldConst.Folder.IS_TRIAGED} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Folder.IS_TRIAGED} = ?
         AND ${FieldConst.ID} $inIdSet
         AND ${FieldConst.ID} NOT IN (SELECT ${FieldConst.ID} FROM staying)
      RETURNING ${FieldConst.ID}
    """

    val repositoryId = RequestContext.getRepository.persistedId
    val ids = idSet(folderIds)
    idsOf(sql, List(repositoryId, nativeBool(false), ids, repositoryId, nativeBool(true), repositoryId, nativeBool(false), ids))

  override def clearAllTriaged(): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Folder.IS_TRIAGED} = ?
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Folder.IS_TRIAGED} = ?
    """
    updateByBySql(sql, List(nativeBool(false), RequestContext.getRepository.persistedId, nativeBool(true)))

  override def recycleEmptied(externalFolderId: String): Int =
    val sql = s"""
      WITH RECURSIVE needed AS (
        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
         WHERE f.${FieldConst.REPO_ID} = ?
           AND f.${FieldConst.Folder.EXTERNAL_FOLDER_ID} = ?
           AND EXISTS (
                 SELECT 1 FROM asset a
                  WHERE a.${FieldConst.Asset.FOLDER_ID} = f.${FieldConst.ID}
                    AND a.${FieldConst.Asset.IS_RECYCLED} = FALSE)

        UNION

        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
          JOIN needed n
            ON f.${FieldConst.ID} = n.${FieldConst.Folder.PARENT_ID}
         WHERE f.${FieldConst.REPO_ID} = ?
      )
      UPDATE $tableName
         SET ${FieldConst.Folder.IS_RECYCLED} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Folder.EXTERNAL_FOLDER_ID} = ?
         AND ${FieldConst.Folder.IS_RECYCLED} = ?
         AND ${FieldConst.ID} NOT IN (SELECT ${FieldConst.ID} FROM needed)
         AND ${FieldConst.ID} NOT IN (
               SELECT e.${FieldConst.ExternalFolder.FOLDER_ID} FROM external_folder e WHERE e.${FieldConst.ID} = ?)
    """

    val repositoryId = RequestContext.getRepository.persistedId
    updateByBySql(
      sql,
      List(
        repositoryId,
        externalFolderId,
        repositoryId,
        nativeBool(true),
        repositoryId,
        externalFolderId,
        nativeBool(false),
        externalFolderId))

  override def restoreExternal(externalFolderId: String): Int =
    val sql = s"""
      WITH RECURSIVE needed AS (
        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
         WHERE f.${FieldConst.REPO_ID} = ?
           AND f.${FieldConst.Folder.EXTERNAL_FOLDER_ID} = ?
           AND EXISTS (
                 SELECT 1 FROM asset a
                  WHERE a.${FieldConst.Asset.FOLDER_ID} = f.${FieldConst.ID}
                    AND a.${FieldConst.Asset.IS_RECYCLED} = FALSE)

        UNION

        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
          JOIN needed n
            ON f.${FieldConst.ID} = n.${FieldConst.Folder.PARENT_ID}
         WHERE f.${FieldConst.REPO_ID} = ?
      )
      UPDATE $tableName
         SET ${FieldConst.Folder.IS_RECYCLED} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Folder.EXTERNAL_FOLDER_ID} = ?
         AND ${FieldConst.Folder.IS_RECYCLED} = ?
         AND ${FieldConst.ID} IN (SELECT ${FieldConst.ID} FROM needed)
         AND ${FieldConst.ID} NOT IN (
               SELECT e.${FieldConst.ExternalFolder.FOLDER_ID} FROM external_folder e WHERE e.${FieldConst.ID} = ?)
    """

    val repositoryId = RequestContext.getRepository.persistedId
    updateByBySql(
      sql,
      List(
        repositoryId,
        externalFolderId,
        repositoryId,
        nativeBool(false),
        repositoryId,
        externalFolderId,
        nativeBool(true),
        externalFolderId))

  private val isDestination: String = s"""(
             EXISTS (
                  SELECT 1 FROM import_watch_folder w WHERE w.${FieldConst.WatchFolder.DEST_FOLDER_ID} = f.${FieldConst.ID})
             OR EXISTS (
                  SELECT 1 FROM import i
                   WHERE i.${FieldConst.Import.DEST_FOLDER_ID} = f.${FieldConst.ID}
                     AND i.${FieldConst.Import.CLOSED_AT} IS NULL))"""

  override def isUnused(folderId: String): Boolean =
    val sql = s"""
      SELECT 1 AS found
        FROM $tableName f
       WHERE f.${FieldConst.REPO_ID} = ?
         AND f.${FieldConst.ID} = ?
         AND NOT EXISTS (
               SELECT 1 FROM asset a
                WHERE a.${FieldConst.Asset.FOLDER_ID} = f.${FieldConst.ID} AND a.${FieldConst.Asset.IS_RECYCLED} = FALSE)
         AND NOT EXISTS (
               SELECT 1 FROM $tableName below
                WHERE below.${FieldConst.REPO_ID} = f.${FieldConst.REPO_ID}
                  AND below.${FieldConst.Folder.PARENT_ID} = f.${FieldConst.ID}
                  AND below.${FieldConst.Folder.IS_RECYCLED} = FALSE)
         AND NOT $isDestination
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, folderId)).nonEmpty

  override def getSpent(): Set[String] =
    val sql = s"""
      WITH RECURSIVE needed AS (
        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
         WHERE f.${FieldConst.REPO_ID} = ?
           AND (f.${FieldConst.Folder.IS_RECYCLED} = ?
             OR EXISTS (SELECT 1 FROM asset a WHERE a.${FieldConst.Asset.FOLDER_ID} = f.${FieldConst.ID})
             OR EXISTS (
                  SELECT 1 FROM external_folder e WHERE e.${FieldConst.ExternalFolder.FOLDER_ID} = f.${FieldConst.ID})
             OR $isDestination)

        UNION

        SELECT f.${FieldConst.ID}, f.${FieldConst.Folder.PARENT_ID}
          FROM $tableName f
          JOIN needed n
            ON f.${FieldConst.ID} = n.${FieldConst.Folder.PARENT_ID}
         WHERE f.${FieldConst.REPO_ID} = ?
      )
      SELECT ${FieldConst.ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} NOT IN (SELECT ${FieldConst.ID} FROM needed)
    """

    val repositoryId = RequestContext.getRepository.persistedId
    idsOf(sql, List(repositoryId, nativeBool(false), repositoryId, repositoryId))

  def getChildrenRecursive(parentId: String): List[Folder] =
    val sql = s"""
      WITH RECURSIVE children AS (
        SELECT * ${Acyclic.anchorColumn}
          FROM folder
         WHERE parent_id = ?
           AND repository_id = ?
           AND is_recycled = ?
           AND id <> parent_id

        UNION ALL

        SELECT f.* ${Acyclic.armColumn("c")}
          FROM folder f
          JOIN children c
            ON f.parent_id = c.id
         WHERE f.repository_id = ?
           AND f.is_recycled = ?
           AND f.id <> f.parent_id
           ${Acyclic.armCondition("c")}
      ) ${Acyclic.clause}
      SELECT *
        FROM children
       WHERE ${Acyclic.kept}
  """

    val repositoryId = RequestContext.getRepository.persistedId
    val recs: List[Map[String, AnyRef]] =
      manyBySqlQuery(sql, List(parentId, repositoryId, nativeBool(false), repositoryId, nativeBool(false)))

    recs.map(makeModel)

  private object Acyclic:
    // SQLite has no CYCLE clause, so there each row carries the IDs on its path.
    private val onSqlite = getDataSourceType == C.DbEngineName.SQLITE

    val anchorColumn: String = if onSqlite then ", ',' || id || ',' AS visited" else ""

    def armColumn(prior: String): String = if onSqlite then s", $prior.visited || f.id || ','" else ""

    def armCondition(prior: String): String = if onSqlite then s"AND instr($prior.visited, ',' || f.id || ',') = 0" else ""

    val clause: String = if onSqlite then "" else "CYCLE id SET is_cycle USING visited"

    val kept: String = if onSqlite then "1 = 1" else "NOT is_cycle"
