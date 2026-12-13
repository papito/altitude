package altitude.core.controller

import altitude.test.Markup.divIn
import altitude.test.Markup.plain
import altitude.test.Markup.valuesOf
import altitude.test.TestContext
import java.net.URLEncoder
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, have, include, not, should, shouldBe, startWith }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Permissions

@DoNotDiscover class IndexControllerTests extends ControllerTestCore {

  /*
  FIXME: This does not pass within the context of other tests (but will pass on its own) - what state is being shared across tests that is causing this to fail?
  test("New installation goes to setup page") {
    uninitializeInstance()

    withServer(App) { host =>
      uninitializeInstance()
      testApp.service.system.readMetadata.isInitialized shouldBe false
      val response = requests.get(s"$host/")
      response.url should endWith("/setup")
    }
  }
   */

  test("Unauthenticated initialized install is not allowed to access protected route") {

    /**
     * Setup:
     *
     * An initialized instance with a user's repository, and a client that has not logged in.
     *
     * Assertions:
     *
     * The main page redirects to login, carrying the page's address to return to.
     */
    val repo = testContext.persistRepository()
    testApp.service.system.readMetadata.isInitialized shouldBe true

    withServer(App) {
      host =>
        val response = requests.get(s"$host/r/${repo.persistedId}", maxRedirects = 0, check = false)
        response.statusCode shouldBe 302
        response.headers("location") shouldBe Seq(s"/login?redirect=${URLEncoder.encode(s"/r/${repo.persistedId}", "UTF-8")}")
    }
  }

