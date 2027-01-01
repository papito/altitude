package altitude.core.routes.web

import cask.model.Response

import altitude.core.App
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.HelpPage
import altitude.core.models.HelpPages
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireLogin

class HelpController extends BaseController:

  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.help.path)
  def help(repoId: String): Response[String] = show(HelpPages.readableBy(reader).head)

  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.helpPage.path)
  def helpPage(repoId: String, page: String): Response[String] =
    answering(show(HelpPages.find(page, reader).getOrElse(throw NotFoundException("No such Help page for this account"))))

  private def reader: AccountType = RequestContext.getAccount.accountType

  private def show(page: HelpPage): Response[String] =
    val (previous, next) = HelpPages.neighborsOf(page, reader)
    htmlResponse(html.help(App.altitude.service.stats.getStats, page, HelpPages.readableBy(reader), previous, next))

  initialize()
