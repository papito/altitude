package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import org.slf4j.Logger

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.QueryTimeoutException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.BatchCounts
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BatchOpForm
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

class TriageController(using logger: Logger) extends BaseController:
  private val prefix = "htmx/triage"

  @requireLogin()
  @requireMember()
  @cask.get(Urls.Triage.summary.path)
  def summary(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.triage_summary(App.altitude.service.library.triageSummary()))

  /**
   * Returns one entry per requested asset ID, including an empty entry when the asset has no Triage to-dos or falls outside
   * Triage. A read timeout returns a 503 specific to TODO rows.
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
   * Sorts the live Triage search with its Exclusions, so the final count can differ from the confirmation. Require the Triage view
   * to prevent a request that lost its search from sorting everything. Describe searches support sorting a selection only.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Triage.sort.path)
  def sort(repoId: String)(using request: Request): Response[String] =
    answering {
      val search = BatchOpForm.wholeSearch(unscrubbedJson.get, BatchOp.Sort)
      batchOpResponse(BatchCounts(App.altitude.service.library.sortMatching(search.query, search.scope.description)))
    }

  initialize()
