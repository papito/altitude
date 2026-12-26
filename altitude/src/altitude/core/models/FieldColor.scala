package altitude.core.models

enum FieldColor(val dbValue: String):
  case Red extends FieldColor("red")
  case Orange extends FieldColor("orange")
  case Yellow extends FieldColor("yellow")
  case Green extends FieldColor("green")
  case Teal extends FieldColor("teal")
  case Blue extends FieldColor("blue")
  case Purple extends FieldColor("purple")
  case Pink extends FieldColor("pink")

object FieldColor:
  def fromDbValue(value: String): Option[FieldColor] = values.find(_.dbValue == value)
