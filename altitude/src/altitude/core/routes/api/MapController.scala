package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.GeocoderException
import altitude.core.IllegalOperationException
import altitude.core.QueryTimeoutException
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BoundingBox

class MapController extends BaseController:
  private val prefix = "api/map"

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/cells")
  def cells(
      repoId: String,
      // Strings, since cask answers a missing or unreadable typed parameter with an error of its own that is not JSON
      viewport: Option[String] = None,
      zoom: Option[String] = None,
      params: cask.QueryParams): Response[String] =
    val scope = plottedSearchIn(params) match
      case Left(refusal) => return refusal
      case Right(scope) => scope
    val box = viewport match
      case None => return jsonError("viewport is required", 400)
      case Some(value) =>
        try BoundingBox.parse(value)
        catch case ex: IllegalArgumentException => return jsonError(s"Invalid viewport: ${ex.getMessage}", 400)
    val level = zoom.flatMap(_.toIntOption) match
      case None => return jsonError("zoom must be an integer", 400)
      case Some(level) => level
    logger.debug(s"Map cells in $box at zoom $level")
    val result =
      try App.altitude.service.librarySearch.mapCells(scope.query, box, level)
      catch case _: QueryTimeoutException => return jsonError(Const.Msg.Err.SEARCH_TIMED_OUT, 503)
    jsonResponse(
      ujson.Obj(
        "cells" -> ujson.Arr.from(
          result.cells.map(
            cell =>
              ujson.Obj(
                "count" -> cell.count,
                "latitude" -> cell.latitude,
                "longitude" -> cell.longitude,
                "assetId" -> cell.assetId,
                "editRev" -> cell.editRev,
                Api.Field.Asset.CONTENT_KEY -> cell.contentKey.map(ujson.Str(_)).getOrElse(ujson.Null)
              ))),
        "locations" -> ujson.Arr.from(
          result.locations.map(
            location =>
              ujson.Obj(
                "id" -> location.id,
                "name" -> location.name,
                "categoryName" -> location.categoryName.map(ujson.Str(_)).getOrElse(ujson.Null),
                "latitude" -> location.latitude,
                "longitude" -> location.longitude,
                "count" -> location.count
              ))),
        "countsPlottedPoints" -> true
      ))

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/bounds")
  def bounds(repoId: String, params: cask.QueryParams): Response[String] =
    val scope = plottedSearchIn(params) match
      case Left(refusal) => return refusal
      case Right(scope) => scope
    val result =
      try App.altitude.service.librarySearch.mapBounds(scope.query)
      catch case _: QueryTimeoutException => return jsonError(Const.Msg.Err.SEARCH_TIMED_OUT, 503)
    logger.debug(s"Map bounds: $result")
    jsonResponse(
      result.fold(ujson.Obj("count" -> 0))(
        bounds =>
          ujson.Obj(
            "south" -> bounds.south,
            "west" -> bounds.west,
            "north" -> bounds.north,
            "east" -> bounds.east,
            "count" -> bounds.count)))

  private def plottedSearchIn(params: cask.QueryParams): Either[Response[String], SearchRequestParser.Scope] =
    searchNamedIn(params, Some(Const.Search.Layout.MAP), json = true, _.copy(bbox = None))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/geocode")
  def geocode(repoId: String, q: String = "")(using request: Request): Response[String] =
    try
      jsonResponse(
        ujson.Arr.from(
          App.altitude.service.geocoder
            .search(q)
            .map(place => ujson.Obj("label" -> place.label, "latitude" -> place.latitude, "longitude" -> place.longitude))))
    catch
      case _: IllegalOperationException => jsonError("The geocoder is disabled", 404)
      case ex: GeocoderException => jsonError(ex.getMessage, 502)

  initialize()
