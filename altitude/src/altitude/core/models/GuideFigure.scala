package altitude.core.models

final case class GuideFigure(name: String, description: String, width: Int, height: Int, hint: Option[String])

object GuideFigures:
  private val MANIFEST = "static/images/guide/figures.json"

  lazy val all: List[GuideFigure] =
    val manifest = Option(getClass.getClassLoader.getResourceAsStream(MANIFEST))
      .getOrElse(throw IllegalStateException(s"No $MANIFEST among the resources"))
    try
      ujson.read(manifest).obj.toList.map {
        (name, figure) =>
          GuideFigure(
            name,
            figure("description").str,
            figure("width").num.toInt,
            figure("height").num.toInt,
            figure.obj.get("hint").map(_.str))
      }
    finally manifest.close()

  def of(name: String): GuideFigure =
    all.find(_.name == name).getOrElse(throw IllegalArgumentException(s"No guide figure [$name]"))
