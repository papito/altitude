package altitude.core.controller

import altitude.test.Markup.plain
import altitude.test.TestContext
import java.net.HttpCookie
import java.time.LocalDateTime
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
import altitude.core.util.TriageSubset

/**
 * Triage's own routes (the Triage summary, the TODO rows on demand, and the submit that sorts everything a Triage search matches,
 * whose confirmation is `BatchControllerTests`'), what Triage's results show around the grid (the summary's host, the Triage-only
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

  private val allButOrganize = Permissions(Permissions.all.mask & ~Permissions.of(Permission.Organize).mask)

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
    // Nothing a sort takes is in the Trash
    detail("duplicates").num shouldBe 0
    detail("taken").num.toInt
  }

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
        val guest = todosOf(host, List(asset.persistedId), sessionOf(host, library, AccountType.Guest, Permissions.none))
        guest.statusCode shouldBe 403
        guest.headers("content-type").head should include("text/plain")

        val member = todosOf(host, List(asset.persistedId), sessionOf(host, library, AccountType.User, Permissions.none))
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
     * or before the Triage-only notice. It declares the JSON body its request for the confirmation dialog has. For the User
     * holding every Permission it precedes Curate All too. The User without Organize is shown the same rows with no button. The
     * Guest is refused Triage, and Browse shows them none.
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

        val organizer = sessionOf(host, library, AccountType.User, Permissions.of(Permission.Organize))
        val holderOfAll = sessionOf(host, library, AccountType.User, Permissions.all)
        val withoutOrganize = sessionOf(host, library, AccountType.User, allButOrganize)
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)

        val whole = List(Map.empty[String, String], Map("layout" -> "map"))
        val inTrips = Map("folderId" -> trips.persistedId)

        for (params <- whole) withClue(params) {
          val page = results(host, params, organizer)
          rowAfterSortButton(page) should include("""id="triageSummary"""")
          page should include.regex("""<button id="sortOutOfTriage"[^>]*class="action-button small success"""")
          page should include.regex("""<button id="sortOutOfTriage"[^>]*\shx-json-enc\s""")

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

  test("A sort of a whole search is refused for a description, for any view but Triage, and for what a search of it refuses") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two triaged assets.
     *
     * Assertions:
     *
     * A description is a plain-text 409 saying that a description's results are not acted on as a whole. Browse, the Trash, a
     * view there is none of, an unknown subset, a blank description, a description beside a subset, a field that is no string and
     * a body that is no JSON object are each a plain-text 400.
     *
     * Edge cases:
     *
     * A body that names no view, with a filter, with no field at all or empty, is a 400 too, not a sort of the whole of Triage:
     * nothing puts a sorted asset back. No refusal sorts an asset: both stay in triage.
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
          Map("view" -> "repository"),
          Map("view" -> "trashbin"),
          Map("view" -> "nowhere"),
          Map("subset" -> "everything"),
          Map("describe" -> " "),
          Map("describe" -> "a dog on a beach", "subset" -> TriageSubset.NoLocation.apiValue),
          Map("folderId" -> ujson.Num(5))
        )
        for (fields <- refusedBySearch) withClue(fields)(refused(submitSort(host, fields), 400))

        for (body <- List("""{"subset": "noFolder"}""", "{}", "", "[]")) withClue(s"[$body]: ") {
          refused(postSort(host, body), 400)
        }

        stillTriaged(assets*) shouldBe assets.map(_.persistedId).toSet
    }
  }

  test("A sort of a whole search sorts everything the search matches by then, and says how many in the success detail") {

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

  test("A sort of a whole search leaves its Exclusions in Triage, and is refused when one is no ID") {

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
     * Exclusion that is no UUID, alone or beside one that is, and a list in place of text are each a plain-text 400 that sorts
     * nothing, rather than a sort that takes what was to stay. An empty field excludes nothing.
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

  test("Sorting out of Triage takes Organize, as a selection and as a whole search") {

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
