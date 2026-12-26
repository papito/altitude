package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class CustomFieldActionController extends BaseController:
  private val F = Api.Field.CustomField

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

  /**
   * Gives the asset the value: in a field of one value in place of the old one, else beside the others. Answers the Fields
   * section, with the reason at the field if the value is refused. An asset in the Trash is a 409.
   */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.put(Urls.CustomField.valueOfAsset.path)
  def putValue(repoId: String, assetId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val fieldId = uuidOf(json, F.FIELD_ID)
      try
        App.altitude.service.customFieldValue.addToOne(uuid(assetId), fieldId, fieldText(json, F.VALUE)): Unit
        fieldsSection(assetId)
      catch
        case ex: ValidationException if ex.errors.contains(F.VALUE) =>
          logger.debug(s"Value refused for asset [$assetId] in Custom field [$fieldId]: ${ex.errors(F.VALUE)}")
          fieldsSection(assetId, Some(fieldId -> ex.errors(F.VALUE)))
    }

  /** Removes the value. A request that names none is a 400, and never clears the field */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.delete(Urls.CustomField.valueOfAsset.path)
  def removeValue(repoId: String, assetId: String, fieldId: String, value: Option[String] = None)(using
      request: Request): Response[String] =
    answering {
      val text = value.getOrElse(throw invalid(F.VALUE, C.Msg.Err.VALUE_REQUIRED))
      App.altitude.service.customFieldValue.removeFromOne(uuid(assetId), uuid(fieldId), text): Unit
      fieldsSection(assetId)
    }

  /** Removes every value that the asset has in the field */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.delete(Urls.CustomField.valuesOfAsset.path)
  def clearValues(repoId: String, assetId: String, fieldId: String)(using request: Request): Response[String] =
    answering {
      App.altitude.service.customFieldValue.clearOne(uuid(assetId), uuid(fieldId)): Unit
      fieldsSection(assetId)
    }

  private def fieldsSection(assetId: String, refusal: Option[(String, String)] = None): Response[String] =
    val asset: Asset = App.altitude.service.asset.getById(assetId)
    htmlResponse(htmx.html.detail_panel_fields(asset, App.altitude.service.customFieldValue.getFieldsOf(assetId), refusal))

  initialize()
