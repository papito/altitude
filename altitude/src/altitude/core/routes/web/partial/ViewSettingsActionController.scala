package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin

class ViewSettingsActionController extends BaseController:
  private val prefix = "htmx/view-settings"

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/dialogs/view-settings")
  def showViewSettingsDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.view_settings_dialog())

  initialize()
