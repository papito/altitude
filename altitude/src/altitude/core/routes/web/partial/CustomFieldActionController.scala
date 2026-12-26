package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.FieldAssetsChangedException
import altitude.core.FieldLossException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldForm
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldValue
import altitude.core.models.Permission
import altitude.core.models.Preset
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.service.CustomFieldService.EditForm

object CustomFieldActionController:
  private val F = Api.Field.CustomField

  /** The most values in use that the form lists. Every save sends its rows, and those left out become Presets all the same. */
  private val MAX_VALUES_LISTED = 1000

  /**
   * The dialog of a new field, or of an edit of `opened`. `form` is as stored or as it was sent, and `openedState` is the field's
   * state when the form was opened.
   */
  final case class Dialog(
      fieldType: CustomFieldType,
      form: CustomFieldForm,
      opened: Option[EditForm] = None,
      openedState: String = "",
      choseMultiple: Boolean = false,
      loss: Option[FieldLossException] = None):

    /** What the form's script starts from (`js/alpine/components/custom-field-form.js`), but for the rows */
    def stateJson: String =
      val types = CustomFieldType.values.map {
        fieldType =>
          fieldType.dbValue -> ujson.Obj(
            "canHaveColor" -> fieldType.canHaveColor,
            "canHavePresets" -> fieldType.canHavePresets,
            "canBeMultiple" -> fieldType.canBeMultiple,
            "isMultipleByDefault" -> fieldType.isMultipleByDefault
          )
      }
      ujson.write(
        ujson.Obj(
          "type" -> fieldType.dbValue,
          F.IS_MULTIPLE -> form.isMultiple,
          F.CHOSE_MULTIPLE -> choseMultiple,
          F.HAS_PRESETS -> form.hasPresets,
          F.CONFIRMED_UNUSED -> loss.fold(0)(_.unusedPresets),
          "asksLoss" -> loss.isDefined,
          "types" -> ujson.Obj.from(types)
        ))

    def hadPresets: Boolean = opened.exists(_.field.hasPresets)

    /** Each stored Preset with how many assets have it, by its ID */
    private lazy val stored: Map[String, (Preset, Int)] =
      opened.toList.flatMap(_.presets).map((preset, count) => preset.persistedId -> (preset, count)).toMap

    /** How many assets have the Preset, where the row is of a stored one */
    def assetsOf(row: CustomFieldForm.Row): Option[Int] = row.presetId.flatMap(stored.get).map((_, count) => count)

    /** The values that the save would take from assets, each with the number of assets */
    def lostValues: List[(FieldValue, Int)] =
      loss.toList.flatMap(_.assetCounts.toList.sortBy(_._1)).map {
        (place, count) =>
          val row = form.presets(place)
          val preset = row.presetId.flatMap(stored.get).map((preset, _) => preset.value)
          preset.getOrElse(FieldValue.read(fieldType, row.valueInUse.getOrElse(row.text))) -> count
      }

  object Dialog:
    def ofField(opened: EditForm): Dialog =
      val field = opened.field
      val rows = opened.presets.map((preset, _) => CustomFieldForm.Row(preset.value.plain, presetId = preset.id))
      val form = CustomFieldForm(field.name, field.color.map(_.dbValue), field.isMultiple, field.hasPresets, rows)
      Dialog(field.fieldType, form, Some(opened), opened.state)

  /** The form as its script sends it: each switch as the text "true" or "false", and the rows as the text of a JSON array */
  private def formSentIn(json: ujson.Obj): CustomFieldForm =
    def text(obj: ujson.Obj, field: String): Option[String] = obj.value.get(field).flatMap(_.strOpt).filter(_.nonEmpty)
    def isOn(field: String): Boolean = text(json, field).contains("true")
    def malformed = ValidationException(C.Msg.Err.MALFORMED_JSON)

    val rows =
      try ujson.read(text(json, F.PRESETS).getOrElse("[]")).arrOpt.getOrElse(throw malformed)
      catch case _: ujson.ParsingFailedException => throw malformed
    CustomFieldForm(
      name = text(json, F.NAME).getOrElse(""),
      color = text(json, F.COLOR),
      isMultiple = isOn(F.IS_MULTIPLE),
      hasPresets = isOn(F.HAS_PRESETS),
      presets = rows.toList.map {
        case row: ujson.Obj =>
          CustomFieldForm.Row(
            text = text(row, F.TEXT).getOrElse(""),
            presetId = text(row, F.PRESET_ID).map(uuid),
            valueInUse = text(row, F.VALUE_IN_USE),
            isDeleted = row.value.get(F.IS_DELETED).flatMap(_.boolOpt).contains(true),
            confirmed = row.value.get(F.CONFIRMED).flatMap(_.numOpt).fold(0)(_.toInt)
          )
        case _ => throw malformed
      },
      confirmedUnused = text(json, F.CONFIRMED_UNUSED).flatMap(_.toIntOption).getOrElse(0)
    )

  def list: Html = htmx.html.custom_field_list(App.altitude.service.customField.getOverview)

