package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import org.slf4j.Logger
import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.QueryTimeoutException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

/** Location dialogs use the shared operation lifecycle: a field error replaces the submitting form with its values intact. */
class LocationActionController(using logger: Logger) extends BaseController:
  private val prefix = "htmx/location"
  private val fields = Api.Field.Location
  private val scrubber =
    DataScrubber(trim = List(fields.NAME, fields.CATEGORY_ID, fields.LATITUDE, fields.LONGITUDE))

  private val numeric = List(fields.LATITUDE, fields.LONGITUDE)
  private val optionalFields = List(fields.CATEGORY_ID)

  /** The Categories a dialog offers, the triaged ones among them only for a dialog that offers those ([[offersTriaged]]) */
  private def categories(showTriaged: Boolean): List[Location] =
    App.altitude.service.location.getListed(showTriaged).filter(_.kind == LocationKind.Category)

  /** As [[categories]], the Locations a dialog offers */
  private def locations(showTriaged: Boolean): List[Location] =
    App.altitude.service.location.getListed(showTriaged).filter(_.kind == LocationKind.Location)

  private def isCategory(location: Location): Boolean = location.kind == LocationKind.Category
  private def renameTitle(location: Location): String =
    if isCategory(location) then Const.UI.RENAME_CATEGORY_DIALOG_TITLE else Const.UI.RENAME_LOCATION_DIALOG_TITLE
  private def deleteTitle(location: Location): String =
    if isCategory(location) then Const.UI.DELETE_CATEGORY_DIALOG_TITLE else Const.UI.DELETE_LOCATION_DIALOG_TITLE

  @requireLogin()
  @cask.get(Urls.Location.tab.path)
  def tab(repoId: String)(using request: Request): Response[String] = htmlResponse(htmx.html.locations())

  /**
   * The Location row of each asset asked for, read again after a change. A Guest is refused, as one changes no Location and the
   * answer does not hide triaged assets.
   */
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

  /**
   * The explorer requests the dialog with its view, which the form carries back to the add: Triage's adds a Triaged Location. The
   * triaged Categories are among those offered when it is opened in Triage or with `triaged=true` ([[offersTriaged]]).
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-location")
  def addLocationDialog(repoId: String, view: Option[String] = None, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    htmlResponse(addForm(fromTriage = openedInTriage(view), showTriaged = offersTriaged(view, triaged)))

  /** As [[addLocationDialog]]: the form carries the view it was requested with */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-category")
  def addCategoryDialog(repoId: String, view: Option[String] = None)(using request: Request): Response[String] =
    htmlResponse(htmx.html.add_category_dialog(fromTriage = openedInTriage(view)))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/rename-location")
  def renameDialog(repoId: String, id: String)(using request: Request): Response[String] =
    withLocation(id) {
      location =>
        htmlResponse(
          htmx.html.rename_location_dialog(location, renameTitle(location), formJson = ujson.Obj(fields.NAME -> location.name)))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/delete-location")
  def deleteDialog(repoId: String, id: String)(using request: Request): Response[String] =
    withLocation(id)(location => htmlResponse(htmx.html.delete_location_dialog(location, deleteTitle(location))))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/move-location")
  def moveDialog(repoId: String, id: String, view: Option[String] = None, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    withLocation(id) {
      location =>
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

  /** Offers the Triaged Locations with the others when it is opened in Triage or with `triaged=true` ([[offersTriaged]]) */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-to-location")
  def addToLocationDialog(repoId: String, view: Option[String] = None, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    val showTriaged = offersTriaged(view, triaged)
    htmlResponse(
      htmx.html
        .add_to_location_dialog(Const.UI.ADD_TO_LOCATION_DIALOG_TITLE, locations(showTriaged), offersTriaged = showTriaged))

  /**
   * The Location is a Triaged Location when the form's view is Triage's. In any other view a name a Triaged Location holds adds
   * nothing and takes that Location into Browse with its own pin and Category, which the success detail says (`addedDetail`).
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Location.add.path)
  def add(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      val fromTriage = submittedInTriage(json)
      respond(errors => addForm(errors, json, fromTriage, submittedOfferingTriaged(json)), fields.CATEGORY_ID) {
        normalize(json)
        validate(json, required = List(fields.NAME), uuid = List(fields.CATEGORY_ID), coordinates = true)
        val added = App.altitude.service.location.addOrAdoptLocation(
          json(fields.NAME).str,
          json(fields.LATITUDE).str.toDouble,
          json(fields.LONGITUDE).str.toDouble,
          optional(json, fields.CATEGORY_ID),
          fromTriage
        )
        // The client expands the category the Location is in (null at the top level): an adopted Location's own
        val categoryId = added.row.categoryId.fold[ujson.Value](ujson.Null)(ujson.Str(_))
        val detail = addedDetail(added.adopted, added.row.name)
        detail(fields.CATEGORY_ID) = categoryId
        dialogSuccessResponse(detail)
      }
    }

  /** As [[add]], for a Category: triaged when added in Triage, and in any other view a triaged one of the name is adopted */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Location.addCategory.path)
  def addCategory(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      val fromTriage = submittedInTriage(json)
      respond(errors => htmx.html.add_category_dialog(errors, json, fromTriage), fields.NAME) {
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
      withLocation(optional(json, Api.Field.ID).getOrElse("")) {
        location =>
          submit(errors => htmx.html.rename_location_dialog(location, renameTitle(location), errors, json), Api.Field.ID) {
            normalize(json)
            validate(json, required = List(fields.NAME))
            App.altitude.service.location.rename(location.persistedId, json(fields.NAME).str)
          }
      }
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Location.move.path)
  def move(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      withLocation(optional(json, Api.Field.ID).getOrElse("")) {
        location =>
          val showTriaged = submittedOfferingTriaged(json)
          submit(
            errors =>
              htmx.html.move_location_dialog(
                location,
                categories(showTriaged),
                Const.UI.MOVE_LOCATION_DIALOG_TITLE,
                errors,
                json,
                showTriaged),
            fields.CATEGORY_ID
          ) {
            normalize(json)
            validate(json, required = Nil, uuid = List(fields.CATEGORY_ID))
            App.altitude.service.location.moveToCategory(location.persistedId, optional(json, fields.CATEGORY_ID))
          }
      }
    }

  /**
   * Adds the picked assets, or everything a search matches but its Exclusions (`BatchOpForm.namesPickedAssets`), to the chosen
   * Location. A field error answers the form that was sent, one over a search with the search's count as it is by then.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Location.assets.path)
  def addAssets(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = scrubber.scrub(unscrubbedJson.get)
      if BatchOpForm.namesPickedAssets(json, BatchOp.AddToLocation) then addPicked(json)
      else addMatching(json, WholeSearchAdds.searchToAdd(json, BatchOp.AddToLocation))
    }

  private def addPicked(json: ujson.Obj): Response[String] =
    val showTriaged = submittedOfferingTriaged(json)
    respond(
      errors =>
        val assetIds = Api.Field.ASSET_IDS
        val dialogErrors =
          if errors.get(assetIds).contains(Const.Msg.Err.VALUE_REQUIRED) then
            errors.updated(assetIds, Const.Msg.Err.ASSET_SELECTION_REQUIRED)
          else errors
        htmx.html
          .add_to_location_dialog(Const.UI.ADD_TO_LOCATION_DIALOG_TITLE, locations(showTriaged), dialogErrors, json, showTriaged),
      fields.LOCATION_ID
    ) {
      normalize(json)
      validate(json, required = List(fields.LOCATION_ID, Api.Field.ASSET_IDS), uuid = List(fields.LOCATION_ID))
      val ids = selectionIds(json, Const.Msg.Err.ASSET_SELECTION_REQUIRED)
      addedResponse(App.altitude.service.location.addAssets(json(fields.LOCATION_ID).str, ids))
    }

  private def addMatching(json: ujson.Obj, search: WholeSearch): Response[String] =
    val target = Api.Field.TARGET_ID
    respond(
      errors => WholeSearchAdds.addToLocationForm(search.counted(BatchOp.AddToLocation), json, errors),
      target
    ) {
      validate(json, required = List(target), uuid = List(target))
      addedResponse(App.altitude.service.location.addMatching(json(target).str, search.query, search.scope.description))
    }

  /** Assets already in the Location are skipped, so the dialog reports this count rather than how many it was to add */
  private def addedResponse(added: Int): Response[String] = dialogSuccessResponse(ujson.Obj("added" -> added))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Location.delete.path)
  def delete(repoId: String, id: String)(using request: Request): Response[String] =
    withLocation(id) {
      location =>
        App.altitude.service.location.deleteById(location.persistedId)
        empty
    }

  /** An invalid hidden ID cannot be repaired in the dialog; reject it before lookup, without exposing a foreign row. */
  private def withLocation(id: String)(action: Location => Response[String]): Response[String] =
    try
      ApiRequestValidator(required = List(Api.Field.ID), uuid = List(Api.Field.ID)).validate(ujson.Obj(Api.Field.ID -> id))
      action(App.altitude.service.location.getById(id))
    catch
      case _: ValidationException => textError("Invalid Location id", 400)
      case ex: NotFoundException => textError(ex.userMessage, 404)

  private def addForm(
      errors: Map[String, String] = Map.empty,
      json: ujson.Obj = ujson.Obj(),
      fromTriage: Boolean = false,
      showTriaged: Boolean = false): Html =
    val settings = App.altitude.settings.server
    htmx.html.add_location_dialog(
      Const.UI.ADD_LOCATION_DIALOG_TITLE,
      categories(showTriaged),
      settings.mapTileUrl,
      settings.mapTileAttribution,
      settings.mapGeocoderEnabled,
      errors,
      json,
      fromTriage,
      showTriaged
    )

  /** Every refusal is a field error; only a success completes the dialog */
  private def submit(render: Map[String, String] => Html, operationField: String)(action: => Any): Response[String] =
    respond(render, operationField) {
      action
      empty
    }

  /** `submit` for an operation whose success response is its own (`dialogSuccessResponse`) */
  private def respond(render: Map[String, String] => Html, operationField: String)(
      action: => Response[String]): Response[String] =
    try action
    catch
      case ex: ValidationException => invalid(render, ex.errors.toMap)
      case ex: DuplicateException => invalid(render, Map(fields.NAME -> ex.message.getOrElse("A Location or Category with this name already exists")))
      case ex: IllegalOperationException => invalid(render, Map(operationField -> ex.getMessage))
      case ex: NotFoundException => invalid(render, Map(operationField -> ex.userMessage))

  private def invalid(render: Map[String, String] => Html, errors: Map[String, String]): Response[String] =
    logger.debug(s"Location dialog validation failed for ${errors.keys.mkString(", ")}")
    dialogFormValidationResponse("<!doctype html>" + render(errors))

  /**
   * Forms submit strings; API callers may use JSON numbers for the pin, and an empty or null optional field means no Category.
   * Rewrites `json` in place so the validation and the re-rendered form see one shape.
   */
  private def normalize(json: ujson.Obj): Unit =
    val errors = ValidationException()
    for ((field, value) <- json.obj.toList) do
      value match
        case number: ujson.Num if numeric.contains(field) => json(field) = number.toString
        case ujson.Null if optionalFields.contains(field) => json.obj.remove(field)
        case _: ujson.Str =>
        case _ => errors.errors += field -> Const.Msg.Err.INCORRECT_VALUE_TYPE
    errors.trigger()
    // Absent optional inputs must not reach UUID or integer validation
    optionalFields.foreach(field => if optional(json, field).isEmpty then json.obj.remove(field))

  /** Field checks on a normalized payload; every failing field is reported at once. */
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
      // The pin is placed on a map, so a missing or out-of-range coordinate is one problem: "no pin", reported once
      val badCoordinate = List((fields.LATITUDE, -90, 90), (fields.LONGITUDE, -180, 180)).find {
        (field, min, max) => !optional(json, field).flatMap(_.toDoubleOption).exists(n => n >= min && n <= max)
      }
      badCoordinate.foreach((field, _, _) => errors.errors += field -> Const.Msg.Err.PIN_REQUIRED)
    errors.trigger()

  private def optional(json: ujson.Obj, field: String): Option[String] = json.obj.get(field).flatMap(_.strOpt).filter(_.nonEmpty)
  private def empty: Response[String] = cask.Response("", 200, Seq("Content-Type" -> "text/html"))

  initialize()
