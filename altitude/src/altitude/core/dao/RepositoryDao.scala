package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Repository

object RepositoryDao:
  val NAME_KEY_INDEX: BaseDao.UniqueIndex = BaseDao.UniqueIndex("repository_01", "repository.name_key")

trait RepositoryDao extends BaseDao[Repository]:
  def getAll: List[Repository]

  def getStored(id: String): Repository

  def getDeleted: List[Repository]

  def setDeleted(id: String): Int

  def getGrantedTo(accountId: String): List[Repository]
