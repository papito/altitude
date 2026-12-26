package altitude.core.models

case class CustomFieldForm(
    name: String,
    color: Option[String] = None,
    isMultiple: Boolean = false,
    hasPresets: Boolean = false,
    presets: List[CustomFieldForm.Row] = Nil,
    confirmedUnused: Int = 0)

object CustomFieldForm:

  case class Row(
      text: String,
      presetId: Option[String] = None,
      valueInUse: Option[String] = None,
      isDeleted: Boolean = false,
      confirmed: Int = 0)
