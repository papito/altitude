package altitude.core.routes.web.partial

import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.ValidationException
import altitude.core.models.LocationKind
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.SearchRequestParser.CountedSearch
import altitude.core.routes.SearchRequestParser.WholeSearch
import altitude.core.util.BatchOp

/**
 * Add to album and Add to location over everything a search matches but its Exclusions, in the dialogs that add picked assets: a
 * form of them that states how many assets it adds and sends the search in place of their IDs. `BatchController` serves that
 * form, and the submit the two forms share (`AlbumActionController.htmxAddAssets`, `LocationActionController.addAssets`) reads it
 * back and answers it again with a field error.
 *
 * The form names its album or Location `Api.Field.TARGET_ID`, since `albumId` and `locationId` are filters of the search.
 */
object WholeSearchAdds:

  /**
   * The search an add's submit carries in place of picked assets; none for a body that names those (`Api.Field.ASSET_IDS`), or
   * neither, which is then refused as an empty selection is (`BaseController.selectionIds`).
   *
   * A body carries a search when it has any field that only the form of one sends, whatever that field holds: the view, the
   * target or the Exclusions. The filters tell nothing, as the forms of picked assets send `albumId`, `locationId` and `triaged`
   * too. So a malformed search is refused as one and never taken for picked assets, and a body with both is refused
   * (`SearchRequestParser.wholeSearch`). Each is a `ValidationException` with no field to show it at: no form sends either, so
   * there is no form to answer again. A description is refused too, since a form answered again states a count.
   */
  def searchToAdd(form: ujson.Obj, op: BatchOp): Option[WholeSearch] =
    val ofSearch = List(Api.Field.Search.VIEW, Api.Field.TARGET_ID, Api.Field.EXCEPT_IDS)
    Option.when(ofSearch.exists(form.value.contains)) {
      val search = SearchRequestParser.wholeSearch(form, op)
      // The form's select always sends one, empty for a new album
      if targetIn(form).isEmpty then throw ValidationException(s"${Api.Field.TARGET_ID} must be text")

      search.refuseDescription()
      search
    }

  /** The search with its count as it is now, for a form answered again: what the first one stated may be out of date */
  def countedSearch(search: WholeSearch): CountedSearch =
    CountedSearch(search, App.altitude.service.library.count(search.query))

  /** The Add to album form over a search; `form` holds the album chosen and a new one's name, as a request sends them */
  def addToAlbumForm(over: CountedSearch, form: ujson.Obj, errors: Map[String, String] = Map.empty): Html =
    htmx.html.add_to_album_dialog(
      Const.UI.ADD_TO_ALBUM_DIALOG_TITLE,
      App.altitude.service.album.getAll,
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  /**
   * The Add to location form over a search; `form` holds the Location chosen. It offers the Triaged Locations where the search
   * reaches triaged assets, the rule of the dialog for picked assets (`LocationActionController.offersTriaged`). The one chosen
   * is offered whatever its flag: left out, the select would show another Location in its place, and add to that one.
   */
  def addToLocationForm(over: CountedSearch, form: ujson.Obj, errors: Map[String, String] = Map.empty): Html =
    val chosen = targetIn(form)
    val offered = App.altitude.service.location.getListed(showTriaged = true).filter {
      location =>
        location.kind == LocationKind.Location &&
        (over.search.reachesTriaged || !location.isTriaged || chosen.contains(location.persistedId))
    }
    htmx.html.add_to_location_dialog(
      Const.UI.ADD_TO_LOCATION_DIALOG_TITLE,
      offered,
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  private def targetIn(form: ujson.Obj): Option[String] = form.value.get(Api.Field.TARGET_ID).flatMap(_.strOpt)
