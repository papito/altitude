package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.Shortcut
import altitude.core.models.ShortcutChange
import altitude.core.models.Shortcuts
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin

class ShortcutController extends BaseController:
  private def service = App.altitude.service.shortcuts
  private def accountId = RequestContext.getAccount.persistedId

  @requireLogin()
  @cask.get(Urls.Account.shortcuts.path)
  def showList()(using request: Request): Response[String] =
    htmlResponse(htmx.html.shortcut_list(service.keysOf(accountId)))

  @requireLogin()
  @cask.get(Urls.Account.shortcutDialog.path)
  def showDialog(shortcut: String, keys: Option[String] = None)(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.change_shortcut_dialog(shortcutOf(shortcut), service.keysOf(accountId), keys, None))
    }

  @requireLogin()
  @cask.put(Urls.Account.changeShortcut.path)
  def htmxChange()(using request: Request): Response[String] =
    answering {
      val (shortcut, keys) = (shortcutOf(field(Api.Field.Shortcut.SHORTCUT)), field(Api.Field.Shortcut.KEYS))
      submitting(
        errors =>
          htmx.html.change_shortcut_dialog(shortcut, service.keysOf(accountId), Some(keys), Some(errors.values.mkString(" ")))) {
        changed(shortcut, service.change(accountId, shortcut.id, keys))
      }
    }

  @requireLogin()
  @cask.put(Urls.Account.resetShortcut.path)
  def htmxReset()(using request: Request): Response[String] =
    answering {
      val shortcut = shortcutOf(field(Api.Field.Shortcut.SHORTCUT))
      changed(shortcut, service.reset(accountId, shortcut.id))
    }

  @requireLogin()
  @cask.get(Urls.Account.resetShortcutsDialog.path)
  def showResetAllDialog()(using request: Request): Response[String] =
    htmlResponse(htmx.html.reset_shortcuts_dialog())

  @requireLogin()
  @cask.delete(Urls.Account.shortcuts.path)
  def htmxResetAll()(using request: Request): Response[String] =
    answering {
      service.resetAll(accountId)
      dialogSuccessResponse(ujson.Obj(Api.Field.Shortcut.MESSAGE -> "All shortcuts reset."))
    }

  private def field(name: String)(using request: Request): String =
    unscrubbedJson.flatMap(_.value.get(name)).flatMap(_.strOpt).getOrElse("")

  private def shortcutOf(id: String): Shortcut =
    Shortcuts.get(id).getOrElse(throw NotFoundException.forUser("No such shortcut"))

  private def changed(shortcut: Shortcut, outcome: ShortcutChange): Response[String] =
    dialogSuccessResponse(ujson.Obj(Api.Field.Shortcut.MESSAGE -> outcome.message, Api.Field.Shortcut.SHORTCUT -> shortcut.id))

  initialize()
