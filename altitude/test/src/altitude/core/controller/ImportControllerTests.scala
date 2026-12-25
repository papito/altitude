package altitude.core.controller

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import java.net.HttpCookie
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.regex.Pattern
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.actors.ImportStatusWsActor
import altitude.core.models.AccountType
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.Feature
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.routes.web.SessionController

object ImportControllerTests {

  def statusPath(repoId: String): String = s"/import/r/$repoId/status"

  /** The session cookie a refused handshake sets, if any */
  def setSessionCookie(response: HttpResponse[?]): Option[HttpCookie] =
    response
      .headers()
      .allValues("set-cookie")
      .asScala
      .flatMap(HttpCookie.parse(_).asScala)
      .find(_.getName == SessionController.AUTH_COOKIE_NAME)
}

@DoNotDiscover class ImportControllerTests extends ControllerTestCore {
  import ImportControllerTests.*

  private val CONNECTED = ImportStatusWsActor.CONNECTED

  test("A Library's import status WebSocket requires a signed-in account with Import in that Library") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library.
     *
     * Assertions:
     *
     * A handshake with the session cookie opens the socket, whose first message says it is connected; one with no cookie is a 401
     * that sets no cookie.
     *
     * Edge cases:
     *
     * A cookie whose token no session has is a 401 that sets no cookie either.
     */
    val path = statusPath(loginAs(AccountType.User, Permissions.of(Permission.Import)))

