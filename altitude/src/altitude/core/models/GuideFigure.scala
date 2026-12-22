package altitude.core.models

/**
 * A figure of the user guide: an animated SVG per theme, `static/images/guide/<name>.<theme>.svg`, of `width` by `height` pixels.
 * `description` says what it shows; `hint` is its shortcut hint, in the form [[ShortcutKeys.hintHtml]] takes.
 */
final case class GuideFigure(name: String, description: String, width: Int, height: Int, hint: Option[String])

/** The user guide's figures in the order of their names, as `make guide-figures` lists them beside their files */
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
