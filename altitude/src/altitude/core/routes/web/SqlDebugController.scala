package altitude.core.routes.web

import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin

/**
 * The SQL explain log as a page, an Admin's, as its statements hold values of every Library. `App` registers this route in dev
 * only.
 */
class SqlDebugController extends BaseController:

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.sqlDebug.path)
  def sqlDebug(repoId: String): Response[String] =
    htmlResponse(html.sql_debug(App.altitude.service.stats.getStats, App.altitude.service.sqlDebug.entries))

  initialize()
