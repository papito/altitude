package altitude.core.routes.web.partial

import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.ValidationException
import altitude.core.models.LocationKind
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.CountedSubject
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.util.BatchOp

object WholeSearchAdds:

  def searchToAdd(form: ujson.Obj, op: BatchOp): WholeSearch =
    val search = BatchOpForm.wholeSearch(form, op)
    if targetIn(form).isEmpty then throw ValidationException(s"${Api.Field.TARGET_ID} must be text")

    search.refuseDescription()
    search

  def addToAlbumForm(over: CountedSubject, form: ujson.Obj, errors: Map[String, String] = Map.empty): Html =
    htmx.html.add_to_album_dialog(
      Const.UI.ADD_TO_ALBUM_DIALOG_TITLE,
      App.altitude.service.album.getAll,
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  def addToLocationForm(over: CountedSubject, form: ujson.Obj, errors: Map[String, String] = Map.empty): Html =
    val chosen = targetIn(form)
    val offered = App.altitude.service.location.getListed(showTriaged = true).filter {
      location =>
        location.kind == LocationKind.Location &&
        (over.subject.reachesTriaged || !location.isTriaged || chosen.contains(location.persistedId))
    }
    htmx.html.add_to_location_dialog(
      Const.UI.ADD_TO_LOCATION_DIALOG_TITLE,
      offered,
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  private def targetIn(form: ujson.Obj): Option[String] = form.value.get(Api.Field.TARGET_ID).flatMap(_.strOpt)