    withServer(App) {
      host =>
        handshake(host, testContext.cookies, path) shouldBe Right(CONNECTED)

        val anonymous = openSocket(host, Map.empty, path).left.toOption.get
        anonymous.statusCode() shouldBe 401
        setSessionCookie(anonymous) shouldBe None

        val forged = testContext.cookies.map((name, cookie) => name -> HttpCookie(cookie.getName, "forged"))
        val refused = openSocket(host, forged, path).left.toOption.get
        refused.statusCode() shouldBe 401
        setSessionCookie(refused) shouldBe None
    }
  }

  test("Import status handshake logs include the account ID, and later WebSocket logs omit the request ID") {

    /**
     * Setup:
     *
     * A Guest logged in to a Library and a User logged in with Import in another, served on one request thread. In a row: the
     * Guest's handshake, which is refused; a handshake with no cookie; then the User's, which opens the socket, and the socket is
     * closed.
     *
     * Assertions:
     *
     * The refusal of the Guest's handshake carries the Guest's ID as its user and the handshake's request ID. The anonymous
     * handshake that follows on the same thread carries a request ID of its own and no user.
     *
     * Edge cases:
     *
     * The line the socket logs when it closes is written off the request thread, after the handshake's request has ended: it
     * carries neither a request ID nor a user, not even the User's whose socket it is.
     */
    val guestPath = statusPath(loginAs(AccountType.Guest, Permissions.none))
    val guest = testContext.user
    val guestCookies = testContext.cookies
    val user = testContext.persistUser()
    val library = testContext.persistRepository()
    testContext.grant(user, library, Permissions.of(Permission.Import))
    val userPath = statusPath(library.persistedId)

    withServer(App, requestThreads = Some(1)) {
      host =>
        val userCookies = cookiesOf(host, user)

        val ofGuest = LoggedLine.during(handshake(host, guestCookies, guestPath) shouldBe Left(403))
        val refusal = ofGuest.filter(_.message.contains("Refused an import status handshake of Guest"))
        refusal should have size 1
        refusal.head.user shouldBe Some(guest.persistedId)
        refusal.head.requestId should not be None
        ofGuest.filter(_.onRequestThread).flatMap(_.user).distinct shouldBe Seq(guest.persistedId)

        val ofNobody =
          LoggedLine.during(handshake(host, Map.empty, guestPath) shouldBe Left(401)).filter(_.onRequestThread)
        ofNobody should not be empty
        ofNobody.flatMap(_.user) shouldBe empty
        ofNobody.map(_.requestId).distinct should (((have size 1).and(not) contain None).and(not) contain refusal.head.requestId)
        ofNobody.map(_.thread).distinct shouldBe ofGuest.filter(_.onRequestThread).map(_.thread).distinct

        LoggedLine.capturing {
          lines =>
            handshake(host, userCookies, userPath) shouldBe Right(CONNECTED)
            // The handshake helper drops the socket once it has its first message, and the socket's actor logs that
            val closed = eventually {
              val found = lines().filter(_.message == "Connection closed.")
              found should not be empty
              found
            }
            closed.foreach {
              line =>
                line.onRequestThread shouldBe false
                line.requestId shouldBe None
                line.user shouldBe None
            }
        }
    }
  }

  test("A Library's import status WebSocket rejects accounts without Import in that Library") {

    /**
     * Setup:
     *
     * A Library, and three Users: one holding every Permission in it but Import, one holding Import in another Library and no
     * grant in this one, and one holding Import alone in it.
     *
     * Assertions:
     *
     * The User without Import gets a 403, and the User with no grant a 404, as for an unknown Library. The User holding Import
     * connects.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val library = testContext.repository
    val withoutImport = testContext.persistUser()
    testContext.grant(withoutImport, library, Permissions(Permissions.all.mask & ~Permissions.of(Permission.Import).mask))
    val stranger = testContext.persistUser()
    testContext.grant(stranger, testContext.persistRepository(), Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        handshake(host, cookiesOf(host, withoutImport), statusPath(repoId)) shouldBe Left(403)
        handshake(host, cookiesOf(host, stranger), statusPath(repoId)) shouldBe Left(404)
        handshake(host, testContext.cookies, statusPath(java.util.UUID.randomUUID.toString)) shouldBe Left(404)
        handshake(host, testContext.cookies, statusPath(repoId)) shouldBe Right(CONNECTED)
    }
  }

  test("The import status WebSocket refuses a handshake from another origin") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library.
     *
     * Assertions:
     *
     * A handshake whose Origin is another site, another port or "null" is a 403. One from the server's own origin (scheme, host
     * and port, as the Host header names them) opens, as does one with no Origin, which only a non-browser client sends.
     */
    val path = statusPath(loginAs(AccountType.User, Permissions.of(Permission.Import)))

    withServer(App) {
      host =>
        handshake(host, testContext.cookies, path, origin = Some("http://evil.example")) shouldBe Left(403)
        handshake(host, testContext.cookies, path, origin = Some("http://localhost:9999")) shouldBe Left(403)
        handshake(host, testContext.cookies, path, origin = Some("null")) shouldBe Left(403)
        handshake(host, testContext.cookies, path, origin = Some(host)) shouldBe Right(CONNECTED)
        handshake(host, testContext.cookies, path) shouldBe Right(CONNECTED)
    }
  }

  test("An account's open import status WebSockets close when one of its sessions logs out or all of them end") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library, with two import status WebSockets open. Another session of the User logs out,
     * then the User opens a third WebSocket and an Admin sets its password.
     *
     * Assertions:
     *
     * The logout closes both sockets with 1013 (try again later), which the client reconnects on, re-checking the login. The
     * password closes the third with 1008 (policy violation), which it does not reconnect on.
     */
    val path = statusPath(loginAs(AccountType.User, Permissions.of(Permission.Import)))

    withServer(App)(host => assertSocketsCloseWithAccount(host, path))
  }

  test("The Import page connects to its Library's import status WebSocket without sending an account ID") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library.
     *
     * Assertions:
     *
     * The Import page connects to the Library's status stream with no query string: the server takes the account from the
     * session.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        val page = requests.get(s"$host/pipeline/r/$repoId", cookies = testContext.cookies).text()
        page.contains(s"""hx-ws:connect="${statusPath(repoId)}"""") shouldBe true
        page.contains("userId") shouldBe false
    }
  }

  test("The Import page shows upload sections and offers sorting options only to accounts with Organize") {

    /**
     * Setup:
     *
     * A Library, a User holding Import alone in it and a User holding Import and Organize, each loading the Import page.
     *
     * Assertions:
     *
     * Both get the file and folder upload sections, with the route that opens an Import and the names imports ignore. Only the
     * User with Organize gets the sorting options and the destination folder field, so the other's uploads all go to Triage.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val organizer = testContext.persistUser()
    testContext.grant(organizer, testContext.repository, Permissions.of(Permission.Import, Permission.Organize))
    val options =
      List("setSorting('file', true)", "setSorting('folder', true)", s"""name="${Api.Field.Import.DEST_FOLDER_ID}"""")

    withServer(App) {
      host =>
        val pages = List(testContext.cookies, cookiesOf(host, organizer)).map(
          cookies => requests.get(s"$host/pipeline/r/$repoId", cookies = cookies).text())

        for (page <- pages) {
          page should include("choose('file')")
          page should include("choose('folder')")
          page should include(s"""data-app-imports-url="/import/r/$repoId/imports"""")
          page should include("thumbs.db")
        }
        options.filter(pages.head.contains) shouldBe empty
        options.filterNot(pages.last.contains) shouldBe empty
    }
  }

  test("The Import page's destination fields exclude Triaged folders and External folders and their descendants") {

    /**
     * Setup:
     *
     * A User holding Import and Organize in a Library with Scans, a folder of Browse, holding Drafts, added in Triage, and Inbox,
     * added in Triage, at the top level, and the External folder Archive with the folder Summer in it.
     *
     * Assertions:
     *
     * Each upload section's destination field names the folder options route asked for a destination, and no form input to send
     * with it. Asked as the field asks it, with the typed text alone added, the route offers Scans, which holds nothing, and no
     * other, also for text that names Drafts, Inbox, Archive or Summer.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import, Permission.Organize))
    val folders = testApp.service.folder
    val scans = folders.add("Scans")
    folders.add("Drafts", scans.id, fromTriage = true)
    folders.add("Inbox", fromTriage = true)
    val archive = addExternalFolder("Archive")
    folders.ensurePath(archive.folderId, Seq("Summer"), archive.id)

    withServer(App) {
      host =>
        val optionsUrl = s"/htmx/search/r/$repoId/options/folders?${Api.Field.Search.PICKS_DESTINATION}=true"
        val page = requests.get(s"$host/pipeline/r/$repoId", cookies = testContext.cookies).text()
        Pattern.quote(s"""data-options-url="$optionsUrl"""").r.findAllIn(page).size shouldBe 2
        (page should not).include("data-options-params")

        def offered(typed: String): List[String] = {
          val options =
            requests.get(s"$host$optionsUrl", params = Map(Api.Field.Search.QUERY_TEXT -> typed), cookies = testContext.cookies)
          """data-option-label="([^"]*)"""".r.findAllMatchIn(options.text()).map(_.group(1)).toList
        }
        offered("") shouldBe List("Scans")
        for (typed <- List("drafts", "inbox", "archive", "summer")) withClue(s"[$typed]: ")(offered(typed) shouldBe empty)
    }
  }

  private val JSON = Map("Content-Type" -> "application/json")

  /** The bytes of a random image, as a browser would send a file */
  private def imageBytes(): Array[Byte] = IntegrationTestUtil.generateRandomImagBytesBgr(dimensions = 150)

  private def openImport(host: String, repoId: String, body: ujson.Obj = ujson.Obj()): requests.Response =
    requests.post(
      s"$host/import/r/$repoId/imports",
      cookies = testContext.cookies,
      headers = JSON,
      data = ujson.write(body),
      check = false)

  private def openedImport(host: String, repoId: String, body: ujson.Obj = ujson.Obj()): String = {
    val response = openImport(host, repoId, body)
    response.statusCode shouldBe 200
    ujson.read(response.text())(Api.Field.ID).str
  }

  private def sendFile(host: String, repoId: String, importId: String, relPath: String, bytes: Array[Byte]): requests.Response =
    requests.post(
      s"$host/import/r/$repoId/imports/$importId/files",
      params = Map("relPath" -> relPath),
      cookies = testContext.cookies,
      headers = Map("Content-Type" -> "application/octet-stream"),
      data = bytes,
      check = false
    )

  private def closeImport(host: String, repoId: String, importId: String): requests.Response =
    requests.post(s"$host/import/r/$repoId/imports/$importId/close", cookies = testContext.cookies, check = false)

  test("An upload opens an Import, sends one request per file and closes it") {

    /**
     * Setup:
     *
     * A User logged in with Import alone in a Library. An Import named "Holiday", with no destination, is opened, sent images
     * under Beach/sea.jpg and sand.jpg, and closed.
     *
     * Assertions:
     *
     * Each file is answered as pending. The Import is stored as an upload named "Holiday" with the files under their sent paths,
     * and once the queue has taken them it is closed with two imported, both in Triage in no folder, the first named sea.jpg.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        val importId = openedImport(host, repoId, ujson.Obj(Api.Field.Import.NAME -> "Holiday"))

        val sent = List("Beach/sea.jpg", "sand.jpg").map(path => sendFile(host, repoId, importId, path, imageBytes()))
        sent.map(_.statusCode) shouldBe List(200, 200)
        sent.map(response => ujson.read(response.text())(Api.Field.Import.OUTCOME).str) shouldBe List("pending", "pending")
        closeImport(host, repoId, importId).statusCode shouldBe 200

        val imports = testApp.service.imports
        eventually(imports.getById(importId).closedAt should not be empty)
        val closed = imports.getById(importId)
        (closed.source, closed.name, closed.destFolderId, closed.imported) shouldBe (
          ImportSource.Upload,
          Some("Holiday"),
          None,
          2)
        val files = testContext.importFiles(importId)
        files.map(_.relPath) shouldBe List("Beach/sea.jpg", "sand.jpg")
        val assets = files.map(file => testApp.service.asset.getById(file.assetId.get))
        assets.map(asset => (asset.isTriaged, asset.folderId)) shouldBe List((true, ""), (true, ""))
        assets.head.fileName shouldBe "sea.jpg"
    }
  }

  test("Opening an Import requires a nonnegative integer file count") {

    /**
     * Setup:
     *
     * An account holding Import in a Library, logged in.
     *
     * Assertions:
     *
     * Imports opened expecting 24, 0, no number and null are stored expecting 24, 0, unknown and unknown. Before any file is
     * sent, the history titles the first by its 24 files and counts 24 remaining.
     *
     * Edge cases:
     *
     * A negative number, a fraction, a number past an Int, a number as text and a boolean are each a 400 naming the field, and
     * open nothing.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    def expecting(value: ujson.Value) = ujson.Obj(Api.Field.Import.EXPECTED_FILES -> value)

    withServer(App) {
      host =>
        val expectsMany = openedImport(host, repoId, expecting(24))
        val expectsNone = openedImport(host, repoId, expecting(0))
        val unknowing = openedImport(host, repoId)
        val nullified = openedImport(host, repoId, expecting(ujson.Null))
        List(expectsMany, expectsNone, unknowing, nullified).map(imports.getById(_).expectedFiles) shouldBe
          List(Some(24), Some(0), None, None)

        val history = partial(host, s"$repoId/history").text()
        val entry = history.split(s"""data-import-id="$expectsMany"""")(1).split("""data-import-id="""")(0)
        (entry should include).regex(""">24\s+files</strong>""")
        entry should include("""<li class="pending">24 remaining</li>""")

        for (refused <- List[ujson.Value](-1, 1.5, 3000000000L, "24", true)) withClue(s"[$refused]: ") {
          val response = openImport(host, repoId, expecting(refused))
          response.statusCode shouldBe 400
          response.text() should include(Api.Field.Import.EXPECTED_FILES)
        }
        testContext.imports.size shouldBe 4
    }
  }

  test("With Triage off, an account with Import alone uploads into the root folder") {

    /**
     * Setup:
     *
     * A User logged in with Import alone in a Library with Triage off. An Import with no destination is opened, sent an image
     * under Beach/sea.jpg, and closed.
     *
     * Assertions:
     *
     * The asset is sorted, in the root folder, and no folder is made of its path. The Import history says that it went to the top
     * level, and names no Triage.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        App.altitude.settings.load()
        RequestContext.repository.withValue(Some(testContext.repository)) {
          App.altitude.settings.saveOverrides(Map(Feature.Triage.setting -> Some("false")))
        }
        val importId = openedImport(host, repoId)
        sendFile(host, repoId, importId, "Beach/sea.jpg", imageBytes()).statusCode shouldBe 200
        closeImport(host, repoId, importId).statusCode shouldBe 200

        eventually(testApp.service.imports.getById(importId).closedAt should not be empty)
        val asset = testApp.service.asset.getById(testContext.importFiles(importId).head.assetId.get)
        (asset.isTriaged, asset.folderId) shouldBe (false, testContext.repository.rootFolderId)
        testApp.service.folder.getAll.map(_.persistedId) shouldBe List(testContext.repository.rootFolderId)

        val page = requests.get(s"$host/pipeline/r/$repoId", cookies = testContext.cookies).text()
        page should include("into Top level")
        (page should not).include("Triage")
    }
  }

  test("With Folders off, an upload takes no destination, and the Import page names no folder") {

    /**
     * Setup:
     *
     * An Admin's Library with an Import into the folder Trips, a closed one with no destination, and an image in Trips. Folders
     * is then turned off, and Triage too.
     *
     * Assertions:
     *
     * An Import into Trips, as a page from before asks for it, answers 409 and opens nothing. The history says of the Import into
     * Trips that it went into Browse, and of the other that it went into Triage. A copy of the image is told to be in Browse.
     *
     * Edge cases:
     *
     * With Triage off too, both Imports went into Browse.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val trips = testApp.service.folder.add("Trips")
    val imports = testApp.service.imports
    for (destination <- List(trips.id, None))
      imports.close(imports.open(ImportSource.Upload, name = Some("Beach"), destFolderId = destination).persistedId)
    val image = imageBytes()

    withServer(App) {
      host =>
        def turnOff(feature: Feature): Unit = RequestContext.repository.withValue(Some(testContext.repository)) {
          App.altitude.settings.saveOverrides(Map(feature.setting -> Some("false")))
        }
        def places(): List[String] = {
          val page = requests.get(s"$host/pipeline/r/$repoId", cookies = testContext.cookies).text()
          (page should not).include("Trips")
          "· into ([A-Za-z ]+)<".r.findAllMatchIn(page).map(_.group(1).trim).toList
        }
        App.altitude.settings.load()
        val into = ujson.Obj(Api.Field.Import.DEST_FOLDER_ID -> trips.persistedId)
        val first = openedImport(host, repoId, into)
        sendFile(host, repoId, first, "sea.jpg", image).statusCode shouldBe 200
        closeImport(host, repoId, first).statusCode shouldBe 200
        eventually(imports.getById(first).closedAt should not be empty)

        turnOff(Feature.Folders)
        val opened = testContext.imports.size
        val refused = openImport(host, repoId, into)
        refused.statusCode shouldBe 409
        ujson.read(refused.text())(Api.Field.ERROR).str shouldBe Const.Msg.Err.FEATURE_OFF.format(Feature.Folders.label)
        testContext.imports.size shouldBe opened
        places().sorted shouldBe List("Browse", "Browse", "Triage")

        val second = openedImport(host, repoId)
        sendFile(host, repoId, second, "copy.jpg", image).statusCode shouldBe 200
        closeImport(host, repoId, second).statusCode shouldBe 200
        eventually(imports.getById(second).closedAt should not be empty)
        testContext.importFiles(second).head.reason shouldBe Some("Browse")

        turnOff(Feature.Triage)
        places().toSet shouldBe Set("Browse")
    }
  }

  test("Opening an Import with a destination requires Organize and Import, and only the uploader can send files to it") {

    /**
     * Setup:
     *
     * A Library with a folder Sorted, a deleted folder Gone and the External folder Archive. A User with Import alone, and a User
     * with Import and Organize.
     *
     * Assertions:
     *
     * Import alone gets a 403 for an Import into Sorted, which opens nothing, and opens one with no destination. With Organize
     * too, an Import into Sorted is stored with that destination, and a file sent as Beach/sea.jpg is imported, sorted, into
     * Sorted/Beach.
     *
     * Edge cases:
     *
     * An unknown destination is a 404 for either User, and a destination in the Trash or an External folder a 400 saying so; none
     * of them opens an Import. The User with Import alone gets a 403 for sending a file to, recording a failure for, or closing
     * the other User's Import, which holds only its opener's file.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val importer = testContext.cookies
    val organizer = testContext.persistUser()
    testContext.grant(organizer, testContext.repository, Permissions.of(Permission.Import, Permission.Organize))
    val sorted = testApp.service.folder.add("Sorted")
    val gone = testApp.service.folder.add("Gone")
    testApp.service.library.deleteFolderById(gone.persistedId)
    val archive = addExternalFolder("Archive")
    val unknown = java.util.UUID.randomUUID.toString
    def into(folderId: String) = ujson.Obj(Api.Field.Import.DEST_FOLDER_ID -> folderId)

    withServer(App) {
      host =>
        openImport(host, repoId, into(sorted.persistedId)).statusCode shouldBe 403
        openImport(host, repoId, into(unknown)).statusCode shouldBe 404
        testContext.imports.size shouldBe 0
        openImport(host, repoId).statusCode shouldBe 200

        testContext.cookies = cookiesOf(host, organizer)
        openImport(host, repoId, into(unknown)).statusCode shouldBe 404
        for (
          (folderId, why) <- List(
            gone.persistedId -> Const.Msg.Err.DESTINATION_IN_TRASH,
            archive.folderId -> Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY)
        ) {
          val refused = openImport(host, repoId, into(folderId))
          refused.statusCode shouldBe 400
          ujson.read(refused.text())(Api.Field.ERROR).str shouldBe why
        }
        testContext.imports.size shouldBe 1

        val importId = openedImport(host, repoId, into(sorted.persistedId))
        testApp.service.imports.getById(importId).destFolderId shouldBe sorted.id
        sendFile(host, repoId, importId, "Beach/sea.jpg", imageBytes()).statusCode shouldBe 200

        testContext.cookies = importer
        sendFile(host, repoId, importId, "Beach/sneaked.jpg", imageBytes()).statusCode shouldBe 403
        requests
          .post(
            s"$host/import/r/$repoId/imports/$importId/failures",
            cookies = importer,
            headers = JSON,
            data = ujson.write(ujson.Obj(Api.Field.Import.REL_PATH -> "Beach/sneaked.jpg")),
            check = false
          )
          .statusCode shouldBe 403
        closeImport(host, repoId, importId).statusCode shouldBe 403
        testApp.service.imports.getById(importId).isComplete shouldBe false

        testContext.cookies = cookiesOf(host, organizer)
        closeImport(host, repoId, importId).statusCode shouldBe 200
        eventually(testApp.service.imports.getById(importId).closedAt should not be empty)
        testContext.importFiles(importId).map(_.relPath) shouldBe List("Beach/sea.jpg")
        val asset = testApp.service.asset.getById(testContext.importFiles(importId).head.assetId.get)
        asset.isTriaged shouldBe false
        testApp.service.folder.getPath(asset.folderId).map(_.name) shouldBe List("Sorted", "Beach")
        testContext.cookies = importer
    }
  }

  test("Uploading a file after its destination is recycled records a failure without staging or importing it") {

    /**
     * Setup:
     *
     * A User logged in with Import and Organize in a Library, and an Import into the folder Sorted, which is then deleted. Two
     * images are sent to the Import.
     *
     * Assertions:
     *
     * Each file is answered 200 as failed, the destination being in the Trash, so the page goes on and does not resend it. The
     * Import holds both as failed with no asset and nothing pending, so closing it closes it at once. Nothing new is staged.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import, Permission.Organize))
    val sorted = testApp.service.folder.add("Sorted")
    def stagedFiles: Int = Option(App.altitude.service.staging.dir.toFile.listFiles).fold(0)(_.length)

    withServer(App) {
      host =>
        val importId = openedImport(host, repoId, ujson.Obj(Api.Field.Import.DEST_FOLDER_ID -> sorted.persistedId))
        testApp.service.library.deleteFolderById(sorted.persistedId)
        val stagedBefore = stagedFiles

        val sent = List("Beach/sea.jpg", "sand.jpg").map(path => sendFile(host, repoId, importId, path, imageBytes()))

        sent.map(_.statusCode) shouldBe List(200, 200)
        sent
          .map(response => ujson.read(response.text()))
          .map(answer => (answer(Api.Field.Import.OUTCOME).str, answer(Api.Field.Import.REASON).str)) shouldBe List.fill(2)(
          ("failed", Const.Msg.Err.DESTINATION_IN_TRASH))
        stagedFiles shouldBe stagedBefore

        val imports = testApp.service.imports
        testContext.importFiles(importId).map(file => (file.relPath, file.outcome, file.reason, file.assetId)) shouldBe List(
          ("Beach/sea.jpg", ImportOutcome.Failed, Some(Const.Msg.Err.DESTINATION_IN_TRASH), None),
          ("sand.jpg", ImportOutcome.Failed, Some(Const.Msg.Err.DESTINATION_IN_TRASH), None)
        )
        closeImport(host, repoId, importId).statusCode shouldBe 200
        val closed = imports.getById(importId)
        (closed.pending, closed.failed) shouldBe (0, 2)
        closed.closedAt should not be empty
    }
  }

  test("While the Library's files cannot be reached, uploads are refused and the Import page offers none") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library, with an Import open as its Object store stops answering.
     *
     * Assertions:
     *
     * Opening an Import and sending a file to the open one are each a 503 with the message for people. No Import is added, and
     * the file is neither staged nor recorded. The Import page's upload buttons are disabled.
     *
     * Edge cases:
     *
     * A file of another account's Import is a 403 all the same. The open Import can be closed. Once the Library is Reachable
     * again, an Import opens.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val library = testContext.repository
    val uploadsClosed = "data-app-uploads-closed"
    def stagedFiles: Int = Option(App.altitude.service.staging.dir.toFile.listFiles).fold(0)(_.length)
    def page(host: String): String = requests.get(s"$host/pipeline/r/$repoId", cookies = testContext.cookies).text()

    withServer(App) {
      host =>
        (page(host) should not).include(uploadsClosed)
        val importId = openedImport(host, repoId)
        val importer = testContext.cookies
        testContext.cookies = sessionOf(host, library, AccountType.User, Permissions.of(Permission.Import))
        val foreignId = openedImport(host, repoId)
        testContext.cookies = importer
        val stagedBefore = stagedFiles
        cutOff(library)

        for (refused <- List(openImport(host, repoId), sendFile(host, repoId, importId, "sea.jpg", imageBytes()))) {
          refused.statusCode shouldBe 503
          ujson.read(refused.text())("error").str shouldBe Const.Msg.Err.FILES_UNREACHABLE
        }
        sendFile(host, repoId, foreignId, "sea.jpg", imageBytes()).statusCode shouldBe 403
        testContext.imports.size shouldBe 2
        testContext.importFiles(importId) shouldBe empty
        stagedFiles shouldBe stagedBefore
        page(host) should include(uploadsClosed)
        closeImport(host, repoId, importId).statusCode shouldBe 200

        serverFileStores.answering(serverFileStores.markerFor) {
          serverFileStores.checkAgain()
          eventually(openImport(host, repoId).statusCode shouldBe 200)
        }
    }
  }

  test("Uploading a folder named after an External folder fails each file and records why in Import history") {

    /**
     * Setup:
     *
     * A User logged in with Import and Organize in a Library with the External folder "Archive", and an Import into the root
     * folder. Three images are sent to it: "archive/sea.jpg", "archive/2026/sand.jpg" and "Beach/shell.jpg".
     *
     * Assertions:
     *
     * The first two are answered as failed as they arrive, saying that a folder of their path cannot be created as an External
     * folder has the name, and none of them is staged; the files of the Import list them so. Archive has no folder in it.
     *
     * Edge cases:
     *
     * The third is imported and sorted into a new folder Beach.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import, Permission.Organize))
    val folders = testApp.service.folder
    val archive = addExternalFolder("Archive")
    val why = Const.Msg.Err.DESTINATION_FOLDER_NAME.format(Const.Msg.Err.FOLDER_NAME_EXTERNAL)
    def stagedFiles: Int = Option(App.altitude.service.staging.dir.toFile.listFiles).fold(0)(_.length)

    withServer(App) {
      host =>
        val importId =
          openedImport(host, repoId, ujson.Obj(Api.Field.Import.DEST_FOLDER_ID -> testContext.repository.rootFolderId))
        val stagedBefore = stagedFiles
        for (path <- List("archive/sea.jpg", "archive/2026/sand.jpg")) {
          val sent = sendFile(host, repoId, importId, path, imageBytes())
          sent.statusCode shouldBe 200
          val answer = ujson.read(sent.text())
          (answer(Api.Field.Import.OUTCOME).str, answer(Api.Field.Import.REASON).str) shouldBe ("failed", why)
        }
        stagedFiles shouldBe stagedBefore
        sendFile(host, repoId, importId, "Beach/shell.jpg", imageBytes()).statusCode shouldBe 200
        closeImport(host, repoId, importId).statusCode shouldBe 200
        eventually(testApp.service.imports.getById(importId).closedAt should not be empty)

        val files = testContext.importFiles(importId)
        files.map(file => (file.relPath, file.outcome, file.reason)) shouldBe List(
          ("archive/2026/sand.jpg", ImportOutcome.Failed, Some(why)),
          ("archive/sea.jpg", ImportOutcome.Failed, Some(why)),
          ("Beach/shell.jpg", ImportOutcome.Imported, None)
        )
        occurrences(partial(host, s"$repoId/imports/$importId/files").text(), why) shouldBe 2

        val shell = testApp.service.asset.getById(files.last.assetId.get)
        folders.getPath(shell.folderId).map(_.name) shouldBe List("Beach")
        folders.getChildrenRecursive(archive.folderId) shouldBe empty
        testContext.rowsOf(testContext.repository)("asset").size shouldBe 1
    }
  }

  test("The upload routes refuse an ignored name, a path with \"..\" or an empty name, and an empty file") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library, and an Import opened over HTTP.
     *
     * Assertions:
     *
     * A file under a dot name, an OS's own file, a partial download, a "..", an empty name or no path is a 400, as is an empty
     * file. Recording an unsent file is a 400 for such a path and for no path. The Import has no file after all of them.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        val importId = openedImport(host, repoId)
        val bytes = imageBytes()

        for (
          path <- List(
            ".DS_Store",
            "Album/.thumbnails/a.jpg",
            "Thumbs.db",
            "a.jpg.part",
            "Album/../a.jpg",
            "Album//a.jpg",
            "/a.jpg",
            "")
        )
          withClue(s"[$path]: ")(sendFile(host, repoId, importId, path, bytes).statusCode shouldBe 400)
        sendFile(host, repoId, importId, "empty.jpg", Array.emptyByteArray).statusCode shouldBe 400

        def recordFailed(body: ujson.Obj) = requests.post(
          s"$host/import/r/$repoId/imports/$importId/failures",
          cookies = testContext.cookies,
          headers = JSON,
          data = ujson.write(body),
          check = false)
        recordFailed(
          ujson.Obj(Api.Field.Import.REL_PATH -> "Album/.hidden.jpg", Api.Field.Import.SIZE_BYTES -> 10)).statusCode shouldBe 400
        recordFailed(ujson.Obj(Api.Field.Import.SIZE_BYTES -> 10)).statusCode shouldBe 400

        testContext.importFiles(importId) shouldBe empty
    }
  }

  test("A NUL in a file path returns and records a failure, and the Import name is sanitized") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library. An Import named with a NUL and a line break is opened over HTTP, and sent an
     * image under a path holding a NUL and one under a path holding a tab.
     *
     * Assertions:
     *
     * The Import opens with its name's two characters replaced by U+FFFD. The file under the NUL is answered 200 as failed, with
     * the reason, and recorded so under its path with the NUL escaped as `\u0000`, so the Import history lists it; the file under
     * the tab is taken as any file, pending.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        val importId = openedImport(host, repoId, ujson.Obj(Api.Field.Import.NAME -> "Al\u0000b\num"))
        imports.getById(importId).name shouldBe Some("Al\ufffdb\ufffdum")

        val refused = sendFile(host, repoId, importId, "Album/a\u0000.jpg", imageBytes())
        refused.statusCode shouldBe 200
        val answer = ujson.read(refused.text())
        (answer(Api.Field.Import.OUTCOME).str, answer(Api.Field.Import.REASON).str) shouldBe
          ("failed", Const.Msg.Err.PATH_HOLDS_NUL)
        val tabbed = sendFile(host, repoId, importId, "Album/a\tb.jpg", imageBytes())
        (tabbed.statusCode, ujson.read(tabbed.text())(Api.Field.Import.OUTCOME).str) shouldBe (200, "pending")

        testContext.importFiles(importId).map(file => (file.relPath, file.outcome, file.reason)) should contain(
          ("Album/a\\u0000.jpg", ImportOutcome.Failed, Some(Const.Msg.Err.PATH_HOLDS_NUL)))
        val files = partial(host, s"$repoId/imports/$importId/files").text()
        files should include("Album/a\\u0000.jpg")
    }
  }

  test("The server records files the page could not send as failed and rejects files for closed or unknown Imports") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library, and an Import opened over HTTP.
     *
     * Assertions:
     *
     * Recording a file the page could not send answers it as failed with its reason, and the Import holds it under its path and
     * size. Once the Import is closed, sending or recording a file is a 409 that explains the import has ended, and the Import
     * still holds the one file.
     *
     * Edge cases:
     *
     * Sending, recording or closing on an unknown Import is a 404.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        val importId = openedImport(host, repoId)
        def recordFailed(to: String) = requests.post(
          s"$host/import/r/$repoId/imports/$to/failures",
          cookies = testContext.cookies,
          headers = JSON,
          data = ujson.write(ujson.Obj(Api.Field.Import.REL_PATH -> "Beach/sea.jpg", Api.Field.Import.SIZE_BYTES -> 2048)),
          check = false
        )

        val recorded = recordFailed(importId)
        recorded.statusCode shouldBe 200
        val answer = ujson.read(recorded.text())
        (answer(Api.Field.Import.OUTCOME).str, answer(Api.Field.Import.REASON).str) shouldBe ("failed", "Upload failed")
        def files = testContext.importFiles(importId).map(file => (file.relPath, file.sizeBytes, file.outcome))
        files shouldBe List(("Beach/sea.jpg", 2048, ImportOutcome.Failed))

        closeImport(host, repoId, importId).statusCode shouldBe 200
        for (refused <- List(sendFile(host, repoId, importId, "late.jpg", imageBytes()), recordFailed(importId))) {
          refused.statusCode shouldBe 409
          ujson.read(refused.text())(Api.Field.ERROR).str shouldBe "This import has already ended."
        }
        files.size shouldBe 1

        val unknown = java.util.UUID.randomUUID.toString
        sendFile(host, repoId, unknown, "lost.jpg", imageBytes()).statusCode shouldBe 404
        recordFailed(unknown).statusCode shouldBe 404
        closeImport(host, repoId, unknown).statusCode shouldBe 404
    }
  }

  private def imports = testApp.service.imports

  /** An htmx partial of the Import history, as the logged-in account */
  private def partial(host: String, path: String, params: Map[String, String] = Map.empty): requests.Response =
    requests.get(s"$host/htmx/import/r/$path", params = params, cookies = testContext.cookies, check = false)

  private val PATH = """<span class="path">"""

  /** The Import history saying that the Library has no Import */
  private val EMPTY_HISTORY = """id="importHistoryList"[^>]*>\s*<p class="empty">""".r

  private def occurrences(text: String, part: String): Int = text.sliding(part.length).count(_ == part)

  test("Import history shows each Import's source, destination and counts") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library with the folder Clients/Wedding. Closed: the User's upload "Wedding 2026" into
     * Wedding (two imported, one duplicate, one failed) and a Watch folder's scan "Phone sync" (one imported, its account gone).
     * In progress: the User's upload of files (one imported, one pending). Another Library has an Import "Theirs".
     *
     * Assertions:
     *
     * The history partial and the Import page list the in-progress upload first, then the other two as closed. The folder upload
     * shows its name, the User, its destination path and its counts by outcome; the scan its name, delivered by the Watch folder
     * into Triage; the files upload its file count and the files remaining.
     *
     * Edge cases:
     *
     * The other Library's Import is in neither. A Library with no Import says nothing was imported yet.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val clients = testApp.service.folder.add("Clients")
    val wedding = testApp.service.folder.add("Wedding", parentId = clients.id)

    def fileOf(importId: String, path: String, outcome: ImportOutcome, reason: Option[String] = None): Unit =
      imports.settle(imports.addFile(importId, path, sizeBytes = 10).persistedId, outcome, reason)

    val folderUpload = imports.open(ImportSource.Upload, name = Some("Wedding 2026"), destFolderId = wedding.id).persistedId
    fileOf(folderUpload, "a.jpg", ImportOutcome.Imported)
    fileOf(folderUpload, "b.jpg", ImportOutcome.Imported)
    fileOf(folderUpload, "c.jpg", ImportOutcome.Duplicate, Some("Triage"))
    fileOf(folderUpload, "d.jpg", ImportOutcome.Failed, Some("Cannot decode image"))
    imports.close(folderUpload)

    val scan = imports.open(ImportSource.WatchFolder, name = Some("Phone sync")).persistedId
    // Every Import is opened by an account; one whose account was deleted names nobody
    testApp.txManager.withTransaction(
      testApp.DAO.user.updateByBySql("UPDATE import SET account_id = NULL WHERE id = ?", List(scan)): Unit)
    fileOf(scan, "IMG_0001.jpg", ImportOutcome.Imported)
    imports.close(scan)

    val filesUpload = imports.open(ImportSource.Upload).persistedId
    fileOf(filesUpload, "one.jpg", ImportOutcome.Imported)
    imports.addFile(filesUpload, "two.jpg", sizeBytes = 10)

    val first = testContext.repositories.head
    testApp.service.repository.switchContextToRepository(testContext.persistRepository())
    imports.open(ImportSource.Upload, name = Some("Theirs"))
    // Adding a Library makes it the context's
    val empty = addLibrary(s"Empty ${java.util.UUID.randomUUID}", testContext.user)
    testApp.service.repository.switchContextToRepository(first)

    withServer(App) {
      host =>
        val history = partial(host, s"$repoId/history")
        history.statusCode shouldBe 200
        val page = requests.get(s"$host/pipeline/r/$repoId", cookies = testContext.cookies).text()

        for (shown <- List(history.text(), page)) {
          occurrences(shown, "data-import-id=") shouldBe 3
          shown should include(s"""<li class="import in-progress" data-import-id="$filesUpload"""")
          for (closed <- List(scan, folderUpload)) shown should include(s"""<li class="import" data-import-id="$closed"""")
          shown.indexOf(s"""data-import-id="$filesUpload"""") should be < shown.indexOf(s"""data-import-id="$scan"""")
          shown.indexOf(s"""data-import-id="$scan"""") should be < shown.indexOf(s"""data-import-id="$folderUpload"""")

          for (
            said <- List(
              "Wedding 2026",
              testContext.user.name,
              "Clients › Wedding",
              s"2 ${ImportOutcome.Imported.label}",
              s"1 ${ImportOutcome.Duplicate.label}",
              s"1 ${ImportOutcome.Failed.label}",
              "Phone sync",
              "Watch folder",
              "into Triage",
              "2 files",
              "1 remaining"
            )
          ) shown should include(said)
          (shown should not).include("Theirs")
          EMPTY_HISTORY.findFirstIn(shown) shouldBe None
        }

        for (
          nothing <- List(
            partial(host, s"${empty.persistedId}/history").text(),
            requests.get(s"$host/pipeline/r/${empty.persistedId}", cookies = testContext.cookies).text())
        ) {
          (nothing should include).regex(EMPTY_HISTORY)
          (nothing should not).include("data-import-id=")
        }
    }
  }

  test("Import history identifies an External folder scan by its name, owner and icon") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library. Its Import history has a scan of an Admin's External folder "Archive" with one
     * file imported, one already in the Library and one unsupported, a Watch folder's scan, an upload of a folder and an upload
     * of files.
     *
     * Assertions:
     *
     * The scan of Archive has its name and the Admin's name, went into Archive, and counts its files by outcome. Each of the four
     * has a glyph no other has, and says in words for a screen reader what it is.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val archive = addExternalFolder("Archive")
    val owner = testApp.service.user.getById(archive.accountId)
    val scan = RequestContext.account.withValue(Some(owner))(imports.openExternal(archive.persistedId)).persistedId
    for (
      (path, outcome) <- List(
        "2026/a.jpg" -> ImportOutcome.Imported,
        "2026/b.jpg" -> ImportOutcome.Duplicate,
        "notes.txt" -> ImportOutcome.Unsupported)
    )
      imports.settle(imports.addFile(scan, path, sizeBytes = 10).persistedId, outcome)
    imports.close(scan)
    val watched = imports.open(ImportSource.WatchFolder, name = Some("Phone sync")).persistedId
    val folder = imports.open(ImportSource.Upload, name = Some("Wedding")).persistedId
    val files = imports.open(ImportSource.Upload).persistedId

    withServer(App) {
      host =>
        val history = partial(host, s"$repoId/history").text()
        def entry(importId: String): String = {
          val start = history.indexOf(s"""data-import-id="$importId"""")
          history.substring(start, history.indexOf("<details", start))
        }

        val counts = List(ImportOutcome.Imported, ImportOutcome.Duplicate, ImportOutcome.Unsupported).map(o => s"1 ${o.label}")
        for (said <- List("Archive", owner.name, "into Archive") ++ counts)
          entry(scan) should include(said)

        for (
          (importId, glyph, kind) <- List(
            (scan, "fa-eye", "External folder scan"),
            (watched, "fa-binoculars", "Watch folder scan"),
            (folder, "fa-folder", "Folder upload"),
            (files, "fa-file", "File upload")
          )
        ) {
          val named = s"""<i class="fas $glyph" aria-hidden="true"></i><span class="visually-hidden">$kind</span>"""
          entry(importId) should include(named)
          occurrences(history, named) shouldBe 1
        }
    }
  }

  test("Import history pages through Imports and offers a link to earlier ones") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library holding one Import more than the history's step.
     *
     * Assertions:
     *
     * The history shows one step of Imports, says how many there are, and links to one step more, which shows them all and offers
     * nothing.
     *
     * Edge cases:
     *
     * Asked for fewer than a step, it still shows a step.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val step = Const.ImportHistory.IMPORTS_STEP
    for (_ <- 0 to step) imports.close(imports.open(ImportSource.Upload).persistedId)

    withServer(App) {
      host =>
        val top = partial(host, s"$repoId/history").text()
        occurrences(top, "data-import-id=") shouldBe step
        top should include(s"Showing $step of ${step + 1} Imports")
        top should include(s"/htmx/import/r/$repoId/history?shown=${step * 2}")

        val all = partial(host, s"$repoId/history", Map("shown" -> (step * 2).toString)).text()
        occurrences(all, "data-import-id=") shouldBe step + 1
        (all should not).include("Showing")

        occurrences(partial(host, s"$repoId/history", Map("shown" -> "1")).text(), "data-import-id=") shouldBe step
    }
  }

  test("An Import's files are paginated by outcome, and imported files link to their assets") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library, whose Import holds a file of every outcome: a.jpg imported with its asset, b.jpg
     * a duplicate in Clients/Wedding, c.pdf unsupported, d.jpg failed, e.jpg imported with no asset, and a step of pending files.
     * Another Library has an Import.
     *
     * Assertions:
     *
     * The files partial shows one step in path order, says how many there are, and links to one step more, which shows them all.
     * Its filter offers all files and each outcome with its count. a.jpg links to its asset, e.jpg links nowhere, b.jpg says
     * where the Library has it and d.jpg why it failed, using the current wording for the saved reason. Filtered by an outcome,
     * it shows that outcome's files alone.
     *
     * Edge cases:
     *
     * An unknown outcome is a 400. The other Library's Import and an unknown one are each a 404.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val step = Const.ImportHistory.FILES_STEP
    val asset = testContext.insertAsset(testContext.makeAsset())
    val importId = imports.open(ImportSource.Upload).persistedId
    def fileOf(path: String) = imports.addFile(importId, path, sizeBytes = 10).persistedId

    imports.settle(fileOf("a.jpg"), ImportOutcome.Imported, assetId = asset.id)
    imports.settle(fileOf("b.jpg"), ImportOutcome.Duplicate, reason = Some("Clients/Wedding"))
    imports.settle(fileOf("c.pdf"), ImportOutcome.Unsupported, reason = Some("Unsupported media type"))
    imports.settle(fileOf("d.jpg"), ImportOutcome.Failed, reason = Some("SamePersonDetectedTwiceException"))
    imports.settle(fileOf("e.jpg"), ImportOutcome.Imported)
    for (n <- 1 to step) fileOf(f"pending/$n%03d.jpg")
    val total = step + 5

    val first = testContext.repositories.head
    testApp.service.repository.switchContextToRepository(testContext.persistRepository())
    val theirs = imports.open(ImportSource.Upload).persistedId
    testApp.service.repository.switchContextToRepository(first)

    withServer(App) {
      host =>
        val files = s"$repoId/imports/$importId/files"
        val top = partial(host, files)
        top.statusCode shouldBe 200
        val shown = top.text()

        occurrences(shown, PATH) shouldBe step
        shown should include(s"$step of $total files")
        shown should include(s"/htmx/import/r/$files?shown=${step * 2}")
        for (path <- List("a.jpg", "b.jpg", "c.pdf", "d.jpg", "e.jpg", f"pending/${step - 5}%03d.jpg"))
          shown should include(s"$PATH$path<")
        (shown should not).include(f"${PATH}pending/${step - 4}%03d.jpg<")
        for (
          filter <- s"All $total" :: List(
            ImportOutcome.Imported -> 2,
            ImportOutcome.Duplicate -> 1,
            ImportOutcome.Unsupported -> 1,
            ImportOutcome.Failed -> 1,
            ImportOutcome.Pending -> step).map((outcome, n) => s"${outcome.label} $n")
        )
          shown should include(filter)

        occurrences(shown, s"/r/$repoId/asset/") shouldBe 1
        shown should include(s"""href="/r/$repoId/asset/${asset.persistedId}"""")
        shown should include("Clients/Wedding")
        shown should include(Const.Msg.Err.SAME_PERSON_DETECTED_TWICE)

        val all = partial(host, files, Map("shown" -> (step * 2).toString)).text()
        occurrences(all, PATH) shouldBe total
        (all should not).include("""<p class="shown">""")

        val failed = partial(host, files, Map("outcome" -> "failed")).text()
        occurrences(failed, PATH) shouldBe 1
        failed should include(s"${PATH}d.jpg<")
        failed should include(s"/htmx/import/r/$files?outcome=failed")

        partial(host, files, Map("outcome" -> "lost")).statusCode shouldBe 400
        partial(host, s"$repoId/imports/$theirs/files").statusCode shouldBe 404
        partial(host, s"$repoId/imports/${java.util.UUID.randomUUID}/files").statusCode shouldBe 404
    }
  }

  test("A file or folder name holding markup is escaped in the Import history and in an Import's files") {

    /**
     * Setup:
     *
     * A User logged in with Import in a Library, whose Import is named with a script element and holds a file named with an image
     * element, failed for a reason with markup.
     *
     * Assertions:
     *
     * The history partial and the Import page escape the Import's name, and the files partial the file's name and reason.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val importId = imports.open(ImportSource.Upload, name = Some("<script>alert(1)</script>")).persistedId
    val file = imports.addFile(importId, "<img src=x onerror=alert(1)>.jpg", sizeBytes = 10)
    imports.settle(file.persistedId, ImportOutcome.Failed, reason = Some("<b>bold</b>"))

    withServer(App) {
      host =>
        for (
          shown <- List(
            partial(host, s"$repoId/history").text(),
            requests.get(s"$host/pipeline/r/$repoId", cookies = testContext.cookies).text())
        ) {
          shown should include("&lt;script&gt;alert(1)&lt;/script&gt;")
          (shown should not).include("<script>alert(1)")
        }

        val files = partial(host, s"$repoId/imports/$importId/files").text()
        files should include("&lt;img src=x onerror=alert(1)&gt;.jpg")
        files should include("&lt;b&gt;bold&lt;/b&gt;")
        (files should not).include("<img")
        (files should not).include("<b>")
    }
  }

  test("Upload progress reaches every import status socket for the same Library") {

    /**
     * Setup:
     *
     * A Library with two Users holding Import, each with a status socket open, and a third User with a socket open on another
     * Library. The first User opens an Import named with markup, sends it one image and closes it.
     *
     * Assertions:
     *
     * Both sockets of the Library get messages that replace the Import's status element, the last saying it is closed with one
     * file imported and none remaining. The Import's name comes escaped.
     *
     * Edge cases:
     *
     * The socket on the other Library receives none of it.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    val watcher = testContext.persistUser()
    testContext.grant(watcher, testContext.repository, Permissions.of(Permission.Import))
    val elsewhere = testContext.persistRepository()
    val outsider = testContext.persistUser()
    testContext.grant(outsider, elsewhere, Permissions.of(Permission.Import))

    withServer(App) {
      host =>
        def socket(cookies: Map[String, HttpCookie], library: String): OpenSocket = {
          val opened = openSocket(host, cookies, statusPath(library)).toOption.get
          opened.next() shouldBe CONNECTED
          opened
        }
        val mine = socket(testContext.cookies, repoId)
        val theirs = socket(cookiesOf(host, watcher), repoId)
        val outside = socket(cookiesOf(host, outsider), elsewhere.persistedId)

        val importId = openedImport(host, repoId, ujson.Obj(Api.Field.Import.NAME -> "<b>Holiday</b>"))
        sendFile(host, repoId, importId, "sea.jpg", imageBytes()).statusCode shouldBe 200
        closeImport(host, repoId, importId).statusCode shouldBe 200

        for (told <- List(mine, theirs)) {
          val statuses = scala.collection.mutable.ListBuffer(ujson.read(told.next()))
          while (!statuses.last(Api.Field.ImportStatus.IS_CLOSED).bool) statuses += ujson.read(told.next())

          for (status <- statuses) {
            status(Api.Field.ImportStatus.IMPORT_ID).str shouldBe importId
            status(Api.Field.ImportStatus.TARGET).str shouldBe s"#${Const.ImportHistory.statusId(importId)}"
            status(Api.Field.ImportStatus.SWAP).str shouldBe "outerHTML"
          }
          val content = statuses.last(Api.Field.ImportStatus.CONTENT).str
          content should include("1 imported")
          (content should not).include("remaining")
          content should include("&lt;b&gt;Holiday&lt;/b&gt;")
          (content should not).include("<b>")
        }

        mine.messages.asScala.toList shouldBe empty
        theirs.messages.asScala.toList shouldBe empty
        outside.messages.asScala.toList shouldBe empty
    }
  }

  test("With Import off no page leads to Import, its routes are gone and an External folder shows as paused") {

    /**
     * Setup:
     *
     * An Admin's Library with an External folder, on a server with Import on, and then off.
     *
     * Assertions:
     *
     * With Import off Browse has no entry for the Import page, and the page's address leads to Browse. Opening an upload, the
     * Import history and the Watch folder cards each answer 404. The dialog of the External folder shows it as paused. It can be
     * paused, as it is not itself, but not scanned: its button is disabled and its route a 409.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val shown = Files.createTempDirectory("altitude-shown").toRealPath()
    val archive = testApp.service.externalFolder.add(ExternalFolderSpec("Archive", shown.toString))
    val inBody = ujson.Obj(Api.Field.ExternalFolder.EXTERNAL_FOLDER_ID -> archive.persistedId)

    withServer(App)(host => browseOf(host, repoId) should include(IMPORT_ENTRY))

    App.altitude.isImportEnabled = false
    try
      withServer(App) {
        host =>
          def get(path: String): requests.Response =
            requests.get(s"$host$path", cookies = testContext.cookies, check = false, maxRedirects = 0)

          (browseOf(host, repoId) should not).include(IMPORT_ENTRY)
          val old = get(Urls.Page.imports(repoId))
          (old.statusCode, old.headers.get("location")) shouldBe (302, Some(Seq(Urls.Page.library(repoId))))
          openImport(host, repoId).statusCode shouldBe 404
          get(s"/htmx/import/r/$repoId/history").statusCode shouldBe 404
          get(s"/htmx/watch-folders/r/$repoId/list").statusCode shouldBe 404

          val id = s"${Api.Field.ExternalFolder.EXTERNAL_FOLDER_ID}=${archive.persistedId}"
          val dialog = get(s"/htmx/external-folders/r/$repoId/dialogs/external-folder?$id").text()
          dialog should include("""<span class="status-chip paused">Paused</span>""")
          (dialog should include).regex("/scan\"[^>]* disabled>")
          dialog should include("/pause\"")
          (dialog should not).include("/resume\"")
          requests
            .put(
              s"$host/htmx/external-folders/r/$repoId/scan",
              cookies = testContext.cookies,
              headers = JSON,
              data = ujson.write(inBody),
              check = false)
            .statusCode shouldBe 409
      }
    finally {
      App.altitude.isImportEnabled = true
      Files.delete(shown)
    }
  }

  private val IMPORT_ENTRY = "<div class=\"menu import\""

  private def browseOf(host: String, repoId: String): String =
    requests.get(s"$host${Urls.Page.library(repoId)}", cookies = testContext.cookies).text()
}
