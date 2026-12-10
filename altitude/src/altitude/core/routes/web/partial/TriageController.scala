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
 * the Triage view's search runs, so each agrees with the results its link opens. The TODO rows of given assets are their cells'
 * rows in Triage's results, read again by the same query after a change of their to-dos. The sort of everything a search of
 * Triage matches is a confirmation dialog and its submit, both a holder of Organize's: a selection is sorted by the asset API
 * instead, with no dialog.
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
   * The TODO rows of the assets a request names, each the row its cells in Triage's results have (`LibraryService.triageTodos`):
   * an entry per asset, keyed by its ID, empty for an asset with no to-do or none in Triage (htmx/triage_todos). The IDs are a
   * JSON array of UUIDs under `assetIds`, at most `Const.Triage.MAX_TODO_ASSETS` of them; any other body is a 400. A read past
   * the time limit is a 503 that names the TODO rows, not a search: the route refreshes cells after a change.
   */
  @requireLogin()
  @requireMember()
  @cask.post(f"/$prefix/r/:repoId/todos")
  def todos(repoId: String)(using request: Request): Response[String] =
    answering {
      val assetIds = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      if assetIds.size > Const.Triage.MAX_TODO_ASSETS then
        logger.debug(s"Refused the TODO rows of ${assetIds.size} assets")
        throw ValidationException(s"TODO rows are read for at most ${Const.Triage.MAX_TODO_ASSETS} assets at a time")
      try htmlResponse(htmx.html.triage_todos(assetIds.toList.sorted, App.altitude.service.library.triageTodos(assetIds)))
      catch case _: QueryTimeoutException => timedOut(Const.Msg.Err.TODOS_TIMED_OUT)
    }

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
  def sortDialog(repoId: String, params: cask.QueryParams /* allow unknown params */ )(using request: Request): Response[String] =
    answering {
      val (named, search) = searchOf(name => params.value.get(name).flatMap(_.headOption))
      val query = sortable(search).query()
      try
        val count = App.altitude.service.library.count(query)
        logger.debug(s"Sort dialog: the search matches $count triaged assets")
        htmlResponse(htmx.html.sort_triage_dialog(count, named))
      catch case _: QueryTimeoutException => timedOut()
    }

  /**
   * The sort dialog's submit: sorts everything the search of its hidden fields matches as the sort runs, which may be more or
   * fewer assets than the dialog counted, and answers how many in the success detail. It reads the parameters the dialog writes,
   * by the same names, and the view is Triage's whatever the body names.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(f"/$prefix/r/:repoId/sort")
  def sort(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      // A form sends every field as text; anything else is no dialog's submit
      val (_, search) = searchOf(
        name => json.value.get(name).map(value => value.strOpt.getOrElse(throw ValidationException(s"$name must be text"))))
      val scope = sortable(search)
      val sorted = App.altitude.service.library.sortMatching(scope.query(), scope.description)
      dialogSuccessResponse(ujson.Obj(Api.Field.Asset.SORTED -> sorted))
    }

  /**
   * The parameters a sort of a whole search reads, each under the name a request spells it with, and the field of the search it
   * sets: the search's filters, and its description, which both routes refuse. The dialog reads them from its query and writes
   * those it was given back as its hidden fields, which its submit reads from its body: what the dialog reads, what it writes and
   * what the submit reads are this one list. A search's other parameters (the view, `triaged`, sort, grouping, layout, paging)
   * are none of them.
   */
  private val searchParams: Seq[(String, (SearchRequestParser.Params, String) => SearchRequestParser.Params)] = Seq(
    fields.QUERY_TEXT -> ((search, value) => search.copy(q = Some(value))),
    fields.FOLDER_ID -> ((search, value) => search.copy(folderId = Some(value))),
    fields.PERSON_ID -> ((search, value) => search.copy(personId = Some(value))),
    fields.ALBUM_ID -> ((search, value) => search.copy(albumId = Some(value))),
    fields.LOCATION_ID -> ((search, value) => search.copy(locationId = Some(value))),
    fields.PEOPLE_MATCH -> ((search, value) => search.copy(peopleMatch = Some(value))),
    fields.TAKEN_FROM -> ((search, value) => search.copy(takenFrom = Some(value))),
    fields.TAKEN_TO -> ((search, value) => search.copy(takenTo = Some(value))),
    fields.IMPORTED_FROM -> ((search, value) => search.copy(importedFrom = Some(value))),
    fields.IMPORTED_TO -> ((search, value) => search.copy(importedTo = Some(value))),
    fields.BBOX -> ((search, value) => search.copy(bbox = Some(value))),
    fields.SUBSET -> ((search, value) => search.copy(subset = Some(value))),
    fields.DESCRIBE -> ((search, value) => search.copy(describe = Some(value)))
  )

  /**
   * The parameters of `searchParams` a request gives, in that list's order, each read by `get`, and the search they name:
   * Triage's whatever view the request names
   */
  private def searchOf(get: String => Option[String]): (Seq[(String, String)], SearchRequestParser.Params) =
    val named = searchParams.flatMap((name, set) => get(name).map(value => (name, value, set)))
    val search = named.foldLeft(SearchRequestParser.Params(view = Const.Search.View.TRIAGE)) {
      case (search, (_, value, set)) => set(search, value)
    }
    (named.map((name, value, _) => name -> value), search)

  /**
   * The scope of a search of Triage that can be sorted as a whole. Filters a search of Triage refuses are a 400 here too, and a
   * description a 409 with the reason `LibraryService.sortMatching` gives: a Describe search is sorted by selection alone.
   */
  private def sortable(search: SearchRequestParser.Params): SearchRequestParser.Scope =
    SearchRequestParser.parse(search) match
      case Left(message) => throw ValidationException(message)
      case Right(scope) if scope.description.isDefined => throw IllegalOperationException(Const.Msg.Err.SORT_DESCRIBED)
      case Right(scope) => scope

  initialize()
