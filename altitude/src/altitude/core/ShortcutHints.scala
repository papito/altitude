package altitude.core

import play.twirl.api.Html

import altitude.core.models.Shortcuts

object ShortcutHints:
  private def keys = App.altitude.service.shortcuts.ofRequest

  def text(id: String): String = Shortcuts.text(keys.keysOf(Shortcuts.of(id)))

  def html(id: String): Html = Html(keys.html(Shortcuts.of(id)))

  def isLong(id: String): Boolean = Shortcuts.labelsOf(keys.keysOf(Shortcuts.of(id))).sizeIs > 2

  def onButton(id: String): Html = if isLong(id) then Html("") else html(id)

  def hint(text: String): Html = Html(keys.hintHtml(text))

  // In a script element, `</script>` inside a JSON string would end the script.
  def pageJson: Html = Html(ujson.write(keys.toBrowserJson).replace("<", "\\u003c"))
