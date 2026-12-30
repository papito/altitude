package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import scala.util.Try

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.RepositoryRow
import altitude.core.models.Repository
import altitude.core.util.Query

abstract class RepositoryDao(override val config: Config) extends BaseDao[Repository] with altitude.core.dao.RepositoryDao:

  final override val tableName = "repository"

  final override protected val repositoryScoped = false

  final override type Row[T[_]] = RepositoryRow[T]
  final override protected def table: Table[Row] = RepositoryRow

  override protected def toModel(row: RepositoryRow[Sc]): Repository =
    Repository(
      id = Option(row.id),
      name = row.name,
      rootFolderId = row.rootFolderId,
      fileStoreType = row.fileStoreType,
      fileStoreConfig = fileStoreConfigOf(row.fileStoreConfig),
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  private def fileStoreConfigOf(column: AnyRef): Map[String, String] =
    val entries = Try(ujson.read(column.toString)).toOption.flatMap(_.objOpt).getOrElse(Map.empty)
    entries.collect { case (key, ujson.Str(value)) => key -> value }.toMap

  override protected def makeModel(rec: Map[String, AnyRef]): Repository =
    val fileStoreConfig = fileStoreConfigOf(rec(FieldConst.Repository.FILES_STORE_CONFIG))

    Repository(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      name = rec(FieldConst.Repository.NAME).asInstanceOf[String],
      rootFolderId = rec(FieldConst.Repository.ROOT_FOLDER_ID).asInstanceOf[String],
      fileStoreType = rec(FieldConst.Repository.FILE_STORE_TYPE).asInstanceOf[String],
      fileStoreConfig = fileStoreConfig,
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def add(repo: Repository): Repository =
    val sql = s"""
        INSERT INTO repository (
             ${FieldConst.ID}, ${FieldConst.Repository.NAME}, ${FieldConst.Repository.NAME_KEY},
             ${FieldConst.Repository.FILE_STORE_TYPE}, ${FieldConst.Repository.ROOT_FOLDER_ID},
             ${FieldConst.Repository.FILES_STORE_CONFIG})
            VALUES (?, ?, ?, ?, ?, $jsonFunc)
    """

    val id = repo.id.getOrElse(BaseDao.genId)
    val fileStoreConfigJson = ujson.Obj()
    repo.fileStoreConfig.foreach { case (k, v) => fileStoreConfigJson(k) = v }
    val sqlVals: List[Any] =
      List(id, repo.name, repo.nameKey, repo.fileStoreType, repo.rootFolderId, ujson.write(fileStoreConfigJson))

    addRecord(sql, sqlVals)
    repo.copy(id = Some(id))

  override def getById(id: String): Repository =
    getOneByQuery(new Query().add(FieldConst.ID -> id).add(FieldConst.Repository.IS_DELETED -> false))

  def getStored(id: String): Repository = super.getById(id)

  def getAll: List[Repository] = getWhereDeleted(false)

  def getDeleted: List[Repository] = getWhereDeleted(true)

  private def getWhereDeleted(isDeleted: Boolean): List[Repository] =
    val sql = s"SELECT ${columnsForSelect.mkString(", ")} FROM repository WHERE ${FieldConst.Repository.IS_DELETED} = ?"
    manyBySqlQuery(sql, List(nativeBool(isDeleted))).map(makeModel)

  def setDeleted(id: String): Int =
    val sql = s"""
        UPDATE repository
           SET ${FieldConst.Repository.IS_DELETED} = ?, ${FieldConst.Repository.NAME_KEY} = ${FieldConst.ID}
         WHERE ${FieldConst.ID} = ?
    """
    updateByBySql(sql, List(nativeBool(true), id))

  def getGrantedTo(accountId: String): List[Repository] =
    val sql = s"""
        SELECT ${columnsForSelect.mkString(", ")}
          FROM repository
         WHERE ${FieldConst.ID} IN (SELECT ${FieldConst.REPO_ID}
                                      FROM repository_grant
                                     WHERE ${FieldConst.RepositoryGrant.ACCOUNT_ID} = ?)
           AND ${FieldConst.Repository.IS_DELETED} = ?
    """
    manyBySqlQuery(sql, List(accountId, nativeBool(false))).map(makeModel)
