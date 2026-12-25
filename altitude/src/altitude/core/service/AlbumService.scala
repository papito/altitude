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

  /** Deletes the album, and leaves its assets as they are */
  def delete(albumId: String): LibraryChange.DeleteAlbum =
    txManager.withTransaction {
      val (album, assetIds) = deleted(albumId)
      LibraryChange.DeleteAlbum(album, assetIds)
    }

  /** Adds the live assets among the IDs, with those that their Stacks hide, to the album. The change holds only the new ones. */
  def addAssets(albumId: String, assetIds: Set[String]): LibraryChange.AddToAlbum =
    txManager.withTransaction {
      // Scopes the album to the repository
      val album: Album = getById(albumId)
      LibraryChange.AddToAlbum(album, added(album, assetIds).assetIds)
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
   * Undoes an add: takes out the assets that it put into the album and that are still there. An album that the add made is
   * deleted too, unless it was renamed since, holds an asset, or would get one back from the Trash. Answers which assets it took
   * out, and whether it deleted the album.
   */
  def undoAdd(add: LibraryChange.AddToAlbum): (Set[String], Boolean) =
    txManager.withTransaction {
      val id = add.album.persistedId
      app.service.asset.shareLockLive(add.assetIds)
      // The album before its memberships, the order that a delete of it locks them in
      val isAsAdded = add.isNew && dao.lockById(id).contains(add.album)
      val removed = dao.removeAssets(id, add.assetIds)

      val isDeleted = isAsAdded && dao.isEmpty(id)
      if isDeleted then
        dao.deleteById(id): Unit
        logger.info(s"Deleted album [$id]: the add that made it was undone")
      (removed, isDeleted)
    }

  /**
   * Takes the assets of the IDs, with those that their Stacks hide, out of the album. The change holds only those that were in
   * it.
   */
  def removeAssets(albumId: String, assetIds: Set[String]): LibraryChange.RemoveFromAlbum =
    txManager.withTransaction {
      // Scopes the album to the repository
      val album: Album = getById(albumId)
      LibraryChange.RemoveFromAlbum(album, removed(album, assetIds))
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
