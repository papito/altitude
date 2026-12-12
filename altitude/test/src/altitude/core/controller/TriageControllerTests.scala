package altitude.core.controller

import altitude.test.TestContext
import java.net.HttpCookie
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe, startWith }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Repository
import altitude.core.service.LibraryService
import altitude.core.util.PeopleMatch
import altitude.core.util.TriageSubset

/**
 * Triage's own routes (the Triage summary, the TODO rows on demand, and the sort of everything a Triage search matches: its
 * confirmation dialog and the dialog's submit), what Triage's results show around the grid (the summary's host, the Triage-only
 * notice, the button that moves assets out of Triage, and the empty state of narrowed results that find nothing), and the TODO
 * row in each of their cells
 */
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

  /** The session of a new account of `accountType` holding `permissions` in `library` */
  private def session(
      host: String,
      library: Repository,
      accountType: AccountType,
      permissions: Permissions): Map[String, HttpCookie] = {
    val account = testContext.persistUser(Some(testContext.makeUser().copy(accountType = accountType)))
    testContext.grant(account, library, permissions)
    cookiesOf(host, account)
  }

  private val allButOrganize = Permissions(Permissions.all.mask & ~Permissions.of(Permission.Organize).mask)

  /** The text a reader sees: the markup dropped and the white space collapsed */
  private def plain(html: String): String =
    html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").replaceAll(" ([.,])", "$1").trim

  /** The text of the link carrying `attribute`, when there is one */
  private def linkText(html: String, attribute: String): Option[String] =
    s"""<a\\b[^>]*${java.util.regex.Pattern.quote(attribute)}[^>]*>([^<]*)</a>""".r
      .findFirstMatchIn(html)
      .map(_.group(1).trim)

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

  /**
   * What Triage's row holds after the button that moves assets out of Triage, which must be the row's first element: the button's
   * opening tag follows the row's, and what follows the button runs to the row's own closing tag
   */
  private def rowAfterSortButton(page: String): String = {
    val start = """(?s)<div id="triageRow">\s*<button id="""" + sortButton + """"[^>]*>.*?</button>"""
    val opening = start.r.findFirstMatchIn(page)
    withClue("No row starting with the button: ")(opening.isDefined shouldBe true)
    // The row's closing tag is the one that balances its opening, past the divs it holds
    val tags = """<div\b|</div>""".r.findAllMatchIn(page.substring(opening.get.end))
    val (_, close) = tags.foldLeft((1, Option.empty[Int])) {
      case ((depth, found @ Some(_)), _) => (depth, found)
      case ((depth, None), tag) if tag.matched == "</div>" && depth == 1 => (0, Some(tag.start))
      case ((depth, None), tag) => (if (tag.matched == "</div>") depth - 1 else depth + 1, None)
    }
    withClue("No end to the row: ")(close.isDefined shouldBe true)
    page.substring(opening.get.end).substring(0, close.get)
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

  private def triagedNamed(filename: String, folder: Option[Folder] = None): Asset =
    testContext.insertAsset(testContext.makeAsset(folder = folder, filename = filename, isTriaged = true))

  private def repoId: String = testContext.repositories.head.persistedId

  /** The confirmation dialog of a sort of everything a Triage search of `params` matches */
  private def sortDialog(
      host: String,
      params: Map[String, String] = Map.empty,
      cookies: Map[String, HttpCookie] = testContext.cookies) =
    requests.get(s"$host/htmx/triage/r/$repoId/dialogs/sort", params = params, cookies = cookies, check = false)

  /** The dialog's submit: `fields` as its form sends them, one JSON object of strings */
  private def submitSort(
      host: String,
      fields: Map[String, ujson.Value] = Map.empty,
      cookies: Map[String, HttpCookie] = testContext.cookies) =
    requests.post(
      s"$host/htmx/triage/r/$repoId/sort",
      headers = Map("Content-Type" -> "application/json"),
      data = ujson.write(ujson.Obj.from(fields)),
      cookies = cookies,
      check = false
    )

  /** How many assets a submit says it sorted, in its success detail */
  private def sortedBy(response: requests.Response): Int = {
    response.statusCode shouldBe 200
    ujson.read(response.headers("app-success-detail").head)(Api.Field.Asset.SORTED).num.toInt
  }

  /** The dialog's hidden fields by name, each value as a form would send it */
  private def hiddenFieldsOf(dialog: String): Map[String, String] =
    """<input type="hidden" name="([^"]*)" value="([^"]*)">""".r
      .findAllMatchIn(dialog)
      .map {
        field =>
          val value = field.group(2)
          // The ampersand last, so an escaped entity's own ampersand is not read as one
          field.group(1) -> List("&lt;" -> "<", "&gt;" -> ">", "&quot;" -> "\"", "&#x27;" -> "'", "&amp;" -> "&").foldLeft(
            value) { case (text, (entity, character)) => text.replace(entity, character) }
      }
      .toMap

  /** Which of the assets are still in triage */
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

  /**
   * The asset's cells in the pages, in their order, each from its `id` to the next cell's or its page's end. An asset has a cell
   * under each of its Locations in a grid grouped by Location (`asset-<id>-in-<locationId>`), and one otherwise.
   */
  private def cellsOf(pages: List[String], asset: Asset): List[String] =
    for {
      page <- pages
      start <- s"""<div id="asset-${asset.persistedId}["-]""".r.findAllMatchIn(page).map(_.start).toList
    } yield {
      val next = page.indexOf("""<div id="asset-""", start + 1)
      page.substring(start, if (next < 0) page.length else next)
    }

  /** A TODO row's badge, as (its to-do's API value, its glyph, its text) */
  private type Badge = (String, String, String)

  private val todoBadge =
    """<span class="todo-badge" data-triage-todo="([^"]*)"><i class="fas ([^"]*)" aria-hidden="true"></i>\s*([^<]*)</span>""".r

  /**
   * The TODO row that opens `html`, a route's entry, or that opens the metadata in it, a cell: its badges. None when the markup
   * holds no TODO row; a row anywhere else, with any attribute but its class, or holding more than badges, a label too, fails.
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

  /** How many times the TODO rows' to-dos are read while the block runs, by `LibraryService.triageTodos`' DEBUG line */
  private def todoReadsDuring(block: => Unit): Int =
    debugLinesDuring(classOf[LibraryService], "Triage to-dos of")(block)

  test("Each cell of Triage's results opens its metadata with a TODO row badging its Triage to-dos in their order") {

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
        testApp.service.location.addAssets(beach.persistedId, located)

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

  test("A grouped grid of Triage gives each cell of an asset its TODO row, on every page") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips", the Locations "Beach" and "Lake", an unnamed person and three
     * triaged assets: one in Beach and in Lake with no folder and no Date Taken, one with every Triage to-do, and one in Trips
     * and Beach with a Date Taken. Triage's results grouped by Location one cell to a page, walked by cursor to the last, and
     * grouped by Date Taken on one page.
     *
     * Assertions:
     *
     * Grouped by Location, the asset in two Locations has a cell under each, both with its TODO row: No folder, then No Date
     * Taken. The asset with every to-do has its four badges, and the one with none no row. Each page reads the to-dos once.
     * Grouped by Date Taken, each asset has its one cell with the same row.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        val lake = testApp.service.location.addLocation("Lake", 3, 4)

        val inTwo = triaged()
        val allFour = triagedWithFaceOf(unknown)
        val nothingToDo = triaged(Some(trips), TestContext.DATE_TAKEN)
        testApp.service.location.addAssets(beach.persistedId, Set(inTwo.persistedId, nothingToDo.persistedId))
        testApp.service.location.addAssets(lake.persistedId, Set(inTwo.persistedId))

        val expected = List(
          inTwo -> rowOf(TriageSubset.NoFolder, TriageSubset.NoDateTaken),
          allFour -> rowOf(TriageSubset.values*),
          nothingToDo -> None
        )

        var byLocation: List[String] = Nil
        todoReadsDuring { byLocation = pagesOf(host, Map("groupBy" -> "location", "rpp" -> "1")) } shouldBe 4
        byLocation.size shouldBe 4
        for ((asset, row) <- expected) withClue(s"By Location, ${asset.fileName}: ") {
          val cells = cellsOf(byLocation, asset)
          cells.size shouldBe (if (asset == inTwo) 2 else 1)
          cells.map(todoRowOf).distinct shouldBe List(row)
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
        testApp.service.location.addAssets(beach.persistedId, Set(placed.persistedId))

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

  /** A request for TODO rows with `body`, sent as `contentType`, by the session of `cookies` */
  private def postTodos(
      host: String,
      body: String,
      cookies: Map[String, HttpCookie] = testContext.cookies,
      contentType: String = "application/json") =
    requests.post(
      s"$host/htmx/triage/r/$repoId/todos",
      headers = Map("Content-Type" -> contentType),
      data = body,
      cookies = cookies,
      check = false
    )

  /** The TODO rows of the assets, as the client asks for them: their IDs in one JSON array */
  private def todosOf(host: String, assetIds: Seq[String], cookies: Map[String, HttpCookie] = testContext.cookies) =
    postTodos(host, ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> assetIds)), cookies)

  private val todoEntry = """(?s)<template data-app-asset-id="([^"]*)">(.*?)</template>""".r

  /** An answer's entries in its order, each its asset's ID and what it holds; the answer holds nothing else */
  private def entriesOf(answer: requests.Response): List[(String, String)] = {
    answer.statusCode shouldBe 200
    answer.headers("content-type").head should include("text/html")
    val text = answer.text()
    withClue(s"Only entries in: $text\n")(todoEntry.replaceAllIn(text, "").replace("<!doctype html>", "").trim shouldBe "")
    todoEntry.findAllMatchIn(text).map(entry => entry.group(1) -> entry.group(2)).toList
  }

  /** The markup of the TODO row in `html`, from its opening tag to its closing one */
  private def todoMarkupOf(html: String): String = {
    val row = """(?s)<div class="triageTodos".*?</div>""".r.findFirstIn(html)
    withClue(s"No TODO row in: $html\n")(row.isDefined shouldBe true)
    row.get
  }

  test("The TODO rows on demand answer each asset asked for with its row as the grid has it, or with an empty placeholder") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips", the Location "Beach", an unnamed person and three triaged assets:
     * one with every Triage to-do, one in Trips and Beach with no Date Taken, and one in Trips and Beach with a Date Taken. A
     * sorted asset with the unnamed person's Face in the root folder, a recycled triaged asset with every to-do, and a triaged
     * asset of another Library. Their TODO rows asked for at once, with an unknown ID and one of the IDs twice.
     *
     * Assertions:
     *
     * The answer, read in one call, holds an entry for each asset asked for, once, keyed by its ID in `data-app-asset-id`, in the
     * order of the IDs, and nothing else. The entry of an asset with to-dos holds its TODO row, the very markup its cell in
     * Triage's results has. The entry of any other is an empty placeholder: no TODO row and nothing else.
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
        testApp.service.location.addAssets(beach.persistedId, Set(undated.persistedId, nothingToDo.persistedId))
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
        todoReadsDuring { answer = todosOf(host, asked :+ allFour.persistedId) } shouldBe 1
        val entries = entriesOf(answer)
        entries.map(_._1) shouldBe asked.sorted

        val held = entries.toMap
        for ((asset, row) <- List(allFour -> rowOf(TriageSubset.values*), undated -> rowOf(TriageSubset.NoDateTaken)))
          withClue(s"${asset.fileName}: ") {
            todoRowOf(held(asset.persistedId)) shouldBe row
            held(asset.persistedId).trim shouldBe todoMarkupOf(cellsOf(List(grid), asset).head)
          }
        for (id <- placeholders) withClue(s"$id: ")(held(id) shouldBe "")

        entriesOf(todosOf(host, Nil)) shouldBe Nil
    }
  }

  test("The TODO rows on demand take at most 500 assets, as a JSON array of UUIDs, and refuse anything else with a 400") {

    /**
     * Setup:
     *
     * A logged-in user's repository. Requests for the TODO rows of 500 unknown IDs and of 501, and requests that are not an array
     * of UUIDs under `assetIds`.
     *
     * Assertions:
     *
     * The 500 are answered an entry each. The 501 are refused with a 400 in plain text saying at most 500 are taken. A request
     * with no `assetIds`, one whose `assetIds` is no array, one with an entry that is no UUID, a body that is no JSON, and a form
     * are each refused with a 400 in plain text.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val ids = List.fill(Const.Triage.MAX_TODO_ASSETS + 1)(java.util.UUID.randomUUID.toString)
        Const.Triage.MAX_TODO_ASSETS shouldBe 500

        entriesOf(todosOf(host, ids.tail)).size shouldBe 500

        val tooMany = todosOf(host, ids)
        tooMany.statusCode shouldBe 400
        tooMany.headers("content-type").head should include("text/plain")
        tooMany.text() should include("at most 500")

        val refused = List(
          "no assetIds" -> postTodos(host, "{}"),
          "assetIds no array" -> postTodos(host, ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> ids.head))),
          "an entry no UUID" -> todosOf(host, List(ids.head, "not-a-uuid")),
          "no JSON" -> postTodos(host, "assetIds=" + ids.head),
          "a form" -> postTodos(host, "assetIds=" + ids.head, contentType = "application/x-www-form-urlencoded")
        )
        for ((what, response) <- refused) withClue(s"$what: ") {
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
        }
    }
  }

  test("The TODO rows on demand are a member's: a Guest is refused, and a User holding no Permission answered") {

    /**
     * Setup:
     *
     * A Library with a triaged asset with every Triage to-do, and two accounts logged in to it: a Guest and a User holding no
     * Permission.
     *
     * Assertions:
     *
     * The Guest is answered 403 in plain text. The User is answered the asset's TODO row, with its four badges.
     */
    val library = testContext.persistRepository()
    val asset = triagedWithFaceOf(testApp.service.person.addPerson(Person()))

    withServer(App) {
      host =>
        val guest = todosOf(host, List(asset.persistedId), session(host, library, AccountType.Guest, Permissions.none))
        guest.statusCode shouldBe 403
        guest.headers("content-type").head should include("text/plain")

        val member = todosOf(host, List(asset.persistedId), session(host, library, AccountType.User, Permissions.none))
        entriesOf(member).map((id, row) => id -> todoRowOf(row)) shouldBe List(asset.persistedId -> rowOf(TriageSubset.values*))
    }
  }

  test("The Triage summary counts the items in triage and those with each Triage to-do, each count opening its Triage subset") {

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
        testApp.service.location.addAssets(beach.persistedId, Set(unknownInBeach.persistedId, inTripsAndBeach.persistedId))
        val sorted = testContext.insertAsset()
        testContext.addTestFace(unknown, sorted, TestContext.unitVector(1))
        testApp.service.library.recycleAssets(Set(triagedWithFaceOf(unknown).persistedId))

        val response = summary(host)
        response.statusCode shouldBe 200
        val page = response.text()
        plain(page) shouldBe
          "There are 6 items in triage. 5 have no folder. 4 have no Locations. 2 have unknown people. 3 have no Date Taken."
        page should include("""class="notice triage-summary"""")
        (page should not).include(allOfTriage)
        page.split("<a ").length shouldBe 5
        subsetLink(page, TriageSubset.NoFolder) shouldBe Some("5" -> "Show the 5 items in triage with no folder")
        subsetLink(page, TriageSubset.NoLocation) shouldBe Some("4" -> "Show the 4 items in triage with no Location")
        subsetLink(page, TriageSubset.UnknownPeople) shouldBe Some("2" -> "Show the 2 items in triage with unknown people")
        subsetLink(page, TriageSubset.NoDateTaken) shouldBe Some("3" -> "Show the 3 items in triage with no Date Taken")
    }
  }

  test("The Triage summary of one item is in the singular") {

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
          "There is 1 item in triage. 1 has no folder. 1 has no Location. 1 has unknown people. 1 has no Date Taken."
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
     * The summary says all are in a folder, all have a Location, none have unknown people and all have a Date Taken, with no
     * link.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val named = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val trips = testApp.service.folder.add("Trips")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        val nothingToDo = List.fill(2)(triagedWithFaceOf(named, Some(trips), TestContext.DATE_TAKEN))
        testApp.service.location.addAssets(beach.persistedId, nothingToDo.map(_.persistedId).toSet)

        val page = summary(host).text()
        plain(page) shouldBe
          "There are 2 items in triage. All are in a folder. All have a Location. None have unknown people. All have a Date Taken."
        (page should not).include("<a ")
    }
  }

  test("An empty triage is one sentence with no link") {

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

  test("Triage's row holds the Triage summary while the results are all of Triage, and the Triage-only notice otherwise") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a triaged asset in the folder "Trips", in no Location, with a Face of an unnamed Person.
     *
     * Assertions:
     *
     * Triage's results hold the row with the summary's host and no Triage-only notice. Triage's results narrowed to the asset by
     * the Person, by the folder or by the No Location, Unknown people or No Date Taken subset, and on the map narrowed by the No
     * folder subset, by Search text, by a date range or by a map area, hold the row with the Triage-only notice and its "Show all
     * results (in new tab)" link opening in a new tab, and no summary's host, as they hold no Curate All. None of them shows the
     * empty state.
     *
     * Edge cases:
     *
     * A sort, a grouping and the map layout narrow nothing: Triage's results under each still hold the summary's host. The
     * repository and trash views' results hold no row.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val person = testApp.service.person.addPerson(Person())
        val folder = testApp.service.folder.add("Trips")
        val asset = testContext.insertAsset(testContext.makeAsset(folder = Some(folder), isTriaged = true))
        testContext.addTestFace(person, asset, TestContext.unitVector(1))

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
          Map("takenFrom" -> "2999-01-01") ++ onTheMap,
          Map("bbox" -> "0,0,10,10") ++ onTheMap
        )
        for (params <- narrowed)
          withClue(params) {
            val page = results(host, params)
            page should include("""id="triageRow"""")
            page should include("""id="triageOnlyNotice"""")
            page should include("Only showing Triage results.")
            page should include("Show all results (in new tab)")
            page should include("""target="_blank"""")
            (page should not).include("triageSummary")
            (page should not).include("emptyResults")
          }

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

  test("Narrowed results in Triage that find nothing say so under the scope's icon, with the way to Browse when it finds some") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one triaged asset, in no folder and with no Face. The folder "Trips", the Person "Bob"
     * and the Location "Beach" each hold a sorted asset. The folder "Empty", the Person "Nobody" and the Location "Park" hold
     * none, and the folder "Old" holds only a recycled asset.
     *
     * Assertions:
     *
     * Triage's results for Trips, Bob and Beach, on the grid and grouped by Sequence, show the empty state as a status: "No
     * triaged assets" under the folder's, a person's and a Location's icon, then "Show all results (in new tab)", a link opening
     * in a new tab. Their page has no Triage row, so neither the Triage-only notice nor the summary's host. Search text, an
     * Unknown people subset and a date range that find nothing show it under the Search text's, the subset's and the filters'
     * icons.
     *
     * Edge cases:
     *
     * Empty, Nobody, Park and Old show the empty state with no link, since Browse finds nothing there either; Old's recycled
     * asset is not found. Trips on the map keeps the Triage-only notice and shows no empty state. Empty in the repository view
     * shows Browse's, and the whole of Triage shows none.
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
        testApp.service.location.addAssets(beach.persistedId, Set(testContext.insertAsset().persistedId))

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
            plain(emptyState) shouldBe "No triaged assets here Show all results (in new tab)"
            linkText(emptyState, """target="_blank"""") shouldBe Some("Show all results (in new tab)")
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
            val emptyState = emptyStateOf(results(host, params))
            emptyState should include(s"""<i class="fas $icon" aria-hidden="true"></i>""")
            plain(emptyState) should startWith("No triaged assets here")
          }

        val withoutBrowse = List(
          Map("folderId" -> empty.persistedId),
          Map("personId" -> nobody.persistedId),
          Map("locationId" -> park.persistedId),
          Map("folderId" -> old.persistedId)
        )
        for (params <- withoutBrowse)
          withClue(params) {
            val emptyState = emptyStateOf(results(host, params))
            plain(emptyState) shouldBe "No triaged assets here"
            (emptyState should not).include("<a ")
          }

        val onTheMap = results(host, Map("folderId" -> trips.persistedId, "layout" -> "map"))
        onTheMap should include("""id="triageOnlyNotice"""")
        (onTheMap should not).include("emptyResults")

        val inBrowse = emptyStateOf(results(host, Map("view" -> "repository", "folderId" -> empty.persistedId)))
        plain(inBrowse) shouldBe "No assets here"

        val whole = results(host, Map.empty)
        whole should include("""id="triageSummary"""")
        (whole should not).include("emptyResults")
    }
  }

  test("Triage's row starts with the button that moves assets out of Triage, for a holder of Organize alone") {

    /**
     * Setup:
     *
     * A Library with the folder "Trips", holding a triaged asset, and the folder "Empty", and four accounts logged in to it: a
     * User holding Organize alone, a User holding every Permission, a User holding every Permission but Organize, and a Guest.
     *
     * Assertions:
     *
     * For the User holding Organize alone, the whole of Triage's results, on the grid and on the map, and the results narrowed to
     * Trips each hold the button, a small success action button, as the first thing in Triage's row: before the summary's host,
     * or before the Triage-only notice. For the User holding every Permission it precedes Curate All too. The User without
     * Organize is shown the same rows with no button. The Guest is refused Triage, and Browse shows them none.
     *
     * Edge cases:
     *
     * The button is rendered only over results that hold something: Triage narrowed to Empty has none, neither on the grid, where
     * the empty state stands in for the row, nor on the map, whose row keeps the notice; and once the asset is sorted the whole
     * of Triage keeps its row and the summary's host with no button. Browse showing the triaged asset holds none, and neither
     * does the Trash.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val empty = testApp.service.folder.add("Empty")
        val asset = triaged(Some(trips))

        val organizer = session(host, library, AccountType.User, Permissions.of(Permission.Organize))
        val holderOfAll = session(host, library, AccountType.User, Permissions.all)
        val withoutOrganize = session(host, library, AccountType.User, allButOrganize)
        val guest = session(host, library, AccountType.Guest, Permissions.none)

        val whole = List(Map.empty[String, String], Map("layout" -> "map"))
        val inTrips = Map("folderId" -> trips.persistedId)

        for (params <- whole) withClue(params) {
          val page = results(host, params, organizer)
          rowAfterSortButton(page) should include("""id="triageSummary"""")
          page should include.regex("""<button id="sortOutOfTriage"[^>]*class="action-button small success"""")

          rowAfterSortButton(results(host, params, holderOfAll)) should include("""id="curateSequences"""")
        }
        rowAfterSortButton(results(host, inTrips, organizer)) should include("""id="triageOnlyNotice"""")

        for (params <- whole :+ inTrips) withClue(params) {
          val page = results(host, params, withoutOrganize)
          page should include("""id="triageRow"""")
          (page should not).include(sortButton)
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

        testApp.service.library.sortAssets(Set(asset.persistedId)) shouldBe 1
        val nothingLeft = results(host, Map.empty, organizer)
        nothingLeft should include("""id="triageSummary"""")
        (nothingLeft should not).include(sortButton)
    }
  }

  test("The sort dialog says how many assets its search takes out of Triage, and that nothing puts them back") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folders "Trips" and "Empty" and three triaged assets: two in Trips, one of them
     * named "harbor.jpg", and one in no folder. Also a sorted asset in Trips and a triaged asset recycled from Trips.
     *
     * Assertions:
     *
     * The dialog of the whole of Triage is a modal fragment titled "Move out of Triage" that says 3 assets leave Triage and
     * nothing puts them back. Its form posts to the sort route, drops a submit made while one is out, and declares the sort's
     * success event, and its action, "Move all 3 out of Triage", is a success button beside Cancel. The dialog of Triage narrowed
     * to Trips counts 2, and narrowed further by the Search text "harbor" counts 1, in the singular.
     *
     * Edge cases:
     *
     * The sorted asset and the recycled one are counted nowhere. The dialog names no field to focus, so opening it leaves focus
     * off its action. A search that matches nothing says there is nothing to move and has no action. A request naming the
     * repository view is counted in Triage all the same.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val empty = testApp.service.folder.add("Empty")
        triaged(Some(trips))
        triagedNamed("harbor.jpg", Some(trips))
        triaged()
        inFolder(trips)
        testApp.service.library.recycleAssets(Set(triaged(Some(trips)).persistedId))

        val whole = sortDialog(host)
        whole.statusCode shouldBe 200
        val page = whole.text()
        page should include("""data-app-fragment="modal"""")
        page should include("""data-app-modal-title="Move out of Triage"""")
        page should include("""data-app-success-event="TRIAGE_SORTED_EVENT"""")
        page should include(s"""hx-post="/htmx/triage/r/$repoId/sort"""")
        // htmx would otherwise queue a second submit behind the first and sort again once it answered
        page should include("""hx-sync="drop"""")
        page should include("""<button type="submit" class="action-button success">""")
        (page should not).include("data-app-dialog-autofocus-selector")
        plain(page) shouldBe "3 assets leave Triage. Nothing puts them back. Move all 3 out of Triage Cancel"

        val inTrips = Map("folderId" -> trips.persistedId)
        plain(sortDialog(host, inTrips).text()) shouldBe
          "2 assets leave Triage. Nothing puts them back. Move all 2 out of Triage Cancel"
        plain(sortDialog(host, inTrips + ("q" -> "harbor")).text()) shouldBe
          "1 asset leaves Triage. Nothing puts it back. Move 1 out of Triage Cancel"
        plain(sortDialog(host, inTrips + ("view" -> "repository")).text()) shouldBe
          "2 assets leave Triage. Nothing puts them back. Move all 2 out of Triage Cancel"

        val nothing = sortDialog(host, Map("folderId" -> empty.persistedId))
        nothing.statusCode shouldBe 200
        plain(nothing.text()) shouldBe "There is nothing to move out of Triage."
        (nothing.text() should not).include("<button")
    }
  }

  test("The sort dialog carries its search's filters as hidden fields, and their submit sorts what the search matches") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding the triaged assets "harbor-dawn.jpg" and
     * "harbor-dawn-dusk.jpg", and the triaged asset "harbor-dawn.png" in no folder. The dialog is asked for Triage narrowed to
     * Trips and by Search text that holds a quoted phrase, angle brackets, an ampersand and an excluded word, in a request that
     * also names the Triage view, a sort, a grouping, a layout and a page size.
     *
     * Assertions:
     *
     * The dialog counts the one asset the search matches. Its hidden fields are the folder and the Search text as typed, and
     * nothing else. Submitting those fields answers 200 with an empty body and a success detail saying 1 was sorted: that asset
     * is out of triage, and the other two stay.
     *
     * Edge cases:
     *
     * The view, the sort, the grouping, the layout and the page size narrow nothing, so none of them becomes a field.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val matched = triagedNamed("harbor-dawn.jpg", Some(trips))
        val excluded = triagedNamed("harbor-dawn-dusk.jpg", Some(trips))
        val elsewhere = triagedNamed("harbor-dawn.png")

        val text = """"harbor <dawn>" & -dusk"""
        val dialog = sortDialog(
          host,
          Map(
            "folderId" -> trips.persistedId,
            "q" -> text,
            "view" -> "triage",
            "sort" -> "filename0",
            "groupBy" -> "sequence",
            "layout" -> "grid",
            "rpp" -> "50"
          )
        )
        dialog.statusCode shouldBe 200
        plain(dialog.text()) should startWith("1 asset leaves Triage.")
        val fields = hiddenFieldsOf(dialog.text())
        fields shouldBe Map("folderId" -> trips.persistedId, "q" -> text)

        val submit = submitSort(host, fields.map((name, value) => name -> ujson.Str(value)))
        sortedBy(submit) shouldBe 1
        submit.text() shouldBe ""
        stillTriaged(matched, excluded, elsewhere) shouldBe Set(excluded.persistedId, elsewhere.persistedId)
    }
  }

  test("Each filter of a whole search goes through the sort dialog's hidden fields into its submit, under the request's name") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a triaged asset for each filter a search of Triage takes, each matched by that filter
     * alone: one named "lighthouse.jpg", one in the folder "Trips", one with a Face of Alice, one in an album, one in the
     * Location "Beach", one with a Face of Bob, two with a capture date (in 2021 and in 1999), two imported in 2091 and in 1999
     * (the rest are imported today), one with coordinates inside a map area that the Location's pin is outside of, and one with a
     * Face of an unnamed person. Also a triaged asset no filter matches. The dialog is asked for one filter at a time: the Search
     * text, the folder, Alice, the album, the Location, Bob and Carol (who is in no asset) with the people matched by any, each
     * of the four dates, the map area, and the subset of Unknown people.
     *
     * Assertions:
     *
     * Each dialog counts one asset, and its hidden fields are exactly the parameters it was asked with, under the names the
     * request spelled them with. Their submit sorts that one asset, and every asset not yet sorted stays in triage.
     *
     * Edge cases:
     *
     * The people match narrows only beside several people: without it Bob and Carol together match no asset, so a submit that
     * dropped it would sort none. The asset no filter matches is still in triage at the end, so a submit that dropped any other
     * filter would have sorted more than one.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val album = testApp.service.album.add("Holiday")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val carol = testApp.service.person.addPerson(Person(name = Some("Carol")))
        val unknown = testApp.service.person.addPerson(Person())

        val inAlbum = triaged()
        testApp.service.album.addAssets(album.persistedId, Set(inAlbum.persistedId))
        val inBeach = triaged()
        testApp.service.location.addAssets(beach.persistedId, Set(inBeach.persistedId))
        val inArea = triaged()
        testContext.setAssetCoordinates(inArea.persistedId, 45, 45)
        def takenOn(day: String): Asset = {
          val asset = triaged()
          testContext.setAssetDates(asset.persistedId, Some(LocalDate.parse(day).atTime(12, 0)), OffsetDateTime.now())
          asset
        }
        def importedOn(day: String): Asset = {
          val asset = triaged()
          testContext.setAssetDates(asset.persistedId, None, LocalDate.parse(day).atTime(12, 0).atOffset(ZoneOffset.UTC))
          asset
        }

        val byFilter = List(
          Map("q" -> "lighthouse") -> triagedNamed("lighthouse.jpg"),
          Map("folderId" -> trips.persistedId) -> triaged(Some(trips)),
          Map("personId" -> alice.persistedId) -> triagedWithFaceOf(alice),
          Map("albumId" -> album.persistedId) -> inAlbum,
          Map("locationId" -> beach.persistedId) -> inBeach,
          Map(
            "personId" -> s"${bob.persistedId},${carol.persistedId}",
            "peopleMatch" -> PeopleMatch.Any.apiValue) -> triagedWithFaceOf(bob),
          Map("takenFrom" -> "2021-01-01") -> takenOn("2021-06-15"),
          Map("takenTo" -> "2000-01-01") -> takenOn("1999-06-15"),
          Map("importedFrom" -> "2090-01-01") -> importedOn("2091-06-15"),
          Map("importedTo" -> "2000-01-01") -> importedOn("1999-06-15"),
          Map("bbox" -> "40,40,50,50") -> inArea,
          Map("subset" -> TriageSubset.UnknownPeople.apiValue) -> triagedWithFaceOf(unknown)
        )
        val unmatched = triaged()
        val assets = byFilter.map(_._2) :+ unmatched

        byFilter.flatMap(_._1.keySet).toSet shouldBe Set(
          "q",
          "folderId",
          "personId",
          "albumId",
          "locationId",
          "peopleMatch",
          "takenFrom",
          "takenTo",
          "importedFrom",
          "importedTo",
          "bbox",
          "subset")

        for (((filters, _), index) <- byFilter.zipWithIndex) withClue(s"$filters: ") {
          val dialog = sortDialog(host, filters)
          dialog.statusCode shouldBe 200
          plain(dialog.text()) should startWith("1 asset leaves Triage.")
          val fields = hiddenFieldsOf(dialog.text())
          fields shouldBe filters

          sortedBy(submitSort(host, fields.map((name, value) => name -> ujson.Str(value)))) shouldBe 1
          stillTriaged(assets*) shouldBe assets.drop(index + 1).map(_.persistedId).toSet
        }
    }
  }

  test("A sort of a whole search is refused for a description, and for what a search of Triage refuses") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two triaged assets.
     *
     * Assertions:
     *
     * The dialog and its submit each answer a description with a plain-text 409 saying that a description's results are not acted
     * on as a whole. Each answers an unknown subset, a blank description and a description beside a subset with a plain-text 400.
     * The submit answers a field that is no string, and a body that is no JSON object, with a 400 too.
     *
     * Edge cases:
     *
     * No refusal renders a dialog, and none sorts an asset: both stay in triage.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val assets = List(triaged(), triaged())

        def refused(response: requests.Response, status: Int): String = {
          response.statusCode shouldBe status
          response.headers("content-type").head should include("text/plain")
          (response.text() should not).include("data-app-fragment")
          response.text()
        }
        def both(fields: Map[String, String]): List[requests.Response] =
          List(sortDialog(host, fields), submitSort(host, fields.map((name, value) => name -> ujson.Str(value))))

        for (response <- both(Map("describe" -> "a dog on a beach")))
          refused(response, 409) shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED

        val refusedBySearch = List(
          Map("subset" -> "everything"),
          Map("describe" -> " "),
          Map("describe" -> "a dog on a beach", "subset" -> TriageSubset.NoLocation.apiValue)
        )
        for (fields <- refusedBySearch; response <- both(fields)) withClue(fields)(refused(response, 400))

        refused(submitSort(host, Map("folderId" -> ujson.Num(5))), 400)
        val noObject = requests.post(
          s"$host/htmx/triage/r/$repoId/sort",
          headers = Map("Content-Type" -> "application/json"),
          data = "[]",
          cookies = testContext.cookies,
          check = false)
        refused(noObject, 400)

        stillTriaged(assets*) shouldBe assets.map(_.persistedId).toSet
    }
  }

  test("Submitting the sort dialog sorts everything its search matches by then, and says how many in the success detail") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" and two triaged assets, one in Trips and one in no folder; also a
     * sorted asset in Trips and a triaged asset recycled from Triage. A second repository of theirs holds a triaged asset. The
     * dialog of the whole of Triage is rendered, counting 2, and a third triaged asset arrives before it is submitted.
     *
     * Assertions:
     *
     * The submit, with no field, answers 200 with an empty body and a success detail saying 3 were sorted. The three are out of
     * triage: the one in Trips still there, the two in no folder in the root folder.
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
        val folderless = testContext.insertAsset(testContext.makeAsset(repository = Some(mine), isTriaged = true))
        testContext.insertAsset(testContext.makeAsset(repository = Some(mine), folder = Some(trips)))
        val recycled = testContext.insertAsset(testContext.makeAsset(repository = Some(mine), isTriaged = true))
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val theirs = testContext.persistRepository()
        testContext.grant(testContext.user, theirs)
        testApp.service.repository.switchContextToRepository(theirs)
        testContext.insertAsset(testContext.makeAsset(repository = Some(theirs), isTriaged = true))
        testApp.service.repository.switchContextToRepository(mine)
        val theirsBefore = testContext.rowsOf(theirs)

        plain(sortDialog(host).text()) should startWith("2 assets leave Triage.")
        val arrived = testContext.insertAsset(testContext.makeAsset(repository = Some(mine), isTriaged = true))

        val submit = submitSort(host)
        sortedBy(submit) shouldBe 3
        submit.text() shouldBe ""

        stillTriaged(inTrips, folderless, arrived) shouldBe Set.empty
        def folderOf(asset: Asset): String = (testApp.service.asset.getById(asset.persistedId): Asset).folderId
        folderOf(inTrips) shouldBe trips.persistedId
        folderOf(folderless) shouldBe mine.rootFolderId
        folderOf(arrived) shouldBe mine.rootFolderId

        val inTrash: Asset = testApp.service.asset.getById(recycled.persistedId)
        (inTrash.isTriaged, inTrash.isRecycled) shouldBe (true, true)
        testContext.rowsOf(theirs) shouldBe theirsBefore

        sortedBy(submitSort(host)) shouldBe 0
    }
  }

  test("A sort of a whole search leaves its Exclusions in Triage, and is refused when one is no ID") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three triaged assets, and a triaged asset in no folder. Every
     * submit sorts Triage narrowed to Trips, with Exclusions as a dialog's hidden field writes them: IDs separated by commas.
     *
     * Assertions:
     *
     * With one of the assets in Trips excluded, the submit answers that 2 were sorted: those two are out of triage, and the
     * excluded one stays.
     *
     * Edge cases:
     *
     * The asset in no folder and an ID no asset has are excluded too, which changes nothing: the search matches neither. An
     * Exclusion that is no UUID, alone or beside one that is, and a list in place of text are each a plain-text 400 that sorts
     * nothing, rather than a sort that takes what was to stay. An empty field excludes nothing. The dialog reads no Exclusion:
     * asked with one, it counts the three assets and has no field for it.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val inTrips = Map("folderId" -> trips.persistedId)
        val excluded = triaged(Some(trips))
        val sorted = List(triaged(Some(trips)), triaged(Some(trips)))
        val elsewhere = triaged()
        val assets = excluded :: elsewhere :: sorted

        def submitExcluding(exclusions: ujson.Value): requests.Response =
          submitSort(host, Map("folderId" -> ujson.Str(trips.persistedId), "exceptIds" -> exclusions))

        val dialog = sortDialog(host, inTrips + ("exceptIds" -> excluded.persistedId)).text()
        plain(dialog) should startWith("3 assets leave Triage.")
        hiddenFieldsOf(dialog) shouldBe inTrips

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

  test("Sorting out of Triage takes Organize, as a selection, in the dialog and at its submit") {

    /**
     * Setup:
     *
     * A Library with a triaged asset, and three accounts logged in to it: a User holding every Permission but Organize, a Guest,
     * and a User holding Organize alone.
     *
     * Assertions:
     *
     * The User without Organize and the Guest are each answered 403 by the sort of a selection, by the sort dialog and by its
     * submit, in JSON on the API and in plain text elsewhere, and the asset stays in triage. The User holding Organize alone is
     * shown the dialog counting the asset, and sorts it as a selection.
     *
     * Edge cases:
     *
     * The triaged asset is another account's: Organize sorts any account's triaged assets.
     */
    val library = testContext.persistRepository()
    val asset = triaged()

    withServer(App) {
      host =>
        def sortSelection(cookies: Map[String, HttpCookie]) =
          requests.put(
            s"$host/api/asset/r/$repoId/sort",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> Seq(asset.persistedId))),
            cookies = cookies,
            check = false
          )

        val refused = List(
          "a User without Organize" -> session(host, library, AccountType.User, allButOrganize),
          "a Guest" -> session(host, library, AccountType.Guest, Permissions.none)
        )
        for ((who, cookies) <- refused) withClue(s"$who: ") {
          val selection = sortSelection(cookies)
          selection.statusCode shouldBe 403
          selection.headers("content-type").head should include("application/json")
          for (response <- List(sortDialog(host, cookies = cookies), submitSort(host, cookies = cookies))) {
            response.statusCode shouldBe 403
            response.headers("content-type").head should include("text/plain")
          }
          stillTriaged(asset) shouldBe Set(asset.persistedId)
        }

        val organizer = session(host, library, AccountType.User, Permissions.of(Permission.Organize))
        plain(sortDialog(host, cookies = organizer).text()) should startWith("1 asset leaves Triage.")
        val sorted = sortSelection(organizer)
        sorted.statusCode shouldBe 200
        ujson.read(sorted.text())(Api.Field.Asset.SORTED).num shouldBe 1
        stillTriaged(asset) shouldBe Set.empty
    }
  }
}
