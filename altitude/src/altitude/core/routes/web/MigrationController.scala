package altitude.core.routes.web

import cask.Request
import cask.model.Response

import altitude.core.Const
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.formPost
import altitude.core.routes.decorators.isApiRequest
import altitude.core.service.UserService

/**
 * The migration page and its Start form (`MigrationApp`)
 *
 * @param adminOf
 *   the ID of the active Admin with this username or email address and this password
 * @param isWaiting
 *   whether the Migration waits for an Admin
 * @param asksForBackup
 *   whether the form asks for a confirmed backup
 * @param approve
 *   lets the Migration begin, or go on after a failure; returns whether it was waiting
 */
class MigrationController(
    adminOf: (String, String) => Option[String],
    isWaiting: () => Boolean,
    asksForBackup: () => Boolean,
    approve: () => Boolean)
  extends BaseController:

  /**
   * The answer to a request for the app, which has not started. A page is answered at its own address, so that a reload opens it
   * once the app has started.
   */
  def unavailable(request: Request): Response[String] =
    if isApiRequest(request) then jsonError(Const.Msg.Err.UPGRADING, 503)
    else htmlResponse(html.migration(asksForBackup())).copy(statusCode = 503)

  /** Leads back to the page. If a Migration already runs, this checks and changes nothing. */
  @formPost(Urls.Migration.start.path)
  def start(request: Request, login: String, password: String, hasBackup: Boolean = false): Response[String] =
    def refused(error: String, statusCode: Int) =
      htmlResponse(html.migration(asksForBackup(), login, hasBackup, Some(error))).copy(statusCode = statusCode)
    def page = cask.Response("", 302, Seq("Location" -> Urls.Page.home()))

    if !isWaiting() then page
    else if asksForBackup() && !hasBackup then refused(Const.Msg.Err.BACKUP_NOT_CONFIRMED, 400)
    else
      adminOf(login, password) match
        case Some(id) =>
          if approve() then logger.info(s"Account [$id] started the Migration of the database")
          page
        case None =>
          val client = BaseController.clientIpOf(request).getOrElse("unknown")
          logger.warn(s"Refused to start the Migration for [${UserService.printableLogin(login)}] from [$client]")
          refused(Const.Msg.Err.UPGRADE_REFUSED, 401)

  initialize()
