package altitude.core.routes

import altitude.core.Api
import altitude.core.ValidationException
import altitude.core.models.FieldChange
import altitude.core.models.FieldChange.Action

/**
 * The rows of the dialog that changes Custom fields, as its form sends them: `Api.Field.CustomField.CHANGES`, the text of a JSON
 * array with an object for each field that is changed. A row's `typed` is what its text field has, which can be a new Preset,
 * apart from the values that were picked.
 */
object FieldChangeForm:
  case class Row(fieldId: String, action: Action, values: Seq[String] = Nil, typed: String = ""):
    def change: FieldChange =
      val more = Option.when(!typed.isBlank)(typed).toSeq
      if action == Action.Add then FieldChange(fieldId, action, values, newPresets = more)
      else FieldChange(fieldId, action, values ++ more)

  /**
   * The rows of a submitted form: at least one, and each of a different field. The dialog sends nothing else, so the rest is
   * refused.
   */
  def rowsIn(form: ujson.Obj): List[Row] =
    val name = Api.Field.CustomField.CHANGES
    def refuse() = throw ValidationException(s"$name is missing or malformed")

    def rowOf(json: ujson.Value): Row =
      val fields = json.objOpt.getOrElse(refuse())
      def text(field: String): Option[String] = fields.get(field).map(_.strOpt.getOrElse(refuse()))
      Row(
        BaseController.uuid(text(Api.Field.CustomField.FIELD_ID).getOrElse(refuse())),
        text(Api.Field.CustomField.ACTION).flatMap(Action.fromApiValue).getOrElse(refuse()),
        fields.get(Api.Field.CustomField.VALUES).toSeq.flatMap(_.arrOpt.getOrElse(refuse())).map(_.strOpt.getOrElse(refuse())),
        text(Api.Field.CustomField.TYPED).getOrElse("")
      )

    val submitted = form.value.get(name).flatMap(_.strOpt).getOrElse(refuse())
    val json =
      try ujson.read(submitted)
      catch case _: ujson.ParsingFailedException => refuse()
    val rows = json.arrOpt.getOrElse(refuse()).toList.map(rowOf)
    if rows.isEmpty || rows.distinctBy(_.fieldId).size < rows.size then refuse()
    rows
