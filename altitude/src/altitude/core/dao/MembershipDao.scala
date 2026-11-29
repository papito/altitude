package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BaseModel

/** A DAO whose rows hold assets as members, through a membership table of its own: albums and Locations */
trait MembershipDao[Model <: BaseModel] extends BaseDao[Model]:
  /**
   * Returns how many were new. Only existing, non-recycled assets are added, and a member already there is skipped. The caller
   * share-locks the assets first (`AssetDao.shareLockLive`), so none recycled meanwhile is added.
   */
  def addAssets(groupId: String, assetIds: Set[String]): Int

  /** The rows holding any of the assets, each with those of them it holds */
  def getMemberships(assetIds: Set[String]): Map[String, Set[String]]
