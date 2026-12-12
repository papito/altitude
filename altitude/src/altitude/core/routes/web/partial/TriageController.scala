package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import org.slf4j.Logger

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.QueryTimeoutException
import altitude.core.ValidationException
import altitude.core.models.BatchCounts
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

/**
 * Triage's own routes. The Triage summary is shown above Triage's results while they are all of Triage; its counts run the query
 * the Triage view's search runs, so each agrees with the results its link opens. The TODO rows of given assets are their cells'
 * rows in Triage's results, read again by the same query after a change of their to-dos. The sort of everything a search of
 * Triage matches is the submit of its confirmation dialog, a holder of Organize's: a selection is sorted by the asset API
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
   * The submit of the sort's confirmation dialog (`BatchController.confirmDialog`): sorts everything the search of its hidden
   * fields matches as the sort runs, but the Exclusions the body names (`Api.Field.EXCEPT_IDS`), and answers how many in the
   * success detail, which may be more or fewer than the dialog counted. It reads the parameters the dialog writes, by the same
   * names. A body that does not name the Triage view is a 400, as is what a search of Triage refuses: nothing puts a sorted asset
   * back, so a request that lost its search never sorts the whole of Triage. A description is a 409
   * (`LibraryService.sortMatching`): of a Describe search only picked assets are sorted.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(f"/$prefix/r/:repoId/sort")
  def sort(repoId: String)(using request: Request): Response[String] =
    answering {
      val search = SearchRequestParser.wholeSearch(unscrubbedJson.get, BatchOp.Sort)
      batchOpResponse(BatchCounts(App.altitude.service.library.sortMatching(search.query, search.scope.description)))
    }

  initialize()
