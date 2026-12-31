package altitude.core.routes
import cask.model.FormEntry
import cask.model.Response
import cask.model.Response.Raw
import cask.model.Status
import cask.router.Result
import io.undertow.server.RequestTooBigException
import io.undertow.server.handlers.form.FormParserFactory
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.lang.System.currentTimeMillis
import java.time.Instant
import java.util.zip.GZIPOutputStream
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.MDC

import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

import altitude.core.App
import altitude.core.Const
import altitude.core.FeatureOffException
import altitude.core.ForbiddenException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Login
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.User
import altitude.core.routes.web.SessionController
import altitude.core.util.MurmurHash
import altitude.core.util.Util

object decorators:
  val logger: Logger = LoggerFactory.getLogger(getClass)

  class compress extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      val acceptsGzip = Option(req.exchange.getRequestHeaders.get("Accept-Encoding")).toSeq
        .flatMap(_.asScala)
        .flatMap(_.split(","))
        .map(_.takeWhile(_ != ';').trim)
        .exists(_.equalsIgnoreCase("gzip"))

      delegate(req, Map()).transform {
        // A byte range names bytes of the uncompressed body, so a response that offers ranges is never gzipped
        case v: Raw if !v.headers.contains(RangeStreaming.ACCEPT_RANGES) && !isImage(v) && !isAttachment(v) =>
          val varied = v.copy(headers = v.headers :+ ("Vary" -> "Accept-Encoding"))
          if acceptsGzip && v.statusCode != 304 then gzip(varied) else varied
        case v: Raw => v
      }

    private def gzip(v: Raw): Raw =
      val gzipped = new Response.Data {
        override def write(out: OutputStream): Unit =
          val wrap = new GZIPOutputStream(out)
          v.data.write(wrap)
          wrap.flush()
          wrap.close()
        override def headers: Seq[(String, String)] = v.data.headers.filter(_._1 != "Content-Length")
      }
      Response(gzipped, v.statusCode, v.headers :+ ("Content-Encoding" -> "gzip"), v.cookies)

    private def isImage(response: Raw): Boolean = hasHeader(response, "Content-Type", "image/")

    private def isAttachment(response: Raw): Boolean = hasHeader(response, "Content-Disposition", "attachment")

    private def hasHeader(response: Raw, name: String, prefix: String): Boolean =
      response.headers.exists((header, value) => header.equalsIgnoreCase(name) && value.startsWith(prefix))

  val SMALL_BODY_BYTES: Long = 64 * 1024

  private def bounded(req: cask.Request, maxBytes: Long): Boolean =
    // A chunked body declares no length (-1): Undertow cuts it off at this limit as it is read
    req.exchange.setMaxEntitySize(maxBytes)
    req.exchange.getRequestContentLength <= maxBytes

  private def bare(status: Int): Result[Raw] =
    Result.Success(Response(s"Error $status: ${Status.codesToStatus(status).reason}", statusCode = status))

  class smallBody(maxBytes: Long = SMALL_BODY_BYTES) extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      if !bounded(req, maxBytes) then bare(413)
      else
        delegate(req, Map("request" -> req)) match {
          case Result.Error.Exception(_: RequestTooBigException) => bare(413)
          case answer => answer
        }

  // cask's `postForm` answers a body it cannot parse with the exception and its stack trace, whatever the debug mode
  class formPost(path: String, maxBytes: Long = SMALL_BODY_BYTES) extends cask.postForm(path):
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      if !bounded(req, maxBytes) then bare(413)
      else
        try
          formOf(req) match {
            case Some(form) => delegate(req, form)
            case None => bare(400)
          }
        catch case _: RequestTooBigException => bare(413)

    private def formOf(req: cask.Request): Option[Map[String, Seq[FormEntry]]] =
      try
        val parser = Option(FormParserFactory.builder().withDefaultCharset("utf-8").build().createParser(req.exchange))
        if parser.isEmpty then logger.debug(s"A POST to ${req.exchange.getRequestPath} is no form: its content type is not one")
        parser.map {
          parser =>
            val data = parser.parseBlocking()
            data.iterator().asScala.map(name => name -> data.get(name).asScala.map(FormEntry.fromUndertow).toSeq).toMap
        }
      catch
        case tooBig: RequestTooBigException => throw tooBig
        case NonFatal(e) =>
          logger.debug(s"A POST to ${req.exchange.getRequestPath} is no form: its body cannot be parsed", e)
          None

  private val AUTH_HEADER_NAME = "Authorization"
  private val BEARER_PREFIX = "Bearer "

  def authenticate(req: cask.Request): Option[Login] =
    App.altitude.service.user.getDevUser.orElse {
      val bearer = Option(req.exchange.getRequestHeaders.getFirst(AUTH_HEADER_NAME))
        .filter(_.startsWith(BEARER_PREFIX))
        .map(_.substring(BEARER_PREFIX.length))
      val cookie = Option(req.exchange.getRequestCookie(SessionController.AUTH_COOKIE_NAME)).map(_.getValue)
      bearer.orElse(cookie) match
        case None =>
          logger.debug("No authentication token found")
          None
        case Some(token) =>
          val login = App.altitude.service.user.checkToken(token)
          if login.isEmpty then logger.warn("The token is of no session, or of one that has ended")
          login
    }

  def isSameOriginOrNone(req: cask.Request): Boolean =
    Option(req.exchange.getRequestHeaders.getFirst("Origin")) match
      // A browser always sends Origin in a WebSocket handshake, so only a client that holds the token itself leaves it out
      case None => true
      case Some(origin) =>
        val host = Option(req.exchange.getRequestHeaders.getFirst("Host"))
        val authority =
          try
            val uri = java.net.URI(origin)
            Option
              .when(Set("http", "https").contains(Option(uri.getScheme).getOrElse("").toLowerCase))(uri.getRawAuthority)
              .flatMap(Option(_))
          catch case _: java.net.URISyntaxException => None
        authority.exists(a => host.exists(_.equalsIgnoreCase(a)))

  def isApiRequest(req: cask.Request): Boolean =
    Option(req.exchange.getRequestHeaders.getFirst("Accept")).getOrElse("").contains("application/json") ||
      req.exchange.getRequestPath.startsWith("/api/")

  private def existingRepositoryOnly(req: cask.Request)(endpoint: => Result[Raw]): Result[Raw] =
    if RequestContext.repository.value.isEmpty && RepoPath.matches(req.exchange.getRequestPath) then
      logger.debug(s"No repository found for [${req.exchange.getRequestURI}]")
      handleNotFound(req)
    else endpoint

  private def handleNotFound(req: cask.Request): Result[Raw] =
    if isApiRequest(req) then
      Result.Success(
        Response(
          """{"error": "Not Found", "message": "Repository not found"}""",
          statusCode = 404,
          headers = Seq("Content-Type" -> "application/json")
        ))
    else
      Result.Success(Response(Const.Msg.Err.LIBRARY_NOT_FOUND, statusCode = 404, headers = Seq("Content-Type" -> "text/plain")))

  class requireLogin extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      authenticate(req) match
        case Some(login) =>
          accessibleRepositoryOnly(req, login)(delegate(req, Map("request" -> req, "user" -> login.account)))
        case None => handleUnauthenticated(req)

    private def accessibleRepositoryOnly(req: cask.Request, login: Login)(endpoint: => Result[Raw]): Result[Raw] =
      val account = login.account
      RequestContext.grants.value = login.grants
      RequestContext.sessionExpiresAt.value = Some(login.expiresAt)
      RequestContext.repository.value match
        case Some(repo) =>
          login.permissionsIn(repo.persistedId) match
            case Some(permissions) =>
              RequestContext.permissions.value = permissions
              featuresOff(Feature.ofPath(req.exchange.getRequestPath)) match
                case Some(off) => Result.Success(refusedFeature(off, json = isApiRequest(req)))
                case None => endpoint
            case None =>
              logger.warn(s"User [${account.persistedId}] denied repository [${repo.persistedId}]: no access")
              handleNotFound(req)
        case None =>
          RequestContext.permissions.value =
            if account.accountType == AccountType.Admin then Permissions.all else Permissions.none
          existingRepositoryOnly(req)(endpoint)

    private def handleUnauthenticated(req: cask.Request): Result[Raw] =
      if Option(req.exchange.getRequestHeaders.getFirst("HX-Request")).contains("true") then
        // The browser would follow a redirect within htmx's request, and htmx would swap the login page into the partial's place
        val toLogin = pageOf(req).fold(Urls.Session.login())(Urls.Session.loginFrom)
        val (body, contentType) =
          if isApiRequest(req) then ("""{"error": "Unauthorized", "message": "Authentication required"}""", "application/json")
          else ("Unauthorized", "text/plain")
        Result.Success(Response(body, 401, Seq("Content-Type" -> contentType, "HX-Redirect" -> toLogin)))
      else if isApiRequest(req) then
        Result.Success(
          Response(
            """{"error": "Unauthorized", "message": "Authentication required"}""",
            statusCode = 401,
            headers = Seq("Content-Type" -> "application/json")
          ))
      else
        val requestPath = req.exchange.getRequestPath
        val queryString = Option(req.exchange.getQueryString).filter(_.nonEmpty).map(qs => s"?$qs").getOrElse("")
        Result.Success(
          Response(
            "",
            statusCode = 302,
            headers = Seq("Location" -> Urls.Session.loginFrom(s"$requestPath$queryString"))
          ))

  private def pageOf(req: cask.Request): Option[String] =
    Option(req.exchange.getRequestHeaders.getFirst("HX-Current-URL")).flatMap {
      url =>
        try
          val uri = java.net.URI(url)
          Option(uri.getRawPath).filter(_.startsWith("/")).map(path => path + Option(uri.getRawQuery).fold("")("?" + _))
        catch case _: java.net.URISyntaxException => None
    }

  class requireLoginOrSignature extends cask.RawDecorator:
    private val login = requireLogin()

    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      def param(name: String): Option[String] = req.queryParams.get(name).flatMap(_.headOption)

      (param("exp"), param("sig")) match
        case (Some(exp), Some(sig)) => signedOnly(req, exp, sig)(delegate(req, Map("request" -> req)))
        case _ => login.wrapFunction(req, delegate)

    private def signedOnly(req: cask.Request, exp: String, sig: String)(endpoint: => Result[Raw]): Result[Raw] =
      val path = req.exchange.getRequestPath
      // `getRequestPath` is percent-decoded, so it can hold a line break that forges a log line
      val requested = req.exchange.getRequestURI
      val now = Instant.now

      if App.altitude.service.contentSigner.verify(path, exp, sig, now) then
        logger.trace(s"Signed URL accepted for [$requested]")
        existingRepositoryOnly(req)(endpoint)
      else
        if exp.toLongOption.exists(_ <= now.getEpochSecond) then
          logger.debug(s"Signed URL for [$requested] refused: expired at [$exp]")
        else logger.warn(s"Signed URL for [$requested] refused: the signature does not match")
        Result.Success(
          Response(
            "Forbidden: the link is invalid or has expired",
            statusCode = 403,
            headers = Seq("Content-Type" -> "text/plain")))

  private def loggedIn(req: cask.Request, decorator: String): User =
    RequestContext.account.value.getOrElse(
      throw IllegalStateException(s"$decorator on ${req.exchange.getRequestPath} ran without requireLogin before it"))

  private def allowedOnly(req: cask.Request, delegate: cask.RawDecorator#Delegate, decorator: String, why: => String)(
      allowed: User => Boolean): Result[Raw] =
    val user = loggedIn(req, decorator)
    // cask fills the endpoint's `request` parameter from the innermost decorator's map
    if allowed(user) then delegate(req, Map("request" -> req))
    else
      logger.warn(s"Account [${user.persistedId}] (${user.accountType}) refused ${req.exchange.getRequestPath}: $why")
      val refusal = forbidden(why, json = isApiRequest(req))
      Result.Success(Response(refusal.data, refusal.statusCode, refusal.headers))

  def forbidden(why: String, json: Boolean): Response[String] =
    if json then Response(ujson.write(ujson.Obj("error" -> why)), 403, Seq("Content-Type" -> "application/json"))
    else Response(s"Forbidden: $why", 403, Seq("Content-Type" -> "text/plain"))

  class requireAdmin extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      allowedOnly(req, delegate, "requireAdmin", Const.Msg.Err.FORBIDDEN_ADMIN)(_.accountType == AccountType.Admin)

  class requirePermission(permissions: Permission*) extends cask.RawDecorator:
    require(permissions.nonEmpty, "requirePermission names at least one Permission")
    val anyOf: Set[Permission] = permissions.toSet

    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      allowedOnly(req, delegate, "requirePermission", lacking(anyOf))(_ => RequestContext.holds(permissions*))

  private def lacking(anyOf: Set[Permission]): String =
    val labels = Permission.values.toList.filter(anyOf.contains).map(_.label)
    val named = if labels.size == 1 then labels.head else s"${labels.init.mkString(", ")} or ${labels.last}"
    Const.Msg.Err.FORBIDDEN_PERMISSION.format(named)

  def requireAnyOf(req: cask.Request, asked: String)(permissions: Permission*): Unit =
    if !RequestContext.holds(permissions*) then
      val why = lacking(permissions.toSet)
      val user = RequestContext.getAccount
      logger.warn(s"Account [${user.persistedId}] (${user.accountType}) refused ${req.exchange.getRequestPath} ($asked): $why")
      throw ForbiddenException(why)

  class requireMember extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      allowedOnly(req, delegate, "requireMember", Const.Msg.Err.FORBIDDEN_GUEST)(_.accountType != AccountType.Guest)

  class requireAccountCreator extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      allowedOnly(req, delegate, "requireAccountCreator", Const.Msg.Err.FORBIDDEN_ACCOUNT_CREATOR)(
        _ => RequestContext.createsAccounts)

  class requireLibraryCreator extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      allowedOnly(req, delegate, "requireLibraryCreator", Const.Msg.Err.FORBIDDEN_LIBRARY_CREATOR)(mayCreateLibraries)

  def featuresOff(asked: Iterable[Feature]): Option[Feature] =
    val library = App.altitude.settings.library
    asked.find(!library.has(_))

  def requireFeatures(asked: Iterable[Feature]): Unit = featuresOff(asked).foreach(off => throw FeatureOffException(off))

  def refusedFeature(off: Feature, json: Boolean): Response[String] =
    val why = Const.Msg.Err.FEATURE_OFF.format(off.label)
    logger.debug(s"Refused a request for $off, which is off in Library [${RequestContext.getRepository.persistedId}]")
    if json then Response(ujson.write(ujson.Obj("error" -> why)), 409, Seq("Content-Type" -> "application/json"))
    else Response(why, 409, Seq("Content-Type" -> "text/plain"))

  def maySeeView(view: String, triaged: Option[Boolean] = None): Boolean =
    RequestContext.isMember || (view == Const.Search.View.DEFAULT && !triaged.contains(true))

  def refusedView(view: String, triaged: Option[Boolean], json: Boolean = false): Option[Response[String]] =
    Option.unless(maySeeView(view, triaged)) {
      logger.warn(s"Account [${RequestContext.getAccount.persistedId}] refused the view [$view] (triaged: $triaged): a Guest")
      forbidden(Const.Msg.Err.FORBIDDEN_GUEST, json)
    }

  def maySeeAsset(asset: Asset): Boolean = !RequestContext.isGuest || (!asset.isTriaged && !asset.isRecycled)

  def maySeeOlderVersions: Boolean = RequestContext.account.value.exists(_.accountType != AccountType.Guest)

  def mayChangeVersions: Boolean = App.altitude.isImportEnabled && RequestContext.holds(Permission.EditImages)

  def visibleOnly(asset: Asset): Asset =
    if maySeeAsset(asset) then asset
    else
      logger.debug(s"Asset [${asset.persistedId}] not shown to Guest [${RequestContext.getAccount.persistedId}]: Browse alone")
      throw NotFoundException.ofRow(NotFoundException.Row.Asset, s"Asset [${asset.persistedId}] not found")

  def mayCreateLibraries(user: User): Boolean = user.accountType == AccountType.Admin || user.canCreateLibraries

  class rememberRepository extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      delegate(req, Map("request" -> req)).transform {
        case v: Raw if v.statusCode == 200 =>
          for
            user <- RequestContext.account.value
            repo <- RequestContext.repository.value
          do
            try App.altitude.service.user.rememberLastActiveRepository(user, repo.persistedId)
            catch
              case NonFatal(e) =>
                logger.warn(
                  s"Could not record [${repo.persistedId}] as the last active repository of user [${user.persistedId}]",
                  e)
          v
        case v: Raw => v
      }

  class cachedForever extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      delegate(req, Map()).transform {
        case v: Raw if v.statusCode == 200 =>
          v.copy(headers = v.headers :+ ("Cache-Control" -> "public, max-age=31536000, immutable"))
        case v: Raw => v
      }

  class revalidated extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      delegate(req, Map()).transform {
        case v: Raw if v.statusCode == 200 =>
          val out = ByteArrayOutputStream()
          v.data.write(out)
          val bytes = out.toByteArray
          val etag = s"W/\"${Integer.toHexString(MurmurHash.hash32(bytes))}-${bytes.length}\""
          val headers = v.headers ++ Seq("ETag" -> etag, "Cache-Control" -> "no-cache")
          val held = Option(req.exchange.getRequestHeaders.getFirst("If-None-Match")).toSeq.flatMap(_.split(",")).map(_.trim)

          if held.contains(etag) then Response("", 304, headers)
          else v.copy(data = bytes, headers = headers)
        case v: Raw => v
      }

  class requestResponseLogger extends cask.RawDecorator:
    private val MAX_LOGGED_LENGTH = 512

    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      MDC.clear()
      try logged(req, delegate)
      finally MDC.clear()

    private def logged(req: cask.Request, delegate: Delegate): Result[Raw] =
      val path = req.exchange.getRequestPath
      val request = s"${req.exchange.getRequestMethod} ${logged(path)}"
      if path.startsWith("/static/") || path.startsWith("/assets/") || path.startsWith("/content") then
        val result = delegate(req, Map())
        result match
          case failure: Result.Error => logFailure(failure, request)
          case _ => ()
        return result

      val startTime = currentTimeMillis
      val requestId = Util.randomStr(size = 6)

      MDC.put(Const.LogContext.REQUEST_ID, requestId)

      val pathInfo = s"${req.exchange.getRequestPath}, ${req.exchange.getRequestMethod}?${req.exchange.getQueryParameters}"

      logger.debug(s"Request START - $pathInfo")

      delegate(req, Map()) match {
        case opened @ cask.router.Result.Success(_: cask.endpoints.WsHandler | _: cask.endpoints.WebsocketResult.Listener) =>
          logger.trace(s"WebSocket connected - $pathInfo in ${currentTimeMillis - startTime}ms")
          opened
        case cask.router.Result.Success(refused: cask.endpoints.WebsocketResult.Response[?]) =>
          logger.debug(s"WebSocket refused [${refused.value.statusCode}] - $pathInfo in ${currentTimeMillis - startTime}ms")
          cask.router.Result.Success(refused)
        case cask.router.Result.Success(response) =>
          logger.debug(s"Request END [${response.statusCode}] - $pathInfo in ${currentTimeMillis - startTime}ms")
          cask.router.Result.Success(response)
        case failure: Result.Error =>
          logFailure(failure, request)
          failure
      }

    private def logFailure(failure: Result.Error, request: String): Unit = failure match
      case Result.Error.Exception(thrown) => logger.error(s"Request FAILED - $request", thrown)
      case refused => logger.warn(s"Request REFUSED, its arguments cannot be bound - $request: ${wrongArguments(refused)}")

    private def wrongArguments(refused: Result.Error): String =
      val wrong = refused match
        case Result.Error.MismatchedArguments(missing, unknown) =>
          missing.map(arg => s"${arg.name} missing") ++ unknown.map(name => s"${logged(name)} unknown")
        case Result.Error.InvalidArguments(values) =>
          values.map {
            case Result.ParamError.Invalid(arg, _, _) => s"${arg.name} unreadable"
            case Result.ParamError.DefaultFailed(arg, _) => s"${arg.name} has no default"
          }
        case Result.Error.Exception(_) => Nil
      wrong.mkString(", ")

    private def logged(text: String): String = Util.printable(text, MAX_LOGGED_LENGTH)

  private val RepoPath = """.*/r/([^/?#]+).*""".r
  private val SQL_DEBUG_PATH = Urls.Page.sqlDebug.path.takeWhile(_ != ':')

  class repoContext extends cask.RawDecorator:
    override def wrapFunction(req: cask.Request, delegate: Delegate): Result[Raw] =
      RequestContext.clear()
      try
        // Before the request's first query, which reads its Library
        RequestContext.isForSqlDebug.value = req.exchange.getRequestPath.startsWith(SQL_DEBUG_PATH)
        req.exchange.getRequestPath match {
          case RepoPath(id) =>
            App.altitude.service.repository.setContextFromRequest(Some(id))
            logger.trace(s"Repository context from [${req.exchange.getRequestURI}]")
          case _ =>
        }

        delegate(req, Map("request" -> req))
      finally RequestContext.clear()
