package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class CustomFieldActionController extends BaseController:
  /** The explorer's Fields tab, which only gives values */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.get(Urls.CustomField.tab.path)
  def showFieldsTab(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.custom_fields_tab())

  /** The values to pick from in the field, narrowed to those that match `q` */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.get(Urls.CustomField.options.path)
  def options(repoId: String, fieldId: String, q: String = "")(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.custom_field_options(App.altitude.service.customField.getOptions(uuid(fieldId), q)))
    }

  initialize()
