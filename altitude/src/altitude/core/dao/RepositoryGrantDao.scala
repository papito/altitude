package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Permissions
import altitude.core.models.RepositoryGrant

trait RepositoryGrantDao extends BaseDao[RepositoryGrant]:

  def setGrant(accountId: String, repositoryId: String, permissions: Permissions): Unit

  def deleteByAccount(accountId: String): Int

  def getByAccounts(accountIds: Set[String]): List[RepositoryGrant]

  def getByAccount(accountId: String): List[RepositoryGrant]

  def getGrant(accountId: String, repositoryId: String): Option[RepositoryGrant]
