package altitude.core.controller

import altitude.test.Markup.{ divIn, valuesOf }
import java.net.HttpCookie
import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.models.AccountSnapshot
import altitude.core.models.AccountType
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.Feature
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryDetail
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Settings
import altitude.core.models.User

/** Who reads the Library history, and what a request may ask of it. What its filters find is `LibraryHistoryReadTests`'. */
@DoNotDiscover class LibraryHistoryControllerTests extends ControllerTestCore {

  private val start: LocalDateTime = LocalDateTime.of(2024, 6, 10, 12, 0)

  /** An entry of the context Library's history, written this many minutes after [[start]] */
  private def entry(minute: Int, action: HistoryAction, actor: Option[User], name: String): String =
    testApp.txManager.withTransaction(
      testApp.DAO.libraryHistory
        .add(
          LibraryHistoryEntry(
            action = action,
            actor = actor.map(AccountSnapshot.of),
            detail = HistoryDetail(names = List(name)),
            createdAt = Some(start.plusMinutes(minute))))
        .persistedId)

  /** An entry of the External folder history, a scan's unless it has an actor, written this many minutes after [[start]] */
  private def scanned(minute: Int, actor: Option[User] = None): String =
    testApp.txManager.withTransaction(
      testApp.DAO.externalHistory
        .add(ExternalHistoryEntry(
          externalFolderId = UUID.randomUUID.toString,
          name = "Archive",
          path = "/volumes/archive",
          kind = ExternalHistoryKind.Unavailable,
          actor = actor.map(AccountSnapshot.of),
          createdAt = Some(start.plusMinutes(minute))
        ))
        .persistedId)

  private def libraryPage(repoId: String) = s"/settings/library-history/r/$repoId"
  private def userPage(repoId: String) = s"/settings/user-history/r/$repoId"
  private def libraryEntries(repoId: String) = s"/htmx/library-history/r/$repoId/entries"
  private def userEntries(repoId: String) = s"/htmx/user-history/r/$repoId/entries"

  private def get(url: String, cookies: Map[String, HttpCookie], params: (String, String)*): requests.Response =
    requests.get(url, params = params, cookies = cookies, check = false, maxRedirects = 0)

  /** The IDs of the entries that an answer lists, in their order */
  private def listedIn(answer: requests.Response): List[String] = {
    answer.statusCode shouldBe 200
    valuesOf(answer.text(), "data-app-history-entry")
  }

