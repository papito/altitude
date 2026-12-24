package altitude.core.routes.web

import cask.Request
import cask.endpoints.WebsocketResult
import cask.model.Response
import play.twirl.api.Html

import altitude.core.Const
import altitude.core.Urls
import altitude.core.actors.MigrationWsActor
import altitude.core.models.MigrationState
import altitude.core.routes.BaseController
import altitude.core.routes.MigrationSocket
import altitude.core.routes.decorators.formPost
import altitude.core.routes.decorators.isApiRequest
import altitude.core.service.UserService

/**
 * The migration page, its Start form and its feed (`MigrationApp`)
 *
 * @param adminOf
 *   the ID of the active Admin with this username or email address and this password
 * @param needsBackup
 *   whether an Admin must confirm a backup before the Migration begins
 * @param assets
 *   the number of assets
 * @param approve
 *   lets the Migration begin, or go on after a failure; returns whether it was waiting
 * @param tellFeed
 *   tells the actor of the feed
 */
class MigrationController(
    adminOf: (String, String) => Option[String],
    needsBackup: Boolean,
    assets: Long,
    state: () => MigrationState,
    approve: () => Boolean,
    tellFeed: MigrationWsActor.Command => Unit)
  extends BaseController:

  /** False once the Migration has begun: a backup made after a failure would hold a half-changed database */
  private def asksForBackup: Boolean = needsBackup && state() == MigrationState.Waiting

  private def page(login: String = "", hasBackup: Boolean = false, error: Option[String] = None): Html =
    html.migration(state(), assets, needsBackup, login, hasBackup, error)

  /**
   * The answer to a request for the app, which has not started. A page is answered at its own address, so that a reload opens it
   * once the app has started.
   */
  def unavailable(request: Request): Response[String] =
    if isApiRequest(request) then jsonError(Const.Msg.Err.UPGRADING, 503)
    else htmlResponse(page()).copy(statusCode = 503)

  /** Leads back to the page. If a Migration already runs, this checks and changes nothing. */
  @formPost(Urls.Migration.start.path)
  def start(request: Request, login: String, password: String, hasBackup: Boolean = false): Response[String] =
    def refused(error: String, statusCode: Int) =
      htmlResponse(page(login, hasBackup, Some(error))).copy(statusCode = statusCode)
    def toPage = cask.Response("", 302, Seq("Location" -> Urls.Page.home()))

    if !state().awaitsAdmin then toPage
    else if asksForBackup && !hasBackup then refused(Const.Msg.Err.BACKUP_NOT_CONFIRMED, 400)
    else
      adminOf(login, password) match
        case Some(id) =>
          if approve() then logger.info(s"Account [$id] started the Migration of the database")
          toPage
        case None =>
          val client = BaseController.clientIpOf(request).getOrElse("unknown")
          logger.warn(s"Refused to start the Migration for [${UserService.printableLogin(login)}] from [$client]")
          refused(Const.Msg.Err.UPGRADE_REFUSED, 401)

  /**
   * The migration feed, for anyone who can open the page. There is none once the Migration has ended, as its actor stops before
   * the app is served. The page then asks the health check.
   */
  @cask.websocket(Urls.Migration.feed.path)
  def feed(request: Request): WebsocketResult =
    def hasEnded = state() == MigrationState.Starting

    refusedOrigin("a migration", request).getOrElse {
      if hasEnded then WebsocketResult.Response(textError(Const.Msg.Err.UPGRADING, 503))
      else
        MigrationSocket.accept(
          opened = socket =>
            tellFeed(MigrationWsActor.AddClient(socket))
            // The Migration may have ended since the check above, and its actor, which closes the sockets, with it
            if hasEnded then socket.close()
          ,
          closed = socket => tellFeed(MigrationWsActor.RemoveClient(socket))
        )
    }

  initialize()
