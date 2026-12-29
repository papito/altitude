package altitude.core

enum Look(val name: String):
  case Default extends Look("default")
  case Darkroom extends Look("darkroom")
  case ContactSheet extends Look("contact-sheet")
  case Blueprint extends Look("blueprint")

  def stylesheet: Option[String] = Option.when(this != Look.Default)(s"/static/css/looks/$name.css")
