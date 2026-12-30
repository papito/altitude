package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.models.Album
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class AlbumController extends BaseController:
  private val prefix = "api/album"

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/list")
  def getAlbumList(repoId: String)(using request: Request): Response[String] =
    val json = ujson.Arr.from(App.altitude.service.album.getAll.map(toJson))
    cask.Response(json.toString, 200, Seq(("Content-Type", "application/json")))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/assets")
  def addAssetsToAlbum(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val json = unscrubbedJson.get
      val assetIds = uuidsOf(json, Api.Field.ASSET_IDS)
      val albums = App.altitude.service.album
      try
        val change = newAlbumName(json) match
          case Some(name) => albums.addAssetsToNewAlbum(name, assetIds)
          case None => albums.addAssets(uuidOf(json, Api.Field.Album.ALBUM_ID), assetIds)
        jsonResponse(addToAlbumAnswer(change))
      catch case _: DuplicateException => jsonError(Const.Msg.Err.ALBUM_NAME_EXISTS, 409)
    }

  private def newAlbumName(json: ujson.Obj): Option[String] =
    val field = Api.Field.Album.NAME
    json.value.get(field).map {
      name =>
        if json.value.contains(Api.Field.Album.ALBUM_ID) then
          throw invalid(field, s"Expected either ${Api.Field.Album.ALBUM_ID} or $field, not both")
        name.strOpt.getOrElse(throw invalid(field, s"Expected $field, a string"))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(f"/$prefix/r/:repoId/assets")
  def removeAssetsFromAlbum(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val json = unscrubbedJson.get
      val albumId = uuidOf(json, Api.Field.Album.ALBUM_ID)
      val assetIds = uuidsOf(json, Api.Field.ASSET_IDS)
      logger.trace(s"Removing assets ${assetIds.mkString(", ")} from album $albumId")
      val change = App.altitude.service.album.removeAssets(albumId, assetIds)
      jsonResponse(withUndo(ujson.Obj("removed" -> change.assetIds.size), change))
    }

  private def toJson(album: Album): ujson.Obj =
    ujson.Obj(
      "id" -> album.persistedId,
      "name" -> album.name,
      "numOfAssets" -> album.numOfAssets
    )

  initialize()
