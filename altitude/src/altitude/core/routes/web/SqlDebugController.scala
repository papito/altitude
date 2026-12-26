package altitude.core.routes.web

import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin

/**
 * The page that shows the SQL explain log. Only an Admin may open it, as the statements can hold values from any Library. `App`
 * registers this route in dev only.
 */
class SqlDebugController extends BaseController:

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.sqlDebug.path)
  def sqlDebug(repoId: String): Response[String] =
    htmlResponse(html.sql_debug(App.altitude.service.stats.getStats, App.altitude.service.sqlDebug.entries))

  initialize()
