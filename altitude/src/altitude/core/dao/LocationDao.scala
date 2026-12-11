package altitude.core.dao

import altitude.core.models.Location
import altitude.core.models.LocationKind

/**
 * Categories, Locations and memberships. `location_asset` has no model and is written only here. Rename and move go through
 * `updateById`.
 */
trait LocationDao extends MembershipDao[Location]:
  /**
   * With category names and asset counts, in path order: categories and top-level Locations by name, each category followed by
   * its Locations
   */
  def getAll: List[Location]

  def removeAssets(locationId: String, assetIds: Set[String]): Int

  def removeAssetsFromAllLocations(assetIds: Set[String]): Int

  def getAssetIds(locationId: String): Set[String]

  /** Those of the assets that some Location holds */
  def getAssetsInAnyLocation(assetIds: Set[String]): Set[String]

  /** In path order, with category names and without asset counts */
  def getLocationsOfAsset(assetId: String): List[Location]

  /** Moves the Category's Locations to the top level, locked in ID order before they are written; how many moved */
  def moveChildrenToRoot(categoryId: String): Int

  /** Whether any of the rows of the IDs, or the Category of any, still carries the triaged flag; read with no lock */
  def anyTriaged(locationIds: Set[String]): Boolean

  /**
   * Clears the triaged flag of the rows of `kind` among the rows of the IDs and their Categories, writing only those that still
   * carry it, locked in ID order; how many it wrote. A Category named by its own ID is written alone, not its Locations. The
   * Locations are cleared before the Categories (`LocationService.enterBrowse` says why).
   */
  def clearTriaged(locationIds: Set[String], kind: LocationKind): Int
