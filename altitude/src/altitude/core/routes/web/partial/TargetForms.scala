package altitude.core.routes.web.partial

import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.ValidationException
import altitude.core.models.LocationKind
import altitude.core.routes.BaseController
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.CountedSubject
import altitude.core.routes.BatchOpForm.PickedAssets
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.util.BatchOp

trait TargetForms extends BaseController:

  def searchToAdd(form: ujson.Obj, op: BatchOp): WholeSearch =
    val search = BatchOpForm.wholeSearch(form, op)
    requiredTarget(form): Unit
    search.refuseDescription()
    search

  def addToAlbumForm(over: CountedSubject, form: ujson.Obj, errors: Map[String, String] = Map.empty): Html =
    htmx.html.add_to_album_dialog(
      Const.UI.ADD_TO_ALBUM_DIALOG_TITLE,
      App.altitude.service.album.getAll,
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  def setLocationForm(over: CountedSubject, form: ujson.Obj, errors: Map[String, String] = Map.empty): Html =
    val chosen = targetIn(form)
    val offered = App.altitude.service.location.getListed(showTriaged = true).filter {
      location =>
        location.kind == LocationKind.Location &&
        (over.subject.reachesTriaged || !location.isTriaged || chosen.contains(location.persistedId))
    }
    htmx.html.set_location_dialog(
      Const.UI.SET_LOCATION_DIALOG_TITLE,
      offered,
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  def pickedForTargetForm(op: BatchOp.CountedPicked, assetIds: Set[String], form: ujson.Obj): PickedAssets =
    val offersTriaged = submittedOfferingTriaged(form)
    val view = Option.when(op == BatchOp.Move)(
      Api.Field.Search.VIEW -> (if submittedInTriage(form) then Const.Search.View.TRIAGE else Const.Search.View.DEFAULT))
    val triaged = Option.when(offersTriaged)(Api.Field.Search.TRIAGED -> true.toString)
    PickedAssets(assetIds, Seq(Api.Field.IS_COUNTED -> true.toString) ++ view ++ triaged, offersTriaged)

  def formOverPicked(op: BatchOp.CountedPicked, form: ujson.Obj)(counted: CountedSubject => Html)(plain: => Html): Html =
    if form.value.contains(Api.Field.IS_COUNTED) then counted(pickedForTargetForm(op, selectionIds(form), form).counted(op))
    else plain

  def requiredTarget(form: ujson.Obj): String =
    targetIn(form).getOrElse(throw ValidationException(s"${Api.Field.TARGET_ID} must be text"))

  private def targetIn(form: ujson.Obj): Option[String] = form.value.get(Api.Field.TARGET_ID).flatMap(_.strOpt)
