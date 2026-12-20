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

/** The settings pages: Defaults, the Settings of the whole server, and User Preferences, every account's own */
class SettingsController(using logger: Logger) extends BaseController:

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.defaults.path)
  def defaults(repoId: String): Response[String] =
    htmlResponse(html.settings(stats = App.altitude.service.stats.getStats, form = SettingsFormController.form()))

  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.preferences.path)
  def preferences(repoId: String): Response[String] =
    htmlResponse(html.preferences(App.altitude.service.stats.getStats))

  initialize()
