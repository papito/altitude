package altitude.core.dao

import altitude.core.models.Album

/** Albums and their memberships. `album_asset` has no model; only this DAO and `AssetDao.returnMemberships` write it. */
trait AlbumDao extends MembershipDao[Album]:
  /** By name, with asset counts */
  def getAll: List[Album]

  def removeAssets(albumId: String, assetIds: Set[String]): Int

  def removeAssetsFromAllAlbums(assetIds: Set[String]): Int

  def getAssetIds(albumId: String): Set[String]

  def getAssetsInAnyAlbum(assetIds: Set[String]): Set[String]

  /** By name in natural order (`SortKey`), without asset counts */
  def getAlbumsOfAsset(assetId: String): List[Album]
