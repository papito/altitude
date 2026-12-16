package altitude.core.controller

import altitude.test.IntegrationTestUtil
import altitude.test.Markup
import altitude.test.TestContext
import java.net.HttpCookie
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Folder
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderSpec
import altitude.core.util.Util

/** The Watch folder routes of the Import page, and the folder delete confirmation's warning of the Watch folders it affects */
@DoNotDiscover class WatchFolderControllerTests extends ControllerTestCore {

  private val F = Api.Field.WatchFolder
  private def watchFolders = testApp.service.watchFolder

  // Holds every directory a test watches, and is deleted with the suite
  private var tempRoot: Path = scala.compiletime.uninitialized

  override def beforeAll(): Unit = {
    super.beforeAll()
    tempRoot = Files.createTempDirectory("altitude-watch-folder-routes")
  }

  override def afterAll(): Unit =
    try FileUtils.deleteDirectory(tempRoot.toFile)
    finally super.afterAll()

  private def directory(): Path = Files.createTempDirectory(tempRoot, "watched").toRealPath()

  private def image(dir: Path, name: String): Path =
    Files.write(dir.resolve(name), IntegrationTestUtil.generateRandomImagBytesBgr())

  private def route(host: String, repoId: String, path: String): String = s"$host/htmx/watch-folders/r/$repoId/$path"

