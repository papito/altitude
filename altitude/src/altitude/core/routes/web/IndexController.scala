package altitude.core.routes.web

import cask.Request
import cask.model.Response
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.Feature
import altitude.core.models.User
import altitude.core.routes.decorators.authenticate
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.renewedCookies
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.visibleOnly

class IndexController extends cask.Routes:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  @cask.get(Urls.Page.home.path)
  def index()(request: Request): cask.Response[String] =
    if !App.altitude.isInitialized then
      logger.warn("App is not initialized, redirecting to setup")
      return Response("", 302, Seq("Location" -> Urls.Page.setup()), Nil)

    authenticate(request) match
      case Right(login) =>
        logger.debug(s"User authenticated: ${login.claims.account.persistedId}")
        val answer = landing(login.claims.account)
        answer.copy(cookies = answer.cookies ++ renewedCookies(login))
      case Left(noLogin) => Response("", 302, Seq("Location" -> Urls.Session.login()), noLogin.cookies)

  /** Redirects to the Library `user` lands in; a user who can see none gets a plain-text 404, as for a foreign Library */
  private def landing(user: User): cask.Response[String] =
    App.altitude.service.repository.landingRepositoryOf(user) match
      case Some(repo) => Response("", 302, Seq("Location" -> Urls.Page.library(repo.persistedId)), Nil)
      case None =>
        logger.info(s"User [${user.persistedId}] can see no library to land in")
        cask.Response(Const.Msg.Err.NO_LIBRARY, 404, Seq(("Content-Type", "text/plain")))

  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.library.path)
  def repositoryView(
      repoId: String,
      view: Option[String] = None,
      personId: Option[String] = None,
      folderId: Option[String] = None,
      params: cask.QueryParams /* allow unknown params */ ): cask.Response[String] =
    if !App.altitude.isInitialized then
      logger.warn("App is not initialized, redirecting to setup")
      Response("", 302, Seq("Location" -> Urls.Page.setup()), Nil)
    else
      val shown = view.getOrElse(Const.Search.View.DEFAULT)
      if shown == Const.Search.View.TRIAGE && !App.altitude.settings.library.has(Feature.Triage) then
        return Response("", 302, Seq("Location" -> Urls.Page.library()), Nil)
      // The client seeds its search from the address, so a view the account may not see is refused here
      val triaged = params.value.get(Api.Field.Search.TRIAGED).flatMap(_.headOption).flatMap(_.toBooleanOption)
      refusedView(shown, triaged).getOrElse(mainPage(shown))

  /**
   * The address of one asset: the main page, on which the client opens Asset detail for the asset in the path
   * (js/search-results/detail-url.js). An asset the account may not open is a 404 before any page is rendered.
   */
  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.asset.path)
  def assetView(repoId: String, assetId: String, params: cask.QueryParams /* allow unknown params */ ): cask.Response[String] =
    val visible =
      try
        visibleOnly(App.altitude.service.asset.getById(assetId)): Unit
        true
      catch case _: NotFoundException => false
    if visible then mainPage(Const.Search.View.DEFAULT)
    else cask.Response("Asset not found", 404, Seq(("Content-Type", "text/plain")))

  private def mainPage(view: String): cask.Response[String] =
    val files = App.altitude.service.fileStores.stateOf(RequestContext.getRepository)
    val payload = "<!doctype html>" + html.index(stats = App.altitude.service.stats.getStats, current = view, files = files)
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  initialize()
