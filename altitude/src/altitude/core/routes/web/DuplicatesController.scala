package altitude.core.routes.web

import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.models.Feature
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.routes.web.partial.DuplicateSetsController
import altitude.core.util.BatchOp

class DuplicatesController extends BaseController:

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @rememberRepository()
  @cask.get(Urls.Page.duplicates.path)
  def page(repoId: String): Response[String] =
    if !App.altitude.settings.library.has(Feature.Triage) then Response("", 302, Seq("Location" -> Urls.Page.library()), Nil)
    else htmlResponse(html.duplicates(App.altitude.service.stats.getStats, DuplicateSetsController.list()))

  initialize()
