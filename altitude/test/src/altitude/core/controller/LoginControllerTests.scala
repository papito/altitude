package altitude.core.controller

import altitude.test.TestContext
import java.net.HttpCookie
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.must.Matchers.include
import org.scalatest.matchers.must.Matchers.not
import org.scalatest.matchers.should.Matchers.{ be, contain, should, shouldBe }

import scala.jdk.CollectionConverters.*

import altitude.core.App
import altitude.core.Const as C
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.User
import altitude.core.routes.decorators
import altitude.core.routes.web.SessionController
import altitude.core.util.Util

@DoNotDiscover class LoginControllerTests extends ControllerTestCore {

  test("The login session cookie is Secure by default") {

    /**
     * Setup:
     *
     * The test server, whose config leaves `server.secure_cookies` at its default, and a User with a repository to land in.
     *
     * Assertions:
     *
     * The server's instance reads the flag as true, and the `Set-Cookie` header of a login carries `Secure` beside `HttpOnly` and
     * `SameSite=Strict`.
     *
     * Edge cases:
     *
     * The cookie a logout clears the session with is `Secure` too.
     */
    testContext.persistRepository()
    testContext.grant(testContext.user, testContext.repository)

    App.altitude.secureCookies shouldBe true

    withServer(App) {
      host =>
        def sessionCookieOf(response: requests.Response): String =
          response.headers("set-cookie").find(_.startsWith(s"${SessionController.AUTH_COOKIE_NAME}=")).get

        val login = requests.post(
          s"$host/login",
          maxRedirects = 0,
          check = false,
          data = Map("login" -> testContext.user.email, "password" -> TestContext.USER_PASSWORD))
        login.statusCode shouldBe 302

        val attributes = sessionCookieOf(login).split("; ").toSet
        attributes should contain("Secure")
        attributes should contain("HttpOnly")
        attributes should contain("SameSite=Strict")

        val logout = requests.post(s"$host/logout", maxRedirects = 0, check = false, cookies = login.cookies)
        sessionCookieOf(logout).split("; ").toSet should contain("Secure")
    }
  }

  test("Login returns a bare 400 for a non-form body and accepts a valid form") {

    /**
     * Setup:
     *
     * An initialized instance with a User who can see a repository. The login route is posted a request with no body and no
     * content type, a body with no content type, a JSON body, a multipart body with no boundary and a multipart body that is not
     * multipart; then the User's login as a URL-encoded form and as a multipart form. The same posts go to the server as dev runs
     * it, in cask's debug mode.
     *
     * Assertions:
     *
     * Each body that is not a form is answered 400 with the status line alone as its body, as any request the server cannot bind
     * is: no exception's name, no message, no stack frame. Both forms log the User in, with the redirect to the repository and
     * the session cookie.
     *
     * Edge cases:
     *
     * Debug mode changes none of it: the bare 400 does not depend on the environment. A form that parses but lacks the login's
     * fields is left to cask's own answer, bare outside dev.
     */
    testContext.persistRepository()
    testContext.grant(testContext.user, testContext.repository)
    val credentials = Map("login" -> testContext.user.email, "password" -> TestContext.USER_PASSWORD)

    def notForms(host: String): Seq[(String, requests.Response)] = {
      def post(data: String, contentType: Option[String]) =
        requests.post(s"$host/login", data = data, headers = contentType.map("Content-Type" -> _).toMap, check = false)

      Seq(
        "no body and no content type" -> requests.post(s"$host/login", check = false),
        "a body and no content type" -> post("login=someone&password=something", None),
        "JSON" -> post(ujson.write(ujson.Obj.from(credentials.view.mapValues(ujson.Str(_)))), Some("application/json")),
        "multipart with no boundary" -> post("login=someone", Some("multipart/form-data")),
        "multipart that is not" -> post("not a part", Some("multipart/form-data; boundary=frontier"))
      )
    }

    def assertLogsIn(response: requests.Response): Unit = {
      response.statusCode shouldBe 302
      response.headers("location").head shouldBe s"/r/${testContext.repository.persistedId}"
      response.cookies.contains(SessionController.AUTH_COOKIE_NAME) shouldBe true
    }

    for (app <- Seq(App, DevApp))
      withServer(app) {
        host =>
          for ((what, response) <- notForms(host))
            withClue(s"[${app.getClass.getSimpleName} $what]: ") {
              response.statusCode shouldBe 400
              response.text() shouldBe "Error 400: Bad Request"
            }

          assertLogsIn(requests.post(s"$host/login", data = credentials, maxRedirects = 0, check = false))
          assertLogsIn(
            requests.post(
              s"$host/login",
              data = requests.MultiPart(credentials.toSeq.map((name, value) => requests.MultiItem(name, value))*),
              maxRedirects = 0,
              check = false))
      }

    DevApp.debugMode shouldBe true
    withServer(App) {
      host =>
        val fieldless = requests.post(s"$host/login", data = Map("unknown" -> "field"), check = false)
        fieldless.statusCode shouldBe 400
        fieldless.text() shouldBe "Error 400: Bad Request"
    }
  }

