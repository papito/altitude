package altitude.test

/** What a test reads out of rendered markup */
object Markup {

  /** The text with its entities read, the ampersand's last so that no escaped entity is read as one */
  private def unescaped(text: String): String =
    List("&lt;" -> "<", "&gt;" -> ">", "&quot;" -> "\"", "&#x27;" -> "'", "&amp;" -> "&").foldLeft(text) {
      case (read, (entity, character)) => read.replace(entity, character)
    }

  /**
   * What a reader sees: the markup dropped, the white space collapsed, and none of it left before a comma, a period or a question
   * mark
   */
  def plain(html: String): String =
    unescaped(html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").replaceAll(" ([.,?])", "$1").trim)

  /** The text of each strong element, in their order */
  def strongIn(html: String): List[String] =
    "<strong>(.*?)</strong>".r.findAllMatchIn(html).map(strong => unescaped(strong.group(1))).toList

  /** The hidden fields by name, in their order, each value as a form would send it */
  def hiddenFieldsOf(html: String): List[(String, String)] =
    """<input type="hidden" name="([^"]*)" value="([^"]*)">""".r
      .findAllMatchIn(html)
      .map(field => field.group(1) -> unescaped(field.group(2)))
      .toList

  /** The values a form's select offers, in their order */
  def offeredIn(html: String): List[String] = optionsIn(html).map(_._1)

  /** The value a form's select shows when the form opens: the option marked as chosen, else the first; none with no option */
  def chosenIn(html: String): Option[String] =
    val options = optionsIn(html)
    options.find(_._2).orElse(options.headOption).map(_._1)

  /** Each option's value, and whether it is marked as chosen */
  private def optionsIn(html: String): List[(String, Boolean)] =
    """<option value="([^"]*)"([^>]*)>""".r
      .findAllMatchIn(html)
      .map(option => unescaped(option.group(1)) -> option.group(2).endsWith(" selected"))
      .toList

  /** Whether a dialog has the page search again once it closes, as one with nothing to act on does */
  def searchesAgain(html: String): Boolean = html.contains("""data-app-dialog-search-again="true"""")

  /** The JSON of a dialog's declared success detail, when it has one */
  def successDetailOf(html: String): Option[ujson.Value] =
    "data-app-success-detail='([^']*)'".r.findFirstMatchIn(html).map(found => ujson.read(unescaped(found.group(1))))
}
