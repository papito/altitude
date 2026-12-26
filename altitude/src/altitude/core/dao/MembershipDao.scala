package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BaseModel

/** A DAO whose rows hold assets as members, through a membership table of its own: albums and Locations */
trait MembershipDao[Model <: BaseModel] extends BaseDao[Model]:
  /**
   * Returns the assets that are new members. Only existing, non-recycled assets are added, and a member already there is skipped.
   * The caller share-locks the assets first (`AssetDao.shareLockLive`), so none recycled meanwhile is added.
   */
  def addAssets(groupId: String, assetIds: Set[String]): Set[String]

  /** Returns the assets that were members. The caller share-locks them first, as for an add. */
  def removeAssets(groupId: String, assetIds: Set[String]): Set[String]

  /**
   * Keeps a membership aside for each asset that is in the Trash or Recoverable, as if it had been a member when it left
   * (`AssetDao.keepMemberships`), so that it joins the row when it comes back. Returns the assets that had none. The caller
   * share-locks the assets first (`AssetDao.shareLockRemaining`), so none has come back meanwhile.
   */
  def keepAssets(groupId: String, assetIds: Set[String]): Set[String]

  /**
   * Takes every asset out of the row, those kept aside for it too, and returns them. The caller locks the row first
   * ([[lockById]]).
   */
  def removeAllAssets(groupId: String): Set[String]

  /** The row, held so that no delete takes it before the transaction ends; none where it is gone */
  def shareLock(id: String): Option[Model]

  /** The row, held for its delete; none where it is gone */
  def lockById(id: String): Option[Model]

  /** Whether the row holds no asset, and none that is in the Trash or Recoverable would come back to it */
  def isEmpty(id: String): Boolean

  /** The rows holding any of the assets, each with those of them it holds */
  def getMemberships(assetIds: Set[String]): Map[String, Set[String]]
