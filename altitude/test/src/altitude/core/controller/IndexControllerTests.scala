package altitude.core.controller

import altitude.test.Markup.divIn
import altitude.test.Markup.plain
import altitude.test.Markup.valuesOf
import altitude.test.TestContext
import java.net.HttpCookie
import java.net.URLEncoder
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, have, include, not, should, shouldBe, startWith }

import altitude.core.App
import altitude.core.Assets
import altitude.core.Const
import altitude.core.Look
import altitude.core.ObjectStoreException
import altitude.core.models.AccountType
import altitude.core.models.CustomFieldType
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Storage

@DoNotDiscover class IndexControllerTests extends ControllerTestCore {

  /*
  FIXME: This does not pass within the context of other tests (but will pass on its own) - what state is being shared across tests that is causing this to fail?
  test("A new installation redirects to the Setup page") {
    uninitializeInstance()

    withServer(App) { host =>
      uninitializeInstance()
      testApp.service.system.readMetadata.isInitialized shouldBe false
      val response = requests.get(s"$host/")
      response.url should endWith("/setup")
    }
  }
   */

  test("A protected route requires login after setup") {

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

  test("An asset URL opens the main page with or without the Detail panel parameter") {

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

  test("The main page includes the Batch op confirmation host in every view") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * Browse, Triage and the Trash each hold one footer that htmx issues the request from, with a JSON body. A new request
     * replaces a pending one, and the footer has no field, since htmx would send it with every request.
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

  test("The main page opens one progress feed in every view, and none for a Guest") {

    /**
     * Setup:
     *
     * A Library that a Guest and a User with no Permission can see, each logged in.
     *
     * Assertions:
     *
     * Browse, Triage and the Trash each hold one element that connects the User to the Library's progress feed. Browse, the one
     * view a Guest may open, holds none for the Guest.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      host =>
        val cases = List(
          (AccountType.User, List("repository", "triage", "trashbin"), List(s"/progress/r/${library.persistedId}/feed")),
          (AccountType.Guest, List("repository"), Nil)
        )

        for ((accountType, views, feeds) <- cases) {
          val cookies = sessionOf(host, library, accountType, Permissions.none)
          for (view <- views) withClue(s"[$accountType, $view]: ") {
            val page = requests.get(s"$host/r/${library.persistedId}", params = Map("view" -> view), cookies = cookies).text()
            "<[^>]* data-app-progress-feed[^>]*>".r.findAllIn(page).toList.flatMap(valuesOf(_, "hx-ws:connect")) shouldBe feeds
          }
        }
    }
  }

  test("The Fields tab shows once it has a field to list, which without Edit metadata is one that can be searched") {

    /**
     * Setup:
     *
     * A Library that three accounts have access to: a User holding Edit metadata, a User without a Permission, and a Guest. It
     * starts with no Custom field.
     *
     * Assertions:
     *
     * With no field nobody has the tab. A keyword field without Presets, and one that uses Presets but has none, give it to the
     * holder of Edit metadata alone. A first Preset gives it to all three, and so does a boolean field once that Preset is gone.
     *
     * Edge cases:
     *
     * The Trash, which refuses a Guest, has no tab for either User.
     */
    val library = testContext.persistRepository()
    val fields = testApp.service.customField

    withServer(App) {
      host =>
        val sessions = List(
          "editor" -> sessionOf(host, library, AccountType.User, Permissions.of(Permission.EditMetadata)),
          "member" -> sessionOf(host, library, AccountType.User, Permissions.none),
          "guest" -> sessionOf(host, library, AccountType.Guest, Permissions.none)
        )
        def hasTheTab(cookies: Map[String, HttpCookie], view: String): Boolean =
          requests
            .get(s"$host/r/${library.persistedId}", params = Map("view" -> view), cookies = cookies)
            .text()
            .contains("""id="fieldsTab"""")
        def haveTheTab: List[String] =
          sessions.collect { case (name, cookies) if hasTheTab(cookies, Const.Search.View.DEFAULT) => name }

        haveTheTab shouldBe Nil

        fields.add("Note", CustomFieldType.Keyword)
        val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = false)
        haveTheTab shouldBe List("editor")

        fields.addPreset(colour, "Red")
        haveTheTab shouldBe List("editor", "member", "guest")

        fields.delete(colour, confirmed = 0)
        haveTheTab shouldBe List("editor")
        fields.add("Printed", CustomFieldType.Boolean)
        haveTheTab shouldBe List("editor", "member", "guest")

        sessions.init.map((_, cookies) => hasTheTab(cookies, Const.Search.View.TRASHBIN)) shouldBe List(false, false)
    }
  }

  test("Every account is told that the Library's files cannot be reached, but only an Admin is told why") {

    /**
     * Setup:
     *
     * A Library that an Admin, a User with every Permission and a Guest can see, each logged in. Its Object store does not
     * answer, and later does.
     *
     * Assertions:
     *
     * The main page shows each of them the notice. The Admin's gives the reason, and so does the route that the page reads it
     * from again. Once the Library is Reachable, the notice is still on the page, hidden, as the page shows it by itself in the
     * next outage.
     *
     * Edge cases:
     *
     * The reason is nowhere on the page of the User or of the Guest, and the route refuses both. While the Library was on This
     * server, no page had a notice, not even a hidden one.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val reason = ObjectStoreException.Reason.Unreachable.cause

    withServer(App) {
      host =>
        def page(cookies: Map[String, HttpCookie]): String = requests.get(s"$host/r/$repoId", cookies = cookies).text()

        /** For each notice on the page, whether it is hidden */
        def notices(page: String): List[Boolean] =
          "<div [^>]*data-app-files-notice[^>]*>".r.findAllIn(page).map(_.contains(" hidden")).toList
        val admin = cookiesOf(host, testContext.persistAdmin())
        val user = sessionOf(host, library, AccountType.User, Permissions.all)
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        notices(page(admin)) shouldBe Nil
        cutOff(library)

        for ((who, cookies, isTold) <- List(("Admin", admin, true), ("User", user, false), ("Guest", guest, false)))
          withClue(s"$who: ") {
            val shown = page(cookies)
            notices(shown) shouldBe List(false)
            shown.contains(reason) shouldBe isTold

            val asked = requests.get(s"$host/htmx/library/r/$repoId/unreachable-reason", cookies = cookies, check = false)
            asked.statusCode shouldBe (if (isTold) 200 else 403)
            asked.text().contains(reason) shouldBe isTold
          }

        serverFileStores.answering(serverFileStores.markerFor) {
          serverFileStores.checkAgain()
          eventually(notices(page(user)) shouldBe List(true))
        }
    }
  }

  test("Each Actions menu opens its own panel, and the page has unique IDs") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an asset in Browse, one in Triage and one in the Trash. Each view's main page is read,
     * with the results it loads, as the browser holds the two together.
     *
     * Assertions:
     *
     * The results and the footer hold a copy of the Batch ops each, with an Actions menu whose trigger names the panel beside it,
     * by an ID that the other copy lacks. The panel's actions ask for a move to a folder, an add to an album, an add to a
     * Location, a Stack and an Unstack, in that order. No ID appears twice in the main page, in the results or across both.
     *
     * Edge cases:
     *
     * The trigger is named by the words it shows, which a narrow pane hides: its title repeats them, and it has no label that
     * would be read in their place.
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
            """Const\.events\.(\w+)\)""".r.findAllMatchIn(items).map(_.group(1)).toList shouldBe
              List(
                "batchMoveToFolderRequested",
                "batchAddToAlbumRequested",
                "batchSetLocationRequested",
                "batchStackRequested",
                "batchUnstackRequested")

            val opening = menu.substring(menu.indexOf("<button"), menu.indexOf("</button>"))
            opening should include(s"""id="$trigger"""")
            plain(opening).nonEmpty shouldBe true
            valuesOf(opening, "aria-label") shouldBe Nil
            valuesOf(opening, "title") shouldBe List(plain(opening).trim)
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

  test("An asset page redirects anonymous visitors to login and returns them to the asset afterward") {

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
     * The Search form is in the nav of the main page, the import page and a nav reload. Its placeholder in the Triage view, whose
     * search covers only Triage, differs from the one it has everywhere else; a nav reload follows the entry it is asked for.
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
          """<input type="search"[^>]* name="q"[^>]*\bplaceholder="([^"]*)"""".r.findFirstMatchIn(page).get.group(1)

        val elsewhere = placeholder(get(s"r/$repoId"))
        placeholder(get(s"r/$repoId?view=trashbin")) shouldBe elsewhere
        placeholder(get(s"pipeline/r/$repoId")) shouldBe elsewhere
        placeholder(get(s"htmx/nav/r/$repoId")) shouldBe elsewhere
        val inTriage = placeholder(get(s"r/$repoId?view=triage"))
        (inTriage should not).be(elsewhere)
        placeholder(get(s"htmx/nav/r/$repoId?current=triage")) shouldBe inTriage
    }
  }

  test("The nav marks the current page, and a nav reload marks the requested entry") {

    /**
     * Setup:
     *
     * A logged-in Admin's repository (an Admin, so the Defaults page answers).
     *
     * Assertions:
     *
     * The main page marks Browse or the view its URL asks for, the import page its own entry, both settings pages the Settings
     * entry, and a nav reload the entry passed as `current`, or none.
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
        current(get(s"settings/defaults/r/$repoId")) shouldBe Some("settings")
        current(get(s"settings/preferences/r/$repoId")) shouldBe Some("settings")
        current(get(s"htmx/nav/r/$repoId", Map("current" -> "trashbin"))) shouldBe Some("trashbin")
        current(get(s"htmx/nav/r/$repoId")) shouldBe None
    }
  }

  test("The tab title escapes and bidi-isolates the Library name") {

    /**
     * Setup:
     *
     * A logged-in Admin with the Library "Smith & Sons".
     *
     * Assertions:
     *
     * The title of the main page and of the import page holds the Library's name HTML-escaped, as a first-strong isolate (U+2068
     * … U+2069), so a right-to-left name neither sets the title's direction nor reorders the text beside it.
     */
    val admin = testContext.persistAdmin()
    val repoId = addLibrary("Smith & Sons", admin).persistedId
    login()

    withServer(App) {
      host =>
        def title(path: String): String = {
          val response = requests.get(s"$host/$path", cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          """<title>([^<]*)</title>""".r.findFirstMatchIn(response.text()).map(_.group(1)).getOrElse("")
        }

        for (path <- List(s"r/$repoId", s"pipeline/r/$repoId")) withClue(path) {
          title(path) should include("\u2068Smith &amp; Sons\u2069")
        }
    }
  }

  test("An unknown or inaccessible Library returns Library not found as plain text or as JSON for an API request") {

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

  test("A Library ID with a trailing space returns Library not found even for an accessible Library") {

    /**
     * Setup:
     *
     * A logged-in User's Library, and its ID padded with a space (`%20`) in the path of its main page and of an API request.
     *
     * Assertions:
     *
     * Both answer the 404 of an unknown Library, plain text for the page and JSON for the API, while the unpadded ID opens the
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

  test("Admins can open any Library, and Users and Guests need a grant in the Library they open") {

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

  test("Browse links to the current Library, and the Library menu lists accessible Libraries and offers New library to Admins") {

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

        for (page <- List(mainPage, get(s"pipeline/r/$repoId"), get(s"settings/defaults/r/$repoId"))) {
          val browseLink =
            s"""<div class="menu repository"[^>]*>\\s*<a [^>]*href="/r/$repoId"><i class="fas fa-database"></i><span>[^<]*</span></a>""".r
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
    testApp.service.repository.addRepository("Nobody's", Storage.ThisServer)

    withServer(App) {
      host =>
        val page = requests.get(s"$host/r/$repoId", cookies = testContext.cookies, check = false).text()
        browseMenuOptions(page) shouldBe List((s"/r/$repoId", name, true))
        browseMenu(page).contains("<hr>") shouldBe false
        page.contains(Const.UI.NEW_LIBRARY_OPTION) shouldBe false
        page.contains("/dialogs/new") shouldBe false
    }
  }

  test("A nav reload leaves the Library menu host empty after the Browse link so the page can reinsert the menu") {

    /**
     * Setup:
     *
     * A logged-in Admin with two Libraries.
     *
     * Assertions:
     *
     * A nav reload's Browse cell holds the Browse link, then the Library menu's host, `hx-preserve` and empty, since htmx keeps
     * the page's built host and drops the reload's. The Settings menu's host comes whole, as nothing keeps it.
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
          s"""<div class="menu repository">\\s*<a [^>]*href="/r/$repoId"><i class="fas fa-database"></i><span>[^<]*</span></a>\\s*<div id="libraryMenuHost" hx-preserve></div>\\s*</div>""".r
        emptyHost.findFirstIn(nav).isDefined shouldBe true
        nav.contains("""data-choice-menu="Library"""") shouldBe false
        nav should include("""<div id="settingsMenuHost" data-choice-menu="Settings"""")
        nav.contains("Library A") shouldBe false
        nav.contains(Const.UI.NEW_LIBRARY_OPTION) shouldBe false
    }
  }

  private def landing(host: String): Seq[String] =
    requests.get(s"$host/", cookies = testContext.cookies, maxRedirects = 0, check = false).headers("location")

  test("The root route opens the last active Library and follows changes made in the same session") {

    /**
     * Setup:
     *
     * A logged-in User with grants in Libraries A, B and C, B recorded as the last active one before the login.
     *
     * Assertions:
     *
     * `/` redirects to B, and once C's main page has loaded, to C.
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

  test("The root route falls back to and records the first accessible Library by name when the last active one is unavailable") {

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

  test("Login and the root route return a plain-text 404 when the user cannot access any Library") {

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

  test("Only full Library page loads record the last active Library") {

    /**
     * Setup:
     *
     * A logged-in Admin (so the Defaults page answers) with Libraries A and B, an image in A.
     *
     * Assertions:
     *
     * With B recorded, A's main page, Triage view, image page, Import and both settings pages each record A, and a reload writes
     * nothing.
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
            s"settings/defaults/r/$aId",
            s"settings/preferences/r/$aId")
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

  test("A full Library page still loads when recording it as the last active Library fails") {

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

  test("Every page links the look's stylesheet after the bundle, and a look with no light scheme offers no theme switch") {

    /**
     * Setup:
     *
     * A logged-in user's repository, on a server with the default look and then with Graphite, a look that has no light scheme.
     *
     * Assertions:
     *
     * With the default look the main page and the login page link no look stylesheet, run the script that shows the remembered
     * theme, and the nav has the theme switch. With Graphite both pages link its stylesheet after the bundle, neither runs that
     * script, and the nav has no theme switch.
     *
     * Edge cases:
     *
     * The stylesheet of every look but the default is served as CSS.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val themeBoot = "/static/js/theme-boot.js"
    val themeSwitch = "data-app-theme-switch"

    withServer(App) {
      host =>
        def mainPage(): String = requests.get(s"$host/r/$repoId", cookies = testContext.cookies).text()
        def loginPage(): String = requests.get(s"$host/login").text()

        Seq(mainPage(), loginPage()).foreach {
          page =>
            (page should not).include("/static/css/looks/")
            page should include(themeBoot)
        }
        mainPage() should include(themeSwitch)

        App.look = Look.Graphite
        try {
          val link = """<link rel="stylesheet" href="/static/css/looks/graphite.css">"""
          Seq(mainPage(), loginPage()).foreach {
            page =>
              page.indexOf(link) should be > page.indexOf(Assets.appCss)
              (page should not).include(themeBoot)
          }
          (mainPage() should not).include(themeSwitch)
        } finally App.look = Look.Default

        Look.values.flatMap(_.stylesheet).toSeq should have size (Look.values.length - 1)
        Look.values.flatMap(_.stylesheet).foreach {
          path =>
            withClue(path) {
              val response = requests.get(s"$host$path", check = false)
              response.statusCode shouldBe 200
              response.contentType.head should startWith("text/css")
            }
        }
    }
  }
}
