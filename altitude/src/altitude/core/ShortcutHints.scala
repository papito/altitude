package altitude.core

import play.twirl.api.Html

import altitude.core.models.Shortcuts

/**
 * The keys of the request's account, as templates write them: in a hint ("Detail panel (M)"), as `kbd`s, in a guide figure's
 * hint, and as the JSON the page's key handlers read (`static/js/common/shortcuts.js`)
 */
object ShortcutHints:
  private def keys = App.altitude.service.shortcuts.ofRequest

  def text(id: String): String = Shortcuts.text(keys.keysOf(Shortcuts.of(id)))

  def html(id: String): Html = Html(keys.html(Shortcuts.of(id)))

  /** Whether the shortcut has too many keys to show on its button. Curation lists it with the key hints instead */
  def isLong(id: String): Boolean = Shortcuts.labelsOf(keys.keysOf(Shortcuts.of(id))).sizeIs > 2

  /** `html` for the shortcut's button, or nothing when the shortcut is too long */
  def onButton(id: String): Html = if isLong(id) then Html("") else html(id)

  /** `text` in the form `ShortcutKeys.hintHtml` takes */
  def hint(text: String): Html = Html(keys.hintHtml(text))

  // Inside a script element, where "</script>" would end it
  def pageJson: Html = Html(ujson.write(keys.toBrowserJson).replace("<", "\\u003c"))
