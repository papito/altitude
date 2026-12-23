package altitude.core.controller

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import java.net.HttpCookie
import java.util.regex.Pattern
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const as C
import altitude.core.models.AccountType
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.User
import altitude.core.routes.web.SessionController
import altitude.core.util.Util

/** The Users page and its dialogs, and every account's own password change and account info dialog */
@DoNotDiscover class UsersControllerTests extends ControllerTestCore {

  private def users = testApp.service.user

  private def send(
      method: String,
      url: String,
      body: ujson.Obj,
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    requests.send(method)(
      url,
      // Identity, because the client cannot read a compressed empty body (a 204)
      headers = Map("Content-Type" -> "application/json", "Accept-Encoding" -> "identity"),
      data = ujson.write(body),
      cookies = cookies,
      check = false,
      maxRedirects = 0
    )

  private def get(url: String, cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    requests.get(url, cookies = cookies, check = false, maxRedirects = 0)

  private def merged(body: ujson.Obj, more: ujson.Obj): ujson.Obj = ujson.Obj.from(body.value ++ more.value)

  /** A Library of the test instance, which nobody holds a grant in */
  private def library(): Repository = testContext.persistRepository()

  /** An account of `accountType` created by `creator` through the service, with `grants` */
  private def created(creator: User, accountType: AccountType, grants: Map[String, Permissions]): User =
    users.create(creator.persistedId, testContext.makeUser().copy(accountType = accountType), "password 1", grants)

  /** The Add User form's body: a User given its listed Permissions in each of `libraries`, its password confirmed */
  private def addBody(username: String, libraries: Map[Repository, List[Permission]], accountType: String = "User"): ujson.Obj =
    ujson.Obj(
      Api.Field.User.NAME -> "Jane Doe",
      Api.Field.User.USERNAME -> username,
      Api.Field.User.EMAIL -> s"$username@example.com",
      Api.Field.User.PASSWORD -> "password 1",
      Api.Field.User.PASSWORD2 -> "password 1",
      Api.Field.User.ACCOUNT_TYPE -> accountType,
      Api.Field.User.LIBRARY_IDS -> ujson.Arr.from(libraries.keys.map(_.persistedId)),
      Api.Field.User.PERMISSIONS -> ujson.Arr.from(
        libraries.toSeq.flatMap((library, held) => held.map(p => s"${library.persistedId}:$p")))
    )

  test("An Admin sees every account under three tabs with counts, and each card has an action menu") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and in a second Library a User holding Import and Organize and a Guest, both created by
     * the Admin, the Guest deactivated.
     *
     * Assertions:
     *
     * The page marks the nav's Users entry as current, counts one account under each tab, and shows each account's card with its
     * name, username and menu: the User's Libraries and Permissions, All Libraries for the Admin, and the Guest as deactivated,
     * with Reactivate.
     *
     * Edge cases:
     *
     * The Admin's own card offers neither Deactivate nor Delete. The page opens on the Admins tab, the first with cards.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val admin = testContext.user
    val other = library()
    val user = created(admin, AccountType.User, Map(other.persistedId -> Permissions.of(Permission.Import, Permission.Organize)))
    val guest = created(admin, AccountType.Guest, Map(other.persistedId -> Permissions.none))
    users.deactivate(admin.persistedId, guest.persistedId)

    withServer(App) {
      host =>
        val response = get(s"$host/users/r/$repoId")
        response.statusCode shouldBe 200
        val page = response.text()

        (page should include).regex("""class="menu users" aria-current="page"""")
        for (accountType <- List(AccountType.Admin, AccountType.User, AccountType.Guest))
          (page should include).regex(s"""showTab\\('$accountType'\\)">[^<]*<span class="tab-count">1</span>""")
        for (account <- List(admin, user, guest)) {
          page should include(account.name)
          page should include(s"@${account.username}")
          page should include(s"""id="accountMenuBtn-${account.persistedId}"""")
        }
        page should include("1 Library · 2 Permissions")
        page should include("Import, Organize")
        page should include("All Libraries")
        page should include("""class="account-card deactivated"""")
        page should include(s"""hx-put="/htmx/users/r/$repoId/reactivate"""")
        val ownMenu = page.split(s"""id="accountMenu-${admin.persistedId}"""")(1).split("</article>")(0)
        (ownMenu should not).include(s"/htmx/users/r/$repoId/dialogs/delete")
        (ownMenu should not).include(s"/htmx/users/r/$repoId/deactivate")
        page should include("""data-app-start-tab="Admin"""")
    }
  }

  test("An account card shows its creation time in the viewer's browser time zone") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a User the Admin created, served with the JVM's zone set to America/New_York.
     *
     * Assertions:
     *
     * The User's card holds its creation as a `<time>` of the UTC instant, for the `localTime` component to show in the viewer's
     * zone, with the UTC day as its text until then: the server's zone plays no part.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val admin = testContext.user
    val user = created(admin, AccountType.User, Map(repoId -> Permissions.none))
    val createdAt = users.accountTimes(user.persistedId).createdAt.get

    withJvmTimeZone("America/New_York") {
      withServer(App) {
        host =>
          val page = get(s"$host/users/r/$repoId").text()
          page should include(
            s"""<time datetime="$createdAt" x-data="localTime" data-app-time-style="date">${Util.utcText(createdAt, false)}</time>""")
      }
    }
  }

  test("A user with Create Users sees only their own created accounts and accessible Libraries, with read-only details") {

    /**
     * Setup:
     *
     * A User holding Create Users in a Library, logged in; an account it created with access to that Library, which an Admin also
     * gave access to a second Library; and an account the Admin created.
     *
     * Assertions:
     *
     * The page shows the account the User created with its first Library only, no card menu, and not the Admin's account.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.CreateUsers))
    val creator = testContext.user
    val admin = testContext.persistAdmin()
    val mine = testApp.service.repository.getById(repoId)
    val hidden = library()
    val account = created(creator, AccountType.User, Map(repoId -> Permissions.none))
    users.update(
      admin.persistedId,
      account,
      Map(repoId -> Permissions.none, hidden.persistedId -> Permissions.none),
      users.openForEdit(account.persistedId).state)
    val adminsAccount = created(admin, AccountType.User, Map(repoId -> Permissions.none))

    withServer(App) {
      host =>
        val response = get(s"$host/users/r/$repoId")
        response.statusCode shouldBe 200
        val page = response.text()

        val card = page.split("<article").find(_.contains(s"@${account.username}")).get.split("</article>")(0)
        card should include(mine.name)
        (page should not).include(hidden.name)
        (page should not).include(adminsAccount.username)
        (page should not).include("accountMenuBtn-")
        page should include("1 Library · 0 Permissions")
    }
  }

  test("The Users page opens the first populated tab, or Guests for a creator with only Create Guests") {

    /**
     * Setup:
     *
     * A User holding Create Guests alone in a Library, logged in, who created no account yet; then a Guest it creates.
     *
     * Assertions:
     *
     * The page opens on the Guests tab before and after the Guest exists, its section shown before the page's script runs. The
     * empty tabs say they hold no accounts, and the Guests tab does not.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.CreateGuests))

    withServer(App) {
      host =>
        get(s"$host/users/r/$repoId").text() should include("""data-app-start-tab="Guest"""")
        created(testContext.user, AccountType.Guest, Map(repoId -> Permissions.none))
        val page = get(s"$host/users/r/$repoId").text()
        page should include("""data-app-start-tab="Guest"""")
        (page should include).regex("""aria-label="Guests" x-show="isTab\('Guest'\)">""")
        def section(accountType: AccountType) =
          page.split(Pattern.quote(s"""x-show="isTab('$accountType')""""))(1).split("</section>")(0)
        section(AccountType.Admin) should include("""class="no-accounts"""")
        section(AccountType.User) should include("""class="no-accounts"""")
        (section(AccountType.Guest) should not).include("""class="no-accounts"""")
    }
  }

  test("The nav shows Users only to Admins and accounts with Create Users or Create Guests") {

    /**
     * Setup:
     *
     * An Admin, a User holding Create Guests alone, a User holding every Permission but Create Users and Create Guests, and a
     * Guest, each logged in to a Library.
     *
     * Assertions:
     *
     * The nav links to the Library's Users page for the Admin and the holder of Create Guests only. Every nav carries the
     * account's cell in its type's color, showing the username and opening the account info dialog.
     *
     * Edge cases:
     *
     * The nav holds no account menu and no info button: Change password and Log out live in the dialog.
     */
    val callers = List(
      (AccountType.Admin, Permissions.all, true),
      (AccountType.User, Permissions.of(Permission.CreateGuests), true),
      (
        AccountType.User,
        Permissions(Permissions.all.mask & ~Permissions.of(Permission.CreateUsers, Permission.CreateGuests).mask),
        false),
      (AccountType.Guest, Permissions.none, false)
    )
    for ((accountType, permissions, shown) <- callers) withClue(s"[$accountType $permissions]: ") {
      testContext = new altitude.test.TestContext(testApp)
      val repoId = loginAs(accountType, permissions)

      withServer(App) {
        host =>
          val page = get(s"$host/r/$repoId").text()
          page.contains(s"""href="/users/r/$repoId"""") shouldBe shown
          page should include(s"""<div class="menu account" data-account-type="$accountType">""")
          page should include(s"""aria-label="Account: ${testContext.user.username} ($accountType)"""")
          page should include(s"""<span class="username">@${testContext.user.username}</span>""")
          page should include(s"""hx-get="/htmx/account/r/$repoId/dialogs/info"""")
          (page should not).include("Change password…")
          (page should not).include("accountInfoBtn")
      }
    }
  }

  test("Add User offers Admins all account types, Libraries, Permissions and Library creation options") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, beside a second Library.
     *
     * Assertions:
     *
     * The form offers the account fields, all three types, a row for each Library, a column for each Permission, and the Create
     * Libraries and new-Library grant switches.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val other = library()

    withServer(App) {
      host =>
        val response = get(s"$host/htmx/users/r/$repoId/dialogs/add")
        response.statusCode shouldBe 200
        val form = response.text()

        form should include(s"""data-app-modal-title="${C.UI.ADD_USER_DIALOG_TITLE}"""")
        for (
          field <- List(
            Api.Field.User.NAME,
            Api.Field.User.USERNAME,
            Api.Field.User.EMAIL,
            Api.Field.User.PASSWORD,
            Api.Field.User.PASSWORD2)
        )
          form should include(s"""name="$field"""")
        for (accountType <- List("Admin", "User", "Guest")) form should include(s"""value="$accountType"""")
        for (library <- List(repoId, other.persistedId))
          form should include(s"""name="${Api.Field.User.LIBRARY_IDS}" value="$library"""")
        for (permission <- Permission.values) form should include(s"""toggleColumn('$permission')""")
        form should include("""id="switch-canCreateLibraries"""")
        form should include("""id="switch-grantsNewLibraries"""")
    }
  }

  test("A non-Admin creator sees only allowed account types, Libraries and Permissions, with no Admin section") {

    /**
     * Setup:
     *
     * A User logged in to a Library where it holds Import, Curate own and Create Users, holding Create Guests alone in a second
     * Library and nothing in a third.
     *
     * Assertions:
     *
     * The form offers the User and Guest types, rows for the first two Libraries, the columns of Import, Curate own and Create
     * Users alone, no Permission cell in the second Library's row, and neither Admin switch. The Library it was opened from
     * starts checked with Import and Curate own.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import, Permission.CurateOwn, Permission.CreateUsers))
    val creator = testContext.user
    val (guests, none) = (library(), library())
    testContext.grant(creator, guests, Permissions.of(Permission.CreateGuests))
    login()

    withServer(App) {
      host =>
        val form = get(s"$host/htmx/users/r/$repoId/dialogs/add").text()

        form should include("""value="User"""")
        form should include("""value="Guest"""")
        (form should not).include("""value="Admin"""")
        form should include(s"""value="$repoId"""")
        form should include(s"""value="${guests.persistedId}"""")
        (form should not).include(none.persistedId)
        val columns = Permission.values.filter(p => form.contains(s"toggleColumn('$p')")).toList
        columns shouldBe List(Permission.Import, Permission.CurateOwn, Permission.CreateUsers)
        (form should not).include(s"""value="${guests.persistedId}:""")
        (form should not).include("switch-canCreateLibraries")
        (form should not).include("switch-grantsNewLibraries")
        form should include("&quot;access&quot;:[&quot;" + repoId)
        form should include(s"&quot;permissions&quot;:{&quot;$repoId&quot;:[&quot;Import&quot;,&quot;CurateOwn&quot;]}")
    }
  }

  test("Add User preserves submitted values and shows validation errors, and a valid submission creates the account") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library; a submission with a refused username and no account type, then one with only the username
     * refused, then a valid one giving Import and Organize.
     *
     * Assertions:
     *
     * The first two answer the form as a validation replacement with each refused field's error, the typed values kept. The third
     * names the account in its success detail and stores it, created by the Admin with Import and Organize.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val mine = testApp.service.repository.getById(repoId)
    val username = s"jane.${Util.randomStr(6)}"

    withServer(App) {
      host =>
        val url = s"$host/htmx/users/r/$repoId/add"
        val untyped = send("POST", url, ujson.Obj.from(addBody("a b", Map(mine -> Nil)).value - Api.Field.User.ACCOUNT_TYPE))
        untyped.statusCode shouldBe 200
        untyped.headers("hx-retarget") shouldBe Seq("this")
        untyped.text() should include(s"""<div class="error">${C.Msg.Err.ACCOUNT_TYPE_REQUIRED}</div>""")
        untyped.text() should include(s"""<div class="error">${C.Msg.Err.USERNAME_RULE}</div>""")

        val refused = send("POST", url, addBody("a b", Map(mine -> Nil)))
        refused.headers("hx-retarget") shouldBe Seq("this")
        refused.text() should include(s"""<div class="error">${C.Msg.Err.USERNAME_RULE}</div>""")
        refused.text() should include("""value="Jane Doe"""")
        refused.text() should include("""value="a b"""")

        val added = send("POST", url, addBody(username, Map(mine -> List(Permission.Import, Permission.Organize))))
        added.statusCode shouldBe 200
        added.headers.get("hx-retarget") shouldBe None
        added.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head should include("Jane Doe added")

        val account = users.accountsVisibleTo(testContext.user).map(_._1).find(_.username == username).get
        account.createdByAccountId shouldBe Some(testContext.user.persistedId)
        testContext.grantOf(account, repoId) shouldBe Some(Permissions.of(Permission.Import, Permission.Organize))
    }
  }

  test("Mismatched passwords show a confirmation error alongside other field errors and prevent account creation") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library; a submission with a mismatched confirmation and a refused username, then one with a valid
     * username and no confirmation, then one that matches.
     *
     * Assertions:
     *
     * The first answers the form with the mismatch beside the username error, both passwords kept; the second with the mismatch
     * alone; neither adds an account. The third adds it.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val mine = testApp.service.repository.getById(repoId)
    val username = s"jane.${Util.randomStr(6)}"
    def added = users.accountsVisibleTo(testContext.user).exists(_._1.username == username)
    val mismatch = s"""<div class="error">${C.Msg.Err.PASSWORDS_DO_NOT_MATCH}</div>"""

    withServer(App) {
      host =>
        val url = s"$host/htmx/users/r/$repoId/add"
        val both =
          send("POST", url, merged(addBody("a b", Map(mine -> Nil)), ujson.Obj(Api.Field.User.PASSWORD2 -> "password 2")))
        both.statusCode shouldBe 200
        both.headers("hx-retarget") shouldBe Seq("this")
        both.text() should include(mismatch)
        both.text() should include(s"""<div class="error">${C.Msg.Err.USERNAME_RULE}</div>""")
        both.text() should include("""value="password 1"""")
        both.text() should include("""value="password 2"""")

        val unconfirmed = send("POST", url, ujson.Obj.from(addBody(username, Map(mine -> Nil)).value - Api.Field.User.PASSWORD2))
        unconfirmed.headers("hx-retarget") shouldBe Seq("this")
        unconfirmed.text() should include(mismatch)
        (unconfirmed.text() should not).include(C.Msg.Err.USERNAME_RULE)
        added shouldBe false

        send("POST", url, addBody(username, Map(mine -> Nil))).headers.get("hx-retarget") shouldBe None
        added shouldBe true
    }
  }

  test("Add User returns 403 and creates nothing if the request exceeds the creator's Permissions") {

    /**
     * Setup:
     *
     * A User holding Import and Create Users in a Library, logged in, beside a Library it holds nothing in.
     *
     * Assertions:
     *
     * Adding a User with Organize, a User in the other Library, an Admin, or a User with the Create Libraries flag is each a 403
     * that adds no account.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import, Permission.CreateUsers))
    val mine = testApp.service.repository.getById(repoId)
    val other = library()

    withServer(App) {
      host =>
        val url = s"$host/htmx/users/r/$repoId/add"
        val bodies = List(
          addBody(s"o.${Util.randomStr(6)}", Map(mine -> List(Permission.Organize))),
          addBody(s"o.${Util.randomStr(6)}", Map(other -> Nil)),
          addBody(s"o.${Util.randomStr(6)}", Map(mine -> Nil), accountType = "Admin"),
          merged(addBody(s"o.${Util.randomStr(6)}", Map(mine -> Nil)), ujson.Obj(Api.Field.User.CAN_CREATE_LIBRARIES -> "true"))
        )
        for (body <- bodies) withClue(s"${ujson.write(body)}: ") {
          send("POST", url, body).statusCode shouldBe 403
          val username = body(Api.Field.User.USERNAME).str
          testApp.txManager.asReadOnly {
            testApp.DAO.user.manyBySqlQuery("SELECT id FROM account WHERE username = ?", List(username))
          } shouldBe empty
        }
    }
  }

  test("An Admin edits an account through the same form, sets its password, deactivates, reactivates and deletes it") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a User it created with Import there, who imported an asset and is logged in too.
     *
     * Assertions:
     *
     * The edit form holds the User's values and the state it was opened over, with no password field. Its save renames the User;
     * a second save over the same state is refused as changed meanwhile and renames nothing. After Set password only the new
     * password logs in. Deactivate refuses the User's session and Reactivate lets it log in again. The Delete dialog names the
     * one asset moving to the Admin, and the delete removes the account and hands the asset over.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val admin = testContext.user
    val user = created(admin, AccountType.User, Map(repoId -> Permissions.of(Permission.Import)))
    val asset = testContext.insertAsset(testContext.makeAsset(user = Some(user)))
    val accountId = Api.Field.User.ACCOUNT_ID

    withServer(App) {
      host =>
        val base = s"$host/htmx/users/r/$repoId"
        val form = get(s"$base/dialogs/edit?$accountId=${user.persistedId}").text()
        """data-app-modal-title="([^"]*)"""".r.findFirstMatchIn(form).get.group(1) should include(user.name)
        form should include(s"""value="${user.username}"""")
        (form should not).include(s"""name="${Api.Field.User.PASSWORD}"""")
        (form should not).include(s"""name="${Api.Field.User.PASSWORD2}"""")
        val opened = s"""name="${Api.Field.User.OPENED_STATE}" value="([0-9a-f]+)"""".r.findFirstMatchIn(form).get.group(1)

        val edited = merged(
          addBody(user.username, Map(testApp.service.repository.getById(repoId) -> List(Permission.Import))),
          ujson.Obj(
            accountId -> user.persistedId,
            Api.Field.User.NAME -> "Renamed User",
            Api.Field.User.EMAIL -> user.email,
            Api.Field.User.OPENED_STATE -> opened)
        )
        val saved = send("PUT", s"$base/edit", edited)
        (saved.statusCode, saved.headers.get("hx-retarget")) shouldBe (200, None)
        users.getById(user.persistedId).name shouldBe "Renamed User"
        val stale = send("PUT", s"$base/edit", merged(edited, ujson.Obj(Api.Field.User.NAME -> "Renamed Twice")))
        stale.headers("hx-retarget") shouldBe Seq("this")
        stale.text() should include(s"""<div class="error">${C.Msg.Err.ACCOUNT_CHANGED}</div>""")
        users.getById(user.persistedId).name shouldBe "Renamed User"

        send(
          "PUT",
          s"$base/password",
          ujson.Obj(accountId -> user.persistedId, Api.Field.User.PASSWORD -> "password 2")).statusCode shouldBe 200
        users.loginAndSetUser(user.username, "password 1") shouldBe None
        val userCookies = requests
          .post(s"$host/login", data = Map("login" -> user.username, "password" -> "password 2"), maxRedirects = 0, check = false)
          .cookies
        get(s"$host/r/$repoId", userCookies).statusCode shouldBe 200

        send("PUT", s"$base/deactivate", ujson.Obj(accountId -> user.persistedId)).statusCode shouldBe 204
        get(s"$host/r/$repoId", userCookies).statusCode shouldBe 302
        send("PUT", s"$base/reactivate", ujson.Obj(accountId -> user.persistedId)).statusCode shouldBe 204
        users.loginAndSetUser(user.username, "password 2").isDefined shouldBe true

        get(s"$base/dialogs/delete?$accountId=${user.persistedId}").text() should include(
          "You will become the owner of their asset.")
        requests
          .delete(
            s"$base/account",
            params = Map(accountId -> user.persistedId),
            headers = Map("Accept-Encoding" -> "identity"),
            cookies = testContext.cookies,
            check = false)
          .statusCode shouldBe 200
        users.accountsVisibleTo(admin).map(_._1.persistedId) should not contain user.persistedId
        (testApp.service.asset.getById(asset.persistedId): altitude.core.models.Asset).ownerUserId shouldBe admin.persistedId
    }
  }

  test("Changing a password with a stale session token keeps the session active with the new token") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, its account version bumped so its token is stale; it changes its own password, then, stale
     * again, sets it from the Users page.
     *
     * Assertions:
     *
     * Each answer sets one session cookie, the new token's, which opens the Library; the token rebuilt for the stale one before
     * the change is not set.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val admin = testContext.user

    withServer(App) {
      host =>
        def sessionCookies(response: requests.Response) =
          response.headers.getOrElse("set-cookie", Nil).filter(_.startsWith(s"${SessionController.AUTH_COOKIE_NAME}="))
        def opens(response: requests.Response) =
          val cookie = response.cookies(SessionController.AUTH_COOKIE_NAME)
          get(s"$host/r/$repoId", Map(SessionController.AUTH_COOKIE_NAME -> cookie)).statusCode shouldBe 200

        testApp.service.accountVersions.bump(admin.persistedId)
        val changed = send(
          "PUT",
          s"$host/htmx/account/password",
          ujson.Obj(
            Api.Field.User.CURRENT_PASSWORD -> altitude.test.TestContext.USER_PASSWORD,
            Api.Field.User.NEW_PASSWORD -> "password 2",
            Api.Field.User.NEW_PASSWORD2 -> "password 2"
          )
        )
        changed.statusCode shouldBe 200
        sessionCookies(changed).size shouldBe 1
        opens(changed)

        testApp.service.accountVersions.bump(admin.persistedId)
        val cookies = Map(SessionController.AUTH_COOKIE_NAME -> changed.cookies(SessionController.AUTH_COOKIE_NAME))
        val set = send(
          "PUT",
          s"$host/htmx/users/r/$repoId/password",
          ujson.Obj(Api.Field.User.ACCOUNT_ID -> admin.persistedId, Api.Field.User.PASSWORD -> "password 3"),
          cookies)
        set.statusCode shouldBe 200
        sessionCookies(set).size shouldBe 1
        opens(set)
    }
  }

  test("The account info dialog shows account details, Permissions in each Library and timestamps") {

    /**
     * Setup:
     *
     * A User holding Import, Curate own and Organize in the Library it is logged in to, and every Permission in a second one;
     * then an Admin, and a Guest, each logged in to a Library.
     *
     * Assertions:
     *
     * The User's dialog, in its type's color, shows the account and its type, the three Permissions held here, its two Libraries
     * and 13 Permissions with this Library marked, no Create Libraries, and as instants for the browser's zone its creation, last
     * login and this session's expiry. It offers Change password and Log out, which submits the nav's form.
     *
     * Edge cases:
     *
     * The Admin's shows every Permission, all Libraries and Create Libraries; the Guest's access only, in its one Library.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import, Permission.CurateOwn, Permission.Organize))
    val user = testContext.user
    val here = testContext.repositories.find(_.persistedId == repoId).get
    val second = addLibrary(s"Client ${Util.randomStr(6)}", user)

    withServer(App) {
      host =>
        val answer = get(s"$host/htmx/account/r/$repoId/dialogs/info")
        answer.statusCode shouldBe 200
        val dialog = answer.text()
        dialog should include(s"""data-app-modal-title="${C.UI.ACCOUNT_INFO_DIALOG_TITLE}"""")
        dialog should include(s"""data-account-type="${AccountType.User}"""")
        dialog should include(user.name)
        dialog should include(s"@${user.username}")
        dialog should include(user.email)
        dialog should include(AccountType.User.description)

        val herePermissions = dialog.split("""<dd class="here">""")(1).split("</dd>")(0)
        for (permission <- List(Permission.Import, Permission.CurateOwn, Permission.Organize)) {
          herePermissions should include(s"<li>${permission.label}</li>")
        }
        (herePermissions should not).include(Permission.Purge.label)

        dialog should include("2 Libraries · 13 Permissions")
        dialog should include(here.name)
        dialog should include(second.name)
        dialog should include(Permission.values.map(_.label).mkString(", "))
        dialog should include("""<span class="current">""")
        dialog should include("<dt>Create Libraries</dt><dd>No</dd>")

        val times = users.accountTimes(user.persistedId)
        val expiresAt =
          App.altitude.service.paseto.readToken(testContext.cookies(SessionController.AUTH_COOKIE_NAME).getValue).get.expiresAt
        dialog should include(s"""<time datetime="${times.createdAt.get}"""")
        dialog should include(s"""<time datetime="${times.lastLoginAt.get}"""")
        dialog should include(s"""<time datetime="$expiresAt"""")
        dialog should include("""hx-get="/htmx/account/dialogs/password"""")
        dialog should include("""<button type="submit" class="action-button" form="logoutForm">""")
    }

    testContext = new altitude.test.TestContext(testApp)
    val adminRepoId = loginAs(AccountType.Admin, Permissions.all)
    withServer(App) {
      host =>
        val dialog = get(s"$host/htmx/account/r/$adminRepoId/dialogs/info").text()
        dialog should include(s"""data-account-type="${AccountType.Admin}"""")
        dialog should include("Every Permission")
        dialog should include("All Libraries")
        dialog should include("<dt>Create Libraries</dt><dd>Yes</dd>")
    }

    testContext = new altitude.test.TestContext(testApp)
    val guestRepoId = loginAs(AccountType.Guest, Permissions.none)
    withServer(App) {
      host =>
        val dialog = get(s"$host/htmx/account/r/$guestRepoId/dialogs/info").text()
        dialog should include(s"""data-account-type="${AccountType.Guest}"""")
        dialog.split("""<dd class="here">""")(1).split("</dd>")(0) should include("Access only")
        dialog should include("<summary>1 Library</summary>")
    }
  }

  test("An account can change its password using the current one and continue with a new session token") {

    /**
     * Setup:
     *
     * A Guest logged in to a Library, and a second session of it; the Guest sends a wrong current password, then a new password
     * that is too short, then a mismatched repeat, then a valid change.
     *
     * Assertions:
     *
     * The first three answer the dialog with the error under its field; the too-short password marks the new password's field
     * alone. The valid change sets a new session cookie that opens the Library, the second session is refused, and the new
     * password logs in.
     */
    val repoId = loginAs(AccountType.Guest, Permissions.none)
    val guest = testContext.user

    withServer(App) {
      host =>
        val other = cookiesOf(host, guest)
        val url = s"$host/htmx/account/password"
        def change(current: String, chosen: String, repeated: String) = send(
          "PUT",
          url,
          ujson.Obj(
            Api.Field.User.CURRENT_PASSWORD -> current,
            Api.Field.User.NEW_PASSWORD -> chosen,
            Api.Field.User.NEW_PASSWORD2 -> repeated))

        get(s"$host/htmx/account/dialogs/password").text() should include(s"""name="${Api.Field.User.CURRENT_PASSWORD}"""")
        change("wrong one", "password 2", "password 2").text() should include(
          s"""<div class="error">${C.Msg.Err.WRONG_PASSWORD}</div>""")
        val tooShort = change(altitude.test.TestContext.USER_PASSWORD, "short", "short").text()
        """<input [^>]*name="([^"]*)"[^>]* class="error">""".r.findAllMatchIn(tooShort).map(_.group(1)).toList shouldBe
          List(Api.Field.User.NEW_PASSWORD)
        change(altitude.test.TestContext.USER_PASSWORD, "password 2", "password 3").text() should include(
          s"""<div class="error">${C.Msg.Err.PASSWORDS_DO_NOT_MATCH}</div>""")

        val changed = change(altitude.test.TestContext.USER_PASSWORD, "password 2", "password 2")
        changed.statusCode shouldBe 200
        val renewed = changed.cookies(SessionController.AUTH_COOKIE_NAME)
        get(s"$host/r/$repoId", Map(SessionController.AUTH_COOKIE_NAME -> renewed)).statusCode shouldBe 200
        get(s"$host/r/$repoId", other).statusCode shouldBe 302
        users.loginAndSetUser(guest.username, "password 2").isDefined shouldBe true
    }
  }

  test("Create Users or Create Guests in any Library opens Users from every accessible Library") {

    /**
     * Setup:
     *
     * A User holding Create Users in one Library and Import alone in a second, logged in; a second User holding Import in that
     * second Library alone.
     *
     * Assertions:
     *
     * Through the second Library, where it holds neither create Permission, the first User gets the Users entry, page, cards and
     * Add User form, which offers the first Library. The second User gets no entry and a 403 from the page.
     */
    val first = testApp.service.repository.getById(loginAs(AccountType.User, Permissions.of(Permission.CreateUsers)))
    val creator = testContext.user
    val second = library()
    testContext.grant(creator, second, Permissions.of(Permission.Import))
    login()
    val bystander = testContext.persistUser()
    testContext.grant(bystander, second, Permissions.of(Permission.Import))
    val repoId = second.persistedId

    withServer(App) {
      host =>
        get(s"$host/r/$repoId").text() should include(s"""href="/users/r/$repoId"""")
        get(s"$host/users/r/$repoId").statusCode shouldBe 200
        get(s"$host/htmx/users/r/$repoId/accounts").statusCode shouldBe 200
        val form = get(s"$host/htmx/users/r/$repoId/dialogs/add")
        form.statusCode shouldBe 200
        form.text() should include(s"""value="${first.persistedId}"""")

        val bystanderCookies = cookiesOf(host, bystander)
        (get(s"$host/r/$repoId", bystanderCookies).text() should not).include(s"""href="/users/r/$repoId"""")
        get(s"$host/users/r/$repoId", bystanderCookies).statusCode shouldBe 403
    }
  }

  test("An Admin's change to an account's flag or type reaches the affected session on its next request") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a User holding every Permission there, logged in too. The Admin gives the User the
     * Create Libraries flag through the edit form, then makes it a Guest.
     *
     * Assertions:
     *
     * The User's open session is refused the New library dialog before the flag and opens it after. Once a Guest, the same
     * session is refused Triage, which it saw before.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val admin = testContext.user
    val user = created(admin, AccountType.User, Map(repoId -> Permissions.all))
    val mine = testApp.service.repository.getById(repoId)

    withServer(App) {
      host =>
        val userCookies = requests
          .post(s"$host/login", data = Map("login" -> user.username, "password" -> "password 1"), maxRedirects = 0, check = false)
          .cookies
        val newLibrary = s"$host/htmx/library/r/$repoId/dialogs/new"
        val triage = s"$host/r/$repoId?${Api.Field.Search.VIEW}=${C.Search.View.TRIAGE}"
        get(newLibrary, userCookies).statusCode shouldBe 403
        get(triage, userCookies).statusCode shouldBe 200

        def edit(more: ujson.Obj) =
          send(
            "PUT",
            s"$host/htmx/users/r/$repoId/edit",
            merged(
              addBody(user.username, Map(mine -> Permission.values.toList)),
              ujson.Obj.from(
                ujson
                  .Obj(
                    Api.Field.User.ACCOUNT_ID -> user.persistedId,
                    Api.Field.User.NAME -> user.name,
                    Api.Field.User.EMAIL -> user.email,
                    Api.Field.User.OPENED_STATE -> users.openForEdit(user.persistedId).state
                  )
                  .value ++ more.value)
            )
          ).headers.get("hx-retarget") shouldBe None

        edit(ujson.Obj(Api.Field.User.CAN_CREATE_LIBRARIES -> "true"))
        get(newLibrary, userCookies).statusCode shouldBe 200

        edit(ujson.Obj(Api.Field.User.ACCOUNT_TYPE -> "Guest"))
        get(triage, userCookies).statusCode shouldBe 403
    }
  }

  test("A rejected edit keeps the stored name in the title and preserves the new-Library grant choices even when switched off") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a User it created there; the Admin saves the User's edit form with a refused name and
     * the new-Library switch off, so the form sends no chips.
     *
     * Assertions:
     *
     * The refused form is titled with the stored name, not the typed one, and its state holds the new-Library preset, Import and
     * Curate own, for the chips once the switch is turned on.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val user = created(testContext.user, AccountType.User, Map(repoId -> Permissions.none))

    withServer(App) {
      host =>
        val refused = send(
          "PUT",
          s"$host/htmx/users/r/$repoId/edit",
          merged(
            addBody(user.username, Map(testApp.service.repository.getById(repoId) -> Nil)),
            ujson.Obj(
              Api.Field.User.ACCOUNT_ID -> user.persistedId,
              Api.Field.User.NAME -> "x",
              Api.Field.User.EMAIL -> user.email,
              Api.Field.User.OPENED_STATE -> users.openForEdit(user.persistedId).state
            )
          )
        )
        refused.headers("hx-retarget") shouldBe Seq("this")
        val form = refused.text()
        form should include(s"""data-app-modal-title="Edit ${user.name}"""")
        form should include("&quot;newLibraryPermissions&quot;:[&quot;Import&quot;,&quot;CurateOwn&quot;]")
    }
  }

  test("Users routes return 400 for invalid account or Library UUIDs and change nothing") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a User it created there.
     *
     * Assertions:
     *
     * A non-UUID account ID is a 400 in every dialog's and the delete's query and in every write's body; a non-UUID Library ID is
     * a 400 in an added account's Libraries or Permissions. No account is added, and the User stays active.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val user = created(testContext.user, AccountType.User, Map(repoId -> Permissions.none))
    val notUuid = "not-a-uuid\nforged"
    val accountId = Api.Field.User.ACCOUNT_ID

    withServer(App) {
      host =>
        val base = s"$host/htmx/users/r/$repoId"
        for (dialog <- List("edit", "set-password", "delete")) withClue(s"[$dialog]: ") {
          requests
            .get(s"$base/dialogs/$dialog", params = Map(accountId -> notUuid), cookies = testContext.cookies, check = false)
            .statusCode shouldBe 400
        }
        requests
          .delete(
            s"$base/account",
            params = Map(accountId -> notUuid),
            headers = Map("Accept-Encoding" -> "identity"),
            cookies = testContext.cookies,
            check = false)
          .statusCode shouldBe 400
        for (write <- List("password", "deactivate", "reactivate")) withClue(s"[$write]: ") {
          send(
            "PUT",
            s"$base/$write",
            ujson.Obj(accountId -> notUuid, Api.Field.User.PASSWORD -> "password 2")).statusCode shouldBe
            400
        }
        val mine = testApp.service.repository.getById(repoId)
        send(
          "PUT",
          s"$base/edit",
          merged(addBody(user.username, Map(mine -> Nil)), ujson.Obj(accountId -> notUuid))).statusCode shouldBe
          400

        val username = s"n.${Util.randomStr(6)}"
        val badLibrary = merged(addBody(username, Map.empty), ujson.Obj(Api.Field.User.LIBRARY_IDS -> ujson.Arr(notUuid)))
        val badPermission =
          merged(addBody(username, Map.empty), ujson.Obj(Api.Field.User.PERMISSIONS -> ujson.Arr(s"$notUuid:Import")))
        send("POST", s"$base/add", badLibrary).statusCode shouldBe 400
        send("POST", s"$base/add", badPermission).statusCode shouldBe 400
        testApp.txManager.asReadOnly {
          testApp.DAO.user.manyBySqlQuery("SELECT id FROM account WHERE username = ?", List(username))
        } shouldBe empty
        users.getById(user.persistedId).isActive shouldBe true
    }
  }
}
