package altitude.core

enum Look(val name: String, val hasLightScheme: Boolean = false):
  case Default extends Look("default", hasLightScheme = true)
  case Graphite extends Look("graphite")
  case Darkroom extends Look("darkroom")
  case ContactSheet extends Look("contact-sheet")
  case Blueprint extends Look("blueprint")

  def stylesheet: Option[String] = Option.when(this != Look.Default)(s"/static/css/looks/$name.css")
