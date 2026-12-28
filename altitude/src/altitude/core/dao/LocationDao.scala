package altitude.core.dao

import altitude.core.models.Location
import altitude.core.models.LocationKind

trait LocationDao extends MembershipDao[Location]:
  def getAll: List[Location]

  def removeAssetsFromAllLocations(assetIds: Set[String]): Int

  def getAssetIds(locationId: String): Set[String]

  def getAssetsInAnyLocation(assetIds: Set[String]): Set[String]

  def getLocationsOfAssets(assetIds: Set[String]): Map[String, Location]

  def moveChildrenToRoot(categoryId: String): Set[String]

  def shareLockAll(ids: Set[String]): List[Location]

  def removeFromOthers(locationId: String, assetIds: Set[String]): Map[String, Set[String]]

  def lockAtTopLevel(locationIds: Set[String]): List[Location]

  def anyTriaged(locationIds: Set[String]): Boolean

  def clearTriaged(locationIds: Set[String], kind: LocationKind): Set[String]

  /** Call it once in a transaction: a second call could lock a new Location after its Category and deadlock */
  def lockWithLocations(ids: Set[String]): Set[String]

  def setTriaged(ids: Set[String], lockedIds: Set[String]): Set[String]
