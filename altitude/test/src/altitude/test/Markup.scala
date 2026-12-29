package altitude.test

import altitude.core.models.Asset

object Markup {

  /** The text with its entities read, the ampersand's last so that no escaped entity is read as one */
  private def unescaped(text: String): String =
    List("&lt;" -> "<", "&gt;" -> ">", "&quot;" -> "\"", "&#x27;" -> "'", "&amp;" -> "&").foldLeft(text) {
      case (read, (entity, character)) => read.replace(entity, character)
    }

  /**
   * What a reader sees: the markup dropped, the white space collapsed, and none of it left before a comma, a period, a question
   * mark or a colon
   */
  def plain(html: String): String =
    unescaped(html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").replaceAll(" ([.,?:])", "$1").trim)

  /** The markup without what its templates hold, which a page does not show: a script copies it from there */
  def shown(html: String): String = html.replaceAll("(?s)<template\\b.*?</template>", "")

  /** The text of each strong element, in their order */
  def strongIn(html: String): List[String] =
    "<strong>(.*?)</strong>".r.findAllMatchIn(html).map(strong => unescaped(strong.group(1))).toList

  /** The hidden fields by name, in their order, each value as a form would send it */
  def hiddenFieldsOf(html: String): List[(String, String)] =
    """<input type="hidden" name="([^"]*)" value="([^"]*)">""".r
      .findAllMatchIn(html)
      .map(field => field.group(1) -> unescaped(field.group(2)))
      .toList

  /** A form's select of this name, whose options the readers below then read alone */
  def selectIn(html: String, name: String): String =
    val select = s"""(?s)<select [^>]*name="$name".*?</select>""".r.findFirstIn(html)
    require(select.isDefined, s"No select $name")
    select.get

  /** The values a form's select offers, in their order */
  def offeredIn(html: String): List[String] = optionsIn(html).map(_._1)

  /** The value a form's select shows when the form opens: the option marked as chosen, else the first; none with no option */
  def chosenIn(html: String): Option[String] =
    val options = optionsIn(html)
    options.find(_._2).orElse(options.headOption).map(_._1)

  /** The values a form's radios offer, in their order */
  def radiosIn(html: String): List[String] =
    """<input type="radio" [^>]*value="([^"]*)"""".r.findAllMatchIn(html).map(radio => unescaped(radio.group(1))).toList

  /** The value of each radio a form has checked, in their order */
  def checkedIn(html: String): List[String] =
    """<input type="radio" [^>]*value="([^"]*)"[^>]* checked""".r
      .findAllMatchIn(html)
      .map(radio => unescaped(radio.group(1)))
      .toList

  /** The tag of a form's first text field, whose attributes `valuesOf` reads */
  def textFieldIn(html: String): String =
    val field = """<input type="text"[^>]*>""".r.findFirstIn(html)
    require(field.isDefined, "No text field")
    field.get

  /** The errors a form shows, each as a reader sees it, in their order */
  def errorsIn(html: String): List[String] =
    """<div class="error"[^>]*>(.*?)</div>""".r.findAllMatchIn(html).map(error => plain(error.group(1))).toList

  /** What an attribute holds on each element that has it, in their order */
  def valuesOf(html: String, attribute: String): List[String] =
    s"""\\s$attribute="([^"]*)"""".r.findAllMatchIn(html).map(found => unescaped(found.group(1))).toList

  /** The first div whose opening tag starts with `opening`, to its own closing tag */
  def divIn(html: String, opening: String): String =
    require(html.contains(opening), s"No $opening")
    val fromHere = html.substring(html.indexOf(opening))
    val tags = "<div\\b|</div>".r.findAllMatchIn(fromHere).toList
    val depths = tags.scanLeft(0)((depth, tag) => if (tag.matched == "</div>") depth - 1 else depth + 1).tail
    fromHere.substring(0, tags(depths.indexOf(0)).end)

  /** The asset's cells in pages of results, in their order, each from its `id` to the next cell's or its page's end */
  def cellsOf(pages: List[String], asset: Asset): List[String] =
    for
      page <- pages
      start <- s"""<div id="asset-${asset.persistedId}"""".r.findAllMatchIn(page).map(_.start).toList
    yield
      val next = page.indexOf("""<div id="asset-""", start + 1)
      page.substring(start, if (next < 0) page.length else next)

  /** The events the Batch ops bar of a page announces its ops by, in its order: nothing else a page renders dispatches one */
  def batchEventsIn(html: String): List[String] =
    "events\\.(batch\\w+)".r.findAllMatchIn(html).map(_.group(1)).toList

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
