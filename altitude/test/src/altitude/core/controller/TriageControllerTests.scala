package altitude.core.controller

import altitude.test.Markup.cellsOf
import altitude.test.Markup.plain
import altitude.test.TestContext
import java.net.HttpCookie
import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.CustomFieldType
import altitude.core.models.Feature
import altitude.core.models.Folder
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Repository
import altitude.core.service.TriageService
import altitude.core.util.TriageSubset

@DoNotDiscover class TriageControllerTests extends ControllerTestCore {

  private def summary(host: String) =
    requests.get(
      s"$host/htmx/triage/r/${testContext.repositories.head.persistedId}/summary",
      cookies = testContext.cookies,
      check = false
    )

  /** A first page of Triage's results, unless `params` names another view, as the logged-in user or the session of `cookies` */
  private def results(host: String, params: Map[String, String], cookies: Map[String, HttpCookie] = testContext.cookies): String =
    requests
      .get(
        s"$host/htmx/search/r/${testContext.repository.persistedId}",
        params = Map("view" -> "triage") ++ params,
        cookies = cookies
      )
      .text()

  private val allButOrganize = Permissions(Permissions.all.mask & ~Permissions.of(Permission.Organize).mask)

  private val emptyStateStart = """<div id="emptyResults""""

  /**
   * The page from the empty state on. The results title comes before it, so an icon found here is the empty state's, not the
   * title's
   */
  private def emptyStateOf(page: String): String = {
    page should include(emptyStateStart)
    page.substring(page.indexOf(emptyStateStart))
  }

  private val sortButton = "sortOutOfTriage"

  private val curateAllButton = """id="curateSequences""""

  /**
   * The toolbar and Triage's row under it, which holds neither of Triage's two buttons, whichever the toolbar has. The toolbar is
   * cut before the Batch ops, which its Triage actions come before
   */
  private def toolbarAndRow(page: String): (String, String) = {
    val List(toolbar, batchOps, row, sortMenu) = List(
      """<div id="searchControl"""",
      """<div class="batch-ops"""",
      """<div id="triageRow">""",
      """data-choice-menu="Sort""""
    ).map(page.indexOf): @unchecked
    withClue("Toolbar, Batch ops, sort menu and row in order: ")(
      List(-1, toolbar, batchOps, sortMenu, row).sliding(2).forall(pair => pair.head < pair.last) shouldBe true)
    val rest = page.substring(row)
    (rest should not).include(sortButton)
    (rest should not).include(curateAllButton)
    (page.substring(toolbar, batchOps), rest)
  }

  /** A triaged asset in the folder and with the Date Taken given; in no folder and with no Date Taken by default */
  private def triaged(folder: Option[Folder] = None, originalCreatedAt: Option[LocalDateTime] = None): Asset =
    testContext.insertAsset(testContext.makeAsset(folder = folder, isTriaged = true, originalCreatedAt = originalCreatedAt))

  /** A triaged asset, as [[triaged]] makes it, with a Face of the person */
  private def triagedWithFaceOf(
      person: Person,
      folder: Option[Folder] = None,
      originalCreatedAt: Option[LocalDateTime] = None): Asset = {
    val asset = triaged(folder, originalCreatedAt)
    testContext.addTestFace(person, asset, TestContext.unitVector(1))
    asset
  }

