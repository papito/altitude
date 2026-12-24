package altitude.core.routes.web.partial

import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember

class StatisticsController extends BaseController:

  @requireLogin()
  @requireMember()
  @cask.get(Urls.Statistics.breakdown.path)
  def breakdown(repoId: String): Response[String] =
    htmlResponse(htmx.html.stats_breakdown(App.altitude.service.stats.getBreakdown))

  initialize()
