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
  def setAssetsLocation(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val json = unscrubbedJson.get
      val (locationId, assetIds) = membershipRequest(json)
      val locations = App.altitude.service.location
      val change =
        if booleanOf(json, Api.Field.Location.ALONE) then locations.setLocationAlone(locationId, assetIds)
        else locations.setLocation(locationId, assetIds)
      jsonResponse(setLocationAnswer(change))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(f"/$prefix/r/:repoId/assets")
  def removeAssetsFromLocation(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val json = unscrubbedJson.get
      val (locationId, assetIds) = membershipRequest(json)
      val locations = App.altitude.service.location
      val change =
        if booleanOf(json, Api.Field.Location.ALONE) then locations.removeAssetsAlone(locationId, assetIds)
        else locations.removeAssets(locationId, assetIds)
      jsonResponse(withUndo(ujson.Obj("removed" -> change.assetIds.size), change))
    }

  private def membershipRequest(jsonIn: ujson.Obj): (String, Set[String]) =
    (uuidOf(jsonIn, Api.Field.Location.LOCATION_ID), uuidsOf(jsonIn, Api.Field.ASSET_IDS))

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
