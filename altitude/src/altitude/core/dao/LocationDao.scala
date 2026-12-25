package altitude.core.dao

import altitude.core.models.Location
import altitude.core.models.LocationKind

/**
 * Categories, Locations and memberships. `location_asset` has no model; only this DAO and `AssetDao.returnMemberships` write it.
 * Rename and move go through `updateById`.
 */
trait LocationDao extends MembershipDao[Location]:
  /**
   * With category names and asset counts, in path order: categories and top-level Locations by name, each category followed by
   * its Locations
   */
  def getAll: List[Location]

  def removeAssetsFromAllLocations(assetIds: Set[String]): Int

  def getAssetIds(locationId: String): Set[String]

  def getAssetsInAnyLocation(assetIds: Set[String]): Set[String]

  /** Each asset's Locations in path order, with category names and without asset counts; an asset in none has no entry */
  def getLocationsOfAssets(assetIds: Set[String]): Map[String, List[Location]]

  /** Moves the Category's Locations to the top level, locked in ID order before they are written, and returns their IDs */
  def moveChildrenToRoot(categoryId: String): Set[String]

  /** The Locations among the IDs that are at the top level, locked in ID order as in [[moveChildrenToRoot]] */
  def lockAtTopLevel(locationIds: Set[String]): List[Location]

  /** Whether any of the rows of the IDs, or the Category of any, still carries the triaged flag; read with no lock */
  def anyTriaged(locationIds: Set[String]): Boolean

  /**
   * Clears the triaged flag of the rows of `kind` among the rows of the IDs and their Categories, writing only those that still
   * carry it, locked in ID order, and returns the IDs of those. A Category named by its own ID is written alone, not its
   * Locations. The Locations are cleared before the Categories (`LocationService.enterBrowse` says why).
   */
  def clearTriaged(locationIds: Set[String], kind: LocationKind): Set[String]

  /**
   * Locks the rows of the IDs and the Locations of the Categories among them: the Locations first, then the Categories, each kind
   * in ID order. Until the transaction ends, no asset joins one of the Locations, and no Location one of the Categories. Returns
   * the IDs of all that it locked. Call it only once in a transaction: while the first call waits for a Category, a Location can
   * join it, and a second call would lock that Location after its Category.
   */
  def lockWithLocations(ids: Set[String]): Set[String]

  /**
   * Sets the triaged flag of those of the IDs that may carry it again, the Locations before the Categories, and returns their
   * IDs. `lockedIds` is what [[lockWithLocations]] of the IDs answered, and no other row is written. A Location may not if it
   * holds a sorted asset or one could come back to it, and a Category may not if one of its Locations is not triaged. Nor may a
   * Category that has a Location which is not locked: that one joined after the Locations were locked, and another transaction
   * may be clearing its flag.
   */
  def setTriaged(ids: Set[String], lockedIds: Set[String]): Set[String]
