package altitude.core.routes.web.partial

import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.ValidationException
import altitude.core.models.LocationKind
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.CountedSearch
import altitude.core.routes.BatchOpForm.WholeSearch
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
   * The search an add's submit carries, once its form is told to name no picked assets (`BatchOpForm.namesPickedAssets`). A
   * malformed one, a body with neither among them, and one with no target are a `ValidationException` with no field to show it
   * at: no form sends either, so there is no form to answer again. A description is refused too, since a form answered again
   * states a count.
   */
  def searchToAdd(form: ujson.Obj, op: BatchOp): WholeSearch =
    val search = BatchOpForm.wholeSearch(form, op)
    // The form's select always sends one, empty for a new album
    if targetIn(form).isEmpty then throw ValidationException(s"${Api.Field.TARGET_ID} must be text")

    search.refuseDescription()
    search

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
