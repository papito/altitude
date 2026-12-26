package altitude.core.dao

import altitude.core.models.Album

trait AlbumDao extends MembershipDao[Album]:
  def getAll: List[Album]

  def removeAssetsFromAllAlbums(assetIds: Set[String]): Int

  def getAssetIds(albumId: String): Set[String]

  def getAssetsInAnyAlbum(assetIds: Set[String]): Set[String]

  def getAlbumsOfAsset(assetId: String): List[Album]
