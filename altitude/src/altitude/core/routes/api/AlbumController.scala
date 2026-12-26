package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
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
      val (albumId, assetIds) = membershipRequest(unscrubbedJson.get)
      logger.trace(s"Adding assets ${assetIds.mkString(", ")} to album $albumId")
      val change = App.altitude.service.album.addAssets(albumId, assetIds)
      jsonResponse(withUndo(ujson.Obj("added" -> change.assetIds.size), change))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(f"/$prefix/r/:repoId/assets")
  def removeAssetsFromAlbum(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val (albumId, assetIds) = membershipRequest(unscrubbedJson.get)
      logger.trace(s"Removing assets ${assetIds.mkString(", ")} from album $albumId")
      val change = App.altitude.service.album.removeAssets(albumId, assetIds)
      jsonResponse(withUndo(ujson.Obj("removed" -> change.assetIds.size), change))
    }

  private def membershipRequest(jsonIn: ujson.Obj): (String, Set[String]) =
    (uuidOf(jsonIn, Api.Field.Album.ALBUM_ID), uuidsOf(jsonIn, Api.Field.ASSET_IDS))

  // Hand-built rather than the model codec: the API is camelCase
  private def toJson(album: Album): ujson.Obj =
    ujson.Obj(
      "id" -> album.persistedId,
      "name" -> album.name,
      "numOfAssets" -> album.numOfAssets
    )

  initialize()
