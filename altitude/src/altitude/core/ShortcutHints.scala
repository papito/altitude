package altitude.core

import play.twirl.api.Html

import altitude.core.models.Shortcuts

/**
 * The keys of the request's account, as templates write them: in a hint ("Detail panel (M)"), as `kbd`s, and as the JSON the
 * page's key handlers read (`static/js/common/shortcuts.js`)
 */
object ShortcutHints:
  private def keys = App.altitude.service.shortcuts.ofRequest

  private def keysOf(id: String): String =
    keys.keysOf(Shortcuts.get(id).getOrElse(throw IllegalArgumentException(s"No shortcut [$id]")))

  def text(id: String): String = Shortcuts.text(keysOf(id))

  def html(id: String): Html = Html(Shortcuts.html(keysOf(id)))

  // Inside a script element, where "</script>" would end it
  def pageJson: Html = Html(ujson.write(keys.toBrowserJson).replace("<", "\\u003c"))