  test("Library History is an Admin's alone, and User History lists a member's own entries, whoever the request names") {

    /**
     * Setup:
     *
     * A Library with entries of an Admin, of a User without any Permission and of a scan. The Admin, the User and a Guest of the
     * Library ask for both pages and for the entries of each.
     *
     * Assertions:
     *
     * The Admin gets every entry in Library History and its own alone in User History. The User gets its own in User History, and
     * a 403 for Library History. The Guest gets a 403 for both. The Settings menu of each links to what it may open.
     *
     * Edge cases:
     *
     * User History lists the reader's own entries also where the request names the Admin, a scan or a malformed account as the
     * person. Asked to load down to the Admin's entry, it answers a 404, as for an ID that no entry has.
     *
     * How long External folder entries are kept is told, where it differs, only on the page that lists one: Library History.
     */
    val admin = testContext.persistAdmin()
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val user = testContext.persistUser(Some(testContext.makeUser()))
    testContext.grant(user, library, Permissions.none)
    val ofAdmin = entry(1, HistoryAction.AssetsMoved, Some(admin), "Trips")
    val ofUser = entry(2, HistoryAction.FolderAdded, Some(user), "Inbox")
    val ofScan = scanned(3)

    withServer(App) {
      host =>
        val asAdmin = cookiesOf(host, admin)
        val asUser = cookiesOf(host, user)
        val asGuest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        val ofLibrary = List(libraryPage(repoId), libraryEntries(repoId)).map(host + _)
        val ofReader = List(userPage(repoId), userEntries(repoId)).map(host + _)

        for (url <- ofLibrary) withClue(s"[$url]: ") {
          listedIn(get(url, asAdmin)) shouldBe List(ofScan, ofUser, ofAdmin)
          for (cookies <- List(asUser, asGuest)) get(url, cookies).statusCode shouldBe 403
        }
        for (url <- ofReader) withClue(s"[$url]: ") {
          listedIn(get(url, asAdmin)) shouldBe List(ofAdmin)
          for (named <- List(Nil, List("who" -> admin.persistedId), List("who" -> "scan"), List("who" -> "nobody"))) {
            listedIn(get(url, asUser, named*)) shouldBe List(ofUser)
          }
          get(url, asGuest).statusCode shouldBe 403
        }

        val days = Settings.EXTERNAL_FOLDER_HISTORY_DAYS
        App.altitude.settings.save(Map(days -> "4321"))
        try
          for ((page, cookies, tells) <- List((libraryPage(repoId), asAdmin, true), (userPage(repoId), asAdmin, false)))
            withClue(s"[$page]: ")(get(host + page, cookies).text().contains("4,321") shouldBe tells)
        finally App.altitude.settings.save(Map(days -> App.altitude.settings.defaults.default(days)))

        listedIn(get(host + userEntries(repoId), asUser, "entryId" -> ofUser)) shouldBe List(ofUser)
        val refused = List(ofAdmin, UUID.randomUUID.toString).map(id => get(host + userEntries(repoId), asUser, "entryId" -> id))
        refused.map(_.statusCode) shouldBe List(404, 404)
        refused.map(_.text()).distinct should have size 1

        val opened =
          List(asAdmin -> Set(libraryPage(repoId), userPage(repoId)), asUser -> Set(userPage(repoId)), asGuest -> Set.empty)
        for ((cookies, pages) <- opened) {
          val menu = divIn(get(s"$host/r/$repoId", cookies).text(), """<div id="settingsMenuHost"""")
          valuesOf(menu, "href").filter(_.contains("-history/")).toSet shouldBe pages
        }
    }
  }

  test("The address holds the filter, which Show more keeps, and another Library's page opens without it") {

    /**
     * Setup:
     *
     * An Admin with two Libraries, one of which holds a page of moves to "Trips" and two more, and between them entries that each
     * filter alone leaves out: another person's move, a new folder, a move to "Inbox", and moves before and after the times asked
     * for. The request names the person, a kind, both times and the name in other letters with spaces around it.
     *
     * Assertions:
     *
     * The page lists the newest moves to "Trips". Its Show more answers the two others, with no further one. The Library menu
     * links to the same page of each Library, with no filter.
     *
     * Edge cases:
     *
     * The entries down to the last move, asked for by its ID, are all of them, and those down to the newest are still a whole
     * page. Parameters left empty filter nothing.
     */
    val admin = testContext.persistAdmin()
    val other = testContext.persistUser(Some(testContext.makeUser()))
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val Pages = Const.LibraryHistory.ENTRIES_PAGE
    val moves = (1 to Pages + 2).toList.map(minute => entry(minute, HistoryAction.AssetsMoved, Some(admin), "Trips")).reverse
    val leftOut = List(
      entry(0, HistoryAction.AssetsMoved, Some(admin), "Trips"),
      entry(5, HistoryAction.AssetsMoved, Some(other), "Trips"),
      entry(6, HistoryAction.FolderAdded, Some(admin), "Trips"),
      entry(7, HistoryAction.AssetsMoved, Some(admin), "Inbox"),
      entry(Pages + 3, HistoryAction.AssetsMoved, Some(admin), "Trips")
    )
    val second = addLibrary("Second", admin).persistedId
    val filter = List(
      "who" -> admin.persistedId,
      "kind" -> "moved",
      "from" -> s"${start.plusMinutes(1)}:00.000Z",
      "to" -> s"${start.plusMinutes(Pages + 3)}:00+00:00",
      "name" -> "  tRIPS "
    )

    withServer(App) {
      host =>
        val cookies = cookiesOf(host, admin)
        val page = get(host + libraryPage(repoId), cookies, filter*)
        listedIn(page) shouldBe moves.take(Pages)

        val List(more) = valuesOf(page.text(), "data-app-more-entries"): @unchecked
        val rest = get(host + more, cookies)
        listedIn(rest) shouldBe moves.drop(Pages)
        valuesOf(rest.text(), "data-app-more-entries") shouldBe empty

        def through(id: String) = listedIn(get(host + libraryEntries(repoId), cookies, filter :+ ("entryId" -> id)*))
        through(moves.last) shouldBe moves
        through(moves.head) shouldBe moves.take(Pages)
        val blank = List("who", "kind", "from", "to", "name").map(_ -> "")
        listedIn(get(host + libraryEntries(repoId), cookies, (blank :+ ("entryId" -> leftOut.head))*)).toSet shouldBe
          (moves ++ leftOut).toSet

        val libraries = valuesOf(divIn(page.text(), """<div id="libraryMenuHost""""), "href")
        (libraries should contain).allOf(libraryPage(repoId), libraryPage(second))
    }
  }

  test("A malformed filter or position is a 400 on every route of the history") {

    /**
     * Setup:
     *
     * An Admin's request for each page and for the entries of each, with one malformed parameter at a time.
     *
     * Assertions:
     *
     * Each answers a 400: an unknown kind, a time that is none, without its zone, before year 1 or after year 9999, an end that
     * is not after its start, and a name too long or with a null character. So do Library History's routes for an unknown person
     * and for too many of them, and the routes of the entries for a malformed position or entry, or for both together.
     */
    val admin = testContext.persistAdmin()
    val repoId = testContext.persistRepository().persistedId
    val pages = List(libraryPage(repoId), userPage(repoId))
    val entries = List(libraryEntries(repoId), userEntries(repoId))
    val id = UUID.randomUUID.toString
    val noon = "2024-06-10T12:00:00Z"
    val tooMany = List.fill(Const.LibraryHistory.MAX_AUTHORS + 1)("who" -> UUID.randomUUID.toString)

    val malformed =
      List(
        List("kind" -> "renamed"),
        List("from" -> "yesterday"),
        List("from" -> "2024-06-10T12:00:00"),
        List("from" -> "-0001-06-10T12:00:00Z"),
        List("to" -> "+10000-01-01T00:00:00Z"),
        List("to" -> "+999999999-12-31T23:59:59-18:00"),
        List("from" -> noon, "to" -> noon),
        List("name" -> "x" * (Const.LibraryHistory.MAX_NAME_LENGTH + 1)),
        List("name" -> "Tri\u0000ps")
      ).map(_ -> (pages ++ entries)) ++
        List(List("who" -> "nobody"), tooMany).map(_ -> List(pages.head, entries.head)) ++
        List(
          List("before" -> "2024-06-10T12:00:00"),
          List("before" -> s"noon,$id"),
          List("before" -> "2024-06-10T12:00:00,1"),
          List("before" -> s"+10000-06-10T12:00:00,$id"),
          List("entryId" -> "1"),
          List("before" -> s"2024-06-10T12:00:00,$id", "entryId" -> id)
        ).map(_ -> entries)

    withServer(App) {
      host =>
        val cookies = cookiesOf(host, admin)
        for ((params, paths) <- malformed; path <- paths) withClue(s"[$path] $params: ") {
          get(host + path, cookies, params*).statusCode shouldBe 400
        }
    }
  }

  test("Undo is offered while the server has it, to whoever may use it, and an undone entry and its Undo link to each other") {

    /**
     * Setup:
     *
     * A User and another User of a Library, both holding Organize and Recycle, and an Admin. The User moved an asset to "Trips"
     * and recycled another, and the other User recycled a third. An entry of a move that the server has no Undo of is older.
     *
     * Assertions:
     *
     * Library History offers the Admin the Undo of all three changes, and User History offers each User the Undo of its own. The
     * User is offered none that takes a Permission it has lost, and nobody that of the move while the Library has Folders off.
     * Once the Admin has undone the move, nobody is offered it, and in Library History its entry and that of the Undo link to
     * each other.
     *
     * Edge cases:
     *
     * With filters, a link names those that leave its entry out, and without them the entries down to that entry are answered. In
     * User History neither the User's undone move nor the Admin's Undo links to the entry of the other person.
     */
    val permissions = Permissions.of(Permission.Organize, Permission.Recycle)
    val repoId = loginAs(AccountType.User, permissions)
    val user = testContext.user
    val library = testContext.repository
    val List(first, second, third) = List.fill(3)(testContext.insertAsset().persistedId)
    val other = testContext.persistUser(Some(testContext.makeUser()))
    testContext.grant(other, library, permissions)
    val admin = testContext.persistAdmin()
    val trips = testApp.service.folder.add("Trips").persistedId
    entry(1, HistoryAction.AssetsMoved, Some(user), "Trips")

    withServer(App) {
      host =>
        def remembered(maker: User)(change: => LibraryChange): String = {
          testApp.service.user.switchContextToUser(maker)
          App.altitude.service.undo.remember(change, RequestContext.libraryHistoryEntryId.value).get
        }
        val move = remembered(user)(testApp.service.library.moveAssetsToFolder(Set(first), trips).change)
        val recycle = remembered(user)(testApp.service.library.recycleAssets(Set(second)).change)
        val ofOther = remembered(other)(testApp.service.library.recycleAssets(Set(third)).change)

        val (asUser, asOther, asAdmin) = (cookiesOf(host, user), cookiesOf(host, other), cookiesOf(host, admin))
        def offered(url: String, cookies: Map[String, HttpCookie]): List[String] =
          valuesOf(get(host + url, cookies).text(), "data-app-undo-entry")

        offered(libraryPage(repoId), asAdmin) shouldBe List(ofOther, recycle, move)
        for (url <- List(userPage(repoId), userEntries(repoId))) {
          offered(url, asUser) shouldBe List(recycle, move)
          offered(url, asOther) shouldBe List(ofOther)
          offered(url, asAdmin) shouldBe empty
        }

        testContext.grant(user, library, Permissions.of(Permission.Organize))
        offered(userPage(repoId), asUser) shouldBe List(move)
        def turnFolders(isOn: Boolean): Unit =
          App.altitude.settings.saveOverrides(Map(Feature.Folders.setting -> Some(isOn.toString)))
        turnFolders(isOn = false)
        offered(userPage(repoId), asUser) shouldBe empty
        offered(libraryPage(repoId), asAdmin) shouldBe List(ofOther, recycle)
        turnFolders(isOn = true)

        requests.post(
          s"$host/api/undo/r/$repoId",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj("undo" -> move)),
          cookies = asAdmin)
        offered(userPage(repoId), asUser) shouldBe empty
        offered(libraryPage(repoId), asAdmin) shouldBe List(ofOther, recycle)

        def linked(url: String, cookies: Map[String, HttpCookie], params: (String, String)*): List[(String, String)] = {
          val page = get(host + url, cookies, params*).text()
          valuesOf(page, "data-app-show-entry").zip(valuesOf(page, "data-app-hidden-by"))
        }
        val undo = listedIn(get(host + libraryPage(repoId), asAdmin)).head
        linked(libraryPage(repoId), asAdmin) shouldBe List(move -> "", undo -> "")
        linked(userPage(repoId), asUser) shouldBe empty
        linked(userPage(repoId), asAdmin) shouldBe empty

        val byUser = "who" -> user.persistedId
        val today = "from" -> "2025-01-01T00:00:00Z"
        for {
          (hiding, kept) <- List(
            List(byUser) -> List(today),
            List("kind" -> "moved") -> List("name" -> "trips"),
            List(byUser, "kind" -> "moved") -> List(today, "name" -> "trips"))
        } withClue(s"$hiding: ") {
          linked(libraryPage(repoId), asAdmin, (hiding ++ kept)*) shouldBe List(undo -> hiding.map(_._1).mkString(" "))
          def through(params: List[(String, String)]) =
            get(host + libraryEntries(repoId), asAdmin, (params :+ ("entryId" -> undo))*)
          through(hiding ++ kept).statusCode shouldBe 404
          listedIn(through(kept)) should contain(undo)
        }
        val byAdmin = "who" -> admin.persistedId
        linked(libraryPage(repoId), asAdmin, byAdmin, "to" -> "9000-01-01T00:00:00Z") shouldBe List(move -> "who")
    }
  }

  test("An Import's entry links to the Import page, and an External folder's to its history, only for those who may open them") {

    /**
     * Setup:
     *
     * A Library with an entry of each action of an Import, of a new folder and of a scan of an External folder, and three
     * accounts: an Admin, a User with Import and a User without it. Each User was an Admin before, so it has an entry of an
     * External folder too, besides an upload.
     *
     * Assertions:
     *
     * In Library History the Admin gets a link to the Import page for each Import and one to the External folder history for each
     * External folder's entry, and none for the new folder. In User History the User with Import gets the link of its own upload
     * alone, and the User without it none.
     *
     * Edge cases:
     *
     * With Folders off, which refuses every request about External folders, the Admin gets the links of the Imports alone.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val admin = testContext.user
    val library = testContext.repository
    val List(importer, reader) = List(Permissions.of(Permission.Import), Permissions.none).map {
      permissions =>
        val user = testContext.persistUser(Some(testContext.makeUser()))
        testContext.grant(user, library, permissions)
        user
    }
    entry(1, HistoryAction.FolderAdded, Some(admin), "Inbox")
    val imports = List(
      entry(2, HistoryAction.WatchFolderImported, None, "Camera"),
      entry(3, HistoryAction.ExternalFolderImported, None, "Archive"),
      entry(4, HistoryAction.Uploaded, Some(importer), "Holiday"),
      entry(5, HistoryAction.Uploaded, Some(reader), "Work")
    )
    val external = List(scanned(6), scanned(7, Some(importer)), scanned(8, Some(reader)))

    withServer(App) {
      host =>
        /** The IDs of the entries with each of the two links, in their order */
        def linked(url: String, account: User): (List[String], List[String]) = {
          val entries = get(host + url, cookiesOf(host, account)).text().split("data-app-history-entry=\"").toList.tail
          def having(link: String) = entries.filter(_.contains(link)).map(_.takeWhile(_ != '"'))
          (having(s"""href="/pipeline/r/$repoId""""), having("data-app-external-history="))
        }

        linked(libraryEntries(repoId), admin) shouldBe (imports.reverse, external.reverse)
        linked(userEntries(repoId), importer) shouldBe (List(imports(2)), Nil)
        linked(userEntries(repoId), reader) shouldBe (Nil, Nil)

        App.altitude.settings.saveOverrides(Map(Feature.Folders.setting -> Some("false")))
        linked(libraryEntries(repoId), admin) shouldBe (imports.reverse, Nil)
    }
  }
}
