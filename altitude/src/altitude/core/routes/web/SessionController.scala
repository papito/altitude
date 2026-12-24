package altitude.core.routes.web

import cask.Request
import cask.model.Cookie
import java.time.Duration
import java.time.Instant
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.formPost
import altitude.core.service.UserService

object SessionController:
  val AUTH_COOKIE_NAME = "auth_token"

  /**
   * The session cookie of `token`, kept until `expiresAt`; every session cookie is built here so all share its attributes.
   * `Secure` follows `server.secure_cookies`, as does the cookie that clears it: over plain HTTP a browser keeps a `Secure`
   * cookie on localhost alone, and takes none that would replace or clear it.
   */
  def authCookie(token: String, expiresAt: Instant, secure: Boolean = App.altitude.secureCookies): Cookie =
    Cookie(
      name = AUTH_COOKIE_NAME,
      value = token,
      path = "/",
      maxAge = math.max(0L, Duration.between(Instant.now, expiresAt).getSeconds).toInt,
      httpOnly = true,
      secure = secure,
      sameSite = "Strict"
    )

  def clearedAuthCookie: Cookie = authCookie("", Instant.EPOCH)

  /**
   * Whether a redirect URL is a same-site relative path, which prevents an open redirect. A browser drops a tab or a line break
   * from a URL, so `/<tab>/evil.com` would be another host; no control character is let through.
   */
  def isValidRedirectUrl(url: String): Boolean =
    url.nonEmpty &&
      url.startsWith("/") &&
      !url.startsWith("//") &&
      !url.contains("://") &&
      !url.contains("\\") &&
      !url.exists(_.isControl)

class SessionController extends cask.Routes:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  @cask.get(Urls.Session.login.path)
  def loginPage(redirect: Option[String] = None): cask.Response[String] =
    val payload = "<!doctype html>" + html.login(redirect)
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  /**
   * The login is a username or an email address. A body that is no form is a bare 400, and one larger than a form may be is
   * refused before it is read into memory (`decorators.formPost`).
   */
  @formPost(Urls.Session.login.path)
  def doLogin(login: String, password: String, redirect: Option[String] = None)(using request: Request): cask.Response[String] =
    logger.trace(s"Login attempt for [${UserService.printableLogin(login)}]")
    val clientIp = BaseController.clientIpOf(request)

    App.altitude.service.user.loginAndSetUser(login, password, clientIp) match {
      case Some((user, token, expiresAt)) =>
        logger.debug(s"Account [${user.persistedId}] logged in")

        // Without a valid redirect, the Library the user lands in; `/` tells a user who can see none so. The form's parser has
        // decoded the field, so what is left encoded belongs to the page's own query
        val redirectUrl = redirect
          .filter(SessionController.isValidRedirectUrl)
          .getOrElse(
            App.altitude.service.repository
              .landingRepositoryOf(user)
              .fold(Urls.Page.home())(repo => Urls.Page.library(repo.persistedId)))

        cask.Response(
          "",
          statusCode = 302,
          headers = Seq("Location" -> redirectUrl),
          cookies = Seq(SessionController.authCookie(token, expiresAt))
        )

      case None =>
        // The login as typed may carry a line break that forges a log line
        logger.warn(s"Failed login attempt for [${UserService.printableLogin(login)}] from [${clientIp.getOrElse("unknown")}]")
        // The login as typed is echoed back; never the password
        val payload = "<!doctype html>" + html.login(redirect, login, failed = true)
        cask.Response(
          payload,
          statusCode = 401,
          headers = Seq(("Content-Type", "text/html"))
        )
    }

  /** Clears the auth cookie alone: the token stays good until it expires or its account's are revoked (`UserService.logout`) */
  @cask.post(Urls.Session.logout.path)
  def doLogout()(using request: Request): cask.Response[String] =
    val cookies = request.exchange.getRequestCookies
    val tokenOpt = Option(cookies.get(SessionController.AUTH_COOKIE_NAME)).map(_.getValue)

    tokenOpt.foreach {
      token =>
        logger.trace("Logging out user")
        App.altitude.service.user.logout(token)
    }

    cask.Response(
      "",
      statusCode = 302,
      headers = Seq("Location" -> Urls.Session.login()),
      cookies = Seq(SessionController.clearedAuthCookie)
    )

  @cask.post("/api/logout")
  def apiLogout()(using request: Request): cask.Response[String] =
    val authHeader = Option(request.exchange.getRequestHeaders.getFirst("Authorization"))
    val tokenFromHeader = authHeader.filter(_.startsWith("Bearer ")).map(_.substring(7))
    val cookies = request.exchange.getRequestCookies
    val tokenFromCookie = Option(cookies.get(SessionController.AUTH_COOKIE_NAME)).map(_.getValue)
    val tokenOpt = tokenFromHeader.orElse(tokenFromCookie)

    tokenOpt.foreach {
      token =>
        logger.trace("API logout")
        App.altitude.service.user.logout(token)
    }

    val responseJson = ujson.Obj("success" -> true, "message" -> "Logged out successfully")
    cask.Response(
      responseJson.toString,
      statusCode = 200,
      headers = Seq(("Content-Type", "application/json")),
      cookies = Seq(SessionController.clearedAuthCookie)
    )

  initialize()