  test("Login rejects oversized forms without reading a declared body and cuts off oversized chunked bodies") {

    /**
     * Setup:
     *
     * An initialized instance with a User who can see a repository. The login route is posted, by nobody signed in, the User's
     * own login with a field of padding that makes the body three times the size a form may have: as a URL-encoded form and as a
     * multipart form, each with its length declared and each chunked. Then a request that declares ten megabytes and sends no
     * byte of them, and the User's login with a redirect of some thousand characters.
     *
     * Assertions:
     *
     * A body that declares its length is answered 413, and the one that only declares it is answered without its body: the
     * refusal reads none of it. A chunked body has no length to judge, so the server reads it up to the limit and then closes the
     * connection with no answer. None of them logs the User in, as each would if the server read it whole: a body is never read
     * into memory beyond the limit, so nobody who can reach the port can exhaust the heap with one. The long login is within the
     * limit and logs the User in.
     */
    testContext.persistRepository()
    testContext.grant(testContext.user, testContext.repository)

    val padding = "A" * Math.toIntExact(decorators.SMALL_BODY_BYTES * 3)
    val fields = Seq("login" -> testContext.user.email, "password" -> TestContext.USER_PASSWORD, "padding" -> padding)
    val urlEncoded = fields.map((name, value) => s"$name=${java.net.URLEncoder.encode(value, "UTF-8")}").mkString("&").getBytes
    val boundary = "frontier"
    val multipart = (fields
      .map((name, value) => s"--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
      .mkString + s"--$boundary--\r\n").getBytes

    withServer(App) {
      host =>
        val forms = Seq(
          "URL-encoded" -> ("application/x-www-form-urlencoded", urlEncoded),
          "multipart" -> (s"multipart/form-data; boundary=$boundary", multipart))
        for ((form, (contentType, body)) <- forms) {
          withClue(s"[$form, its length declared]: ") {
            rawPostStatus(host, "/login", contentType, body, Some(body.length.toLong)) shouldBe Some(413)
          }
          withClue(s"[$form, chunked]: ") {
            rawPostStatus(host, "/login", contentType, body, declaredLength = None) shouldBe None
          }
        }

        val unsent = rawPostStatus(host, "/login", "application/x-www-form-urlencoded", Array.emptyByteArray, Some(10000000L))
        unsent shouldBe Some(413)

        val long = requests.post(
          s"$host/login",
          data = Map(
            "login" -> testContext.user.email,
            "password" -> TestContext.USER_PASSWORD,
            "redirect" -> s"/r/${testContext.repository.persistedId}?text=${"a" * 4000}"),
          maxRedirects = 0,
          check = false
        )
        long.statusCode shouldBe 302
        long.cookies.contains(SessionController.AUTH_COOKIE_NAME) shouldBe true
    }
  }

  test("Login rejects invalid credentials") {

    /**
     * Setup:
     *
     * An initialized instance with a User and a repository.
     *
     * Assertions:
     *
     * A login is refused with a 401 both for credentials that match no user and for the user's email with a wrong password.
     */
    testContext.persistRepository()
    testApp.app.isInitialized = true

    withServer(App) {
      host =>
        def loginStatus(email: String, password: String): Int =
          requests
            .post(s"$host/login", maxRedirects = 0, check = false, data = Map("login" -> email, "password" -> password))
            .statusCode

        loginStatus("blah", "blahblahblah") shouldBe 401
        loginStatus(testContext.user.email, s"wrong${TestContext.USER_PASSWORD}") shouldBe 401
    }
  }

  /** Where a login with the test context's user's password sends them */
  private def loginLocation(host: String): Seq[String] = {
    val response = requests.post(
      s"$host/login",
      maxRedirects = 0,
      check = false,
      data = Map("login" -> testContext.user.email, "password" -> TestContext.USER_PASSWORD))
    response.statusCode shouldBe 302
    response.headers("location")
  }

  test("Login opens the last active Library") {

    /**
     * Setup:
     *
     * A User with grants in Libraries A, B and C, B recorded as the last active one.
     *
     * Assertions:
     *
     * The login redirects to B, neither the first Library by name nor the newest.
     */
    val user = testContext.persistUser()
    addLibrary("Library A", user)
    val b = addLibrary("Library B", user)
    addLibrary("Library C", user)
    testApp.service.user.rememberLastActiveRepository(user, b.persistedId)

    withServer(App)(host => loginLocation(host) shouldBe Seq(s"/r/${b.persistedId}"))
  }

  test("Login without a last active Library opens and records the first accessible Library by name") {

    /**
     * Setup:
     *
     * A User with grants in Libraries "Client 10" and "Client 2", the second added last, and no last active Library.
     *
     * Assertions:
     *
     * The login redirects to "Client 2" rather than failing, and records it as the last active one.
     */
    val user = testContext.persistUser()
    addLibrary("Client 10", user)
    val firstByName = addLibrary("Client 2", user)

    withServer(App) {
      host =>
        loginLocation(host) shouldBe Seq(s"/r/${firstByName.persistedId}")
        lastActiveRepoIdOf(user) shouldBe Some(firstByName.persistedId)
    }
  }

  /** The status of a request for `path`, with the session cookie or a Bearer token, and the session cookie it sets, if any */
  private def request(
      host: String,
      path: String,
      cookies: Map[String, HttpCookie] = Map.empty,
      bearer: Option[String] = None,
      json: Boolean = false): (Int, Option[HttpCookie]) = {
    val headers = bearer.map(token => "Authorization" -> s"Bearer $token").toMap ++
      (if (json) Map("Accept" -> "application/json") else Map.empty)
    val response = requests.get(s"$host$path", cookies = cookies, headers = headers, maxRedirects = 0, check = false)
    (response.statusCode, response.cookies.get(SessionController.AUTH_COOKIE_NAME))
  }

  /** Logs in by `login` with the fixtures' password: the session cookies */
  private def loginBy(host: String, login: String): Map[String, HttpCookie] = {
    val response = requests.post(
      s"$host/login",
      maxRedirects = 0,
      check = false,
      data = Map("login" -> login, "password" -> TestContext.USER_PASSWORD))
    response.statusCode shouldBe 302
    response.cookies
  }

  private def setActive(account: User, active: Boolean): Unit =
    testApp.txManager.withTransaction {
      testApp.DAO.user.updateByBySql("UPDATE account SET is_active = ? WHERE id = ?", List(active, account.persistedId))
    }

  test("Logging in with a username opens the account's Library regardless of case") {

    /**
     * Setup:
     *
     * A User holding a grant in a Library, with a username in mixed case.
     *
     * Assertions:
     *
     * Logging in with the username in upper case redirects to the Library, and the cookie it sets opens the Library's page.
     */
    val user = testContext.persistUser(username = Some(s"Mixed.Case.${Util.randomStr(8)}"))
    val library = addLibrary("Library A", user)

    withServer(App) {
      host =>
        val cookies = loginBy(host, user.username.toUpperCase)
        request(host, s"/r/${library.persistedId}", cookies)._1 shouldBe 200
    }
  }

  test("Login returns the same 401 for a deactivated account and for a wrong password") {

    /**
     * Setup:
     *
     * A User holding a grant in a Library, deactivated by hand-written SQL.
     *
     * Assertions:
     *
     * Logging in with its email and its right password answers 401 with the login page, as a wrong password does, and sets no
     * session cookie.
     */
    val user = testContext.persistUser()
    addLibrary("Library A", user)
    setActive(user, active = false)

    withServer(App) {
      host =>
        def attempt(password: String) =
          requests.post(
            s"$host/login",
            maxRedirects = 0,
            check = false,
            data = Map("login" -> user.email, "password" -> password))

        val refused = attempt(TestContext.USER_PASSWORD)
        val wrong = attempt(s"wrong${TestContext.USER_PASSWORD}")
        refused.statusCode shouldBe 401
        refused.text() shouldBe wrong.text()
        refused.cookies.get(SessionController.AUTH_COOKIE_NAME) shouldBe None
    }
  }

  test("A failed login shows an error and preserves the entered login name while clearing the password") {

    /**
     * Setup:
     *
     * The login page, then a login with a wrong password sent with a page to come back to.
     *
     * Assertions:
     *
     * The page links the app's stylesheet, carries the brand, a labelled login field and a submit button, and shows no error. The
     * failed login answers 401 with the page showing the generic error, the login as typed and the page to come back to, with no
     * trace of the password.
     */
    val user = testContext.persistUser()

    withServer(App) {
      host =>
        val page = requests.get(s"$host/login").text()
        page should include(s"""href="${altitude.core.Assets.appCss}"""")
        page should include("""<body class="login">""")
        page should include("""<div class="brand">""")
        page should include("""<label for="login">""")
        page should include("""id="login"""")
        page should include("""<button type="submit" class="action-button primary">""")
        (page should not).include(C.Msg.Err.LOGIN_FAILED)

        val password = s"wrong${Util.randomStr(8)}"
        val failed = requests.post(
          s"$host/login",
          maxRedirects = 0,
          check = false,
          data = Map("login" -> user.username, "password" -> password, "redirect" -> "/settings"))
        failed.statusCode shouldBe 401
        failed.text() should include(s"""<div class="error" role="alert">${C.Msg.Err.LOGIN_FAILED}</div>""")
        failed.text() should include(s"""value="${user.username}"""")
        failed.text() should include("""name="redirect" value="/settings"""")
        (failed.text() should not).include(password)
    }
  }

  test("Login returns to the original page and preserves its query string") {

    /**
     * Setup:
     *
     * A User holding a grant in a Library and no session. The Library's pages requested are searches whose text holds each
     * character the query's encoding escapes: an ampersand, a plus, a percent sign, a hash, a slash after a colon, and a letter
     * outside ASCII.
     *
     * Assertions:
     *
     * Each request is sent to the login, whose form carries the page. Posting the form with the User's credentials redirects to
     * the path and query first requested, byte for byte, so the search is the one asked for.
     *
     * Edge cases:
     *
     * A page whose query is not validly encoded still logs the User in, and is returned to unchanged.
     */
    val library = testContext.persistRepository()
    testContext.grant(testContext.user, library)
    val redirectField = """name="redirect" value="([^"]*)"""".r

    withServer(App) {
      host =>
        for (text <- Seq("salt & pepper", "a+b", "100%", "c# d", "http://example.com", "café")) withClue(s"[$text]: ") {
          val page = s"/r/${library.persistedId}?q=${java.net.URLEncoder.encode(text, "UTF-8")}&sort=name"
          val toLogin = requests.get(s"$host$page", maxRedirects = 0, check = false)
          toLogin.statusCode shouldBe 302

          val form = requests.get(host + toLogin.headers("location").head).text()
          // The browser submits the attribute's value, unescaped
          val redirect = redirectField.findFirstMatchIn(form).get.group(1).replace("&amp;", "&")
          val login = requests.post(
            s"$host/login",
            maxRedirects = 0,
            check = false,
            data = Map("login" -> testContext.user.email, "password" -> TestContext.USER_PASSWORD, "redirect" -> redirect))

          login.statusCode shouldBe 302
          login.headers("location") shouldBe Seq(page)
        }

        val malformed = s"/r/${library.persistedId}?q=%zz"
        val login = requests.post(
          s"$host/login",
          maxRedirects = 0,
          check = false,
          data = Map("login" -> testContext.user.email, "password" -> TestContext.USER_PASSWORD, "redirect" -> malformed))
        login.statusCode shouldBe 302
        login.headers("location") shouldBe Seq(malformed)
        login.cookies.contains(SessionController.AUTH_COOKIE_NAME) shouldBe true
    }
  }

  test("A change to an account's access holds from its next request on, in the same session") {

    /**
     * Setup:
     *
     * A User logged in while granted access to Library A alone, then granted every Permission in Library B, a grant that is then
     * deleted by hand-written SQL.
     *
     * Assertions:
     *
     * B's page is a 404 before the grant, a 200 after it and a 404 once it is deleted. No answer sets a session cookie.
     *
     * Edge cases:
     *
     * The session's token opens B as a Bearer token too, though the grant is newer than the token.
     */
    val user = testContext.persistUser()
    addLibrary("Library A", user)
    val b = testContext.persistRepository()

    withServer(App) {
      host =>
        val cookies = loginBy(host, user.email)
        val page = s"/r/${b.persistedId}"
        request(host, page, cookies) shouldBe (404, None)

        testContext.grant(user, b)
        request(host, page, cookies) shouldBe (200, None)
        val token = cookies(SessionController.AUTH_COOKIE_NAME).getValue
        request(host, s"/api/folder/r/${b.persistedId}/tree", bearer = Some(token), json = true) shouldBe (200, None)

        testApp.txManager.withTransaction {
          testApp.DAO.user.updateByBySql("DELETE FROM repository_grant WHERE account_id = ?", List(user.persistedId))
        }
        request(host, page, cookies) shouldBe (404, None)
    }
  }

  test("Sessions of a deactivated account and those a password change ended are rejected on the next request") {

    /**
     * Setup:
     *
     * An Admin, and two logged-in Users holding a grant in a Library: the Admin deactivates the first and sets the second's
     * password.
     *
     * Assertions:
     *
     * Each session's next page request redirects to the login, and its next API request is a 401.
     */
    val admin = testContext.persistAdmin()
    val deactivated = testContext.persistUser()
    val reset = testContext.persistUser()
    val library = testContext.persistRepository()
    testContext.grant(deactivated, library)
    testContext.grant(reset, library)

    withServer(App) {
      host =>
        val deactivatedCookies = loginBy(host, deactivated.email)
        val resetCookies = loginBy(host, reset.email)

        testApp.service.user.deactivate(admin.persistedId, deactivated.persistedId)
        testApp.service.user.setPassword(admin.persistedId, reset.persistedId, "password 2")

        for (cookies <- List(deactivatedCookies, resetCookies)) {
          request(host, s"/r/${library.persistedId}", cookies)._1 shouldBe 302
          request(host, s"/api/folder/r/${library.persistedId}/tree", cookies, json = true)._1 shouldBe 401
        }
    }
  }

  test("Logging out ends the session for every copy of its token") {

    /**
     * Setup:
     *
     * A User holding a grant in a Library, logged in twice, as in two browsers. It logs out of the first session with the page's
     * logout, then of a third one with the API's, its token sent as a Bearer header.
     *
     * Assertions:
     *
     * A copy of the first session's token no longer opens the folder tree, as a cookie or as a Bearer token, and neither does the
     * third's.
     *
     * Edge cases:
     *
     * The second session goes on. A logout with a token that no session has answers as any other.
     */
    val user = testContext.persistUser()
    val library = addLibrary("Library A", user)
    val tree = s"/api/folder/r/${library.persistedId}/tree"

    withServer(App) {
      host =>
        val first = loginBy(host, user.email)
        val second = loginBy(host, user.email)
        val firstToken = first(SessionController.AUTH_COOKIE_NAME).getValue
        request(host, tree, first, json = true)._1 shouldBe 200

        requests.post(s"$host/logout", maxRedirects = 0, check = false, cookies = first).statusCode shouldBe 302
        request(host, tree, first, json = true)._1 shouldBe 401
        request(host, tree, bearer = Some(firstToken), json = true)._1 shouldBe 401
        request(host, tree, second, json = true)._1 shouldBe 200

        val thirdToken = loginBy(host, user.email)(SessionController.AUTH_COOKIE_NAME).getValue
        def apiLogout(token: String) =
          requests.post(s"$host/api/logout", headers = Map("Authorization" -> s"Bearer $token"), check = false).statusCode
        apiLogout(thirdToken) shouldBe 200
        request(host, tree, bearer = Some(thirdToken), json = true)._1 shouldBe 401
        apiLogout(thirdToken) shouldBe 200
    }
  }

  /** The session cookie an answer sets, as its value (quotes off) and Max-Age, if any */
  private def sessionCookieOf(response: requests.Response): Option[(String, Long)] =
    response.headers
      .getOrElse("set-cookie", Nil)
      .flatMap(header => HttpCookie.parse(header).asScala)
      .find(_.getName == SessionController.AUTH_COOKIE_NAME)
      .map(cookie => (cookie.getValue.stripPrefix("\"").stripSuffix("\""), cookie.getMaxAge))

  test("An htmx request without a valid session returns 401 and redirects the browser to login") {

    /**
     * Setup:
     *
     * A User holding a grant in a Library, and htmx requests for a nav partial sent from the Library's Import page (with a
     * query): one with a forged session cookie, one with no cookie, and one with no `HX-Current-URL`.
     *
     * Assertions:
     *
     * Each is a 401, not a redirect htmx would follow and swap in, with `HX-Redirect` to the login carrying the page's own path
     * and query (not the partial's). Neither sets a session cookie.
     *
     * Edge cases:
     *
     * Without `HX-Current-URL`, `HX-Redirect` is the login alone.
     */
    val user = testContext.persistUser()
    val library = addLibrary("Library A", user)
    val forged = Map(SessionController.AUTH_COOKIE_NAME -> HttpCookie(SessionController.AUTH_COOKIE_NAME, "forged"))

    withServer(App) {
      host =>
        val page = s"/pipeline/r/${library.persistedId}?tab=1"
        def htmx(cookies: Map[String, HttpCookie], from: Option[String]) =
          requests.get(
            s"$host/htmx/nav/r/${library.persistedId}?current=import",
            cookies = cookies,
            headers = Map("HX-Request" -> "true") ++ from.map("HX-Current-URL" -> _),
            maxRedirects = 0,
            check = false
          )

        val toLogin = s"/login?redirect=${java.net.URLEncoder.encode(page, "UTF-8")}"
        val refused = htmx(forged, Some(s"$host$page"))
        refused.statusCode shouldBe 401
        refused.headers.get("hx-redirect") shouldBe Some(Seq(toLogin))
        sessionCookieOf(refused) shouldBe None

        val anonymous = htmx(Map.empty, Some(s"$host$page"))
        (anonymous.statusCode, anonymous.headers.get("hx-redirect")) shouldBe (401, Some(Seq(toLogin)))
        sessionCookieOf(anonymous) shouldBe None

        htmx(Map.empty, None).headers.get("hx-redirect") shouldBe Some(Seq("/login"))
    }
  }

  test("A refused session leaves its cookie with the browser") {

    /**
     * Setup:
     *
     * A User holding a grant in a Library, logged in, whose password an Admin then sets.
     *
     * Assertions:
     *
     * A page request with the ended session's cookie redirects to the login, and an API request is a 401. Neither answer sets a
     * session cookie, so one that the browser got meanwhile, as from a change of its own password, is not cleared.
     */
    val admin = testContext.persistAdmin()
    val user = testContext.persistUser()
    val library = addLibrary("Library A", user)

    withServer(App) {
      host =>
        val cookies = loginBy(host, user.email)
        testApp.service.user.setPassword(admin.persistedId, user.persistedId, "password 2")

        def answer(path: String) = {
          val response = requests.get(s"$host$path", cookies = cookies, maxRedirects = 0, check = false)
          (response.statusCode, sessionCookieOf(response))
        }
        answer(s"/r/${library.persistedId}") shouldBe (302, None)
        answer(s"/api/folder/r/${library.persistedId}/tree") shouldBe (401, None)
    }
  }
}