  private def send(
      method: String,
      url: String,
      body: ujson.Obj = ujson.Obj(),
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

  private def encoded(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

  /** The body of an action that names a Watch folder */
  private def named(id: String): ujson.Obj = ujson.Obj(F.WATCH_FOLDER_ID -> id)

  /** The Watch folder dialog's body, as the form posts it: a switch is the text of its hidden input */
  private def form(
      name: String,
      path: String,
      keepsStructure: Boolean = false,
      destFolderId: String = "",
      deletesImported: Boolean = false): ujson.Obj =
    ujson.Obj(
      F.NAME -> name,
      F.PATH -> path,
      F.KEEPS_STRUCTURE -> keepsStructure.toString,
      F.DEST_FOLDER_ID -> destFolderId,
      F.DELETES_IMPORTED -> deletesImported.toString
    )

  /** A Watch folder of the Library on a fresh directory, added as the test context's account, which must be an Admin */
  private def watch(name: String, destination: Option[Folder] = None, deletesImported: Boolean = false): WatchFolder =
    watchFolders.add(WatchFolderSpec(name, directory().toString, destination.flatMap(_.id), deletesImported))

  /** The card of the Watch folder in a rendering of the cards */
  private def cardOf(html: String, watchFolder: WatchFolder): String =
    html.split(s"""data-watch-folder-id="${watchFolder.persistedId}"""")(1).split("</article>")(0)

  /** The cookies of a new User holding `permissions` in `repository`, logged in at `host` */
  private def userCookies(host: String, repository: Repository, permissions: Permissions): Map[String, HttpCookie] = {
    val user = testContext.persistUser()
    testContext.grant(user, repository, permissions)
    cookiesOf(host, user)
  }

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(100, Millis)))(f)

  test("The Import page shows the Library's Watch folders: an Admin's cards with their actions, an Import holder's without") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library that has the folder "Scans" and two Watch folders of the Admin's: "Phone sync", to Triage,
     * and "Scanner", which sorts into "Scans", deletes imported files and is paused. A User who holds Import alone in the
     * Library, and one who holds every Permission but Import.
     *
     * Assertions:
     *
     * The Admin's page and the cards route show a card per Watch folder with its name, path, destination, status and import
     * count, and its actions: Scan now, disabled while paused, and a menu offering Resume instead of Pause on the paused card.
     * "Scanner" says it deletes imported files and, being paused, that it was not scanned yet.
     *
     * Edge cases:
     *
     * The Import holder sees both cards with their statuses and no action. The account without Import is refused the cards route
     * with a 403.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val repository = testContext.repository
    val scans = testApp.service.folder.add("Scans")
    val phoneSync = watch("Phone sync")
    val scanner = watch("Scanner", destination = Some(scans), deletesImported = true)
    watchFolders.pause(scanner.persistedId)

    withServer(App) {
      host =>
        val page = get(s"$host/pipeline/r/$repoId")
        page.statusCode shouldBe 200
        val html = page.text()
        html should include("""<h2 id="watchFoldersTitle">Watch folders</h2>""")
        html should include("""id="addWatchFolderBtn"""")
        html should include(s"""data-app-view-url="/htmx/watch-folders/r/$repoId/list"""")

        val listed = get(route(host, repoId, "list"))
        listed.statusCode shouldBe 200

        for (cards <- List(html, listed.text())) {
          val phone = cardOf(cards, phoneSync)
          phone should include("<h3>Phone sync</h3>")
          phone should include(phoneSync.path)
          phone should include("into Triage")
          phone should include("""<span class="status-chip watching">Watching</span>""")
          phone should include("""<span class="imported">0</span> imported""")
          (phone should not).include("deletes imported files")
          phone should include(">Scan now</button>")
          (phone should not).include("disabled")
          phone should include(s"""id="${Const.WatchFolder.menuButtonId(phoneSync.persistedId)}"""")
          for (action <- List("Pause", "Retry failed", "Edit…", "Remove…")) phone should include(s">$action</button>")
          (phone should not).include(">Resume</button>")

          val scan = cardOf(cards, scanner)
          scan should include("<h3>Scanner</h3>")
          (scan should include).regex("""into <i class="fas fa-folder" aria-hidden="true"></i> Scans""")
          scan should include("""<span class="status-chip paused">Paused</span>""")
          // The server scans on its own every interval, but never a paused Watch folder
          scan should include("not scanned yet")
          scan should include("deletes imported files")
          (scan should include).regex("""class="action-button small" disabled>Scan now</button>""")
          scan should include(">Resume</button>")
          (scan should not).include(">Pause</button>")
        }

        val importer = userCookies(host, repository, Permissions.of(Permission.Import))
        for (response <- List(get(s"$host/pipeline/r/$repoId", importer), get(route(host, repoId, "list"), importer))) {
          response.statusCode shouldBe 200
          val readOnly = response.text()
          cardOf(readOnly, phoneSync) should include("""<span class="status-chip watching">Watching</span>""")
          cardOf(readOnly, scanner) should include("""<span class="status-chip paused">Paused</span>""")
          (readOnly should not).include("addWatchFolderBtn")
          (readOnly should not).include("Scan now")
          (readOnly should not).include("watchFolderMenuBtn")
          (readOnly should not).include("Remove…")
        }

        val others = Permissions(Permissions.all.mask & ~Permissions.of(Permission.Import).mask)
        get(route(host, repoId, "list"), userCookies(host, repository, others)).statusCode shouldBe 403
    }
  }

  test("A Watch folder's card says that its path overlaps another directory, and names that one to nobody") {

    /**
     * Setup:
     *
     * An Admin, and a User who holds Import alone in a Library with two Watch folders, each on a symbolic link to an empty
     * directory. In another Library, which the User cannot open, the External folder "Divorce papers" and the Watch folder "Court
     * scans". Each link is then made to lead to the directory of one of those, and both Watch folders are scanned.
     *
     * Assertions:
     *
     * The cards, on the Import page and alone, show the User both Watch folders as unavailable, for a path that overlaps an
     * External folder and for one that overlaps another Watch folder. Neither the names, nor the directories, nor the other
     * Library is named, and the stored reasons name them no more than the cards, the Admin's too.
     *
     * Edge cases:
     *
     * The Admin, who may set the path, is told by the form which External folder it overlaps, and in which Library.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val mine = testContext.repository
    val theirs = addLibrary(TestContext.nextRepositoryName(), testContext.user)
    testApp.service.repository.switchContextToRepository(theirs)
    val papers = addExternalFolder("Divorce papers")
    val court = watch("Court scans")
    testApp.service.repository.switchContextToRepository(mine)
    val links = List("Phone sync", "Scanner").map {
      name =>
        val link = Files.createSymbolicLink(directory().resolve("link"), directory())
        (watchFolders.add(WatchFolderSpec(name, link.toString)), link)
    }
    for (((watchFolder, link), target) <- links.zip(List(papers.path, court.path))) {
      Files.delete(link)
      Files.createSymbolicLink(link, Path.of(target))
      Await.result(watchFolders.scan(watchFolder.persistedId), 60.seconds)
    }
    val reasons = List(Const.ExternalFolder.PATH_OVERLAPS, Const.WatchFolder.PATH_OVERLAPS)
    val List(phoneSync, scanner) = links.map(_._1): @unchecked

    withServer(App) {
      host =>
        val importer = userCookies(host, mine, Permissions.of(Permission.Import))
        for (
          cookies <- List(importer, testContext.cookies); url <- List(s"$host/pipeline/r/$repoId", route(host, repoId, "list"))
        ) {
          val shown = get(url, cookies).text()
          for ((watchFolder, reason) <- List(phoneSync, scanner).zip(reasons)) {
            val card = cardOf(shown, watchFolder)
            card should include("""<span class="status-chip unavailable">Unavailable</span>""")
            card should include(reason)
            for (named <- List(papers.path, court.path, "Divorce papers", "Court scans", theirs.name))
              (card should not).include(named)
          }
        }
        List(phoneSync, scanner).map(watchFolder => watchFolders.getById(watchFolder.persistedId).statusReason) shouldBe
          reasons.map(Some(_))

        val body = ujson.Obj.from(form("Phone sync", phoneSync.path).value ++ named(phoneSync.persistedId).value)
        val refused = send("PUT", route(host, repoId, "edit"), body)
        refused.headers("hx-retarget") shouldBe List("this")
        for (told <- List("Divorce papers", theirs.name)) refused.text() should include(told)
    }
  }

  test("A card says that imported files are kept while an External folder cannot say whether it has them, and not which one") {

    /**
     * Setup:
     *
     * An Admin's Watch folder that deletes imported files, on a directory with an image, beside an External folder "Archive"
     * whose directory is empty, as one whose volume is not mounted.
     *
     * Assertions:
     *
     * Before its scans the card says that the Watch folder deletes imported files. Once a scan has imported the image, the image
     * is there still, and the card says that such files are kept for now, why, and neither the name nor the path of the External
     * folder.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = addExternalFolder("Archive")
    val phoneSync = watch("Phone sync", deletesImported = true)
    val file = image(Path.of(phoneSync.path), "a.png")
    val keeps = "keeps imported files while an External folder may have them"

    withServer(App) {
      host =>
        def card: String = cardOf(get(route(host, repoId, "list")).text(), phoneSync)
        def scan(): Unit = {
          send("PUT", route(host, repoId, "scan"), named(phoneSync.persistedId)).statusCode shouldBe 204
          eventually(testContext.isWatchFolderWorking(phoneSync.persistedId, App.altitude.service.watchFolder) shouldBe false)
          testContext.letWatchedFilesRest()
        }
        card should include("""<span class="deletes">deletes imported files</span>""")

        scan()
        scan()

        val kept = card
        kept should include("""<span class="imported">1</span> imported""")
        kept should include(s"""<span class="deletes">$keeps</span>""")
        (kept should not).include("deletes imported files")
        for (secret <- List("Archive", archive.path)) (kept should not).include(secret)
        Files.exists(file) shouldBe true
    }
  }

  test("A card names to an Admin alone the deleted External folder that holds up its deletions, and says until when to all") {

    /**
     * Setup:
     *
     * An Admin's Watch folder that deletes imported files, on a directory with an image, beside an External folder "Archive"
     * whose directory is empty, as one whose volume is not mounted, which the Admin deletes. A User who holds Import alone in the
     * Library.
     *
     * Assertions:
     *
     * Once a scan has imported the image, the image is there still. The Admin's card names the deleted External folder that holds
     * up the deletion of such files, the day its Recovery window ends, until which it can be restored, and Purge now in the
     * External folder history.
     *
     * Edge cases:
     *
     * The User's card says that a deleted External folder holds the deletion up until that day, unless an Admin purges it now,
     * and names neither the External folder nor its path. A Watch folder at the External folder's directory is refused with the
     * same day, as the page shows a day.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val repository = testContext.repository
    val archive = addExternalFolder("Archive")
    testApp.service.externalFolder.remove(archive.persistedId) shouldBe 0
    val removedAt = testApp.txManager.asReadOnly(testApp.DAO.externalFolder.findRemoved(archive.persistedId)).get.removedAt.get
    val until = Util.instantOf(removedAt.plusDays(testApp.settings.current.externalFolderRecoveryDays))
    val day =
      s"""<time datetime="$until" x-data="localTime" data-app-time-style="date">${Util.utcText(until, withTime = false)}</time>"""
    val phoneSync = watch("Phone sync", deletesImported = true)
    val file = image(Path.of(phoneSync.path), "a.png")

    withServer(App) {
      host =>
        def card(cookies: Map[String, HttpCookie]): String = cardOf(get(route(host, repoId, "list"), cookies).text(), phoneSync)
        for (_ <- 1 to 2) {
          send("PUT", route(host, repoId, "scan"), named(phoneSync.persistedId)).statusCode shouldBe 204
          eventually(testContext.isWatchFolderWorking(phoneSync.persistedId, App.altitude.service.watchFolder) shouldBe false)
          testContext.letWatchedFilesRest()
        }
        Files.exists(file) shouldBe true

        Markup.plain(card(testContext.cookies)) should include(
          s"""The deleted External folder "Archive" holds up their deletion until ${Util.utcText(until, withTime = false)}, """ +
            "unless you purge it now in the External folder history.")
        card(testContext.cookies) should include(day)

        val importer = card(userCookies(host, repository, Permissions.of(Permission.Import)))
        Markup.plain(importer) should include(
          s"A deleted External folder holds up their deletion until ${Util.utcText(until, withTime = false)}, unless an Admin " +
            "purges it now.")
        importer should include(day)
        for (secret <- List("Archive", archive.path)) (importer should not).include(secret)

        val refused = send("POST", route(host, repoId, "add"), form("At Archive", archive.path))
        refused.headers("hx-retarget") shouldBe List("this")
        refused.text() should include(s"It can be restored until $day: purge it now in the External folder history")
    }
  }

  test("Every write of a Watch folder, and each of its dialogs, is an Admin's") {

    /**
     * Setup:
     *
     * A Library with a Watch folder of an Admin's, and a User who holds every Permission in the Library, logged in.
     *
     * Assertions:
     *
     * The User is refused every dialog, write and the deletion notice with a 403. The Watch folder is unchanged, and no other is
     * added.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val repository = testContext.repository
    val watchFolder = watch("Phone sync")
    val id = watchFolder.persistedId
    val another = directory().toString

    withServer(App) {
      host =>
        val user = userCookies(host, repository, Permissions.all)
        def at(path: String) = route(host, repoId, path)

        val refused = List(
          get(at("dialogs/add"), user),
          get(at(s"dialogs/edit?${F.WATCH_FOLDER_ID}=$id"), user),
          send("POST", at("add"), form("Another", another), user),
          send("PUT", at("edit"), ujson.Obj.from(form("Renamed", watchFolder.path).value ++ named(id).value), user),
          get(at(s"deletion-notice?path=${encoded(watchFolder.path)}"), user),
          send("PUT", at("pause"), named(id), user),
          send("PUT", at("resume"), named(id), user),
          send("PUT", at("scan"), named(id), user),
          send("PUT", at("retry"), named(id), user),
          get(at(s"dialogs/remove?${F.WATCH_FOLDER_ID}=$id"), user),
          send("DELETE", at(s"watch-folder?${F.WATCH_FOLDER_ID}=$id"), cookies = user)
        )

        refused.map(_.statusCode) shouldBe List.fill(refused.size)(403)
    }

    val List(stored) = watchFolders.cards().map(_.watchFolder)
    (stored.id, stored.name, stored.path, stored.isPaused) shouldBe (watchFolder.id, "Phone sync", watchFolder.path, false)
  }

  test("An Admin adds and edits a Watch folder through the dialog, and a refused field comes back under its field") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the folder "Scans" and the External folder "Archive", and an empty directory on the
     * server.
     *
     * Assertions:
     *
     * The Add dialog opens with both switches off and states the scan interval as set, in minutes and hours. An add with a
     * relative path, or keeping the folder structure with no folder chosen or with Archive, comes back as the form with the error
     * under its field and the values kept, and adds nothing. A valid add, kept under "Scans" with deletion on, is stored so and
     * owned by the Admin. Its Edit dialog opens over what is stored, with the deletion notice and the deleting save label. An
     * edit that renames it and turns both switches off is stored with no destination.
     *
     * Edge cases:
     *
     * An add whose destination is no folder of the Library is a 404.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val scans = testApp.service.folder.add("Scans")
    val archive = addExternalFolder("Archive")
    val dir = directory()

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)

        val dialog = get(at("dialogs/add")).text()
        dialog should include("""data-app-modal-title="Add Watch folder"""")
        for (legend <- List("Source", "Destination", "After import")) dialog should include(s"<legend>$legend</legend>")
        dialog should include("""data-app-keeps-structure="false"""")
        dialog should include("""data-app-deletes-imported="false"""")
        (dialog should include).regex("""x-text="saveLabel">Save</button>""")
        dialog should include("Scanned with its subfolders every 10 min, and at startup")
        App.altitude.settings.save(Map(Settings.WATCH_FOLDER_SCAN_INTERVAL -> "90"))
        get(at("dialogs/add")).text() should include("Scanned with its subfolders every 1 h 30 min, and at startup")
        App.altitude.settings.save(Map(Settings.WATCH_FOLDER_SCAN_INTERVAL -> "120"))
        get(at("dialogs/add")).text() should include("Scanned with its subfolders every 2 h, and at startup")
        (dialog should not).include("notice deletion")

        val relative = send("POST", at("add"), form("Phone sync", "relative/path"))
        relative.statusCode shouldBe 200
        relative.headers("hx-retarget") shouldBe List("this")
        relative.text() should include("""value="Phone sync"""")
        relative.text() should include("""value="relative/path"""")
        relative.text() should include(Const.Msg.Err.SERVER_PATH_RELATIVE)

        val noFolder = send("POST", at("add"), form("Phone sync", dir.toString, keepsStructure = true))
        noFolder.headers("hx-retarget") shouldBe List("this")
        noFolder.text() should include(Const.Msg.Err.DESTINATION_REQUIRED)
        noFolder.text() should include("""data-app-keeps-structure="true"""")

        val intoArchive =
          send("POST", at("add"), form("Phone sync", dir.toString, keepsStructure = true, destFolderId = archive.folderId))
        intoArchive.headers("hx-retarget") shouldBe List("this")
        intoArchive.text() should include(Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY)
        intoArchive.text() should include(s"""name="${F.DEST_FOLDER_ID}" value="${archive.folderId}"""")
        watchFolders.cards() shouldBe empty

        send(
          "POST",
          at("add"),
          form(
            "Phone sync",
            dir.toString,
            keepsStructure = true,
            destFolderId = java.util.UUID.randomUUID.toString)).statusCode shouldBe 404

        val added =
          send(
            "POST",
            at("add"),
            form(" Phone sync ", dir.toString, keepsStructure = true, scans.persistedId, deletesImported = true))
        added.statusCode shouldBe 200
        added.headers.get("hx-retarget") shouldBe None
        added.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head should include("Watch folder Phone sync added")
        val List(stored) = watchFolders.cards().map(_.watchFolder)
        (stored.name, stored.path, stored.destFolderId, stored.deletesImported) shouldBe (
          "Phone sync",
          dir.toString,
          scans.id,
          true)
        stored.accountId shouldBe testContext.user.persistedId

        val edit = get(at(s"dialogs/edit?${F.WATCH_FOLDER_ID}=${stored.persistedId}")).text()
        edit should include("""data-app-modal-title="Edit Phone sync"""")
        edit should include(s"""name="${F.WATCH_FOLDER_ID}" value="${stored.persistedId}"""")
        edit should include("""data-app-keeps-structure="true"""")
        edit should include("""data-app-deletes-imported="true"""")
        edit should include(s"""name="${F.DEST_FOLDER_ID}" value="${scans.persistedId}"""")
        edit should include(s"""data-option-id="${scans.persistedId}"""")
        edit should include("<strong>No files are in this folder now.</strong>")
        (edit should include).regex("""x-text="saveLabel">Save and delete imported files</button>""")

        val body = ujson.Obj.from(form("Renamed", dir.toString).value ++ named(stored.persistedId).value)
        val edited = send("PUT", at("edit"), body)
        edited.statusCode shouldBe 200
        edited.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head should include("Watch folder Renamed saved")
        val now = watchFolders.getById(stored.persistedId)
        (now.name, now.destFolderId, now.deletesImported) shouldBe ("Renamed", None, false)
    }
  }

  test("The Watch folder dialog's destination folder field is offered every folder, an empty one too, but a Triaged one") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with Scans, a folder of Browse, holding Drafts, added in Triage, and Inbox, added in
     * Triage, at the top level.
     *
     * Assertions:
     *
     * The Add dialog's destination field names the folder options route asked for a destination, and no form input to send with
     * it. Asked as the field asks it, with the typed text alone added, the route offers Scans, which holds nothing, and no other,
     * also for text that names Drafts or Inbox.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val folders = testApp.service.folder
    val scans = folders.add("Scans")
    folders.add("Drafts", scans.id, fromTriage = true)
    folders.add("Inbox", fromTriage = true)

    withServer(App) {
      host =>
        val optionsUrl = s"/htmx/search/r/$repoId/options/folders?${Api.Field.Search.PICKS_DESTINATION}=true"
        val dialog = get(route(host, repoId, "dialogs/add")).text()
        dialog should include(s"""data-options-url="$optionsUrl"""")
        (dialog should not).include("data-options-params")

        def offered(typed: String): List[String] = {
          val options = get(s"$host$optionsUrl&${Api.Field.Search.QUERY_TEXT}=${encoded(typed)}").text()
          """data-option-label="([^"]*)"""".r.findAllMatchIn(options).map(_.group(1)).toList
        }
        offered("") shouldBe List("Scans")
        offered("drafts") shouldBe empty
        offered("inbox") shouldBe empty
    }
  }

  test("The notice of what is deleted names the number of files a scan would find in the folder now") {

    /**
     * Setup:
     *
     * An Admin logged in, and a directory on the server holding two images, one of them in a subdirectory, a hidden file and an
     * empty file. A Watch folder of the Library is on another directory, which holds one image.
     *
     * Assertions:
     *
     * The notice for the first directory counts 2 files, skipping the hidden and the empty one, and says what is deleted and that
     * a file an External folder may have stays. The Watch folder's own directory, asked for its edit, counts 1.
     *
     * Edge cases:
     *
     * A path that cannot be a Watch folder's as it stands, one that does not exist or another Watch folder's, gets no count.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val dir = directory()
    image(dir, "a.png")
    image(Files.createDirectory(dir.resolve("2026")), "b.png")
    image(dir, ".hidden.png")
    Files.createFile(dir.resolve("empty.png"))
    val watchFolder = watch("Phone sync")
    image(Path.of(watchFolder.path), "c.png")

    withServer(App) {
      host =>
        def notice(path: String, self: String = ""): String = {
          val response =
            get(route(host, repoId, s"deletion-notice?path=${encoded(path)}&${F.WATCH_FOLDER_ID}=$self"))
          response.statusCode shouldBe 200
          response.text()
        }

        val counted = notice(dir.toString)
        counted should include("<strong>2 files are in this folder now.</strong>")
        counted should include("Unsupported and failed files stay, and so does a file that an External folder may have.")
        notice(watchFolder.path, watchFolder.persistedId) should include("<strong>1 file is in this folder now.</strong>")

        for (unusable <- List(notice(dir.resolve("missing").toString), notice(watchFolder.path))) {
          unusable should include("<strong>The files in this folder are deleted.</strong>")
          (unusable should not).include("in this folder now")
        }
    }
  }

  test("An Admin pauses, resumes, scans, retries and removes a Watch folder from its card") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with a Watch folder on a directory that holds one image.
     *
     * Assertions:
     *
     * Pause pauses it, and Scan now is then a 409 saying so; Resume resumes it. Scan now answers at once, and its scan remembers
     * the file; a second scan, once the file has rested, imports it. Retry failed answers 204. The Remove dialog says its files
     * stay; the removal leaves no Watch folder and the image in its directory.
     *
     * Edge cases:
     *
     * An action with no Watch folder named, and one named by something that is no ID, is a 400.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val watchFolder = watch("Phone sync")
    val id = watchFolder.persistedId
    val file = image(Path.of(watchFolder.path), "a.png")

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        def scanned(): Unit = {
          send("PUT", at("scan"), named(id)).statusCode shouldBe 204
          eventually(testContext.isWatchFolderWorking(id, App.altitude.service.watchFolder) shouldBe false)
        }

        send("PUT", at("pause"), named(id)).statusCode shouldBe 204
        watchFolders.getById(id).isPaused shouldBe true
        val paused = send("PUT", at("scan"), named(id))
        (paused.statusCode, paused.text()) shouldBe (409, Const.Msg.Err.WATCH_FOLDER_PAUSED)

        send("PUT", at("resume"), named(id)).statusCode shouldBe 204
        watchFolders.getById(id).isPaused shouldBe false

        scanned()
        eventually(testContext.watchFolderMemory(id).map(_.relPath) shouldBe List("a.png"))
        // The interval between two scans, without the wait: the file has rested
        testContext.letWatchedFilesRest()
        scanned()
        eventually(testApp.service.asset.getByChecksum(altitude.core.util.Sha256.hex(file)) should not be empty)
        eventually(testContext.isWatchFolderWorking(id, App.altitude.service.watchFolder) shouldBe false)

        send("PUT", at("retry"), named(id)).statusCode shouldBe 204
        send("PUT", at("pause")).statusCode shouldBe 400
        send("PUT", at("pause"), named("not-an-id")).statusCode shouldBe 400

        val dialog = get(at(s"dialogs/remove?${F.WATCH_FOLDER_ID}=$id")).text()
        dialog should include("""data-app-modal-title="Remove Phone sync"""")
        dialog should include(watchFolder.path)
        dialog should include("Its files stay on the server")

        val removed = send("DELETE", at(s"watch-folder?${F.WATCH_FOLDER_ID}=$id"))
        removed.statusCode shouldBe 200
        removed.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head should include("Watch folder Phone sync removed")
        get(at("list")).text() should include("No Watch folders.")
        Files.exists(file) shouldBe true
    }
  }

  test("An Admin naming another Library's Watch folder is answered as for one that does not exist") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a second Library with a folder and a Watch folder, paused.
     *
     * Assertions:
     *
     * Through the first Library, every dialog and action on the second Library's Watch folder is a 404, as for an unknown ID, and
     * no answer names it. So is an add into the second Library's folder. The second Library's rows are unchanged, and the first
     * has no Watch folder.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val mine = testContext.repository
    val theirs = addLibrary(TestContext.nextRepositoryName(), testContext.user)
    testApp.service.repository.switchContextToRepository(theirs)
    val theirFolder = testApp.service.folder.add("Quxtheirs folder")
    val theirWatch = watch("Quxtheirs watch")
    watchFolders.pause(theirWatch.persistedId)
    testApp.service.repository.switchContextToRepository(mine)
    val before = testContext.rowsOf(theirs)
    val dir = directory().toString

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)

        for (id <- List(theirWatch.persistedId, java.util.UUID.randomUUID.toString)) {
          val answers = List(
            get(at(s"dialogs/edit?${F.WATCH_FOLDER_ID}=$id")),
            send("PUT", at("edit"), ujson.Obj.from(form("Mine", dir).value ++ named(id).value)),
            send("PUT", at("pause"), named(id)),
            send("PUT", at("resume"), named(id)),
            send("PUT", at("scan"), named(id)),
            send("PUT", at("retry"), named(id)),
            get(at(s"dialogs/remove?${F.WATCH_FOLDER_ID}=$id")),
            send("DELETE", at(s"watch-folder?${F.WATCH_FOLDER_ID}=$id"))
          )

          answers.map(_.statusCode) shouldBe List.fill(answers.size)(404)
          answers.foreach(answer => (answer.text() should not).include("Quxtheirs"))
        }

        send(
          "POST",
          at("add"),
          form("Mine", dir, keepsStructure = true, destFolderId = theirFolder.persistedId)).statusCode shouldBe 404
    }

    testContext.rowsOf(theirs) shouldBe before
    watchFolders.cards() shouldBe empty
  }

  test("The folder delete confirmation warns of the Watch folders that sort their files into the folder") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the folders "Archive", "Archive/2026" and "Other". One Watch folder sorts into
     * "Archive", another into "Archive/2026", and a third goes to Triage.
     *
     * Assertions:
     *
     * The Delete confirmation of "Archive" names both Watch folders that sort into it or below, and says they pause until the
     * folder is restored or they get another destination. That of "Archive/2026" names only the one sorting into it, in the
     * singular.
     *
     * Edge cases:
     *
     * The confirmation of "Other", which no Watch folder sorts into, has no warning.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = testApp.service.folder.add("Archive")
    val year = testApp.service.folder.add("2026", archive.id)
    val other = testApp.service.folder.add("Other")
    watch("Phone sync", destination = Some(archive))
    watch("Scanner", destination = Some(year))
    watch("To Triage")

    withServer(App) {
      host =>
        def confirmation(folder: Folder): String = {
          val response = get(s"$host/htmx/folder/r/$repoId/dialogs/delete-folder?id=${folder.persistedId}")
          response.statusCode shouldBe 200
          response.text()
        }

        val ofArchive = confirmation(archive)
        ofArchive should include("""<p class="notice warning" role="alert">""")
        (ofArchive should include).regex(
          """The Watch folders\s+<strong>Phone sync</strong>,\s+<strong>Scanner</strong>\s+sort their files""")
        (ofArchive should include).regex(
          """They pause until the folder is restored, or until an Admin gives them another\s+destination""")
        (ofArchive should not).include("To Triage")
        (ofArchive should not).include("It pauses")

        val ofYear = confirmation(year)
        (ofYear should include).regex("""The Watch folder <strong>Scanner</strong> sorts its files into this folder. It pauses""")
        (ofYear should not).include("Phone sync")
        // One wording or the other, with no template text such as an `else` leaking between them
        for (text <- List(ofArchive, ofYear)) (text should not).include("else")
        (ofYear should not).include("They pause")

        (confirmation(other) should not).include("notice warning")
    }
  }
}
