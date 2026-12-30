package altitude.core.service

import scala.util.Try

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.Validators
import altitude.core.dao.AlbumDao
import altitude.core.models.Album
import altitude.core.models.HistoryAction
import altitude.core.models.LibraryChange
import altitude.core.util.NameKey
import altitude.core.util.NumberedNames
import altitude.core.util.SearchQuery
import altitude.core.util.SearchText
import altitude.core.util.Util

class AlbumService(val app: Altitude) extends MembershipService[Album]:
  override protected val dao: AlbumDao = app.DAO.album

  private def validName(name: String): String =
    Validators.validName(name, Api.Field.Album.NAME, Api.Constraints.MAX_ALBUM_NAME_LENGTH)

  override protected def renumbered(album: Album): Iterator[Album] =
    NumberedNames.of(album.name)(validName).map(name => album.copy(name = name))

  def add(name: String): Album =
    history.recording[Album](album => Some(history.entryNaming(HistoryAction.AlbumAdded, album.name))) {
      logger.debug(s"Adding album [$name]")
      add(Album(name = validName(name.trim)))
    }

  def getAll: List[Album] =
    txManager.asReadOnly {
      dao.getAll
    }

  def getOptions(typed: String): (List[Album], Option[String]) =
    val albums = getAll
    val expression = SearchText.parse(typed)
    val name = typed.trim
    val key = NameKey.of(name)

    val options = albums.filter(album => album.nameKey == key || expression.forall(_.isIn(album.name)))
    val isFree = name.nonEmpty && !albums.exists(_.nameKey == key)
    val newName = if isFree then Try(validName(name)).toOption else None
    (options.take(Const.Search.MAX_FILTER_OPTIONS), newName)

  def getAlbumsByIds(ids: Set[String]): List[Album] =
    txManager.asReadOnly {
      dao.getByIds(ids)
    }

  def rename(albumId: String, newName: String): Album =
    history.recordingWith[Album, Album](
      (renamed, former) => history.entryOfRename(HistoryAction.AlbumRenamed, former.name, renamed.name)) {
      val album: Album = getById(albumId)
      val renamed = album.copy(name = validName(newName.trim))

      logger.debug(s"Renaming album [${album.name}] to [${renamed.name}]")
      updateById(albumId, Map(FieldConst.Album.NAME -> renamed.name, FieldConst.Album.NAME_KEY -> renamed.nameKey))
      (renamed, album)
    }

  def delete(albumId: String): LibraryChange.DeleteAlbum =
    history.recordingChange {
      val (album, assetIds) = deleted(albumId)
      LibraryChange.DeleteAlbum(album, assetIds)
    }

  def addAssets(albumId: String, assetIds: Set[String]): LibraryChange.AddToAlbum =
    history.recordingChange {
      val album: Album = getById(albumId)
      LibraryChange.AddToAlbum(album, added(album, assetIds).assetIds)
    }

  def addMatching(albumId: String, query: SearchQuery, description: Option[String]): LibraryChange.AddToAlbum =
    app.service.librarySearch.onMatching("Add to album", query, description)(addAssets(albumId, _))

  def addAssetsToNewAlbum(name: String, assetIds: Set[String]): LibraryChange.AddToAlbum =
    history.recordingChange {
      val change = addAssets(add(name).persistedId, assetIds)
      logger.info(s"Created album [${change.album.name}] with ${change.assetIds.size} asset(s)")
      change.copy(isNew = true)
    }

  def addMatchingToNewAlbum(name: String, query: SearchQuery, description: Option[String]): LibraryChange.AddToAlbum =
    app.service.librarySearch.onMatching("Add to new album", query, description)(addAssetsToNewAlbum(name, _))

  def undoAdd(add: LibraryChange.AddToAlbum): (Set[String], Boolean) =
    txManager.withTransaction {
      val id = add.album.persistedId
      app.service.asset.shareLockLive(add.assetIds)
      val isAsAdded = add.isNew && dao.lockById(id).contains(add.album)
      val removed = dao.removeAssets(id, add.assetIds)

      val isDeleted = isAsAdded && dao.isEmpty(id)
      if isDeleted then
        dao.deleteById(id): Unit
        logger.info(s"Deleted album [$id]: the add that made it was undone")
      (removed, isDeleted)
    }

  def removeAssets(albumId: String, assetIds: Set[String]): LibraryChange.RemoveFromAlbum =
    history.recordingChange {
      val album: Album = getById(albumId)
      LibraryChange.RemoveFromAlbum(album, removed(album, app.service.asset.withStacks(assetIds)))
    }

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
