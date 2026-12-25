package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.web.SessionController

/** Changing one's own password. The routes name no Library, since a password is the account's. */
class OwnPasswordController extends BaseController:
  @requireLogin()
  @cask.get(Urls.Account.passwordDialog.path)
  def showDialog()(using request: Request): Response[String] =
    htmlResponse(htmx.html.own_password_dialog())

  /** Ends every session of the account; the browser that made the change goes on in a new one */
  @requireLogin()
  @cask.put(Urls.Account.password.path)
  def htmxChange()(using request: Request): Response[String] =
    answering {
      val account = RequestContext.getAccount
      val json = unscrubbedJson.get
      def text(field: String) = fieldText(json, field)
      val (current, chosen, repeated) =
        (text(Api.Field.User.CURRENT_PASSWORD), text(Api.Field.User.NEW_PASSWORD), text(Api.Field.User.NEW_PASSWORD2))

      submitting(
        htmx.html.own_password_dialog(_),
        fieldOf = Map(
          FieldConst.User.CURRENT_PASSWORD -> Api.Field.User.CURRENT_PASSWORD,
          FieldConst.User.PASSWORD -> Api.Field.User.NEW_PASSWORD)
      ) {
        if chosen != repeated then throw invalid(Api.Field.User.NEW_PASSWORD2, C.Msg.Err.PASSWORDS_DO_NOT_MATCH)
        val (token, expiresAt) = App.altitude.service.user
          .changeOwnPassword(account.persistedId, current, chosen, clientIp = BaseController.clientIpOf(request))
        logger.info(s"Account [${account.persistedId}] changed its password")
        dialogSuccessResponse(ujson.Obj("message" -> "Your password has been changed."))
          .copy(cookies = Seq(SessionController.authCookie(token, expiresAt)))
      }
    }

  initialize()