  test("An asset's page is the main page, with or without the Detail panel in its URL") {

    /**
     * Setup:
     *
     * A logged-in user's repository holding an image.
     *
     * Assertions:
     *
     * The asset's URL answers the main page, with the Asset detail host and Browse marked, with and without the Detail panel's
     * parameter.
     */
    val repoId = testContext.persistRepository().persistedId
    login()

    withServer(App) {
      host =>
        val asset = testContext.persistAsset()

        def page(params: Map[String, String]): String = {
          val response = requests.get(
            s"$host/r/$repoId/asset/${asset.persistedId}",
            params = params,
            cookies = testContext.cookies,
            check = false)
          response.statusCode shouldBe 200
          response.text()
        }

        for (params <- Seq(Map.empty[String, String], Map("panel" -> "open"))) {
          val text = page(params)
          text should include("""id="imageDetailModalContent"""")
          text should include("""class="menu repository" aria-current="page"""")
        }
    }
  }

  test("The main page holds the element a Batch op's confirmation is asked for through, in every view") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * Browse, Triage and the Trash each hold one footer that htmx issues the request from: its body is JSON, one made while
     * another is out replaces it, and no field is in it, since htmx would send that along with every request.
     */
    val repoId = testContext.persistRepository().persistedId
    login()

    withServer(App) {
      host =>
        for (view <- Seq("repository", "triage", "trashbin")) withClue(view) {
          val page = requests.get(s"$host/r/$repoId", params = Map("view" -> view), cookies = testContext.cookies).text()

          page.split("""id="batchOpRequests"""").length shouldBe 2
          val footer = page.substring(page.indexOf("""<footer id="batchOpRequests""""), page.indexOf("</footer>"))
          footer should include("""<div class="batch-ops"""")
          val opening = footer.substring(0, footer.indexOf(">"))
          opening should include(" hx-json-enc")
          opening should include(""" hx-sync="replace"""")
          (footer should not).include(" name=")
        }
    }
  }

  test("The Move to menus of the two copies of the Batch ops open each its own panel, and no ID is twice on their page") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an asset in Browse, one in Triage and one in the Trash. Each view's main page is read,
     * with the results it loads, as the browser holds the two together.
     *
     * Assertions:
     *
     * The results and the footer hold a copy of the Batch ops each, with one menu whose trigger names the panel beside it, by an
     * ID the other copy has not. The panel holds Folder, Location and Album, in that order. No ID of the main page or of the
     * results is in either twice, or in both.
     *
     * Edge cases:
     *
     * The trigger is named by the words it shows: it has no label and no title that would be read in their place.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    testContext.insertAsset()
    testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testApp.service.library.recycleAssets(Set(testContext.insertAsset().persistedId))

    withServer(App) {
      host =>
        for (view <- Seq("repository", "triage", "trashbin")) withClue(s"$view: ") {
          val List(page, results) = List(s"$host/r/$repoId", s"$host/htmx/search/r/$repoId").map {
            requests.get(_, params = Map("view" -> view), cookies = testContext.cookies).text()
          }: @unchecked
          results should include("""id="asset-""")

          val panels = for (copy <- List(page, results)) yield {
            val menu = divIn(divIn(copy, """<div class="batch-ops""""), """<div class="menu-ctrl"""")
            val List(trigger, panel) = valuesOf(menu, "id"): @unchecked
            valuesOf(menu, "popovertarget") shouldBe List(panel)
            val items = divIn(menu, """<div class="context-menu"""")
            valuesOf(items, "id") shouldBe List(panel)
            plain(items) shouldBe "Folder Location Album"

            val opening = menu.substring(menu.indexOf("<button"), menu.indexOf("</button>"))
            opening should include(s"""id="$trigger"""")
            plain(opening) shouldBe "Move to…"
            valuesOf(opening, "aria-label") ++ valuesOf(opening, "title") shouldBe Nil
            panel
          }
          panels.distinct should have size 2

          val ids = valuesOf(page, "id") ++ valuesOf(results, "id")
          ids.diff(ids.distinct) shouldBe Nil
        }
    }
  }

  test("An asset's page opens for an asset in the trash") {

    /**
     * Setup:
     *
     * A logged-in user's repository holding a recycled image.
     *
     * Assertions:
     *
     * The asset's URL answers the main page, so reloading a detail opened from the trash does not lose it.
     */
    val repoId = testContext.persistRepository().persistedId
    login()

    withServer(App) {
      host =>
        val asset = testContext.persistAsset()
        testApp.service.library.recycleAssets(Set(asset.persistedId))

        val response = requests.get(s"$host/r/$repoId/asset/${asset.persistedId}", cookies = testContext.cookies, check = false)

        response.statusCode shouldBe 200
        response.text() should include("""id="imageDetailModalContent"""")
    }
  }

  test("An asset's page is not found for an unknown asset or another repository's") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second repository of theirs holding an image.
     *
     * Assertions:
     *
     * Through the first repository, the page is a 404 for an unknown asset ID and for the other repository's asset.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val foreign = testContext.persistAsset(repository = Some(otherRepo))
        testApp.service.repository.switchContextToRepository(repo)

        def status(assetId: String): Int =
          requests.get(s"$host/r/$repoId/asset/$assetId", cookies = testContext.cookies, check = false).statusCode

        status(java.util.UUID.randomUUID().toString) shouldBe 404
        status(foreign.persistedId) shouldBe 404
    }
  }

  test("An asset's page sends a client that has not logged in to the login page and back") {

    /**
     * Setup:
     *
     * An initialized instance with a user's repository, and a client that has not logged in.
     *
     * Assertions:
     *
     * The asset's URL redirects to login, carrying the whole address to return to, the Detail panel's parameter included.
     */
    val repoId = testContext.persistRepository().persistedId

    withServer(App) {
      host =>
        val assetPath = s"/r/$repoId/asset/${java.util.UUID.randomUUID()}?panel=open"
        val response = requests.get(s"$host$assetPath", maxRedirects = 0, check = false)

        response.statusCode shouldBe 302
        response.headers("location") shouldBe Seq(s"/login?redirect=${URLEncoder.encode(assetPath, "UTF-8")}")
    }
  }

  test("The Search input is in the nav of every page, and a nav reload keeps it there") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * The Search form is in the nav of the main page, the import page and a nav reload. Its placeholder names Triage in the
     * Triage view, the assets a search there covers, and is the quick search elsewhere; a nav reload follows the entry it is
     * asked for.
     */
    val repoId = testContext.persistRepository().persistedId
    login()

    withServer(App) {
      host =>
        def get(path: String): String = {
          val response = requests.get(s"$host/$path", cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          response.text()
        }
        val searchForm = """<form id="searchForm" role="search""""

        get(s"r/$repoId") should include(searchForm)
        get(s"pipeline/r/$repoId") should include(searchForm)
        get(s"htmx/nav/r/$repoId") should include(searchForm)

        def placeholder(page: String): String =
          """<input type="search" name="q"[^>]*\bplaceholder="([^"]*)"""".r.findFirstMatchIn(page).get.group(1)

        placeholder(get(s"r/$repoId")) shouldBe "quick search"
        placeholder(get(s"r/$repoId?view=trashbin")) shouldBe "quick search"
        placeholder(get(s"pipeline/r/$repoId")) shouldBe "quick search"
        placeholder(get(s"r/$repoId?view=triage")) shouldBe "search triage"
        placeholder(get(s"htmx/nav/r/$repoId?current=triage")) shouldBe "search triage"
        placeholder(get(s"htmx/nav/r/$repoId")) shouldBe "quick search"
    }
  }

  test("The nav marks the entry of the page shown, and a nav reload marks the entry it is asked for") {

    /**
     * Setup:
     *
     * A logged-in Admin's repository (an Admin, so the Settings page answers).
     *
     * Assertions:
     *
     * The main page marks Browse or the view its URL asks for, the import and settings pages their own entries, and a nav reload
     * the entry passed as `current`, or none.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        def get(path: String, params: Map[String, String] = Map.empty): String = {
          val response = requests.get(s"$host/$path", params = params, cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          response.text()
        }
        // The entry class of the one element carrying aria-current (an empty Triage or Trash entry can carry it too)
        val currentEntry = """class="menu ([a-z-]+)(?: empty)?" aria-current="page"""".r
        def current(page: String): Option[String] = {
          val marked = currentEntry.findAllMatchIn(page).map(_.group(1)).toList
          marked.size should be <= 1
          marked.headOption
        }

        current(get(s"r/$repoId")) shouldBe Some("repository")
        current(get(s"r/$repoId", Map("view" -> "triage"))) shouldBe Some("triage")
        current(get(s"pipeline/r/$repoId")) shouldBe Some("import")
        current(get(s"settings/r/$repoId")) shouldBe Some("settings")
        current(get(s"htmx/nav/r/$repoId", Map("current" -> "trashbin"))) shouldBe Some("trashbin")
        current(get(s"htmx/nav/r/$repoId")) shouldBe None
    }
  }

  test("Each page's browser tab title names its Library: alone on the main page, after the page's name elsewhere") {

    /**
     * Setup:
     *
     * A logged-in Admin (so the Settings page answers) with the Library "Smith & Sons".
     *
     * Assertions:
     *
     * The main page's title is the Library's name in any view, and the import and Settings pages put their own name first. The
     * Library's name is a first-strong isolate (U+2068 … U+2069), so a right-to-left name neither sets the title's direction nor
     * reorders the text beside it.
     *
     * Edge cases:
     *
     * The name is HTML-escaped in the title.
     */
    val admin = testContext.persistAdmin()
    val repoId = addLibrary("Smith & Sons", admin).persistedId
    login()

    withServer(App) {
      host =>
        def title(path: String, params: Map[String, String] = Map.empty): String = {
          val response = requests.get(s"$host/$path", params = params, cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          """<title>([^<]*)</title>""".r.findFirstMatchIn(response.text()).map(_.group(1)).getOrElse("")
        }

        // The name between FIRST STRONG ISOLATE and POP DIRECTIONAL ISOLATE
        val name = "\u2068Smith &amp; Sons\u2069"
        title(s"r/$repoId") shouldBe s"$name · Altitude"
        title(s"r/$repoId", Map(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE)) shouldBe s"$name · Altitude"
        title(s"pipeline/r/$repoId") shouldBe s"Import · $name · Altitude"
        title(s"settings/r/$repoId") shouldBe s"Settings · $name · Altitude"
    }
  }

  test("A Library that does not exist or is another user's is a plain-text Library not found, and JSON for an API request") {

    /**
     * Setup:
     *
     * A logged-in User's Library, and a Library another User holds a grant in and the first does not.
     *
     * Assertions:
     *
     * The main page of the other user's Library and of an unknown Library ID answer the same plain-text 404; an API request for
     * either is a JSON 404.
     */
    testContext.persistRepository()
    login()
    val stranger = testApp.service.user.add(testContext.makeUser(), TestContext.USER_PASSWORD)
    val strangersRepo = addLibrary("Stranger's library", stranger)

    withServer(App) {
      host =>
        for (repoId <- List(strangersRepo.persistedId, java.util.UUID.randomUUID().toString)) {
          val page = requests.get(s"$host/r/$repoId", cookies = testContext.cookies, check = false)
          page.statusCode shouldBe 404
          page.contentType.head should startWith("text/plain")
          page.text() shouldBe Const.Msg.Err.LIBRARY_NOT_FOUND

          val api = requests.get(s"$host/api/album/r/$repoId/list", cookies = testContext.cookies, check = false)
          api.statusCode shouldBe 404
          api.contentType.head should startWith("application/json")
        }
    }
  }

  test("A Library ID padded with a space is a Library not found, though the Library is the user's") {

    /**
     * Setup:
     *
     * A logged-in User's Library, and its ID padded with a space (`%20`) in the path of its main page and of an API request.
     *
     * Assertions:
     *
     * Both answer the 404 of an unknown Library, plain text for the page and JSON for the API, while the ID as it is opens the
     * page.
     *
     * Edge cases:
     *
     * This suite runs on SQLite, which never matched a padded ID, so it checks only the 404's shape. `RepositoryServiceTests`
     * proves on both engines that a padded ID is refused before any read, where PostgreSQL would otherwise match it.
     */
    val library = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        requests.get(s"$host/r/${library.persistedId}/", cookies = testContext.cookies, check = false).statusCode shouldBe 200

        val page = requests.get(s"$host/r/${library.persistedId}%20/", cookies = testContext.cookies, check = false)
        page.statusCode shouldBe 404
        page.contentType.head should startWith("text/plain")
        page.text() shouldBe Const.Msg.Err.LIBRARY_NOT_FOUND

        val api = requests.get(s"$host/api/album/r/${library.persistedId}%20/list", cookies = testContext.cookies, check = false)
        api.statusCode shouldBe 404
        api.contentType.head should startWith("application/json")
    }
  }

  test("An Admin opens every Library; a User and a Guest only one they hold a grant in") {

    /**
     * Setup:
     *
     * A Library a User and a Guest each hold a grant in, and a Library that grants nobody; an Admin, the User and the Guest, each
     * logged in on its own.
     *
     * Assertions:
     *
     * The Admin opens both Libraries. The User and the Guest open the first, and the second answers the plain-text 404 of an
     * unknown Library.
     */
    val shared = addLibrary("Shared", testApp.service.user.add(testContext.makeUser(), TestContext.USER_PASSWORD))
    val nobodys = addLibrary("Nobody's", testApp.service.user.add(testContext.makeAdminUser(), TestContext.USER_PASSWORD))

    val opens = List(AccountType.Admin -> Set(shared, nobodys), AccountType.User -> Set(shared), AccountType.Guest -> Set(shared))

    for ((accountType, opened) <- opens) withClue(s"[$accountType]: ") {
      testContext = new TestContext(testApp)
      val account = testContext.persistUser(Some(testContext.makeUser().copy(accountType = accountType)))
      if (accountType != AccountType.Admin) {
        val permissions = if (accountType == AccountType.User) Permissions.all else Permissions.none
        testContext.grant(account, shared, permissions)
      }
      login()

      withServer(App) {
        host =>
          for (library <- List(shared, nobodys)) withClue(s"[${library.name}]: ") {
            val page = requests.get(s"$host/r/${library.persistedId}", cookies = testContext.cookies, check = false)
            if (opened.contains(library)) page.statusCode shouldBe 200
            else {
              page.statusCode shouldBe 404
              page.text() shouldBe Const.Msg.Err.LIBRARY_NOT_FOUND
            }
          }
      }
    }
  }

  /** The Library menu's host in `page`: from its opening tag to the end of the host, which holds no other `div` */
  private def browseMenu(page: String): String = {
    val start = page.indexOf("""data-choice-menu="Library"""")
    start should be >= 0
    page.substring(start, page.indexOf("</div>", start))
  }

  /** The Library menu's options in order: link, title, and whether it is checked */
  private def browseMenuOptions(page: String): List[(String, String, Boolean)] =
    """<a href="([^"]+)" title="([^"]*)"( aria-checked="true")?>""".r
      .findAllMatchIn(browseMenu(page))
      .map(m => (m.group(1), m.group(2), m.group(3) != null))
      .toList

  test(
    "The nav's Browse links the current Library's main page, and its Library menu lists the account's Libraries and offers an Admin New library") {

    /**
     * Setup:
     *
     * A logged-in Admin, the Libraries "Client 10", "client 2" and "Alpha", and a Library "Beta" a User holds a grant in.
     *
     * Assertions:
     *
     * On the main, Import and Settings pages of "client 2", the Browse cell holds a Browse link to its main page, then the
     * Library menu, whose trigger shows the Library's name alone. The menu lists the Libraries in natural, case-insensitive
     * order, each linking to its main page, "client 2" alone checked, then a separator and New library, which loads its dialog
     * into the popover. The main page's Browse cell keeps `aria-current`.
     *
     * Edge cases:
     *
     * The User's Library is listed too: an Admin sees every Library.
     */
    val admin = testContext.persistAdmin()
    val client10 = addLibrary("Client 10", admin)
    val client2 = addLibrary("client 2", admin)
    val alpha = addLibrary("Alpha", admin)
    // Not one of the test context's users, whose one user logs in
    val beta = addLibrary("Beta", testApp.service.user.add(testContext.makeUser(), TestContext.USER_PASSWORD))
    login()
    val repoId = client2.persistedId

    withServer(App) {
      host =>
        def get(path: String): String = {
          val response = requests.get(s"$host/$path", cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          response.text()
        }

        val mainPage = get(s"r/$repoId")
        mainPage should include("""<div class="menu repository" aria-current="page">""")

        for (page <- List(mainPage, get(s"pipeline/r/$repoId"), get(s"settings/r/$repoId"))) {
          val browseLink =
            s"""<div class="menu repository"[^>]*>\\s*<a href="/r/$repoId"><i class="fas fa-database"></i><span>Browse</span></a>""".r
          browseLink.findFirstIn(page).isDefined shouldBe true
          val menu = browseMenu(page)
          menu should include("data-choice-menu-choice-only")
          menu.contains("data-choice-menu-icon") shouldBe false
          browseMenuOptions(page) shouldBe List(
            (s"/r/${alpha.persistedId}", "Alpha", false),
            (s"/r/${beta.persistedId}", "Beta", false),
            (s"/r/$repoId", "client 2", true),
            (s"/r/${client10.persistedId}", "Client 10", false)
          )
          menu should include("<hr>")
          menu should include(s"""hx-get="/htmx/library/r/$repoId/dialogs/new"""")
          menu should include("""hx-target="#popoverContent"""")
          menu should include(s">${Const.UI.NEW_LIBRARY_OPTION}</button>")
        }
    }
  }

  test("A User's Library menu lists the Libraries they hold a grant in and offers no New library") {

    /**
     * Setup:
     *
     * A logged-in User's Library, and a Library that grants nobody.
     *
     * Assertions:
     *
     * The Library menu lists the User's Library alone, checked, with no separator and no New library entry.
     */
    val repoId = loginAs(AccountType.User, Permissions.none)
    val name = testContext.repository.name
    testApp.service.repository.addRepository("Nobody's", Const.StorageEngineName.FS)

    withServer(App) {
      host =>
        val page = requests.get(s"$host/r/$repoId", cookies = testContext.cookies, check = false).text()
        browseMenuOptions(page) shouldBe List((s"/r/$repoId", name, true))
        browseMenu(page).contains("<hr>") shouldBe false
        page.contains(Const.UI.NEW_LIBRARY_OPTION) shouldBe false
        page.contains("/dialogs/new") shouldBe false
    }
  }

  test("A nav reload renders the Library menu's host empty, for the page's built one to take its place, after the Browse link") {

    /**
     * Setup:
     *
     * A logged-in Admin with two Libraries.
     *
     * Assertions:
     *
     * A nav reload's Browse cell holds the Browse link, then the Library menu's host, `hx-preserve` and empty, since htmx keeps
     * the page's built host and drops the reload's.
     */
    val admin = testContext.persistAdmin()
    val repoId = addLibrary("Library A", admin).persistedId
    addLibrary("Library B", admin)
    login()

    withServer(App) {
      host =>
        val response = requests.get(s"$host/htmx/nav/r/$repoId", cookies = testContext.cookies, check = false)
        response.statusCode shouldBe 200
        val nav = response.text()
        val emptyHost =
          s"""<div class="menu repository">\\s*<a href="/r/$repoId"><i class="fas fa-database"></i><span>Browse</span></a>\\s*<div id="libraryMenuHost" hx-preserve></div>\\s*</div>""".r
        emptyHost.findFirstIn(nav).isDefined shouldBe true
        nav.contains("data-choice-menu") shouldBe false
        nav.contains("Library A") shouldBe false
        nav.contains(Const.UI.NEW_LIBRARY_OPTION) shouldBe false
    }
  }

  /** Where `/` sends the logged-in client */
  private def landing(host: String): Seq[String] =
    requests.get(s"$host/", cookies = testContext.cookies, maxRedirects = 0, check = false).headers("location")

  test("`/` opens the last active Library, and after a page load of another, that one, with the same login") {

    /**
     * Setup:
     *
     * A logged-in User with grants in Libraries A, B and C, B recorded as the last active one before the login.
     *
     * Assertions:
     *
     * `/` redirects to B, and once C's main page has loaded, to C, though the login's token predates the switch.
     */
    val user = testContext.persistUser()
    addLibrary("Library A", user)
    val b = addLibrary("Library B", user)
    val c = addLibrary("Library C", user)
    testApp.service.user.rememberLastActiveRepository(user, b.persistedId)
    login()

    withServer(App) {
      host =>
        landing(host) shouldBe Seq(s"/r/${b.persistedId}")
        requests.get(s"$host/r/${c.persistedId}", cookies = testContext.cookies).statusCode shouldBe 200
        landing(host) shouldBe Seq(s"/r/${c.persistedId}")
    }
  }

  test("`/` falls back to the first Library by name when the last active one is another user's or gone, and records it") {

    /**
     * Setup:
     *
     * A logged-in User's grants in the Libraries "Client 10" and "Client 2", the second added last, and another User's Library.
     *
     * Assertions:
     *
     * With the other user's Library, then an unknown ID, recorded as the last active one, `/` redirects to "Client 2" and records
     * it.
     */
    val user = testContext.persistUser()
    addLibrary("Client 10", user)
    val firstByName = addLibrary("Client 2", user)
    // Not one of the test context's users, whose one user logs in
    val foreign = addLibrary("Client 1", testApp.service.user.add(testContext.makeUser(), TestContext.USER_PASSWORD))
    login()

    withServer(App) {
      host =>
        for (lastActiveId <- List(foreign.persistedId, java.util.UUID.randomUUID().toString)) {
          withClue(s"[$lastActiveId]: ") {
            testApp.service.user.rememberLastActiveRepository(user, lastActiveId)
            landing(host) shouldBe Seq(s"/r/${firstByName.persistedId}")
            lastActiveRepoIdOf(user) shouldBe Some(firstByName.persistedId)
          }
        }
    }
  }

  test("A login and `/` of a user who can see no Library end in a plain not found, not a server error") {

    /**
     * Setup:
     *
     * A User who holds no grant.
     *
     * Assertions:
     *
     * The login redirects to `/`, which answers a plain-text 404 saying there is no library to open.
     */
    testContext.persistUser()

    withServer(App) {
      host =>
        val loginResponse = requests.post(
          s"$host/login",
          maxRedirects = 0,
          check = false,
          data = Map("login" -> testContext.user.email, "password" -> TestContext.USER_PASSWORD))
        loginResponse.statusCode shouldBe 302
        loginResponse.headers("location") shouldBe Seq("/")

        val response = requests.get(s"$host/", cookies = loginResponse.cookies, maxRedirects = 0, check = false)
        response.statusCode shouldBe 404
        response.text() shouldBe Const.Msg.Err.NO_LIBRARY
    }
  }

  test("Each full page of a Library records it as the last active one; a reload, a partial and an API call write nothing") {

    /**
     * Setup:
     *
     * A logged-in Admin (so the Settings page answers) with Libraries A and B, an image in A.
     *
     * Assertions:
     *
     * With B recorded, A's main page, Triage view, image page, Import and Settings each record A, and a reload writes nothing.
     *
     * Edge cases:
     *
     * With B recorded, A's nav reload, its folder tree API and an unknown asset's page leave B recorded and write nothing.
     */
    val admin = testContext.persistAdmin()
    val a = addLibrary("Library A", admin)
    val b = addLibrary("Library B", admin)
    login()

    withServer(App) {
      host =>
        testApp.service.repository.switchContextToRepository(a)
        val asset = testContext.persistAsset(repository = Some(a))
        val aId = a.persistedId

        for (
          path <- List(
            s"r/$aId",
            s"r/$aId?view=triage",
            s"r/$aId/asset/${asset.persistedId}",
            s"pipeline/r/$aId",
            s"settings/r/$aId")
        ) {
          assertPageRecords(host, admin, path, a, b)
        }

        testApp.service.user.rememberLastActiveRepository(admin, b.persistedId)
        val unrecorded =
          List(s"htmx/nav/r/$aId" -> 200, s"api/folder/r/$aId/tree" -> 200, s"r/$aId/asset/${java.util.UUID.randomUUID()}" -> 404)
        writesAccount(admin) {
          for ((path, status) <- unrecorded) {
            requests.get(s"$host/$path", cookies = testContext.cookies, check = false).statusCode shouldBe status
          }
        } shouldBe false
        lastActiveRepoIdOf(admin) shouldBe Some(b.persistedId)
    }
  }

  test("A full page of a Library answers though recording it as the last active one fails") {

    /**
     * Setup:
     *
     * A logged-in user with Libraries A and B, B recorded as the last active one, and a trigger refusing every account update.
     *
     * Assertions:
     *
     * A's main page and its Import page answer 200, and B stays recorded.
     */
    val user = testContext.persistUser()
    val a = addLibrary("Library A", user)
    val b = addLibrary("Library B", user)
    testApp.service.user.rememberLastActiveRepository(user, b.persistedId)
    login()

    def ddl(sql: String): Unit = testApp.txManager.withTransaction(testApp.DAO.user.updateByBySql(sql, Nil): Unit)
    ddl("CREATE TRIGGER refuse_account_update BEFORE UPDATE ON account BEGIN SELECT RAISE(ABORT, 'refused'); END")

    try
      withServer(App) {
        host =>
          for (path <- List(s"r/${a.persistedId}", s"pipeline/r/${a.persistedId}")) {
            withClue(s"[$path]: ") {
              requests.get(s"$host/$path", cookies = testContext.cookies, check = false).statusCode shouldBe 200
            }
          }
      }
    finally ddl("DROP TRIGGER refuse_account_update")

    lastActiveRepoIdOf(user) shouldBe Some(b.persistedId)
  }
}
