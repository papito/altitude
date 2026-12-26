package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.Location
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class LocationController extends BaseController:
  private val prefix = "api/location"

  /**
   * Categories and Locations in path order. Only `triaged=true` lists the Triaged Locations and the triaged Categories, as the
   * People list takes it: a client sends it only where triaged assets are in scope, in Triage and with the triaged items shown. A
   * Guest sees none of those, so its `triaged=true` is a 403.
   */
  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/list")
  def getLocationList(repoId: String, triaged: Option[Boolean] = None)(using request: Request): Response[String] =
    refusedView(Const.Search.View.DEFAULT, triaged, json = true) match
      case Some(refusal) => return refusal
      case None =>
    val listed = App.altitude.service.location.getListed(showTriaged = triaged.contains(true))
    jsonResponse(ujson.Arr.from(listed.map(toJson)))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/assets")
  def addAssetsToLocation(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val (locationId, assetIds) = membershipRequest(unscrubbedJson.get)
      val change = App.altitude.service.location.addAssets(locationId, assetIds)
      jsonResponse(withUndo(ujson.Obj("added" -> change.assetIds.size), change))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(f"/$prefix/r/:repoId/assets")
  def removeAssetsFromLocation(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val (locationId, assetIds) = membershipRequest(unscrubbedJson.get)
      val change = App.altitude.service.location.removeAssets(locationId, assetIds)
      jsonResponse(withUndo(ujson.Obj("removed" -> change.assetIds.size), change))
    }

  private def membershipRequest(jsonIn: ujson.Obj): (String, Set[String]) =
    (uuidOf(jsonIn, Api.Field.Location.LOCATION_ID), uuidsOf(jsonIn, Api.Field.ASSET_IDS))

  // Hand-built rather than the model codec: the API is camelCase
  private def toJson(location: Location): ujson.Obj =
    ujson.Obj(
      "id" -> location.persistedId,
      "name" -> location.name,
      "kind" -> location.kind.dbValue,
      "categoryId" -> location.categoryId.map(ujson.Str(_)).getOrElse(ujson.Null),
      "categoryName" -> location.categoryName.map(ujson.Str(_)).getOrElse(ujson.Null),
      "latitude" -> location.latitude.map(ujson.Num(_)).getOrElse(ujson.Null),
      "longitude" -> location.longitude.map(ujson.Num(_)).getOrElse(ujson.Null),
      "numOfAssets" -> location.numOfAssets,
      "isTriaged" -> location.isTriaged
    )

  initialize()
