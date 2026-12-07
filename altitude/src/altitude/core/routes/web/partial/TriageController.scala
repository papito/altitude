package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import org.slf4j.Logger

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.QueryTimeoutException
import altitude.core.ValidationException
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission

/**
 * Triage's own routes. The Triage summary is shown above Triage's results while they are all of Triage; its counts run the query
 * the Triage view's search runs, so each agrees with the results its link opens. The sort of everything a search of Triage
 * matches is a confirmation dialog and its submit, both a holder of Organize's: a selection is sorted by the asset API instead,
 * with no dialog.
 */
class TriageController(using logger: Logger) extends BaseController:
  private val prefix = "htmx/triage"
  private val fields = Api.Field.Search

  @requireLogin()
  @requireMember()
  @cask.get(f"/$prefix/r/:repoId/summary")
  def summary(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.triage_summary(App.altitude.service.library.triageSummary()))

  /**
   * The confirmation of a sort of everything a search of Triage matches: how many assets that is now, and the search's filters as
   * the hidden fields its submit sends back. The view is Triage's whatever the request names, so the dialog never counts another
   * view. A search's other parameters (`triaged`, sort, grouping, layout, paging) narrow nothing in Triage and are accepted and
   * ignored, so the client sends its search parameters as they are. A map area (`bbox`) narrows whenever it is sent, in either
   * layout, unlike the map layout of the results, which counts the whole search behind the crowded-pin panel. A description is
   * refused, as the submit refuses it: the count knows nothing of one, and would be the count of its filters alone.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/sort")
  def sortDialog(
      repoId: String,
      q: Option[String] = None,
      folderId: Option[String] = None,
      personId: Option[String] = None,
      albumId: Option[String] = None,
      locationId: Option[String] = None,
      peopleMatch: Option[String] = None,
      takenFrom: Option[String] = None,
      takenTo: Option[String] = None,
      importedFrom: Option[String] = None,
      importedTo: Option[String] = None,
      bbox: Option[String] = None,
      subset: Option[String] = None,
      describe: Option[String] = None,
      params: cask.QueryParams /* allow unknown params */ )(using request: Request): Response[String] =
    answering {
      val search = SearchRequestParser.Params(
        view = Const.Search.View.TRIAGE,
        q = q,
        folderId = folderId,
        personId = personId,
        albumId = albumId,
        locationId = locationId,
        peopleMatch = peopleMatch,
        takenFrom = takenFrom,
        takenTo = takenTo,
        importedFrom = importedFrom,
        importedTo = importedTo,
        bbox = bbox,
        subset = subset,
        describe = describe
      )
      val query = sortable(search).query()
      try
        val count = App.altitude.service.library.count(query)
        logger.debug(s"Sort dialog: the search matches $count triaged assets")
        htmlResponse(htmx.html.sort_triage_dialog(count, filtersOf(search)))
      catch case _: QueryTimeoutException => textError(Const.Msg.Err.SEARCH_TIMED_OUT, 503)
    }

  /**
   * The sort dialog's submit: sorts everything the search of its hidden fields matches as the sort runs, which may be more or
   * fewer assets than the dialog counted, and answers how many in the success detail. It reads the filters the dialog writes, by
   * the same names, and the view is Triage's whatever the body names.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(f"/$prefix/r/:repoId/sort")
  def sort(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      // A form sends every field as text; anything else is no dialog's submit
      def text(field: String): Option[String] =
        json.value.get(field).map(value => value.strOpt.getOrElse(throw ValidationException(s"$field must be text")))
      val search = SearchRequestParser.Params(
        view = Const.Search.View.TRIAGE,
        q = text(fields.QUERY_TEXT),
        folderId = text(fields.FOLDER_ID),
        personId = text(fields.PERSON_ID),
        albumId = text(fields.ALBUM_ID),
        locationId = text(fields.LOCATION_ID),
        peopleMatch = text(fields.PEOPLE_MATCH),
        takenFrom = text(fields.TAKEN_FROM),
        takenTo = text(fields.TAKEN_TO),
        importedFrom = text(fields.IMPORTED_FROM),
        importedTo = text(fields.IMPORTED_TO),
        bbox = text(fields.BBOX),
        subset = text(fields.SUBSET),
        describe = text(fields.DESCRIBE)
      )
      val scope = sortable(search)
      val sorted = App.altitude.service.library.sortMatching(scope.query(), scope.description)
      dialogSuccessResponse(ujson.Obj(Api.Field.Asset.SORTED -> sorted))
    }

  /**
   * The scope of a search of Triage that can be sorted as a whole. Filters a search of Triage refuses are a 400 here too, and a
   * description a 409 with the reason `LibraryService.sortMatching` gives: a Describe search is sorted by selection alone.
   */
  private def sortable(search: SearchRequestParser.Params): SearchRequestParser.Scope =
    SearchRequestParser.parse(search) match
      case Left(message) => throw ValidationException(message)
      case Right(scope) if scope.description.isDefined => throw IllegalOperationException(Const.Msg.Err.SORT_DESCRIBED)
      case Right(scope) => scope

  /**
   * The filters a search names, each under the name a request spells it by, which is its field's name in `Params`. The view is
   * not among them: both routes set it.
   */
  private def filtersOf(search: SearchRequestParser.Params): Seq[(String, String)] =
    search.productElementNames.zip(search.productIterator).collect { case (name, Some(value: String)) => name -> value }.toSeq

  initialize()
