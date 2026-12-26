package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.App
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin

class AccountInfoController extends BaseController:

  @requireLogin()
  @cask.get(Urls.Account.infoDialog.path)
  def showDialog(repoId: String)(using request: Request): Response[String] =
    val account = RequestContext.getAccount
    val libraries =
      if account.accountType == AccountType.Admin then Nil
      else
        App.altitude.service.repository
          .getAccessibleTo(account)
          .flatMap(library => RequestContext.grants.value.get(library.persistedId).map(library -> _))
    htmlResponse(
      htmx.html.account_info_dialog(
        account,
        libraries,
        App.altitude.service.user.accountTimes(account.persistedId),
        RequestContext.sessionExpiresAt.value))

  initialize()
