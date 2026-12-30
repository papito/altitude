package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.DataScrubber
import altitude.core.QueryTimeoutException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.LibraryChange
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.models.Permission
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

class LocationActionController extends TargetForms:
  private val prefix = "htmx/location"
  private val fields = Api.Field.Location
  private val scrubber =
    DataScrubber(trim = List(fields.NAME, fields.CATEGORY_ID, fields.LATITUDE, fields.LONGITUDE))

  private val numeric = List(fields.LATITUDE, fields.LONGITUDE)
  private val optionalFields = List(fields.CATEGORY_ID)

  private def categories(showTriaged: Boolean): List[Location] =
    App.altitude.service.location.getListed(showTriaged).filter(_.kind == LocationKind.Category)

  private def isCategory(location: Location): Boolean = location.kind == LocationKind.Category
  private def renameTitle(location: Location): String =
    if isCategory(location) then Const.UI.RENAME_CATEGORY_DIALOG_TITLE else Const.UI.RENAME_LOCATION_DIALOG_TITLE
  private def deleteTitle(location: Location): String =
    if isCategory(location) then Const.UI.DELETE_CATEGORY_DIALOG_TITLE else Const.UI.DELETE_LOCATION_DIALOG_TITLE

  @requireLogin()
  @cask.get(Urls.Location.tab.path)
  def tab(repoId: String)(using request: Request): Response[String] = htmlResponse(htmx.html.locations())

  @requireLogin()
  @requireMember()
  @cask.post(f"/$prefix/r/:repoId/rows")
  def rows(repoId: String)(using request: Request): Response[String] =
    answering {
      val assetIds = rowAssetIds("Location rows")
      try
        val locations = App.altitude.service.location.getLocationsOfAssets(assetIds)
        htmlResponse(htmx.html.location_rows(assetIds.toList.sorted, locations))
      catch case _: QueryTimeoutException => timedOut(Const.Msg.Err.LOCATIONS_TIMED_OUT)
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-location")
  def addLocationDialog(repoId: String, view: Option[String] = None, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    htmlResponse(addForm(fromTriage = openedInTriage(view), showTriaged = offersTriaged(view, triaged)))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-category")
  def addCategoryDialog(repoId: String, view: Option[String] = None)(using request: Request): Response[String] =
    htmlResponse(htmx.html.add_category_dialog(fromTriage = openedInTriage(view)))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/rename-location")
  def renameDialog(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      val location = locationOf(id)
      htmlResponse(
        htmx.html.rename_location_dialog(location, renameTitle(location), formJson = ujson.Obj(fields.NAME -> location.name)))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/delete-location")
  def deleteDialog(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      val location = locationOf(id)
      htmlResponse(htmx.html.delete_location_dialog(location, deleteTitle(location)))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/move-location")
  def moveDialog(repoId: String, id: String, view: Option[String] = None, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    answering {
      val location = locationOf(id)
      val showTriaged = offersTriaged(view, triaged)
      htmlResponse(
        htmx.html.move_location_dialog(
          location,
          categories(showTriaged),
          Const.UI.MOVE_LOCATION_DIALOG_TITLE,
          formJson = ujson.Obj(fields.CATEGORY_ID -> location.categoryId.getOrElse("")),
          offersTriaged = showTriaged
        ))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/set-location")
  def setLocationDialog(repoId: String, view: Option[String] = None, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    val showTriaged = offersTriaged(view, triaged)
    htmlResponse(
      htmx.html.set_location_dialog(
        Const.UI.SET_LOCATION_DIALOG_TITLE,
        App.altitude.service.location.getListed(showTriaged),
        fromTriage = openedInTriage(view),
        offersTriaged = showTriaged))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Location.add.path)
  def add(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      val fromTriage = submittedInTriage(json)
      respond(errors => addForm(errors, json, fromTriage, submittedOfferingTriaged(json)), Some(fields.CATEGORY_ID)) {
        normalize(json)
        val added = withNewLocation(json)(App.altitude.service.location.addOrAdoptLocation(_, _, _, _, fromTriage))
        dialogSuccessResponse(locationDetail(added.row, added.adopted))
      }
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Location.addCategory.path)
  def addCategory(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      val fromTriage = submittedInTriage(json)
      respond(errors => htmx.html.add_category_dialog(errors, json, fromTriage)) {
        normalize(json)
        validate(json, required = List(fields.NAME))
        val added = App.altitude.service.location.addOrAdoptCategory(json(fields.NAME).str, fromTriage)
        dialogSuccessResponse(addedDetail(added.adopted, added.row.name))
      }
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Location.rename.path)
  def rename(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      val location = locationOf(fieldText(json, Api.Field.ID))
      submit(errors => htmx.html.rename_location_dialog(location, renameTitle(location), errors, json)) {
        normalize(json)
        validate(json, required = List(fields.NAME))
        App.altitude.service.location.rename(location.persistedId, json(fields.NAME).str)
      }
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Location.move.path)
  def move(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      val location = locationOf(fieldText(json, Api.Field.ID))
      val showTriaged = submittedOfferingTriaged(json)
      submit(
        errors =>
          htmx.html
            .move_location_dialog(
              location,
              categories(showTriaged),
              Const.UI.MOVE_LOCATION_DIALOG_TITLE,
              errors,
              json,
              showTriaged),
        Some(fields.CATEGORY_ID)
      ) {
        normalize(json)
        validate(json, required = Nil, uuid = List(fields.CATEGORY_ID))
        App.altitude.service.location.moveToCategory(location.persistedId, optional(json, fields.CATEGORY_ID))
      }
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Location.assets.path)
  def setAssets(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      if BatchOpForm.namesPickedAssets(json, BatchOp.SetLocation) then setPicked(json)
      else setSearched(json, searchToAdd(json, BatchOp.SetLocation))
    }

  private def setPicked(json: ujson.Obj): Response[String] =
    val service = App.altitude.service.location
    val fromTriage = submittedInTriage(json)
    val showTriaged = submittedOfferingTriaged(json)
    respond(
      errors =>
        formOverPicked(BatchOp.SetLocation, json)(setLocationForm(_, json, errors)) {
          htmx.html.set_location_dialog(
            Const.UI.SET_LOCATION_DIALOG_TITLE,
            service.getListed(showTriaged),
            errors,
            json,
            fromTriage,
            showTriaged)
        },
      Some(refusedField(json))
    ) {
      normalize(json)
      val ids = selectionIds(json, Const.Msg.Err.ASSET_SELECTION_REQUIRED)
      if clears(json) then clearedResponse(service.clearLocation(ids))
      else setTo(json)(service.setLocation(_, ids))(service.setNewLocation(_, _, _, _, ids, fromTriage))
    }

  private def setSearched(json: ujson.Obj, search: WholeSearch): Response[String] =
    val service = App.altitude.service.location
    val (query, description) = (search.query, search.scope.description)
    respond(
      errors => setLocationForm(search.counted(BatchOp.SetLocation), json, errors),
      Some(refusedField(json))
    ) {
      normalize(json)
      if clears(json) then clearedResponse(service.clearMatching(query, description))
      else
        setTo(json)(service.setMatching(_, query, description))(service.setMatchingToNewLocation(_, _, _, _, query, description))
    }

  private def clears(json: ujson.Obj): Boolean = requiredTarget(json) == fields.NONE

  private def clearedResponse(change: LibraryChange.ClearLocation): Response[String] =
    dialogSuccessResponse(withUndo(ujson.Obj("cleared" -> change.numOfAssets), change))

  private def refusedField(json: ujson.Obj): String =
    if requiredTarget(json).isEmpty then fields.CATEGORY_ID else Api.Field.TARGET_ID

  private def setTo(json: ujson.Obj)(chosen: String => LibraryChange.SetLocation)(
      made: (String, Double, Double, Option[String]) => LibraryChange.SetLocation): Response[String] =
    val targetId = requiredTarget(json)
    val change =
      if targetId.isEmpty then withNewLocation(json)(made)
      else
        ApiRequestValidator(uuid = List(Api.Field.TARGET_ID)).validate(json)
        chosen(targetId)

    val detail = locationDetail(change.location, adopted = targetId.isEmpty && !change.isNew)
    detail(fields.LOCATION_ID) = change.location.persistedId
    detail("created") = change.isNew
    detail.value ++= setLocationAnswer(change).value
    dialogSuccessResponse(detail)

  private def withNewLocation[T](json: ujson.Obj)(write: (String, Double, Double, Option[String]) => T): T =
    validate(json, required = List(fields.NAME), uuid = List(fields.CATEGORY_ID), coordinates = true)
    write(
      json(fields.NAME).str,
      json(fields.LATITUDE).str.toDouble,
      json(fields.LONGITUDE).str.toDouble,
      optional(json, fields.CATEGORY_ID))

  private def locationDetail(location: Location, adopted: Boolean): ujson.Obj =
    val detail = addedDetail(adopted, location.name)
    detail(fields.CATEGORY_ID) = location.categoryId.fold[ujson.Value](ujson.Null)(ujson.Str(_))
    detail

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Location.delete.path)
  def delete(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      dialogSuccessResponse(withUndo(ujson.Obj(), App.altitude.service.location.delete(locationOf(id).persistedId)))
    }

  private def locationOf(id: String): Location = App.altitude.service.location.getById(uuid(id))

  private def addForm(
      errors: Map[String, String] = Map.empty,
      json: ujson.Obj = ujson.Obj(),
      fromTriage: Boolean = false,
      showTriaged: Boolean = false): Html =
    htmx.html.add_location_dialog(
      Const.UI.ADD_LOCATION_DIALOG_TITLE,
      categories(showTriaged),
      errors,
      json,
      fromTriage,
      showTriaged
    )

  private def submit(render: Map[String, String] => Html, operationField: Option[String] = None)(
      action: => Any): Response[String] =
    respond(render, operationField) {
      action
      empty
    }

  private def respond(render: Map[String, String] => Html, operationField: Option[String] = None)(
      action: => Response[String]): Response[String] =
    submitting(
      render,
      taken = Some(fields.NAME -> "A Location or Category with this name already exists"),
      refusedAt = operationField)(action)

  private def normalize(json: ujson.Obj): Unit =
    val errors = ValidationException()
    for ((field, value) <- json.obj.toList) do
      value match
        case number: ujson.Num if numeric.contains(field) => json(field) = number.toString
        case ujson.Null if optionalFields.contains(field) => json.obj.remove(field)
        case _: ujson.Str =>
        case _ => errors.errors += field -> Const.Msg.Err.INCORRECT_VALUE_TYPE
    errors.trigger()
    optionalFields.foreach(field => if optional(json, field).isEmpty then json.obj.remove(field))

  private def validate(json: ujson.Obj, required: List[String], uuid: List[String] = Nil, coordinates: Boolean = false): Unit =
    val errors = ValidationException()
    try
      ApiRequestValidator(
        required = required,
        uuid = uuid,
        maxLengths = Map(fields.NAME -> Api.Constraints.MAX_LOCATION_NAME_LENGTH),
        minLengths = Map(fields.NAME -> Api.Constraints.MIN_LOCATION_NAME_LENGTH)
      ).validate(json)
    catch case ex: ValidationException => errors.errors ++= ex.errors

    if coordinates then
      val badCoordinate = List((fields.LATITUDE, -90, 90), (fields.LONGITUDE, -180, 180)).find {
        (field, min, max) => !optional(json, field).flatMap(_.toDoubleOption).exists(n => n >= min && n <= max)
      }
      badCoordinate.foreach((field, _, _) => errors.errors += field -> Const.Msg.Err.PIN_REQUIRED)
    errors.trigger()

  private def optional(json: ujson.Obj, field: String): Option[String] = json.obj.get(field).flatMap(_.strOpt).filter(_.nonEmpty)
  private def empty: Response[String] = cask.Response("", 200, Seq("Content-Type" -> "text/html"))

  initialize()