/**
 * The dialogs and the list of the Custom fields page, the explorer's Fields tab, the values of one asset, and the values to pick
 * from in a field elsewhere
 */
class CustomFieldActionController extends BaseController:
  import CustomFieldActionController.*

  private def fields = App.altitude.service.customField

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
      htmlResponse(htmx.html.custom_field_options(fields.getOptions(uuid(fieldId), q)))
    }

  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.get(Urls.CustomField.list.path)
  def htmxList(repoId: String)(using request: Request): Response[String] =
    htmlResponse(CustomFieldActionController.list)

  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.get(Urls.CustomField.addDialog.path)
  def showAddDialog(repoId: String)(using request: Request): Response[String] =
    val fieldType = CustomFieldType.Keyword
    htmlResponse(htmx.html.custom_field_form(Dialog(fieldType, CustomFieldForm("", isMultiple = fieldType.isMultipleByDefault))))

  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.post(Urls.CustomField.add.path)
  def htmxAdd(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val fieldType = CustomFieldType
        .fromDbValue(fieldText(json, F.TYPE))
        .getOrElse(throw invalid(F.TYPE, C.Msg.Err.CHOICE_UNKNOWN))
      val form = formSentIn(json)
      saving(Dialog(fieldType, form, choseMultiple = fieldText(json, F.CHOSE_MULTIPLE) == "true")) {
        saved(fields.addForm(fieldType, form), "added")
      }
    }

  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.get(Urls.CustomField.editDialog.path)
  def showEditDialog(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.custom_field_form(Dialog.ofField(fields.openForEdit(uuid(id)))))
    }

  /** The rows that the form gets as its switch turns Presets on: one for each value that would become a Preset, or their number */
  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.get(Urls.CustomField.valuesInUse.path)
  def valuesInUse(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      val values = fields.getValuesInUse(uuid(id))
      val isListed = values.size <= MAX_VALUES_LISTED
      val rows = if isListed then values.map(_.plain).map(text => CustomFieldForm.Row(text, valueInUse = Some(text))) else Nil
      htmlResponse(htmx.html.custom_field_presets(rows, unlisted = if isListed then 0 else values.size))
    }

  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.put(Urls.CustomField.edit.path)
  def htmxEdit(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val id = uuidOf(json, F.ID)
      val opened = fields.openForEdit(id)
      val form = formSentIn(json)
      val openedState = fieldText(json, F.OPENED_STATE)
      saving(Dialog(opened.field.fieldType, form, Some(opened), openedState)) {
        saved(fields.saveForm(id, openedState, form), "saved")
      }
    }

  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.get(Urls.CustomField.deleteDialog.path)
  def showDeleteDialog(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      htmlResponse(deleteDialog(fields.openForEdit(uuid(id)), fields.countAssets(id)))
    }

  /** Answers the dialog again if the number of assets is no longer the one that it showed */
  @requireLogin()
  @requirePermission(Permission.ManageMetadata)
  @cask.delete(Urls.CustomField.delete.path)
  def htmxDelete(repoId: String, id: String, confirmed: Int)(using request: Request): Response[String] =
    answering {
      val opened = fields.openForEdit(uuid(id))
      try
        fields.delete(id, confirmed)
        saved(opened.field, "deleted")
      catch
        case ex: FieldAssetsChangedException =>
          dialogFormValidationResponse(deleteDialog(opened, ex.assetCount, hasChanged = true))
    }

  private def deleteDialog(opened: EditForm, assets: Int, hasChanged: Boolean = false): Html =
    htmx.html.delete_custom_field_dialog(opened.field, opened.presets.size, assets, hasChanged)

  private def saved(field: CustomField, what: String): Response[String] =
    dialogSuccessResponse(ujson.Obj("message" -> s"Custom field ${field.name} $what"))

  /** Runs the save, or answers the form again: with the reasons it was refused for, or with what it would lose */
  private def saving(dialog: Dialog)(save: => Response[String]): Response[String] =
    submitting(
      htmx.html.custom_field_form(dialog, _),
      taken = Some(F.NAME -> C.Msg.Err.FIELD_NAME_EXISTS),
      refusedAt = Some(F.OPENED_STATE)) {
      try save
      catch
        case loss: FieldLossException =>
          dialogFormValidationResponse(htmx.html.custom_field_form(dialog.copy(loss = Some(loss))))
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
