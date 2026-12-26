package altitude.core.routes.web.partial

import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin

class NavController extends BaseController:
  @requireLogin()
  @cask.get(Urls.Nav.reload.path)
  def htmxAdminSetup(repoId: String, current: String = ""): Response[String] =
    val stats = App.altitude.service.stats.getStats
    htmlResponse(includes.html.nav(stats, current = current, reload = true))

  initialize()
