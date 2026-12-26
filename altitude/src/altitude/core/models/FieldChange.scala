package altitude.core.models

/**
 * What a change of many assets does in one Custom field, its values as text. `Add` puts them beside the values that an asset has
 * or, in a field of one value, in place of the old one. In a field that uses Presets, each of `newPresets` that is not a Preset
 * yet becomes one. `Clear` removes every value, and has no `values`.
 */
case class FieldChange(fieldId: String, action: FieldChange.Action, values: Seq[String] = Nil, newPresets: Seq[String] = Nil)

object FieldChange:
  enum Action(val apiValue: String):
    case Add extends Action("add")
    case Remove extends Action("remove")
    case Clear extends Action("clear")

  object Action:
    def fromApiValue(value: String): Option[Action] = values.find(_.apiValue == value)
