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
import altitude.core.routes.decorators.requireFeatures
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
    val service = App.altitude.service
    htmlResponse(htmx.html.triage_summary(service.triage.triageSummary(), duplicateSets = service.nearDuplicate.count))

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
      requireFeatures(BatchOp.Sort.feature)
      val form = unscrubbedJson.get
      val triage = App.altitude.service.triage
      batchOpResponse(pickedIn(form, BatchOp.Sort) match
        case Some(assetIds) => triage.sortAssets(assetIds)
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.Sort)
          triage.sortMatching(search.query, search.scope.description))
    }

  initialize()
