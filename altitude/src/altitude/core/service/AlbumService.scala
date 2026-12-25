package altitude.core.service

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.FieldConst
import altitude.core.Validators
import altitude.core.dao.AlbumDao
import altitude.core.models.Album
import altitude.core.util.SearchQuery
import altitude.core.util.Util

/**
 * Nothing here writes an asset: album writes change membership rows only, an add and a removal share-locking the assets they
 * name. A recycle (`LibraryService.recycleAssets`) drops a recycled asset from every album, and purging cascades the memberships.
 */
class AlbumService(val app: Altitude) extends MembershipService[Album]:
  override protected val dao: AlbumDao = app.DAO.album

  private def validName(name: String): String =
    Validators.validName(name, Api.Field.Album.NAME, Api.Constraints.MAX_ALBUM_NAME_LENGTH)

  def add(name: String): Album =
    txManager.withTransaction {
      logger.debug(s"Adding album [$name]")
      add(Album(name = validName(name.trim)))
    }

  def getAll: List[Album] =
    txManager.asReadOnly {
      dao.getAll
    }

  def rename(albumId: String, newName: String): Album =
    txManager.withTransaction {
      val album: Album = getById(albumId)
      // The new name passes the same rule as a new album's, and the copy derives its name key
      val renamed = album.copy(name = validName(newName.trim))

      logger.debug(s"Renaming album [${album.name}] to [${renamed.name}]")
      updateById(albumId, Map(FieldConst.Album.NAME -> renamed.name, FieldConst.Album.NAME_KEY -> renamed.nameKey))
      renamed
    }

  /** Adds the live assets among the IDs, and those that the Stack of one hides, to the album; how many were new */
  def addAssets(albumId: String, assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    txManager.withTransaction {
      // Scopes the album to the repository
      getById(albumId)

      // A recycle of one of them meanwhile either waits for this add and then drops the member, or is waited for, and the asset
      // is then left out
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val added = dao.addAssets(albumId, taken)
      logger.debug(s"Added $added of ${taken.size} asset(s) to album [$albumId]")
      added
    }

  /** [[addAssets]] of every asset a search matches as the add runs (`LibrarySearchService.onMatching`) */
  def addMatching(albumId: String, query: SearchQuery, description: Option[String]): Int =
    app.service.librarySearch.onMatching("Add to album", query, description)(addAssets(albumId, _))

  /** In one transaction, so a failed add leaves no empty album behind; returns the album and how many assets it added */
  def addAssetsToNewAlbum(name: String, assetIds: Set[String]): (Album, Int) =
    txManager.withTransaction {
      val album: Album = add(name)
      val added = addAssets(album.persistedId, assetIds)
      logger.info(s"Created album [${album.name}] with $added asset(s)")
      (album, added)
    }

  /** [[addAssetsToNewAlbum]] of every asset a search matches as the add runs (`LibrarySearchService.onMatching`) */
  def addMatchingToNewAlbum(name: String, query: SearchQuery, description: Option[String]): (Album, Int) =
    app.service.librarySearch.onMatching("Add to new album", query, description)(addAssetsToNewAlbum(name, _))

  /** Takes the assets among the IDs, and those that the Stack of one hides, out of the album; how many were in it */
  def removeAssets(albumId: String, assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    txManager.withTransaction {
      // Scopes the album to the repository
      getById(albumId)

      // A recycle of one of them deletes the same memberships, which it may reach in another order than this: it waits for this
      // removal at the assets, or is waited for there, so neither holds a membership the other wants
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val removed = dao.removeAssets(albumId, taken)
      logger.debug(s"Removed $removed asset(s) from album [$albumId]")
      removed
    }

  /** [[removeAssets]] of every asset a search matches as the removal runs (`LibrarySearchService.onMatching`) */
  def removeMatching(albumId: String, query: SearchQuery, description: Option[String]): Int =
    app.service.librarySearch.onMatching("Remove from album", query, description)(removeAssets(albumId, _))

  def removeAssetsFromAllAlbums(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    txManager.withTransaction {
      val removed = dao.removeAssetsFromAllAlbums(assetIds)
      logger.trace(s"Removed $removed album membership(s) for assets: ${Util.inBrief(assetIds)}")
      removed
    }

  def getAssetIds(albumId: String): Set[String] =
    txManager.asReadOnly {
      dao.getAssetIds(albumId)
    }

  def getAssetsInAnyAlbum(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getAssetsInAnyAlbum(assetIds)
    }

  def getAlbumsOfAsset(assetId: String): List[Album] =
    txManager.asReadOnly {
      dao.getAlbumsOfAsset(assetId)
    }
