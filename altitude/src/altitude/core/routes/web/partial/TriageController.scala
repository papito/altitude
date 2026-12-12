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
   * the hidden fields its submit sends back (`SearchRequestParser.wholeSearch`). The view is Triage's whatever the request names,
   * so the dialog never counts another view. A search's other parameters (`triaged`, sort, grouping, layout, paging) narrow
   * nothing in Triage and are accepted and ignored, so the client sends its search parameters as they are. A map area (`bbox`)
   * narrows whenever it is sent, in either layout, unlike the map layout of the results, which counts the whole search behind the
   * crowded-pin panel. Filters a search of Triage refuses are a 400 here too, and a description a 409 with the reason the submit
   * is refused for: the count knows nothing of one, and would be the count of its filters alone.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/sort")
  def sortDialog(repoId: String, params: cask.QueryParams /* allow unknown params */ )(using request: Request): Response[String] =
    answering {
      // Without the Exclusions, which the dialog has no field to hand to its submit: it counts what that would sort
      val named = (params.value - Api.Field.EXCEPT_IDS).flatMap((name, values) => values.headOption.map(name -> ujson.Str(_)))
      val search = searchOfTriage(ujson.Obj.from(named))
      if search.scope.description.isDefined then throw IllegalOperationException(Const.Msg.Err.WHOLE_SEARCH_DESCRIBED)
      try
        val count = App.altitude.service.library.count(search.query)
        logger.debug(s"Sort dialog: the search matches $count triaged assets")
        htmlResponse(htmx.html.sort_triage_dialog(count, search.filters))
      catch case _: QueryTimeoutException => timedOut()
    }

  /**
   * The sort dialog's submit: sorts everything the search of its hidden fields matches as the sort runs, but the Exclusions the
   * body names (`Api.Field.EXCEPT_IDS`), and answers how many in the success detail, which may be more or fewer than the dialog
   * counted. It reads the parameters the dialog writes, by the same names, and the view is Triage's whatever the body names. What
   * a search of Triage refuses is a 400, and a description a 409 (`LibraryService.sortMatching`): of a Describe search only
   * picked assets are sorted.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(f"/$prefix/r/:repoId/sort")
  def sort(repoId: String)(using request: Request): Response[String] =
    answering {
      val search = searchOfTriage(unscrubbedJson.get)
      val sorted = App.altitude.service.library.sortMatching(search.query, search.scope.description)
      dialogSuccessResponse(ujson.Obj(Api.Field.Asset.SORTED -> sorted))
    }

  /** The whole search both routes read: Triage's, whatever view the request names */
  private def searchOfTriage(form: ujson.Obj): SearchRequestParser.WholeSearch =
    SearchRequestParser.wholeSearch(form, forcedView = Some(Const.Search.View.TRIAGE))

  initialize()
