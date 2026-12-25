package altitude.core.service

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.FieldConst
import altitude.core.Validators
import altitude.core.dao.AlbumDao
import altitude.core.models.Album
import altitude.core.models.LibraryChange
import altitude.core.util.NumberedNames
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

  override protected def renumbered(album: Album): Iterator[Album] =
    NumberedNames.of(album.name)(validName).map(name => album.copy(name = name))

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

  /** Adds the live assets among the IDs, and those that the Stack of one hides, to the album; the change has those that were new */
  def addAssets(albumId: String, assetIds: Set[String]): LibraryChange.AddToAlbum =
    txManager.withTransaction {
      // Scopes the album to the repository
      val album: Album = getById(albumId)

      // A recycle of one of them meanwhile either waits for this add and then drops the member, or is waited for, and the asset
      // is then left out
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val added = addMembers(album, taken)
      logger.debug(s"Added ${added.size} of ${taken.size} asset(s) to album [$albumId]")
      LibraryChange.AddToAlbum(album, added)
    }

  /** [[addAssets]] of every asset a search matches as the add runs (`LibrarySearchService.onMatching`) */
  def addMatching(albumId: String, query: SearchQuery, description: Option[String]): LibraryChange.AddToAlbum =
    app.service.librarySearch.onMatching("Add to album", query, description)(addAssets(albumId, _))

  /** [[addAssets]] to an album added for them, in one transaction, so a failed add leaves no empty album behind */
  def addAssetsToNewAlbum(name: String, assetIds: Set[String]): LibraryChange.AddToAlbum =
    txManager.withTransaction {
      val change = addAssets(add(name).persistedId, assetIds)
      logger.info(s"Created album [${change.album.name}] with ${change.assetIds.size} asset(s)")
      change.copy(isNew = true)
    }

  /** [[addAssetsToNewAlbum]] of every asset a search matches as the add runs (`LibrarySearchService.onMatching`) */
  def addMatchingToNewAlbum(name: String, query: SearchQuery, description: Option[String]): LibraryChange.AddToAlbum =
    app.service.librarySearch.onMatching("Add to new album", query, description)(addAssetsToNewAlbum(name, _))

  /**
   * Undoes an add: takes the assets that it put into the album, where they are still in it, out again. The album that the add
   * made goes too, unless it was renamed since or an asset is in it, or would come back to it from the Trash. Answers which
   * assets it took out, and whether the album is gone.
   */
  def undoAdd(change: LibraryChange.AddToAlbum): (Set[String], Boolean) =
    txManager.withTransaction {
      val albumId = change.album.persistedId
      app.service.asset.shareLockLive(change.assetIds)
      // Before its memberships, as a delete of the album takes them
      val isAsAdded = change.isNew && dao.lockById(albumId).exists(_.name == change.album.name)
      val removed = dao.removeAssets(albumId, change.assetIds)

      val isGone = isAsAdded && dao.isEmpty(albumId)
      if isGone then
        dao.deleteById(albumId): Unit
        logger.info(s"Album [$albumId] is deleted: the add that made it was undone")
      (removed, isGone)
    }

  /** Takes the assets among the IDs, and those that the Stack of one hides, out of the album; the change has those that were in it */
  def removeAssets(albumId: String, assetIds: Set[String]): LibraryChange.RemoveFromAlbum =
    txManager.withTransaction {
      // Scopes the album to the repository
      val album: Album = getById(albumId)

      // A recycle of one of them deletes the same memberships, which it may reach in another order than this: it waits for this
      // removal at the assets, or is waited for there, so neither holds a membership the other wants
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val removed = dao.removeAssets(albumId, taken)
      logger.debug(s"Removed ${removed.size} asset(s) from album [$albumId]")
      LibraryChange.RemoveFromAlbum(album, removed)
    }

  /** [[removeAssets]] of every asset a search matches as the removal runs (`LibrarySearchService.onMatching`) */
  def removeMatching(albumId: String, query: SearchQuery, description: Option[String]): LibraryChange.RemoveFromAlbum =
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
