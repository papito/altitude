package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BaseModel

trait MembershipDao[Model <: BaseModel] extends BaseDao[Model]:
  def addAssets(groupId: String, assetIds: Set[String]): Set[String]

  def removeAssets(groupId: String, assetIds: Set[String]): Set[String]

  def keepAssets(groupId: String, assetIds: Set[String]): Set[String]

  def removeAllAssets(groupId: String): Set[String]

  def shareLock(id: String): Option[Model]

  def shareLockAll(ids: Set[String]): List[Model]

  def lockById(id: String): Option[Model]

  def isEmpty(id: String): Boolean

  def getMemberships(assetIds: Set[String]): Map[String, Set[String]]
