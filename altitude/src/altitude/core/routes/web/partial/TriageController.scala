package altitude.core.routes.web.partial

import cask.Request
import cask.Response

import altitude.core.App
import altitude.core.Const
import altitude.core.QueryTimeoutException
import altitude.core.Urls
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BatchOpForm
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

class TriageController extends BaseController:
  private val prefix = "htmx/triage"

  @requireLogin()
  @requireMember()
  @cask.get(Urls.Triage.summary.path)
  def summary(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.triage_summary(App.altitude.service.triage.triageSummary()))

  @requireLogin()
  @requireMember()
  @cask.post(f"/$prefix/r/:repoId/todos")
  def todos(repoId: String)(using request: Request): Response[String] =
    answering {
      val assetIds = rowAssetIds("TODO rows")
      try htmlResponse(htmx.html.triage_todos(assetIds.toList.sorted, App.altitude.service.triage.triageTodos(assetIds)))
      catch case _: QueryTimeoutException => timedOut(Const.Msg.Err.TODOS_TIMED_OUT)
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Triage.sort.path)
  def sort(repoId: String)(using request: Request): Response[String] =
    answering {
      val search = BatchOpForm.wholeSearch(unscrubbedJson.get, BatchOp.Sort)
      batchOpResponse(App.altitude.service.triage.sortMatching(search.query, search.scope.description))
    }

  initialize()
