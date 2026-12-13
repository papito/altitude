package altitude.core.routes.web

import cask.model.Response
import org.slf4j.Logger

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.web.partial.SettingsFormController

class SettingsController(using logger: Logger) extends BaseController:

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.settings.path)
  def page(repoId: String): Response[String] =
    val stats = App.altitude.service.stats.getStats
    val payload = "<!doctype html>" + html.settings(stats = stats, form = SettingsFormController.form())
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  initialize()
