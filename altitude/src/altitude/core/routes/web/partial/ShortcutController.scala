package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import org.slf4j.Logger

import altitude.core.Api
import altitude.core.App
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.Shortcut
import altitude.core.models.ShortcutChange
import altitude.core.models.Shortcuts
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin

/**
 * The account's keyboard shortcuts on User Preferences: the list, the Change shortcut dialog, a change, a reset, and Reset all.
 * The routes name no Library, since the shortcuts are the account's. A success answers the snackbar's words, and the page reads
 * the list again.
 */
class ShortcutController(using logger: Logger) extends BaseController:
  private def service = App.altitude.service.shortcuts
  private def accountId = RequestContext.getAccount.persistedId

  @requireLogin()
  @cask.get(Urls.Account.shortcuts.path)
  def showList()(using request: Request): Response[String] =
    htmlResponse(htmx.html.shortcut_list(service.keysOf(accountId)))

  /** The editor; `keys` opens it on those keys as pressed, as a reset of a default another shortcut has by now does */
  @requireLogin()
  @cask.get(Urls.Account.shortcutDialog.path)
  def showDialog(shortcut: String, keys: Option[String] = None)(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.change_shortcut_dialog(shortcutOf(shortcut), service.keysOf(accountId), keys, None))
    }

  /** A refusal answers the editor again on the keys sent, with what has them now */
  @requireLogin()
  @cask.put(Urls.Account.changeShortcut.path)
  def htmxChange()(using request: Request): Response[String] =
    answering {
      val (shortcut, keys) = (shortcutOf(field(Api.Field.Shortcut.SHORTCUT)), field(Api.Field.Shortcut.KEYS))
      try changed(shortcut, service.change(accountId, shortcut.id, keys))
      catch
        case ex: ValidationException =>
          dialogFormValidationResponse(
            "<!doctype html>" + htmx.html.change_shortcut_dialog(shortcut, service.keysOf(accountId), Some(keys), Some(ex.message)))
    }

  /** A default another shortcut has by now is refused with a 409 that names it */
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
