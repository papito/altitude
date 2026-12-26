package altitude.core.routes.web

import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.routes.web.partial.CustomFieldActionController

class CustomFieldsController extends BaseController:

  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @rememberRepository()
  @cask.get(Urls.Page.customFields.path)
  def page(repoId: String): Response[String] =
    htmlResponse(html.custom_fields(App.altitude.service.stats.getStats, CustomFieldActionController.list))

  initialize()