  private def inFolder(folder: Folder): Asset = testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))

  private def repoId: String = testContext.repositories.head.persistedId

  /** The submit of a whole search's sort, with `body` as it is */
  private def postSort(host: String, body: String, cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    requests.post(
      s"$host/htmx/triage/r/$repoId/sort",
      headers = Map("Content-Type" -> "application/json"),
      data = body,
      cookies = cookies,
      check = false
    )

  /**
   * The sort of everything a Triage search matches: the view, unless `fields` names another, and `fields`, as its dialog's form
   * sends them, one JSON object of strings
   */
  private def submitSort(
      host: String,
      fields: Map[String, ujson.Value] = Map.empty,
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    postSort(host, ujson.write(ujson.Obj.from(Map("view" -> ujson.Str("triage")) ++ fields)), cookies)

  /** How many assets a submit says it sorted, in its success detail, whose names are those of every confirmed Batch op */
  private def sortedBy(response: requests.Response): Int = {
    response.statusCode shouldBe 200
    val detail = ujson.read(response.headers("app-success-detail").head)
    // Nothing a sort takes is in the Trash, nor an External asset
    (detail("duplicates").num, detail("external").num) shouldBe (0, 0)
    detail("taken").num.toInt
  }

  private def stillTriaged(assets: Asset*): Set[String] =
    assets.map(_.persistedId).filter(id => (testApp.service.asset.getById(id): Asset).isTriaged).toSet

  private val allOfTriage = """data-app-search-person-id="""""

  /** The text and the accessible name of the search trigger that opens `subset`, when there is one */
  private def subsetLink(html: String, subset: TriageSubset): Option[(String, String)] =
    s"""<a\\b([^>]*data-app-search-subset="${subset.apiValue}"[^>]*)>([^<]*)</a>""".r
      .findFirstMatchIn(html)
      .filter(_.group(1).contains("""data-app-search="click""""))
      .map(link => link.group(2).trim -> """aria-label="([^"]*)"""".r.findFirstMatchIn(link.group(1)).fold("")(_.group(1)))

  /** The cursor the page's last cell carries, when more results follow */
  private def cursorOf(page: String): Option[String] =
    "data-app-search-after=\"([^\"]+)\"".r.findFirstMatchIn(page).map(_.group(1))

  /**
   * A first page of results of `params` and each continuation after it, walked by cursor to the last, as the logged-in user. The
   * continuations hold one page of cells each, with no results around them.
   */
  private def pagesOf(host: String, params: Map[String, String]): List[String] = {
    val first = results(host, params)
    first :: List.unfold(cursorOf(first)) {
      _.map {
        after =>
          val page = results(host, params ++ Map("isContinuousScroll" -> "true", "after" -> after))
          page -> cursorOf(page)
      }
    }
  }

  /** A TODO row's badge, as (its to-do's API value, its glyph, its text) */
  private type Badge = (String, String, String)

  private val todoBadge =
    """<span class="todo-badge" data-triage-todo="([^"]*)"><i class="fas ([^"]*)" aria-hidden="true"></i>\s*([^<]*)</span>""".r

  /**
   * The badges of the TODO row that opens `html` (a route's entry) or the metadata in it (a cell). None when the markup holds no
   * TODO row; a row anywhere else, with any attribute but its class, or holding anything but badges, even a label, fails.
   */
  private def todoRowOf(html: String): Option[List[Badge]] =
    if (!html.contains("triageTodos") && !html.contains("todo-badge")) None
    else {
      val row = """(?s)^(?:.*?<div class="metadata">)?\s*<div class="triageTodos">\s*(.*?)\s*</div>""".r.findFirstMatchIn(html)
      withClue(s"No TODO row where one goes, in: $html\n")(row.isDefined shouldBe true)
      val content = row.get.group(1)
      withClue(s"A TODO row holds its badges alone: $content\n") {
        todoBadge.replaceAllIn(content, "").trim shouldBe ""
      }
      Some(todoBadge.findAllMatchIn(content).map(badge => (badge.group(1), badge.group(2), badge.group(3).trim)).toList)
    }

  /** The badges' plain glyphs: a badge is the to-do itself, where a subset's title shows what it lacks */
  private val glyphs = Map(
    TriageSubset.NoFolder -> "fa-folder",
    TriageSubset.NoLocation -> "fa-map-marker-alt",
    TriageSubset.UnknownPeople -> "fa-user-secret",
    TriageSubset.NoDateTaken -> "fa-calendar-times"
  )

  /** The TODO row of the to-dos, as [[todoRowOf]] reads it */
  private def rowOf(todos: TriageSubset*): Option[List[Badge]] =
    Some(todos.toList.map(todo => (todo.apiValue, glyphs(todo), todo.label)))

  /** How many times the TODO rows' to-dos are read while the block runs, by `TriageService.triageTodos`' DEBUG line */
  private def todoReadsDuring(block: => Unit): Int =
    debugLinesDuring(classOf[TriageService], "Triage to-dos of")(block)

  test("Each Triage result starts its metadata with the Triage to-dos in order") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips", the Location "Beach", an unnamed person and four triaged assets: one
     * with every Triage to-do (in no folder, no Location, a Face of the unnamed person, no Date Taken), one in Beach with no Date
     * Taken moved onto the root folder, one in Trips and Beach with a Date Taken and a Face of the unnamed person, and one in
     * Trips and Beach with a Date Taken. Triage's results one to a page, walked by cursor to the last.
     *
     * Assertions:
     *
     * Each asset's cell opens its metadata with its TODO row: a badge per Triage to-do in their order, each naming its to-do by
     * its API value, with its glyph and its name; the row has no label and no title. The asset with no to-do has no TODO row.
     * Each page reads the to-dos once, whatever its cells.
     *
     * Edge cases:
     *
     * The first page and each continuation render the rows alike. The root folder counts as no folder.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)

        val allFour = triagedWithFaceOf(unknown)
        val atRoot = triaged()
        testApp.service.library.moveAssetsToFolder(Set(atRoot.persistedId), testContext.repository.rootFolderId)
        val unknownFace = triagedWithFaceOf(unknown, Some(trips), TestContext.DATE_TAKEN)
        val nothingToDo = triaged(Some(trips), TestContext.DATE_TAKEN)
        val located = Set(atRoot, unknownFace, nothingToDo).map(_.persistedId)
        testApp.service.location.setLocation(beach.persistedId, located)

        var pages: List[String] = Nil
        todoReadsDuring { pages = pagesOf(host, Map("rpp" -> "1")) } shouldBe 4
        pages.size shouldBe 4

        val expected = List(
          allFour -> rowOf(TriageSubset.values*),
          atRoot -> rowOf(TriageSubset.NoFolder, TriageSubset.NoDateTaken),
          unknownFace -> rowOf(TriageSubset.UnknownPeople),
          nothingToDo -> None
        )
        for ((asset, row) <- expected) withClue(s"${asset.fileName}: ") {
          val cells = cellsOf(pages, asset)
          cells.size shouldBe 1
          todoRowOf(cells.head) shouldBe row
        }
    }
  }

  test("Every cell in a grouped Triage grid shows its TODO row on every page") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips", the Locations "Beach" and "Lake", an unnamed person and three
     * triaged assets: one in Lake with no folder and no Date Taken, one with every Triage to-do, and one in Trips and Beach with
     * a Date Taken. Triage's results grouped by Location one cell to a page, walked by cursor to the last, and grouped by Date
     * Taken on one page.
     *
     * Assertions:
     *
     * Grouped by Location, the asset in Lake has a cell with its TODO row: No folder, then No Date Taken. The asset with every
     * to-do has its four badges, and the one with none no row. Each page reads the to-dos once. Grouped by Date Taken, each asset
     * has its one cell with the same row.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        val lake = testApp.service.location.addLocation("Lake", 3, 4)

        val inLake = triaged()
        val allFour = triagedWithFaceOf(unknown)
        val nothingToDo = triaged(Some(trips), TestContext.DATE_TAKEN)
        testApp.service.location.setLocation(beach.persistedId, Set(nothingToDo.persistedId))
        testApp.service.location.setLocation(lake.persistedId, Set(inLake.persistedId))

        val expected = List(
          inLake -> rowOf(TriageSubset.NoFolder, TriageSubset.NoDateTaken),
          allFour -> rowOf(TriageSubset.values*),
          nothingToDo -> None
        )

        var byLocation: List[String] = Nil
        todoReadsDuring { byLocation = pagesOf(host, Map("groupBy" -> "location", "rpp" -> "1")) } shouldBe 3
        byLocation.size shouldBe 3
        for ((asset, row) <- expected) withClue(s"By Location, ${asset.fileName}: ") {
          cellsOf(byLocation, asset).map(todoRowOf) shouldBe List(row)
        }

        val byDateTaken = results(host, Map("groupBy" -> "dateTaken"))
        for ((asset, row) <- expected) withClue(s"By Date Taken, ${asset.fileName}: ") {
          cellsOf(List(byDateTaken), asset).map(todoRowOf) shouldBe List(row)
        }
    }
  }

  test("A Describe search of Triage shows each cell's TODO row, flat and grouped") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips", the Location "Beach" and two triaged still images that look like "a
     * cactus", with no Date Taken: one in no folder and no Location, one moved into Trips and added to Beach. Triage's results of
     * the description, flat and grouped by Date Taken.
     *
     * Assertions:
     *
     * Each image's cell has its TODO row: No folder, No Location and No Date Taken for the first, No Date Taken alone for the
     * second.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val description = "a cactus"
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        val unsorted = lookingLike(description, 0.8, seed = 1, isTriaged = true)
        val placed = lookingLike(description, 0.5, seed = 2, isTriaged = true)
        testApp.service.library.moveAssetsToFolder(Set(placed.persistedId), trips.persistedId)
        testApp.service.location.setLocation(beach.persistedId, Set(placed.persistedId))

        for (params <- List(Map("describe" -> description), Map("describe" -> description, "groupBy" -> "dateTaken")))
          withClue(s"$params: ") {
            val page = results(host, params)
            cellsOf(List(page), unsorted).map(todoRowOf) shouldBe
              List(rowOf(TriageSubset.NoFolder, TriageSubset.NoLocation, TriageSubset.NoDateTaken))
            cellsOf(List(page), placed).map(todoRowOf) shouldBe List(rowOf(TriageSubset.NoDateTaken))
          }
    }
  }

  test("Browse and the Trash show no TODO row, even for a triaged asset with Show triaged items on") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an unnamed person and two triaged assets with every Triage to-do, one of them recycled.
     * Browse's results with the triaged items shown, flat and grouped by Date Taken, and the Trash's.
     *
     * Assertions:
     *
     * Browse shows the triaged asset's cell, and the Trash the recycled one's, with no TODO row and no badge. Neither reads the
     * to-dos.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val inTriage = triagedWithFaceOf(unknown)
        val recycled = triagedWithFaceOf(unknown)
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val views = List(
          (Map("view" -> Const.Search.View.DEFAULT, "triaged" -> "true"), inTriage),
          (Map("view" -> Const.Search.View.DEFAULT, "triaged" -> "true", "groupBy" -> "dateTaken"), inTriage),
          (Map("view" -> Const.Search.View.TRASHBIN), recycled)
        )
        for ((params, asset) <- views) withClue(s"$params: ") {
          var page = ""
          todoReadsDuring { page = results(host, params) } shouldBe 0
          cellsOf(List(page), asset).size shouldBe 1
          (page should not).include("triageTodos")
          (page should not).include("todo-badge")
        }
    }
  }

  private def todosUrl(host: String): String = s"$host/htmx/triage/r/$repoId/todos"

  /** The markup of the TODO row in `html`, from its opening tag to its closing one */
  private def todoMarkupOf(html: String): String = {
    val row = """(?s)<div class="triageTodos".*?</div>""".r.findFirstIn(html)
    withClue(s"No TODO row in: $html\n")(row.isDefined shouldBe true)
    row.get
  }

  test("The on-demand TODO endpoint returns each asset's grid row or an empty placeholder") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips", the Location "Beach", an unnamed person and three triaged assets:
     * one with every Triage to-do, one in Trips and Beach with no Date Taken, and one in Trips and Beach with a Date Taken. A
     * sorted asset with the unnamed person's Face in the root folder, a recycled triaged asset with every to-do, and a triaged
     * asset of another Library. Their TODO rows are requested together, with an unknown ID and one of the IDs twice.
     *
     * Assertions:
     *
     * The answer, read in one call, holds an entry for each asset asked for, once, keyed by its ID in `data-app-asset-id`, in the
     * order of the IDs, and nothing else. The entry of an asset with to-dos holds its TODO row, with the same markup as in its
     * cell in Triage's results. The entry of any other is an empty placeholder: no TODO row and nothing else.
     *
     * Edge cases:
     *
     * The asset in triage with no to-do, the sorted asset, the recycled one, the other Library's and the unknown ID each have a
     * placeholder. An empty list of IDs is answered with no entry.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)

        val allFour = triagedWithFaceOf(unknown)
        val undated = triaged(Some(trips))
        val nothingToDo = triaged(Some(trips), TestContext.DATE_TAKEN)
        testApp.service.location.setLocation(beach.persistedId, Set(undated.persistedId, nothingToDo.persistedId))
        val sorted = testContext.insertAsset()
        testContext.addTestFace(unknown, sorted, TestContext.unitVector(1))
        val recycled = triagedWithFaceOf(unknown)
        testApp.service.library.recycleAssets(Set(recycled.persistedId))
        val grid = results(host, Map.empty)

        val mine = testContext.repository
        val otherLibrary = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherLibrary)
        val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), isTriaged = true))
        testApp.service.repository.switchContextToRepository(mine)
        val unknownId = java.util.UUID.randomUUID.toString

        val placeholders = List(nothingToDo, sorted, recycled, foreign).map(_.persistedId) :+ unknownId
        val asked = List(allFour, undated).map(_.persistedId) ++ placeholders
        var answer: requests.Response = null
        todoReadsDuring { answer = rowsOf(todosUrl(host), asked :+ allFour.persistedId) } shouldBe 1
        val entries = rowEntriesOf(answer)
        entries.map(_._1) shouldBe asked.sorted

        val held = entries.toMap
        for ((asset, row) <- List(allFour -> rowOf(TriageSubset.values*), undated -> rowOf(TriageSubset.NoDateTaken)))
          withClue(s"${asset.fileName}: ") {
            todoRowOf(held(asset.persistedId)) shouldBe row
            held(asset.persistedId).trim shouldBe todoMarkupOf(cellsOf(List(grid), asset).head)
          }
        for (id <- placeholders) withClue(s"$id: ")(held(id) shouldBe "")

        rowEntriesOf(rowsOf(todosUrl(host), Nil)) shouldBe Nil
    }
  }

  test("The on-demand TODO endpoint accepts a JSON array of up to 500 asset UUIDs and rejects other input with 400") {

    /**
     * Setup:
     *
     * A logged-in user's repository. Requests for the TODO rows of 500 unknown IDs and of 501, and requests that are not an array
     * of UUIDs under `assetIds`.
     *
     * Assertions:
     *
     * The 500 each get an entry. The 501 are refused with a 400 in plain text saying at most 500 are taken. A request with no
     * `assetIds`, one whose `assetIds` is not an array, one with a non-UUID entry, a body that is not JSON, and a form are each
     * refused with a 400 in plain text.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val ids = List.fill(Const.Search.MAX_ROW_ASSETS + 1)(java.util.UUID.randomUUID.toString)
        Const.Search.MAX_ROW_ASSETS shouldBe 500

        rowEntriesOf(rowsOf(todosUrl(host), ids.tail)).size shouldBe 500

        val tooMany = rowsOf(todosUrl(host), ids)
        tooMany.statusCode shouldBe 400
        tooMany.headers("content-type").head should include("text/plain")
        tooMany.text() should include("at most 500")

        val refused = List(
          "no assetIds" -> postRows(todosUrl(host), "{}"),
          "assetIds no array" -> postRows(todosUrl(host), ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> ids.head))),
          "an entry no UUID" -> rowsOf(todosUrl(host), List(ids.head, "not-a-uuid")),
          "no JSON" -> postRows(todosUrl(host), "assetIds=" + ids.head),
          "a form" -> postRows(todosUrl(host), "assetIds=" + ids.head, contentType = "application/x-www-form-urlencoded")
        )
        for ((what, response) <- refused) withClue(s"$what: ") {
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
        }
    }
  }

  test("The on-demand TODO endpoint allows Users without Permissions and rejects Guests") {

    /**
     * Setup:
     *
     * A Library with a triaged asset with every Triage to-do, and two accounts logged in to it: a Guest and a User holding no
     * Permission.
     *
     * Assertions:
     *
     * The Guest gets a plain-text 403. The User gets the asset's TODO row, with its four badges.
     */
    val library = testContext.persistRepository()
    val asset = triagedWithFaceOf(testApp.service.person.addPerson(Person()))

    withServer(App) {
      host =>
        val guest = rowsOf(todosUrl(host), List(asset.persistedId), sessionOf(host, library, AccountType.Guest, Permissions.none))
        guest.statusCode shouldBe 403
        guest.headers("content-type").head should include("text/plain")

        val member = rowsOf(todosUrl(host), List(asset.persistedId), sessionOf(host, library, AccountType.User, Permissions.none))
        rowEntriesOf(member).map((id, row) => id -> todoRowOf(row)) shouldBe List(
          asset.persistedId -> rowOf(TriageSubset.values*))
    }
  }

  test("The Triage summary counts all items and each Triage to-do, with links to the corresponding subsets") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips", the Location "Beach" and six triaged assets. Two have a Face of an
     * unnamed person, no folder and no Date Taken, and one of them is in Beach. Of the four with no Face, one has no folder, no
     * Location and no Date Taken; one moved onto the root folder and one in no folder have a Date Taken and no Location; one in
     * Trips and in Beach has a Date Taken. Also a sorted asset with the unnamed person's Face, in the root folder with no Date
     * Taken, and a recycled triaged one with that Face.
     *
     * Assertions:
     *
     * The summary counts 6 items in triage, then, in the to-dos' order, 5 with no folder, 4 with no Location, 2 with unknown
     * people and 3 with no Date Taken. The total is plain text; each other count is a search trigger for its Triage subset, with
     * an accessible name saying what it shows.
     *
     * Edge cases:
     *
     * The root folder counts as no folder. The sorted asset and the recycled triaged one are counted nowhere.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)

        triagedWithFaceOf(unknown)
        val unknownInBeach = triagedWithFaceOf(unknown)
        triaged()
        val atRoot = triaged(originalCreatedAt = TestContext.DATE_TAKEN)
        testApp.service.library.moveAssetsToFolder(Set(atRoot.persistedId), testContext.repository.rootFolderId)
        triaged(originalCreatedAt = TestContext.DATE_TAKEN)
        val inTripsAndBeach = triaged(Some(trips), TestContext.DATE_TAKEN)
        testApp.service.location.setLocation(beach.persistedId, Set(unknownInBeach.persistedId, inTripsAndBeach.persistedId))
        val sorted = testContext.insertAsset()
        testContext.addTestFace(unknown, sorted, TestContext.unitVector(1))
        testApp.service.library.recycleAssets(Set(triagedWithFaceOf(unknown).persistedId))

        val response = summary(host)
        response.statusCode shouldBe 200
        val page = response.text()
        plain(page) shouldBe
          "There are 6 items in triage. 5 have no folder. 4 have no Locations. 2 assets with unnamed people. 3 have no Date Taken."
        page should include("""class="notice triage-summary"""")
        (page should not).include(allOfTriage)
        page.split("<a ").length shouldBe 5
        subsetLink(page, TriageSubset.NoFolder) shouldBe Some("5" -> "Show the 5 items in triage with no folder")
        subsetLink(page, TriageSubset.NoLocation) shouldBe Some("4" -> "Show the 4 items in triage with no Location")
        subsetLink(page, TriageSubset.UnknownPeople) shouldBe Some("2" -> "Show the 2 items in triage with unknown people")
        subsetLink(page, TriageSubset.NoDateTaken) shouldBe Some("3" -> "Show the 3 items in triage with no Date Taken")
    }
  }

  test("The Triage summary and the TODO rows leave out the to-do of a Feature that is off") {

    /**
     * Setup:
     *
     * One triaged asset with every Triage to-do: in no folder and no Location, with a Face of an unnamed person and no Date
     * Taken.
     *
     * Assertions:
     *
     * With the Feature of a to-do off, neither the summary nor the asset's TODO row names it, and both still name the others.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val asset = triagedWithFaceOf(testApp.service.person.addPerson(Person()))
        def named(): Seq[TriageSubset] = {
          val page = summary(host).text()
          val linked = TriageSubset.values.toSeq.filter(subsetLink(page, _).isDefined)
          val row = rowsOf(s"$host/htmx/triage/r/$repoId/todos", Seq(asset.persistedId))
          todoRowOf(rowEntriesOf(row).head._2) shouldBe rowOf(linked*)
          linked
        }

        named() shouldBe TriageSubset.values.toSeq
        for (feature <- Feature.values; todos = TriageSubset.values.toSeq.filter(_.feature.contains(feature)) if todos.nonEmpty) {
          App.altitude.settings.saveOverrides(Map(feature.setting -> Some("false")))
          named() shouldBe TriageSubset.values.toSeq.diff(todos)
          App.altitude.settings.saveOverrides(Map(feature.setting -> None))
        }
    }
  }

  test("The Triage summary uses singular wording for one item") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one triaged asset, with a Face of an unnamed person, in no folder, in no Location and
     * with no Date Taken.
     *
     * Assertions:
     *
     * The summary is in the singular, the total plain text and each of the four to-dos' counts a search trigger for its Triage
     * subset, named for the one item it shows.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        triagedWithFaceOf(testApp.service.person.addPerson(Person()))

        val page = summary(host).text()
        plain(page) shouldBe
          "There is 1 item in triage. 1 has no folder. 1 has no Location. 1 asset with unnamed people. 1 has no Date Taken."
        (page should not).include(allOfTriage)
        subsetLink(page, TriageSubset.NoFolder) shouldBe Some("1" -> "Show the 1 item in triage with no folder")
        subsetLink(page, TriageSubset.NoLocation) shouldBe Some("1" -> "Show the 1 item in triage with no Location")
        subsetLink(page, TriageSubset.UnknownPeople) shouldBe Some("1" -> "Show the 1 item in triage with unknown people")
        subsetLink(page, TriageSubset.NoDateTaken) shouldBe Some("1" -> "Show the 1 item in triage with no Date Taken")
    }
  }

  test("A count of zero in the Triage summary is plain text") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two triaged assets, each with a Face of a named person and a Date Taken, both in the
     * folder "Trips" and in the Location "Beach".
     *
     * Assertions:
     *
     * The summary says all assets have folders and Locations and all have a Date Taken. It reports no unnamed people. The summary
     * has no links.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val named = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        val nothingToDo = List.fill(2)(triagedWithFaceOf(named, Some(trips), TestContext.DATE_TAKEN))
        testApp.service.location.setLocation(beach.persistedId, nothingToDo.map(_.persistedId).toSet)

        val page = summary(host).text()
        plain(page) shouldBe
          "There are 2 items in triage. All assets have folders. All have a Location. No unnamed people in Triage. All have a Date Taken."
        (page should not).include("<a ")
    }
  }

  test("Empty Triage shows a single sentence without a link") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a sorted asset with a Face of an unnamed person, in no Location, and nothing in triage.
     *
     * Assertions:
     *
     * The summary is the one sentence that triage is empty, with no link.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val sorted = testContext.insertAsset()
        testContext.addTestFace(testApp.service.person.addPerson(Person()), sorted, TestContext.unitVector(1))

        val page = summary(host).text()
        plain(page) shouldBe "There are no items in triage."
        (page should not).include("<a ")
    }
  }

  test("Triage shows the Triage summary for all results and the Triage-only notice for narrowed results") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a triaged asset in the folder "Trips", in no Location, with a Face of an unnamed Person.
     *
     * Assertions:
     *
     * Triage's results hold the row with the summary's host and no Triage-only notice. Triage's results narrowed to the asset by
     * the Person, by the folder or by the No Location, Unknown people or No Date Taken subset, and on the map narrowed by the No
     * folder subset, by Search text, by a Field value or by a date range, hold the Triage-only notice and its link opening in a
     * new tab in their title, above the toolbar, and no row. None of them shows the summary's host or the empty state.
     *
     * Edge cases:
     *
     * Results narrowed by a map area alone have no title, so the row under the toolbar holds the notice. A sort, a grouping and
     * the map layout narrow nothing: Triage's results under each still hold the summary's host. The repository and trash views'
     * results hold no row and no notice.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val person = testApp.service.person.addPerson(Person())
        val folder = testApp.service.folder.add("Trips")
        val asset = testContext.insertAsset(testContext.makeAsset(folder = Some(folder), isTriaged = true))
        testContext.addTestFace(person, asset, TestContext.unitVector(1))
        val printed = testApp.service.customField.add("Printed", CustomFieldType.Boolean).persistedId

        // The map keeps its notice whatever it finds, so the narrowings that find nothing here are asked for on the map
        val onTheMap = Map("layout" -> "map")
        val narrowed = List(
          Map("personId" -> person.persistedId),
          Map("folderId" -> folder.persistedId),
          Map("subset" -> TriageSubset.NoLocation.apiValue),
          Map("subset" -> TriageSubset.UnknownPeople.apiValue),
          Map("subset" -> TriageSubset.NoDateTaken.apiValue),
          Map("subset" -> TriageSubset.NoFolder.apiValue) ++ onTheMap,
          Map("q" -> "beach") ++ onTheMap,
          Map("fieldValues" -> s"$printed:true") ++ onTheMap,
          Map("takenFrom" -> "2999-01-01") ++ onTheMap
        )
        for (params <- narrowed)
          withClue(params) {
            val page = results(host, params)
            page should include.regex("""(?s)class="results-title.*id="triageOnlyNotice".*target="_blank".*id="searchControl"""")
            (page should not).include("triageRow")
            (page should not).include("triageSummary")
            (page should not).include("emptyResults")
          }

        val inArea = results(host, Map("bbox" -> "0,0,10,10") ++ onTheMap)
        (inArea should not).include("results-title")
        inArea should include.regex("""(?s)id="searchControl".*id="triageRow".*id="triageOnlyNotice"""")
        (inArea should not).include("triageSummary")

        for (params <- List(Map("view" -> "repository"), Map("view" -> "trashbin")))
          withClue(params) {
            val page = results(host, params)
            (page should not).include("triageRow")
            (page should not).include("triageOnlyNotice")
            (page should not).include("triageSummary")
          }

        val whole = List(Map.empty, Map("sort" -> "filename0"), Map("groupBy" -> "sequence"), Map("layout" -> "map"))
        for (params <- whole)
          withClue(params) {
            val page = results(host, params)
            page should include("""id="triageRow"""")
            page should include("""id="triageSummary"""")
            (page should not).include("triageOnlyNotice")
          }
    }
  }

  test("The nav's Triage count is the Triage summary's as assets are stacked, unstacked, recycled and sorted") {

    /**
     * Setup:
     *
     * A logged-in user's repository with four triaged assets.
     *
     * Assertions:
     *
     * A nav reload and the Triage summary both count four. With two of the assets in a Stack they count three, and four once it
     * is taken apart. With the two stacked again, a recycle of the Stack leaves two, and a sort of one of those leaves one.
     *
     * Edge cases:
     *
     * With nothing left in Triage, the nav has no link to it.
     */
    testContext.persistRepository()
    login()
    val assets = List.fill(4)(triaged())
    val stack = assets.take(2).map(_.persistedId)
    val service = testApp.service

    withServer(App) {
      host =>
        def navCount(): Option[Int] =
          val nav = requests.get(s"$host/htmx/nav/r/$repoId", cookies = testContext.cookies).text()
          """(?s)id="navTriage".*?class="count">(\d+)<""".r.findFirstMatchIn(nav).map(_.group(1).toInt)

        def bothCount(expected: Int): Unit =
          summary(host).text() should include(s"$expected item")
          navCount() shouldBe Some(expected)

        bothCount(4)
        service.stack.stack(stack)
        bothCount(3)
        service.stack.unstack(stack.toSet)
        bothCount(4)
        service.stack.stack(stack)
        service.library.recycleAssets(Set(stack.head))
        bothCount(2)
        service.triage.sortAssets(Set(assets(2).persistedId))
        bothCount(1)
        service.triage.sortAssets(Set(assets(3).persistedId))
        navCount() shouldBe None
    }
  }

  test("Empty narrowed Triage results show the scope icon and link to Browse when Browse has matches") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one triaged asset, in no folder and with no Face. The folder "Trips", the Person "Bob"
     * and the Location "Beach" each hold a sorted asset. The folder "Empty", the Person "Nobody" and the Location "Park" hold
     * none, and the folder "Old" holds only a recycled asset.
     *
     * Assertions:
     *
     * Triage's results for Trips, Bob and Beach, on the grid and grouped by Sequence, show the empty state as a status under the
     * folder's, a person's and a Location's icon, with a link to all results opening in a new tab. Their page has no toolbar and
     * no Triage row, so neither the Triage-only notice nor the summary's host. Search text, an Unknown people subset and a date
     * range that find nothing show it under the Search text's, the subset's and the filters' icons.
     *
     * Edge cases:
     *
     * Empty, Nobody, Park and Old show the empty state with no link, since Browse finds nothing there either; Old's recycled
     * asset is not found. Trips on the map keeps the Triage-only notice and shows no empty state. Empty in the repository view
     * shows Browse's own headline, not Triage's, and the whole of Triage shows none.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        triaged()
        val trips = testApp.service.folder.add("Trips")
        inFolder(trips)
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        testContext.addTestFace(bob, testContext.insertAsset(), TestContext.unitVector(1))
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        testApp.service.location.setLocation(beach.persistedId, Set(testContext.insertAsset().persistedId))

        val empty = testApp.service.folder.add("Empty")
        val nobody = testApp.service.person.addPerson(Person(name = Some("Nobody")))
        val park = testApp.service.location.addLocation("Park", 3, 4)
        val old = testApp.service.folder.add("Old")
        testApp.service.library.recycleAssets(Set(inFolder(old).persistedId))

        val inSequences = Map("groupBy" -> "sequence")
        val withBrowse = List(
          Map("folderId" -> trips.persistedId) -> "fa-folder",
          Map("personId" -> bob.persistedId) -> "fa-user",
          Map("locationId" -> beach.persistedId) -> "fa-map-marker-alt"
        )
        for ((params, icon) <- withBrowse; grouping <- List(Map.empty, inSequences))
          withClue(params ++ grouping) {
            val page = results(host, params ++ grouping)
            val emptyState = emptyStateOf(page)
            emptyState should include("""role="status"""")
            emptyState should include(s"""<i class="fas $icon" aria-hidden="true"></i>""")
            emptyState should include("""target="_blank"""")
            (page should not).include("searchControl")
            (page should not).include("triageRow")
            (page should not).include("triageOnlyNotice")
            (page should not).include("triageSummary")
          }

        val otherScopes = List(
          Map("q" -> "nothing like it") -> "fa-search",
          Map("subset" -> TriageSubset.UnknownPeople.apiValue) -> "fa-user-secret",
          Map("takenFrom" -> "2999-01-01") -> "fa-sliders-h"
        )
        for ((params, icon) <- otherScopes)
          withClue(params) {
            emptyStateOf(results(host, params)) should include(s"""<i class="fas $icon" aria-hidden="true"></i>""")
          }

        val withoutBrowse = List(
          Map("folderId" -> empty.persistedId),
          Map("personId" -> nobody.persistedId),
          Map("locationId" -> park.persistedId),
          Map("folderId" -> old.persistedId)
        )
        for (params <- withoutBrowse)
          withClue(params) {
            (emptyStateOf(results(host, params)) should not).include("<a ")
          }

        val onTheMap = results(host, Map("folderId" -> trips.persistedId, "layout" -> "map"))
        onTheMap should include("""id="triageOnlyNotice"""")
        (onTheMap should not).include("emptyResults")

        val inTriage = emptyStateOf(results(host, Map("folderId" -> empty.persistedId)))
        val inBrowse = emptyStateOf(results(host, Map("view" -> "repository", "folderId" -> empty.persistedId)))
        (plain(inBrowse) should not).be(plain(inTriage))

        val whole = results(host, Map.empty)
        whole should include("""id="triageSummary"""")
        (whole should not).include("emptyResults")
    }
  }

  test("The Triage toolbar holds the move out of Triage button before the Batch ops only for accounts with Organize") {

    /**
     * Setup:
     *
     * A Library with the folder "Trips", holding a triaged asset, and the folder "Empty", and four accounts logged in to it: a
     * User holding Organize alone, a User holding every Permission, a User holding every Permission but Organize, and a Guest.
     *
     * Assertions:
     *
     * For the User holding Organize alone, the whole of Triage's results, on the grid and on the map, and the results narrowed to
     * Trips each hold the button, a small success action button, in the toolbar before the Batch ops. Over the whole of Triage,
     * the row under it holds the summary's host and no button. For the User holding every Permission the button precedes Curate
     * all in the toolbar over the whole of Triage. The User without Organize is shown no button. The Guest is refused Triage, and
     * Browse shows them none.
     *
     * Edge cases:
     *
     * The button is rendered only over results that hold something: Triage narrowed to Empty has none, neither on the grid, where
     * the empty state shows, nor on the map, whose title keeps the notice; and once the asset is sorted the whole of Triage keeps
     * its row and the summary's host with no button and no toolbar. Browse showing the triaged asset holds none, and neither does
     * the Trash.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val empty = testApp.service.folder.add("Empty")
        val asset = triaged(Some(trips))

        val organizer = sessionOf(host, library, AccountType.User, Permissions.of(Permission.Organize))
        val holderOfAll = sessionOf(host, library, AccountType.User, Permissions.all)
        val withoutOrganize = sessionOf(host, library, AccountType.User, allButOrganize)
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)

        val whole = List(Map.empty[String, String], Map("layout" -> "map"))
        val inTrips = Map("folderId" -> trips.persistedId)

        for (params <- whole) withClue(params) {
          val page = results(host, params, organizer)
          val (toolbar, row) = toolbarAndRow(page)
          toolbar should include(s"""<button id="$sortButton"""")
          (toolbar should not).include(curateAllButton)
          row should include("""id="triageSummary"""")

          val (toolbarOfAll, _) = toolbarAndRow(results(host, params, holderOfAll))
          toolbarOfAll should include.regex(s"""(?s)id="$sortButton".*$curateAllButton""")
        }
        val pageInTrips = results(host, inTrips, holderOfAll)
        pageInTrips should include.regex(s"""(?s)id="searchControl".*id="$sortButton".*class="batch-ops"""")
        (pageInTrips should not).include(curateAllButton)

        for (params <- whole :+ inTrips) withClue(params) {
          (results(host, params, withoutOrganize) should not).include(sortButton)
        }

        val refused = requests.get(
          s"$host/htmx/search/r/${library.persistedId}",
          params = Map("view" -> "triage"),
          cookies = guest,
          check = false)
        refused.statusCode shouldBe 403
        (results(host, Map("view" -> "repository"), guest) should not).include(sortButton)

        val inEmpty = Map("folderId" -> empty.persistedId)
        val emptyGrid = results(host, inEmpty, organizer)
        emptyGrid should include(emptyStateStart)
        (emptyGrid should not).include(sortButton)
        val emptyMap = results(host, inEmpty + ("layout" -> "map"), organizer)
        emptyMap should include("""id="triageOnlyNotice"""")
        (emptyMap should not).include(sortButton)

        val inBrowse = results(host, Map("view" -> "repository", "triaged" -> "true"), organizer)
        inBrowse should include(s"""id="asset-${asset.persistedId}"""")
        (inBrowse should not).include(sortButton)
        (results(host, Map("view" -> "trashbin"), organizer) should not).include(sortButton)

        testApp.service.triage.sortAssets(Set(asset.persistedId)).numOfAssets shouldBe 1
        val nothingLeft = results(host, Map.empty, organizer)
        nothingLeft should include("""id="triageSummary"""")
        (nothingLeft should not).include(sortButton)
        (nothingLeft should not).include("searchControl")
    }
  }

  test("Sorting a whole search rejects Describe and parameters that Triage search rejects") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two triaged assets.
     *
     * Assertions:
     *
     * A description is a plain-text 409 saying that a description's results are not acted on as a whole. An unknown subset, a
     * blank description, a description beside a subset, a non-string field and a body that is empty or not a JSON object are each
     * a plain-text 400. No refusal sorts an asset: both stay in triage.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val assets = List(triaged(), triaged())

        def refused(response: requests.Response, status: Int): String = {
          response.statusCode shouldBe status
          response.headers("content-type").head should include("text/plain")
          response.text()
        }

        refused(submitSort(host, Map("describe" -> "a dog on a beach")), 409) shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED

        val refusedBySearch = List[Map[String, ujson.Value]](
          Map("subset" -> "everything"),
          Map("describe" -> " "),
          Map("describe" -> "a dog on a beach", "subset" -> TriageSubset.NoLocation.apiValue),
          Map("folderId" -> ujson.Num(5))
        )
        for (fields <- refusedBySearch) withClue(fields)(refused(submitSort(host, fields), 400))

        for (body <- List("", "[]")) withClue(s"[$body]: ") {
          refused(postSort(host, body), 400)
        }

        stillTriaged(assets*) shouldBe assets.map(_.persistedId).toSet
    }
  }

  test("Sorting a whole search uses the current matches and reports the count on success") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" and three triaged assets, one in Trips and two in no folder; also a
     * sorted asset in Trips and a triaged asset recycled from Triage. A second repository of theirs holds a triaged asset.
     *
     * Assertions:
     *
     * The submit, with the view alone, answers 200 with an empty body and a success detail saying 3 were sorted. The three are
     * out of triage: the one in Trips still there, the two in no folder in the root folder.
     *
     * Edge cases:
     *
     * The recycled asset stays triaged, in the Trash. No row of the second repository changes. A second submit finds nothing left
     * in Triage and says 0.
     */
    val mine = testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val inTrips =
          testContext.insertAsset(testContext.makeAsset(repository = Some(mine), folder = Some(trips), isTriaged = true))
        val folderless =
          List.fill(2)(testContext.insertAsset(testContext.makeAsset(repository = Some(mine), isTriaged = true)))
        testContext.insertAsset(testContext.makeAsset(repository = Some(mine), folder = Some(trips)))
        val recycled = testContext.insertAsset(testContext.makeAsset(repository = Some(mine), isTriaged = true))
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val theirs = testContext.persistRepository()
        testContext.grant(testContext.user, theirs)
        testApp.service.repository.switchContextToRepository(theirs)
        testContext.insertAsset(testContext.makeAsset(repository = Some(theirs), isTriaged = true))
        testApp.service.repository.switchContextToRepository(mine)
        val theirsBefore = testContext.rowsOf(theirs)

        val submit = submitSort(host)
        sortedBy(submit) shouldBe 3
        submit.text() shouldBe ""

        stillTriaged(inTrips :: folderless*) shouldBe Set.empty
        def folderOf(asset: Asset): String = (testApp.service.asset.getById(asset.persistedId): Asset).folderId
        folderOf(inTrips) shouldBe trips.persistedId
        folderless.map(folderOf).toSet shouldBe Set(mine.rootFolderId)

        val inTrash: Asset = testApp.service.asset.getById(recycled.persistedId)
        (inTrash.isTriaged, inTrash.isRecycled) shouldBe (true, true)
        testContext.rowsOf(theirs) shouldBe theirsBefore

        sortedBy(submitSort(host)) shouldBe 0
    }
  }

  test("Sorting a whole search leaves Exclusions in Triage and rejects invalid exclusion IDs") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three triaged assets, and a triaged asset in no folder. Every
     * submit is of Triage narrowed to Trips, with Exclusions as a dialog's hidden field writes them: IDs separated by commas.
     *
     * Assertions:
     *
     * With one of the assets in Trips excluded, the submit answers that 2 were sorted: those two are out of triage, and the
     * excluded one stays.
     *
     * Edge cases:
     *
     * The asset in no folder and an ID no asset has are excluded too, which changes nothing: the search matches neither. An
     * Exclusion that is not a UUID, alone or beside one that is, and a list in place of text are each a plain-text 400 that sorts
     * nothing, rather than sorting what was meant to stay. An empty field excludes nothing.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val excluded = triaged(Some(trips))
        val sorted = List(triaged(Some(trips)), triaged(Some(trips)))
        val elsewhere = triaged()
        val assets = excluded :: elsewhere :: sorted

        def submitExcluding(exclusions: ujson.Value): requests.Response =
          submitSort(host, Map("folderId" -> ujson.Str(trips.persistedId), "exceptIds" -> exclusions))

        val malformed =
          List[ujson.Value]("not-an-id", s"${excluded.persistedId},not-an-id", ujson.Arr(excluded.persistedId), ujson.Null)
        for (exclusions <- malformed) withClue(s"$exclusions: ") {
          val refusal = submitExcluding(exclusions)
          refusal.statusCode shouldBe 400
          refusal.headers("content-type").head should include("text/plain")
          stillTriaged(assets*) shouldBe assets.map(_.persistedId).toSet
        }

        val named = List(excluded.persistedId, elsewhere.persistedId, UUID.randomUUID.toString)
        sortedBy(submitExcluding(named.mkString(","))) shouldBe 2
        stillTriaged(assets*) shouldBe Set(excluded.persistedId, elsewhere.persistedId)

        sortedBy(submitExcluding("")) shouldBe 1
        stillTriaged(assets*) shouldBe Set(elsewhere.persistedId)
    }
  }

  test("Sorting picked assets or a whole search out of Triage requires Organize") {

    /**
     * Setup:
     *
     * A Library with two triaged assets, and three accounts logged in to it: a User holding every Permission but Organize, a
     * Guest, and a User holding Organize alone.
     *
     * Assertions:
     *
     * The User without Organize and the Guest are each answered 403 by the sort of one asset as a selection, in JSON, and by the
     * sort of the whole of Triage, in plain text, and both assets stay in triage. The User holding Organize alone sorts the one
     * as a selection and the other as all that is left in Triage.
     *
     * Edge cases:
     *
     * The triaged assets are another account's: Organize sorts any account's triaged assets.
     */
    val library = testContext.persistRepository()
    val (picked, other) = (triaged(), triaged())

    withServer(App) {
      host =>
        def sortSelection(cookies: Map[String, HttpCookie]) =
          requests.put(
            s"$host/api/asset/r/$repoId/sort",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> Seq(picked.persistedId))),
            cookies = cookies,
            check = false
          )

        val refused = List(
          "a User without Organize" -> sessionOf(host, library, AccountType.User, allButOrganize),
          "a Guest" -> sessionOf(host, library, AccountType.Guest, Permissions.none)
        )
        for ((who, cookies) <- refused) withClue(s"$who: ") {
          val selection = sortSelection(cookies)
          selection.statusCode shouldBe 403
          selection.headers("content-type").head should include("application/json")
          val whole = submitSort(host, cookies = cookies)
          whole.statusCode shouldBe 403
          whole.headers("content-type").head should include("text/plain")
          stillTriaged(picked, other) shouldBe Set(picked.persistedId, other.persistedId)
        }

        val organizer = sessionOf(host, library, AccountType.User, Permissions.of(Permission.Organize))
        val sorted = sortSelection(organizer)
        sorted.statusCode shouldBe 200
        ujson.read(sorted.text())(Api.Field.Asset.SORTED).num shouldBe 1
        stillTriaged(picked, other) shouldBe Set(other.persistedId)
        sortedBy(submitSort(host, cookies = organizer)) shouldBe 1
        stillTriaged(picked, other) shouldBe Set.empty
    }
  }
}
