package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.RequestContext
import altitude.core.models.FieldChange
import altitude.core.models.OfferedField
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class CustomFieldController extends BaseController:
  private val prefix = "api/custom-field"

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/list")
  def getFieldList(repoId: String, params: cask.QueryParams): Response[String] =
    val scope = searchNamedIn(params, json = true) match
      case Left(refusal) => return refusal
      case Right(scope) => scope
    val offered = App.altitude.service.customFieldValue.getOffered(Option.when(scope.description.isEmpty)(scope.query))
    val listed = if RequestContext.holds(Permission.EditMetadata) then offered else offered.filter(_.values.nonEmpty)
    jsonResponse(ujson.Arr.from(listed.map(toJson)))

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
            "numOfAssets" -> value.numOfAssets.map(ujson.Num(_)).getOrElse(ujson.Null)
          )
      }
    )

  initialize()
