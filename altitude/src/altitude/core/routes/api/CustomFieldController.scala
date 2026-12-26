package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.models.FieldChange
import altitude.core.models.OfferedField
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class CustomFieldController extends BaseController:
  private val prefix = "api/custom-field"

  /** The rows of the explorer's Fields tab. Only `triaged=true` counts triaged assets, as it lists the Triaged Locations. */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.get(f"/$prefix/r/:repoId/list")
  def getFieldList(repoId: String, triaged: Option[Boolean] = None)(using request: Request): Response[String] =
    val fields = App.altitude.service.customFieldValue.getOffered(countTriaged = triaged.contains(true))
    jsonResponse(ujson.Arr.from(fields.map(toJson)))

  /** Gives one value to assets: a Preset where the field uses Presets, never a new one */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.put(f"/$prefix/r/:repoId/values")
  def giveValue(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val json = unscrubbedJson.get
      val change = FieldChange(
        uuidOf(json, Api.Field.CustomField.FIELD_ID),
        FieldChange.Action.Add,
        Seq(fieldText(json, Api.Field.CustomField.VALUE)))
      val done = App.altitude.service.customFieldValue.change(uuidsOf(json, Api.Field.ASSET_IDS), Seq(change))
      val answer = ujson.Obj("changed" -> done.changed, "replaced" -> done.replaced)
      jsonResponse(done.undoable.fold(answer)(withUndo(answer, _)))
    }

  private def toJson(offered: OfferedField): ujson.Obj =
    val field = offered.field
    ujson.Obj(
      "id" -> field.persistedId,
      "name" -> field.name,
      "color" -> field.color.map(color => ujson.Str(color.dbValue)).getOrElse(ujson.Null),
      "isMultiple" -> field.isMultiple,
      "takesAnyValue" -> field.takesAnyValue,
      "values" -> offered.values.map {
        value =>
          ujson.Obj(
            "id" -> value.id,
            "value" -> value.value.plain,
            "label" -> value.value.shown,
            "numOfAssets" -> value.numOfAssets
          )
      }
    )

  initialize()
