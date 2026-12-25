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
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Feature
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

  private def cardOf(html: String, watchFolder: WatchFolder): String =
    html.split(s"""data-watch-folder-id="${watchFolder.persistedId}"""")(1).split("</article>")(0)

  /** The cookies of a new User holding `permissions` in `repository`, logged in at `host` */
  private def userCookies(host: String, repository: Repository, permissions: Permissions): Map[String, HttpCookie] = {
    val user = testContext.persistUser()
    testContext.grant(user, repository, permissions)
    cookiesOf(host, user)
  }

  test("The Import page shows Watch folder cards with actions for Admins and without actions for accounts with Import alone") {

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
        html should include("""id="watchFoldersTitle"""")
        html should include("""id="addWatchFolderBtn"""")
        html should include(s"""data-app-view-url="/htmx/watch-folders/r/$repoId/list"""")

        val listed = get(route(host, repoId, "list"))
        listed.statusCode shouldBe 200

        val urls = Urls.WatchFolder
        val (scanNow, pause, resume) = (urls.scan(repoId), urls.pause(repoId), urls.resume(repoId))
        for (cards <- List(html, listed.text())) {
          val phone = cardOf(cards, phoneSync)
          phone should include("<h3>Phone sync</h3>")
          phone should include(phoneSync.path)
          phone should include("into Triage")
          phone should include("""<span class="status-chip watching">""")
          phone should include("""<span class="imported">0</span>""")
          (phone should not).include("""class="deletes"""")
          phone should include(s"""hx-put="$scanNow"""")
          (phone should not).include("disabled")
          phone should include(s"""id="${Const.WatchFolder.menuButtonId(phoneSync.persistedId)}"""")
          for (action <- List(pause, urls.retry(repoId), urls.editDialog(repoId), urls.removeDialog(repoId)))
            phone should include(action)
          (phone should not).include(resume)

          val scan = cardOf(cards, scanner)
          scan should include("<h3>Scanner</h3>")
          (scan should include).regex("""into <i class="fas fa-folder" aria-hidden="true"></i> Scans""")
          scan should include("""<span class="status-chip paused">""")
          // The server scans on its own every interval, but never a paused Watch folder
          scan should include("not scanned yet")
          scan should include("""class="deletes"""")
          scan should include("""class="action-button small" disabled>""")
          scan should include(resume)
          (scan should not).include(pause)
        }

        val importer = userCookies(host, repository, Permissions.of(Permission.Import))
        for (response <- List(get(s"$host/pipeline/r/$repoId", importer), get(route(host, repoId, "list"), importer))) {
          response.statusCode shouldBe 200
          val readOnly = response.text()
          cardOf(readOnly, phoneSync) should include("""<span class="status-chip watching">""")
          cardOf(readOnly, scanner) should include("""<span class="status-chip paused">""")
          (readOnly should not).include("addWatchFolderBtn")
          (readOnly should not).include(scanNow)
          (readOnly should not).include("watchFolderMenuBtn")
          (readOnly should not).include(urls.removeDialog(repoId))
        }

        val others = Permissions(Permissions.all.mask & ~Permissions.of(Permission.Import).mask)
        get(route(host, repoId, "list"), userCookies(host, repository, others)).statusCode shouldBe 403
    }
  }

  test("A Watch folder's card reports a path overlap without naming the other directory") {

    /**
     * Setup:
     *
     * An Admin, and a User who holds Import alone in a Library with two Watch folders, each on a symbolic link to an empty
     * directory. In another Library, which the User cannot open, the External folder "Divorce papers" and the Watch folder "Court
     * scans". Each link is then pointed at the directory of one of those, and both Watch folders are scanned.
     *
     * Assertions:
     *
     * The cards, on the Import page and alone, show the User both Watch folders as unavailable, for a path that overlaps an
     * External folder and for one that overlaps another Watch folder. Neither the cards, the Admin's included, nor the stored
     * reasons name those folders, their directories or the other Library.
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
            card should include("""<span class="status-chip unavailable">""")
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

  test("A Watch folder card explains that files are kept when an External folder cannot confirm it has them, without naming it") {

    /**
     * Setup:
     *
     * An Admin's Watch folder that deletes imported files, on a directory with an image, beside an External folder "Archive"
     * whose directory is empty, as if its volume were not mounted.
     *
     * Assertions:
     *
     * Before its scans the card says that the Watch folder deletes imported files. Once a scan has imported the image, it is
     * still there, and the card says that such files are kept for now and why, without the External folder's name or path.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = addExternalFolder("Archive")
    val phoneSync = watch("Phone sync", deletesImported = true)
    val file = image(Path.of(phoneSync.path), "a.png")
    val keeps = "keeps files that an External folder may still need"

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

  test("A Watch folder card shows the deletion hold deadline to everyone and names the deleted External folder only to Admins") {

    /**
     * Setup:
     *
     * An Admin's Watch folder that deletes imported files, on a directory with an image, beside an External folder "Archive"
     * whose directory is empty, as if its volume were not mounted, and which the Admin deletes. A User who holds Import alone in
     * the Library.
     *
     * Assertions:
     *
     * Once a scan has imported the image, it is still there. The Admin's card names the deleted External folder that holds up the
     * deletion of such files, the day its Recovery window ends, until which it can be restored, and Purge now in the External
     * folder history.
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
    val until = Util.instantOf(removedAt.plusDays(testApp.settings.server.externalFolderRecoveryDays))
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
          s"""Imported files are kept until ${Util.utcText(until, withTime = false)}. """ +
            """To end the wait, select Purge now for "Archive" in External folder history.""")
        card(testContext.cookies) should include(day)

        val importer = card(userCookies(host, repository, Permissions.of(Permission.Import)))
        Markup.plain(importer) should include(
          s"Imported files are kept until ${Util.utcText(until, withTime = false)} unless an Admin purges the deleted " +
            "External folder sooner.")
        importer should include(day)
        for (secret <- List("Archive", archive.path)) (importer should not).include(secret)

        val refused = send("POST", route(host, repoId, "add"), form("At Archive", archive.path))
        refused.headers("hx-retarget") shouldBe List("this")
        refused.text() should include(
          s"You can restore the folder until $day. To use this path sooner, select Purge now in the External folder history.")
    }
  }

  test("Watch folder changes and dialogs require an Admin") {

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

  test("An Admin can add and edit a Watch folder through the dialog, where invalid fields show their errors") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the folder "Scans", which holds nothing, "Drafts" in it and "Inbox" at the top level,
     * both added in Triage, and the External folder "Archive", and an empty directory on the server.
     *
     * Assertions:
     *
     * The Add dialog opens with both switches off and states the scan interval as set, in minutes and hours. Its destination
     * field names the folder options route asked for a destination, and no form input to send with it. An add with a relative
     * path, or keeping the folder structure with no folder chosen or with Archive, comes back as the form with the error under
     * its field and the values kept, and adds nothing. A valid add, kept under "Scans" with deletion on, is stored so and owned
     * by the Admin. Its Edit dialog opens over what is stored, with the deletion notice saying that the folder is empty, as
     * counted for this Watch folder. An edit that renames it and turns both switches off is stored with no destination.
     *
     * Edge cases:
     *
     * Asked as the destination field asks it, with the typed text alone added, the options route offers Scans, empty as it is,
     * and no other, also for text that names Drafts or Inbox. An add whose destination is not a folder of the Library is a 404.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val folders = testApp.service.folder
    val scans = folders.add("Scans")
    folders.add("Drafts", scans.id, fromTriage = true)
    folders.add("Inbox", fromTriage = true)
    val archive = addExternalFolder("Archive")
    val dir = directory()

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)

        val dialog = get(at("dialogs/add")).text()
        dialog should include(s"""data-app-modal-title="${Const.UI.ADD_WATCH_FOLDER_DIALOG_TITLE}"""")
        dialog should include("""data-app-keeps-structure="false"""")
        dialog should include("""data-app-deletes-imported="false"""")
        dialog should include("every 10 min")
        App.altitude.settings.save(Map(Settings.WATCH_FOLDER_SCAN_INTERVAL -> "90"))
        get(at("dialogs/add")).text() should include("every 1 h 30 min")
        App.altitude.settings.save(Map(Settings.WATCH_FOLDER_SCAN_INTERVAL -> "120"))
        get(at("dialogs/add")).text() should include("every 2 h")
        (dialog should not).include("notice error")

        val optionsUrl = s"/htmx/search/r/$repoId/options/folders?${Api.Field.Search.PICKS_DESTINATION}=true"
        dialog should include(s"""data-options-url="$optionsUrl"""")
        (dialog should not).include("data-options-params")
        def offered(typed: String): List[String] = {
          val options = get(s"$host$optionsUrl&${Api.Field.Search.QUERY_TEXT}=${encoded(typed)}").text()
          """data-option-label="([^"]*)"""".r.findAllMatchIn(options).map(_.group(1)).toList
        }
        offered("") shouldBe List("Scans")
        offered("drafts") shouldBe empty
        offered("inbox") shouldBe empty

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
        intoArchive.text() should include(Const.Msg.Err.WATCH_DESTINATION_EXTERNAL)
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
        edit should include(s"""data-app-modal-title="${Const.UI.EDIT_WATCH_FOLDER_DIALOG_TITLE.format("Phone sync")}"""")
        edit should include(s"""name="${F.WATCH_FOLDER_ID}" value="${stored.persistedId}"""")
        edit should include("""data-app-keeps-structure="true"""")
        edit should include("""data-app-deletes-imported="true"""")
        edit should include(s"""name="${F.DEST_FOLDER_ID}" value="${scans.persistedId}"""")
        edit should include(s"""data-option-id="${scans.persistedId}"""")
        edit should include("<strong>This folder is currently empty.</strong>")

        val body = ujson.Obj.from(form("Renamed", dir.toString).value ++ named(stored.persistedId).value)
        val edited = send("PUT", at("edit"), body)
        edited.statusCode shouldBe 200
        edited.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head should include("Watch folder Renamed saved")
        val now = watchFolders.getById(stored.persistedId)
        (now.name, now.destFolderId, now.deletesImported) shouldBe ("Renamed", None, false)
    }
  }

  test("The deletion notice counts the files a scan would currently find in the folder") {

    /**
     * Setup:
     *
     * An Admin logged in, and a directory on the server holding two images, one of them in a subdirectory, a hidden file and an
     * empty file. A Watch folder of the Library is on another directory, which holds one image.
     *
     * Assertions:
     *
     * The notice for the first directory counts 2 files, skipping the hidden and the empty one, and says what will be deleted and
     * that a file an External folder may have will stay. The Watch folder's own directory, asked for its edit, counts 1.
     *
     * Edge cases:
     *
     * A path that a Watch folder cannot use, one that does not exist or is another Watch folder's, gets no count.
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
        counted should include("<strong>This folder contains 2 files.</strong>")
        counted should include(
          "Altitude will keep unsupported files, files that fail to import, and files that may belong to an External folder.")
        notice(watchFolder.path, watchFolder.persistedId) should include("<strong>This folder contains 1 file.</strong>")

        for (unusable <- List(notice(dir.resolve("missing").toString), notice(watchFolder.path))) {
          unusable should include("<strong>Altitude will delete files from this folder after importing them.</strong>")
          (unusable should not).include("This folder contains")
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
     * the file; a second scan, once the file has rested, imports it. Retry failed answers 204. The Remove dialog asks whether to
     * stop scanning its path; the removal leaves no Watch folder and the image in its directory.
     *
     * Edge cases:
     *
     * An action that names no Watch folder, or something that is not an ID, is a 400.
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
        dialog should include(s"""data-app-modal-title="${Const.UI.REMOVE_WATCH_FOLDER_DIALOG_TITLE.format("Phone sync")}"""")
        dialog should include(watchFolder.path)
        dialog should include(s"Stop scanning <span class=\"path\">${watchFolder.path}</span>?")

        val removed = send("DELETE", at(s"watch-folder?${F.WATCH_FOLDER_ID}=$id"))
        removed.statusCode shouldBe 200
        removed.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head should include("Watch folder Phone sync removed")
        get(at("list")).text() should include("Add a Watch folder to import supported files automatically.")
        Files.exists(file) shouldBe true
    }
  }

  test("Scan now of a Watch folder says so while the Library's files cannot be reached") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with two Watch folders, one of them paused, whose Object store does not answer.
     *
     * Assertions:
     *
     * Scan now is a 503 with the message for people, and the Watch folder is not scanned.
     *
     * Edge cases:
     *
     * Scan now of the paused one still says that it is paused.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val (watched, paused) = (watch("Phone sync"), watch("Scanner"))
    watchFolders.pause(paused.persistedId)
    cutOff(testContext.repository)

    withServer(App) {
      host =>
        def scanned(watchFolder: WatchFolder): (Int, String) = {
          val answer = send("PUT", route(host, repoId, "scan"), named(watchFolder.persistedId))
          (answer.statusCode, answer.text())
        }

        scanned(watched) shouldBe (503, Const.Msg.Err.FILES_UNREACHABLE)
        watchFolders.getById(watched.persistedId).lastScanAt shouldBe None
        scanned(paused) shouldBe (409, Const.Msg.Err.WATCH_FOLDER_PAUSED)
    }
  }

  test("Requests for a Watch folder in another Library get the same response as for an unknown folder") {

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
     * The Delete confirmation of "Archive" names both Watch folders that sort into it or below, joined by "and", and says they
     * will pause until the folder is restored or they get another destination. That of "Archive/2026" names only the one sorting
     * into it, in the singular.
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
          """The Watch folders\s+<strong>Phone sync</strong> and <strong>Scanner</strong>\s+import files into this folder""")
        (ofArchive should include).regex(
          """Scanning will pause until the folder is restored or an Admin selects a\s+new destination""")
        (ofArchive should not).include("To Triage")
        (ofArchive should not).include("imports files")

        val ofYear = confirmation(year)
        (ofYear should include).regex(
          """The Watch folder <strong>Scanner</strong> imports files into this folder or its subfolders. Scanning will\s+pause""")
        (ofYear should not).include("Phone sync")
        // One wording or the other, with no template text such as an `else` leaking between them
        for (text <- List(ofArchive, ofYear)) (text should not).include("else")
        (ofYear should not).include("The Watch folders")

        (confirmation(other) should not).include("notice warning")
    }
  }

  test("With Folders off, a Watch folder keeps the destination it has, and no other is asked for") {

    /**
     * Setup:
     *
     * An Admin, a Watch folder into the folder Scans and one with no destination, and Folders then turned off.
     *
     * Assertions:
     *
     * Neither the cards nor the dialogs name a folder or have a field for one: the first Watch folder's files go into Browse and
     * the other's into Triage. An edit of the first by that dialog keeps its destination.
     *
     * Edge cases:
     *
     * An add or an edit by a dialog from before Folders was turned off, which has the field, answers 409 and changes nothing.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val scans = testApp.service.folder.add("Scans")
    val sorted = watch("Sorted", destination = Some(scans))
    val plain = watch("Plain")

    withServer(App) {
      host =>
        def at(path: String): String = s"$host/htmx/watch-folders/r/$repoId/$path"
        def editing(watchFolder: WatchFolder): String =
          get(at(s"dialogs/edit?${F.WATCH_FOLDER_ID}=${watchFolder.persistedId}")).text()
        App.altitude.settings.load()
        RequestContext.repository.withValue(Some(testContext.repository)) {
          App.altitude.settings.saveOverrides(Map(Feature.Folders.setting -> Some("false")))
        }

        val cards = get(at("list")).text()
        (cards should not).include("Scans")
        cardOf(cards, sorted) should include("into Browse")
        cardOf(cards, plain) should include("into Triage")

        for (
          (dialog, place) <-
            List(editing(sorted) -> "Browse", editing(plain) -> "Triage", get(at("dialogs/add")).text() -> "Triage")
        ) {
          dialog should include(s"Imported assets will appear in $place.")
          for (absent <- List(F.KEEPS_STRUCTURE, F.DEST_FOLDER_ID, "Scans")) (dialog should not).include(absent)
        }

        val asSent = form("Renamed", sorted.path)
        List(F.KEEPS_STRUCTURE, F.DEST_FOLDER_ID).foreach(asSent.value.remove)
        send("PUT", at("edit"), ujson.Obj.from(asSent.value ++ named(sorted.persistedId).value)).statusCode shouldBe 200
        val edited = watchFolders.getById(sorted.persistedId)
        (edited.name, edited.destFolderId) shouldBe ("Renamed", scans.id)

        val fromBefore = form("From before", sorted.path, keepsStructure = true, destFolderId = scans.persistedId)
        send("POST", at("add"), fromBefore).statusCode shouldBe 409
        send("PUT", at("edit"), ujson.Obj.from(fromBefore.value ++ named(plain.persistedId).value)).statusCode shouldBe 409
        watchFolders.cards().map(_.watchFolder.name).toSet shouldBe Set("Renamed", "Plain")
    }
  }
}
