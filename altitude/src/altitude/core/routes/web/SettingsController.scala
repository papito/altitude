package altitude.core.routes.web

import cask.model.Response
import play.twirl.api.Html

import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.web.partial.BackupController
import altitude.core.routes.web.partial.SettingsFormController

class SettingsController extends BaseController:

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.defaults.path)
  def defaults(repoId: String): Response[String] =
    settingsPage("System Defaults", Const.NavEntry.DEFAULTS, SettingsFormController.form())

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.libraryFeatures.path)
  def libraryFeatures(repoId: String): Response[String] =
    settingsPage("Library Features", Const.NavEntry.LIBRARY_FEATURES, SettingsFormController.featuresForm())

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.libraryOverrides.path)
  def libraryOverrides(repoId: String): Response[String] =
    settingsPage("Library Overrides", Const.NavEntry.LIBRARY_OVERRIDES, SettingsFormController.overridesForm())

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.libraries.path)
  def libraries(repoId: String): Response[String] =
    val service = App.altitude.service
    val tallies = service.stats.tallyByLibrary
    val rows = service.repository.getAccessibleTo(RequestContext.getAccount).flatMap {
      library => tallies.get(library.persistedId).map(library -> _)
    }
    htmlResponse(html.libraries(service.stats.getStats, rows))

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.backup.path)
  def backup(repoId: String): Response[String] =
    htmlResponse(html.backup(App.altitude.service.stats.getStats, BackupController.status(), BackupController.form))

  @requireLogin()
  @requireMember()
  @rememberRepository()
  @cask.get(Urls.Page.statistics.path)
  def statistics(repoId: String): Response[String] =
    htmlResponse(html.statistics(App.altitude.service.stats.getStats))

  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.preferences.path)
  def preferences(repoId: String): Response[String] =
    htmlResponse(html.preferences(App.altitude.service.stats.getStats))

  private def settingsPage(title: String, current: String, form: Html): Response[String] =
    htmlResponse(html.settings(App.altitude.service.stats.getStats, title, current, form))

  initialize()
