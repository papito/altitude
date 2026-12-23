package altitude.core.routes.web.partial

import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin

class NavController extends BaseController:
  /**
   * The nav with fresh counts. `current` (a `Const.NavEntry` key) keeps the page's entry marked across the swap; the Library menu
   * comes empty, as the page keeps its own (`hx-preserve`).
   */
  @requireLogin()
  @cask.get(Urls.Nav.reload.path)
  def htmxAdminSetup(repoId: String, current: String = ""): Response[String] =
    val stats = App.altitude.service.stats.getStats
    htmlResponse(includes.html.nav(stats, current = current, reload = true))

  initialize()
