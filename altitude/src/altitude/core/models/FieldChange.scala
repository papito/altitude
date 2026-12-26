package altitude.core.models

case class FieldChange(fieldId: String, action: FieldChange.Action, values: Seq[String] = Nil, newPresets: Seq[String] = Nil)

object FieldChange:
  enum Action(val apiValue: String):
    case Add extends Action("add")
    case Remove extends Action("remove")
    case Clear extends Action("clear")

  object Action:
    def fromApiValue(value: String): Option[Action] = values.find(_.apiValue == value)
