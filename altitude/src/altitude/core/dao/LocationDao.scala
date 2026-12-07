package altitude.core.dao

import altitude.core.models.Location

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

  /** Returns how many moved */
  def moveChildrenToRoot(categoryId: String): Int

  /**
   * Clears the triaged flag of the Locations and of their Categories, writing only those that still carry it, locked in ID order;
   * how many it wrote. A Category named by its own ID is written alone, not its Locations.
   */
  def clearTriaged(locationIds: Set[String]): Int
