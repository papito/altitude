package altitude.core.controller

import altitude.test.IntegrationTestUtil
import altitude.test.TestContext
import java.net.HttpCookie
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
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
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Settings

/** The External folder routes: the form, the dialog of one in each of its states, what an Admin decides on a hold, the delete */
@DoNotDiscover class ExternalFolderControllerTests extends ControllerTestCore {

  private val F = Api.Field.ExternalFolder
  private val E = Const.Msg.Err
  private def externalFolders = testApp.service.externalFolder

  // Holds every directory a test shows, and is deleted with the suite
  private var tempRoot: Path = scala.compiletime.uninitialized

  override def beforeAll(): Unit = {
    super.beforeAll()
    tempRoot = Files.createTempDirectory("altitude-external-folder-routes")
  }

  override def afterAll(): Unit =
    try FileUtils.deleteDirectory(tempRoot.toFile)
    finally super.afterAll()

  private def directory(): Path = Files.createTempDirectory(tempRoot, "shown").toRealPath()

  private def image(dir: Path, name: String, size: Int = 30): Path =
    Files.write(dir.resolve(name), IntegrationTestUtil.generateRandomImagBytesBgr(size))

  private def route(host: String, repoId: String, path: String): String = s"$host/htmx/external-folders/r/$repoId/$path"

  private def send(
      method: String,
      url: String,
      body: ujson.Obj = ujson.Obj(),
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    requests.send(method)(
      url,
      // Identity, because the client cannot read a compressed empty body
      headers = Map("Content-Type" -> "application/json", "Accept-Encoding" -> "identity"),
      data = ujson.write(body),
      cookies = cookies,
      check = false,
      maxRedirects = 0
    )

  private def get(url: String, cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    requests.get(url, cookies = cookies, check = false, maxRedirects = 0)

  /** The body of an action that names an External folder, with the form's fields or what an Admin was shown */
  private def named(id: String, more: (String, String)*): ujson.Obj =
    ujson.Obj.from((F.EXTERNAL_FOLDER_ID -> id :: more.toList).map((field, value) => field -> ujson.Str(value)))

  private def form(name: String, path: String): ujson.Obj = ujson.Obj(F.NAME -> name, F.PATH -> path)

  /**
   * What each route that names an External folder answers for the ID: its five dialogs, the edit, which leads to a directory of
   * its own, the four actions, the two decisions on what was `shown` of a hold, and the delete. `at` is a route of the Library
   */
  private def answersOf(id: String, shown: String = "what was shown", cookies: Map[String, HttpCookie] = testContext.cookies)(
      at: String => String): List[requests.Response] =
    List("edit", "external-folder", "remove-gone", "accept-changes", "delete").map {
      dialog => get(at(s"dialogs/$dialog?${F.EXTERNAL_FOLDER_ID}=$id"), cookies)
    } ++ List(send("PUT", at("edit"), named(id, F.NAME -> "Another", F.PATH -> directory().toString), cookies)) ++
      List("scan", "pause", "resume", "retry").map(action => send("PUT", at(action), named(id), cookies)) ++
      List("remove-gone", "accept-changes").map(decision => send("PUT", at(decision), named(id, F.SHOWN -> shown), cookies)) :+
      send("DELETE", at(s"external-folder?${F.EXTERNAL_FOLDER_ID}=$id"), cookies = cookies)

  /** What a page says in the answer, as it is read: its tags out, each run of spaces one */
  private def textOf(response: requests.Response): String =
    response.text().replaceAll("<[^>]*>", "").replace("&#x27;", "'").replaceAll("\\s+", " ")

  /** The success detail of an answer, which tells the page what was done */
  private def detailOf(response: requests.Response): ujson.Obj =
    ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head).obj

  private def messageOf(response: requests.Response): String = detailOf(response)("message").str

  private def stored(externalFolder: ExternalFolder): ExternalFolder = externalFolders.getById(externalFolder.persistedId)
  private def statusOf(externalFolder: ExternalFolder): ExternalFolderStatus =
    externalFolders.statuses()(externalFolder.folderId)

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(100, Millis)))(f)

  /** A scan by the suite's own instance, whose scans nothing follows, with all that its files wait for let pass after it */
  private def scan(externalFolder: ExternalFolder): Unit = {
    Await.result(externalFolders.scan(externalFolder.persistedId), 60.seconds): Unit
    eventually(testContext.isExternalFolderWorking(externalFolder.persistedId) shouldBe false)
    testContext.letExternalFilesRest()
  }

  /** An External folder of the context Library with an asset of an image at each of the names, added by the context account */
  private def withImages(name: String, files: String*): ExternalFolder = {
    val dir = directory()
    for ((file, n) <- files.zipWithIndex) image(dir, file, size = 30 + n)
    val externalFolder = externalFolders.add(ExternalFolderSpec(name, dir.toString))
    for (_ <- 1 to 2) scan(externalFolder)
    externalFolder
  }

  private def assetAt(externalFolder: ExternalFolder, relPath: String): Asset =
    testApp.service.asset.getById(testContext.externalMemory(externalFolder).find(_.relPath == relPath).flatMap(_.assetId).get)

  /** Sets how many files the scans remove unasked, in both instances: the server's scans, and the suite's own */
  private def limit(files: Int): Unit = for (app <- List(App.altitude, testApp))
    app.settings.save(Map(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT -> files.toString))

  /** Deletes the files, with as many scans as take them for gone, or put them on hold */
  private def lose(externalFolder: ExternalFolder, files: String*): Unit = {
    files.foreach(file => Files.delete(Path.of(externalFolder.path, file)))
    for (_ <- 1 to 2) scan(externalFolder)
  }

  test("Every route of the External folders is an Admin's, and tells nobody else of the path") {

    /**
     * Setup:
     *
     * A Library with an External folder of an Admin's, which is on a Removal hold: its one image is gone, and a text file is
     * left, as an emptied directory would be taken for one that is away. A User who holds every Permission in the Library and a
     * Guest of it, both logged in.
     *
     * Assertions:
     *
     * Both are refused every dialog and every write with a 403, which names neither the External folder nor its directory. The
     * External folder is as it was, and no other is added.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val library = testContext.repository
    val archive = withImages("Divorce papers", "a.png")
    Files.writeString(Path.of(archive.path, "notes.txt"), "no image")
    lose(archive, "a.png")
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    val (id, before, shown) = (archive.persistedId, stored(archive), externalFolders.removalHold(archive.persistedId).get.bound)
    val another = directory().toString

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        for (accountType <- List(AccountType.User, AccountType.Guest)) withClue(s"$accountType: ") {
          val cookies =
            sessionOf(host, library, accountType, if (accountType == AccountType.User) Permissions.all else Permissions.none)
          val refused =
            List(get(at("dialogs/add"), cookies), send("POST", at("add"), form("Another", another), cookies)) ++
              answersOf(id, shown, cookies)(at)

          refused.map(_.statusCode) shouldBe List.fill(15)(403)
          for (answer <- refused; secret <- List("Divorce papers", archive.path)) (answer.text() should not).include(secret)
        }
    }

    externalFolders.all() shouldBe List(before)
    testApp.service.folder.getById(archive.folderId).name shouldBe "Divorce papers"
  }

  test("An Admin adds and edits an External folder through the form, either starts a scan, and a refusal is under its field") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the folder "Scans", and a directory on the server with an image.
     *
     * Assertions:
     *
     * The Add form says that the files are never changed, how often they are looked for, and that the assets will be the Admin's,
     * by name. An add with no name and a relative path comes back as the form, with both errors and what was typed, and the first
     * refused field to focus. So do a name that Scans has, and the path of the app's own data. Nothing is added by any of them. A
     * valid add is stored as the Admin's and scanned at once. The Edit form has what is stored, and says too that the files are
     * never changed. An edit that gives it another name and another directory is stored, owned by the Admin who edits it, and
     * scanned at once too.
     *
     * Edge cases:
     *
     * The scans that follow the one of the add import the image, with nobody asking again. An edit that is refused comes back as
     * the form of the same External folder, which is as it was.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val library = testContext.repository
    testApp.service.folder.add("Scans")
    val dir = directory()
    image(dir, "a.png")

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)

        val dialog = get(at("dialogs/add"))
        dialog.text() should include("""data-app-modal-title="Add External folder"""")
        dialog.text() should include("""data-app-dialog-autofocus-selector="#field-externalFolderPath"""")
        textOf(dialog) should include("nothing in the directory is ever changed, moved or deleted")
        textOf(dialog) should include("Scanned every 10 min")
        textOf(dialog) should include(s"belong to your account, ${testContext.user.name}.")

        def refused(method: String, path: String, body: ujson.Obj): requests.Response = {
          val answer = send(method, at(path), body)
          (answer.statusCode, answer.headers("hx-retarget")) shouldBe (200, List("this"))
          answer.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
          answer
        }
        val both = refused("POST", "add", form("", "relative/path"))
        textOf(both) should include(E.SERVER_PATH_RELATIVE)
        textOf(both) should include(E.VALUE_REQUIRED)
        both.text() should include("""value="relative/path"""")
        both.text() should include("""data-app-dialog-autofocus-selector="#field-externalFolderPath"""")
        val taken = refused("POST", "add", form("Scans", dir.toString))
        textOf(taken) should include(E.FOLDER_NAME_EXISTS)
        taken.text() should include("""data-app-dialog-autofocus-selector="#field-externalFolderName"""")
        textOf(refused("POST", "add", form("Data", testApp.dataPath))) should include(E.SERVER_PATH_OVERLAPS_DATA)
        externalFolders.all() shouldBe empty

        val added = send("POST", at("add"), form(" NAS photos ", dir.toString))
        (added.statusCode, added.headers.get("hx-retarget")) shouldBe (200, None)
        messageOf(added) shouldBe "External folder NAS photos added: its files show as they are read"
        val List(archive) = externalFolders.all(): @unchecked
        (archive.path, archive.accountId, nameOf(archive)) shouldBe (dir.toString, testContext.user.persistedId, "NAS photos")
        eventually(stored(archive).lastScanAt should not be empty)
        eventually(testContext.externalMemory(archive).map(_.state) shouldBe List(ExternalFileState.Indexed))

        val editor = testContext.persistAdmin()
        val cookies = cookiesOf(host, editor)
        val edit = get(at(s"dialogs/edit?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}"), cookies)
        edit.text() should include("""data-app-modal-title="Edit External folder"""")
        edit.text() should include(s"""data-app-dialog-return-focus="#folderMenuCtrl-${archive.folderId}"""")
        edit.text() should include(s"""name="${F.EXTERNAL_FOLDER_ID}" value="${archive.persistedId}"""")
        edit.text() should include(s"""value="${archive.path}"""")
        textOf(edit) should include(s"belong to your account, ${editor.name}.")
        textOf(edit) should include("nothing in the directory is ever changed, moved or deleted")
        refused("PUT", "edit", named(archive.persistedId, F.NAME -> "Scans", F.PATH -> archive.path)).text() should
          include(s"""name="${F.EXTERNAL_FOLDER_ID}" value="${archive.persistedId}"""")
        nameOf(archive) shouldBe "NAS photos"

        val moved = directory()
        Files.copy(dir.resolve("a.png"), moved.resolve("a.png"))
        val edited = send("PUT", at("edit"), named(archive.persistedId, F.NAME -> "Photos", F.PATH -> moved.toString), cookies)
        messageOf(edited) shouldBe "External folder Photos saved"
        val now = stored(archive)
        (now.path, now.accountId, nameOf(now)) shouldBe (moved.toString, editor.persistedId, "Photos")
        eventually(stored(archive).isPathUnproven shouldBe false)
        testApp.service.repository.getById(library.persistedId).name shouldBe library.name
    }
  }

  private def nameOf(externalFolder: ExternalFolder): String =
    testApp.service.folder.getById(externalFolder.folderId).name

  test("An Admin pauses, resumes, scans and retries an External folder, each answered in words") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive", on a directory with two images and a text file.
     *
     * Assertions:
     *
     * Scan now answers at once that it scans. Pause pauses it, and Scan now is then a 409 saying so. Read again has the text
     * file, which is unsupported, read again, which waits for the resume, and says so of the file without calling it failed.
     * Resume has it scanned at once. Read again with nothing paused starts a scan too.
     *
     * Edge cases:
     *
     * An action that names no External folder, or something that is no ID, is a 400.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", "a.png", "b.png")
    Files.writeString(Path.of(archive.path, "notes.txt"), "no image")
    for (_ <- 1 to 2) scan(archive)
    def stateOfNotes = testContext.externalMemory(archive).find(_.relPath == "notes.txt").map(_.state)
    stateOfNotes shouldBe Some(ExternalFileState.Final)

    withServer(App) {
      host =>
        def put(action: String, body: ujson.Obj = named(archive.persistedId)) = send("PUT", route(host, repoId, action), body)
        def scannedSince(before: Any) = eventually(stored(archive).lastScanAt should not be before)

        val first = stored(archive).lastScanAt
        messageOf(put("scan")) shouldBe "Scanning Archive"
        scannedSince(Some(first))

        messageOf(put("pause")) shouldBe "Archive paused"
        stored(archive).isPaused shouldBe true
        val refused = put("scan")
        (refused.statusCode, refused.text()) shouldBe (409, E.EXTERNAL_FOLDER_PAUSED)
        messageOf(put("retry")) shouldBe "1 file of Archive is read again once it is resumed"
        stateOfNotes shouldBe Some(ExternalFileState.Seen)

        val paused = stored(archive).lastScanAt
        messageOf(put("resume")) shouldBe "Archive resumed"
        stored(archive).isPaused shouldBe false
        scannedSince(paused)
        eventually(stateOfNotes shouldBe Some(ExternalFileState.Final))

        Files.writeString(Path.of(archive.path, "more.txt"), "no image either")
        for (_ <- 1 to 2) scan(archive)
        messageOf(put("retry")) shouldBe "2 files of Archive are read again"
        eventually(stateOfNotes shouldBe Some(ExternalFileState.Final))

        for (action <- List("scan", "pause", "resume", "retry", "remove-gone", "accept-changes")) withClue(s"$action: ") {
          put(action, ujson.Obj()).statusCode shouldBe 400
          put(action, named("not-an-id")).statusCode shouldBe 400
        }
    }
  }

  test("The dialog of an External folder says how it is, what its last scan found, and what an Admin can do") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive", on a directory with two images, a copy of one of them
     * and a text file. It is scanned, paused, resumed, and then its directory goes away.
     *
     * Assertions:
     *
     * While it is available the dialog has its path, when it was scanned, whose its new assets are and how many files of each
     * kind it has, with the actions Scan now, Pause, Read again and Edit. Paused, it says that no scan runs, offers Resume in
     * place of Pause, and Scan now is disabled. Once the directory is gone it says why it is unavailable, and that the assets
     * stay.
     *
     * Edge cases:
     *
     * One that was never scanned says so, and does not offer to read anything again. One whose owner was deactivated says that
     * this is why it is paused, and that a resume makes the Admin its owner.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val owner = testContext.user
    val archive = withImages("Archive", "a.png", "b.png")
    val dir = Path.of(archive.path)
    Files.copy(dir.resolve("a.png"), dir.resolve("copy.png"))
    Files.writeString(dir.resolve("notes.txt"), "no image")
    for (_ <- 1 to 2) scan(archive)

    withServer(App) {
      host =>
        def dialog(externalFolder: ExternalFolder): requests.Response =
          get(route(host, repoId, s"dialogs/external-folder?${F.EXTERNAL_FOLDER_ID}=${externalFolder.persistedId}"))
        def chip(status: ExternalFolderStatus) = s"""<span class="status-chip ${status.jsonValue}">${status.label}</span>"""

        val available = dialog(archive)
        available.text() should include(chip(ExternalFolderStatus.Available))
        available.text() should include(s"""data-app-dialog-return-focus="#folderMenuCtrl-${archive.folderId}"""")
        for (
          words <- List(
            "Archive",
            archive.path,
            s"New assets belong to ${owner.name}",
            "2 indexed",
            "1 already in the Library",
            "1 unsupported, or cannot be decoded",
            "then every 10 min"
          )
        ) textOf(available) should include(words)
        for (action <- List("Scan now", "Pause", "Read again", "Edit…")) available.text() should include(s">$action</button>")
        for (absent <- List(">Resume</button>", "Remove", " disabled")) (available.text() should not).include(absent)

        externalFolders.pause(archive.persistedId)
        val paused = dialog(archive)
        paused.text() should include(chip(ExternalFolderStatus.Paused))
        textOf(paused) should include("No scan runs until it is resumed")
        paused.text() should include(">Resume</button>")
        (paused.text() should not).include(">Pause</button>")
        (paused.text() should include).regex("""disabled[^>]*>Scan now</button>""")

        externalFolders.resume(archive.persistedId)
        FileUtils.deleteDirectory(dir.toFile)
        scan(archive)
        val unavailable = dialog(archive)
        unavailable.text() should include(chip(ExternalFolderStatus.Unavailable))
        textOf(unavailable) should include("The path does not exist")
        textOf(unavailable) should include("Its assets stay")

        val unscanned = externalFolders.add(ExternalFolderSpec("New", directory().toString))
        textOf(dialog(unscanned)) should include("Not scanned yet")
        (dialog(unscanned).text() should not).include("Read again")

        val editor = testContext.persistAdmin()
        testApp.service.user.deactivate(editor.persistedId, owner.persistedId)
        val another = cookiesOf(host, editor)
        val orphaned =
          get(route(host, repoId, s"dialogs/external-folder?${F.EXTERNAL_FOLDER_ID}=${unscanned.persistedId}"), another)
        textOf(orphaned) should include("Its owner was deactivated")
        textOf(orphaned) should include("If you resume it, it is yours")
    }
  }

  /** Puts the asset in an album, gives it an Edit, and a Face of a named Person */
  private def workOn(asset: Asset): Unit = {
    testApp.service.album.addAssetsToNewAlbum(s"Album ${UUID.randomUUID}", Set(asset.persistedId))
    testApp.service.assetEdit.save(asset.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), testContext.user)
    val person = testApp.service.person.addPerson(Person(name = Some(s"Person ${UUID.randomUUID}")))
    testContext.addTestFace(person, asset, TestContext.unitVector(asset.persistedId.hashCode)): Unit
  }

  test("An Admin removes the assets on a Removal hold once they were told what goes with them, as they were shown them") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive", on a directory with eight images, and a removal limit
     * of 3 files. The files of four assets are deleted, one of which is in an album, is edited and has a named Person on it, and
     * the scans put them on hold.
     *
     * Assertions:
     *
     * The dialog says how many assets lost their files, that so many at once are never removed unasked, and lists the files. Its
     * button opens a confirmation that says what goes with the four, names no field to focus, and sends what was shown. One file
     * is put back before it is confirmed: nothing is removed, and the dialog comes again with the three that are gone now and
     * says why. Confirmed anew, the three are removed, kept as Recoverable assets, the page is told that assets left, and the
     * hold is over.
     *
     * Edge cases:
     *
     * One of the files is there under another name by then, unread. Its asset is not removed, and the dialog stays to say which
     * file was kept and why. The confirmation of what is over by now shows the dialog.
     */
    limit(3)
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", (1 to 8).map(n => s"$n.png")*)
    val dir = Path.of(archive.path)
    val assets = (1 to 4).map(n => assetAt(archive, s"$n.png"))
    workOn(assets.head)
    val away = directory()
    for (n <- 1 to 4) Files.copy(dir.resolve(s"$n.png"), away.resolve(s"$n.png"))
    lose(archive, (1 to 4).map(n => s"$n.png")*)

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        def dialog(path: String) = get(at(s"dialogs/$path?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}"))
        def shownIn(confirmation: requests.Response): String =
          s"""name="${F.SHOWN}" value="([^"]+)"""".r.findFirstMatchIn(confirmation.text()).get.group(1)
        def remove(shown: String) = send("PUT", at("remove-gone"), named(archive.persistedId, F.SHOWN -> shown))
        def isLive(asset: Asset) = !testApp.service.asset.getById(asset.persistedId).isRecycled

        val held = dialog("external-folder")
        held.text() should include("""<span class="status-chip on_hold">On hold</span>""")
        for (words <- List("The files of 4 assets are gone", "That is many at once: the scans ask", "1.png", "4.png"))
          textOf(held) should include(words)
        held.text() should include(">Remove 4 assets…</button>")

        val confirmation = dialog("remove-gone")
        confirmation.text() should include("""data-app-modal-title="Remove 4 assets"""")
        (confirmation.text() should not).include("autofocus")
        textOf(confirmation) should include("Remove 4 assets from the Library permanently. Their files are gone from")
        textOf(confirmation) should include("1 is in an album, 1 is edited and 1 named person is on them")

        // Back with the time it had, as a file put back by hand has
        Files.copy(away.resolve("4.png"), dir.resolve("4.png"), StandardCopyOption.COPY_ATTRIBUTES): Unit
        val again = remove(shownIn(confirmation))
        (again.statusCode, again.headers("hx-retarget")) shouldBe (200, List("this"))
        again.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
        again.text() should include("""id="externalFolder"""")
        textOf(again) should include("so nothing was done")
        assets.forall(isLive) shouldBe true

        scan(archive)
        Files.copy(away.resolve("3.png"), dir.resolve("three.png")): Unit
        val partly = remove(shownIn(dialog("remove-gone")))
        (partly.statusCode, partly.headers("hx-retarget")) shouldBe (200, List("this"))
        (messageOf(partly), detailOf(partly)(F.ASSETS_LEFT).bool, detailOf(partly)(F.KEPT).num) shouldBe
          ("2 assets removed from Archive: 1 file stays on hold", true, 1)
        textOf(partly) should include("2 assets were removed")
        textOf(partly) should include("1 file stays on hold")
        textOf(partly) should include(s"3.png ${Const.ExternalFolder.KEPT_UNREAD.format("three.png").capitalize}")
        // Kept out of sight, so that no read by ID finds it
        testApp.service.asset.isRecoverable(assets.head.persistedId) shouldBe true
        isLive(assets(2)) shouldBe true

        for (_ <- 1 to 2) scan(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.Available
        val over = dialog("remove-gone")
        over.text() should include("""id="externalFolder"""")
        textOf(over) should include("The hold is over")
        val ended = remove("what was shown")
        (ended.statusCode, ended.text().contains("""id="externalFolder"""")) shouldBe (200, true)
    }
  }

  test("The words of a Removal hold fit one file, and a decision is refused while it cannot be made") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive" on a directory with one image, whose file is deleted and
     * a text file put there, and the scans have it on hold. Then the same with "Scans", whose one image is overwritten with
     * another picture.
     *
     * Assertions:
     *
     * Of Archive the dialog says that the file of 1 asset is gone, and that it is more than half of what there was. The
     * confirmation is of 1 asset, which nobody has touched. While Archive is paused the dialog offers no decision and says when
     * there is one, and the removal is a 409 in words, with nothing removed. Resumed, it removes the asset and says so. Of Scans
     * the dialog says that 1 file has another picture, and the confirmation what becomes of its asset. Accepted, the hold is
     * over, and the scan that follows refreshes the asset.
     *
     * Edge cases:
     *
     * The message of the removal is for one asset. The confirmation of the decision that neither hold is about, as it was made
     * meanwhile, is the dialog with the hold, which says that this part is over and not that the hold is.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", "a.png")
    val asset = assetAt(archive, "a.png")
    Files.writeString(Path.of(archive.path, "notes.txt"), "no image")
    lose(archive, "a.png")
    val scans = withImages("Scans", "b.png")
    val rewritten = assetAt(scans, "b.png")
    workOn(rewritten)
    image(Path.of(scans.path), "b.png", size = 90)
    for (_ <- 1 to 2) scan(scans)
    List(archive, scans).map(statusOf) shouldBe List.fill(2)(ExternalFolderStatus.OnHold)

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        def dialog(path: String, externalFolder: ExternalFolder) =
          get(at(s"dialogs/$path?${F.EXTERNAL_FOLDER_ID}=${externalFolder.persistedId}"))
        def decide(path: String, externalFolder: ExternalFolder) = send(
          "PUT",
          at(path),
          named(externalFolder.persistedId, F.SHOWN -> externalFolders.removalHold(externalFolder.persistedId).get.bound))

        textOf(dialog("external-folder", archive)) should include("The file of 1 asset is gone")
        textOf(dialog("external-folder", archive)) should include("more than half of the files there were")
        dialog("external-folder", archive).text() should include(">Remove 1 asset…</button>")
        for ((path, externalFolder) <- List("accept-changes" -> archive, "remove-gone" -> scans)) withClue(s"$path: ") {
          val rest = dialog(path, externalFolder)
          rest.text() should include("""<section class="hold">""")
          textOf(rest) should include("This part of the hold is over. What is left to decide on is below.")
          (textOf(rest) should not).include("The hold is over")
        }
        val confirmation = textOf(dialog("remove-gone", archive))
        confirmation should include("Remove 1 asset from the Library permanently. Its file is gone from")
        confirmation should include("It is in no album and at no Location, it is not edited, and no named person is on it")

        externalFolders.pause(archive.persistedId)
        textOf(dialog("external-folder", archive)) should include("You can decide once it is resumed.")
        (dialog("external-folder", archive).text() should include).regex("""disabled>Remove 1 asset…</button>""")
        val refused = decide("remove-gone", archive)
        (refused.statusCode, refused.text()) shouldBe (409, E.EXTERNAL_FOLDER_PAUSED)
        testApp.service.asset.getById(asset.persistedId).isRecycled shouldBe false
        externalFolders.resume(archive.persistedId)
        val removed = decide("remove-gone", archive)
        removed.headers.get("hx-retarget") shouldBe None
        (messageOf(removed), detailOf(removed)(F.ASSETS_LEFT).bool) shouldBe ("1 asset removed from Archive", true)

        textOf(dialog("external-folder", scans)) should include("1 file has another picture than its asset was made from")
        dialog("external-folder", scans).text() should include(">Accept 1 changed file…</button>")
        val acceptance = textOf(dialog("accept-changes", scans))
        acceptance should include("Make 1 asset anew from its file")
        acceptance should include("Its Faces are found anew")
        acceptance should include("1 named person is on it")
        messageOf(decide("accept-changes", scans)) shouldBe "1 changed file of Scans accepted"
        eventually(testApp.service.asset.getById(rewritten.persistedId).checksum should not be rewritten.checksum)
        statusOf(scans) shouldBe ExternalFolderStatus.Available
    }
  }

  test("The dialog says by which rule so many lost files are on hold, and counts what that rule counts") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, with the removal limit at 50 files, and the External folder "Archive" on a directory with
     * five images and 30 text files. One image is deleted, and the scans remove its asset. Then two more are. The limit is then
     * lowered to 3 files, and the two that are left are overwritten with other pictures as well.
     *
     * Assertions:
     *
     * The two are not more than half of the files there were, nor are they many: they are more than half of the files that assets
     * were made from, with the asset that the scans removed, and the dialog says that. With the lower limit it says that 3 files
     * are what the scans ask for, whether they are gone or have another picture, and counts the removal as a file.
     *
     * Edge cases:
     *
     * Once nothing is gone any more, as one of the two files is back and the other has another picture, no removal is counted.
     * The three other pictures are more than half of the files that assets were made from, and the dialog mentions no removal.
     */
    limit(50)
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", (1 to 5).map(n => s"$n.png")*)
    val dir = Path.of(archive.path)
    for (n <- 1 to 30) Files.writeString(dir.resolve(s"$n.txt"), s"no image $n")
    for (_ <- 1 to 2) scan(archive)
    lose(archive, "1.png")
    testContext.externalMemory(archive).count(_.isOriginal) shouldBe 4
    val away = directory().resolve("3.png")
    Files.copy(dir.resolve("3.png"), away, StandardCopyOption.COPY_ATTRIBUTES)
    lose(archive, "2.png", "3.png")
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold

    withServer(App) {
      host =>
        def words: String =
          textOf(get(route(host, repoId, s"dialogs/external-folder?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}")))

        words should include(
          "Of the files that assets were made from, that is more than half, and the scans ask before they remove so much, " +
            "counted with 1 asset that they removed within the last day.")

        limit(3)
        words should include(
          "That is many at once: the scans ask before they remove 3 files or more, counted with 1 file that they removed within " +
            "the last day.")
        for (n <- 4 to 5) image(dir, s"$n.png", size = 80 + n)
        for (_ <- 1 to 2) scan(archive)
        words should include("the scans ask before they remove or replace 3 files or more")

        limit(50)
        Files.copy(away, dir.resolve("3.png"), StandardCopyOption.COPY_ATTRIBUTES)
        image(dir, "2.png", size = 99)
        for (_ <- 1 to 2) scan(archive)
        words should include("3 files have another picture")
        words should include(
          "Of the files that assets were made from, that is more than half, and the scans ask before they replace so much.")
        (words should not).include("within the last day")
    }
  }

  test("A file that is copied into the directory of an External folder shows in the folder tree with nobody asking") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a directory with an image, which they add as an External folder through its form. The
     * server watches the directory by the system's own file events. Once its scans have the image, a second one is copied there,
     * into a directory that is made for it.
     *
     * Assertions:
     *
     * With no other request, and minutes before the next round of scans, the folder has the second image in the folder that
     * mirrors its directory. The watch is no news to anybody: the dialog says nothing of how changes are noticed.
     *
     * Edge cases:
     *
     * Nothing but the test has written to the directory: its files are those two, with the bytes and the times they had.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val dir = directory()
    val first = image(dir, "a.png")
    def look(files: Path*) = files.map(file => (Files.readAllBytes(file).toSeq, Files.getLastModifiedTime(file)))

    withServer(App) {
      host =>
        messageOf(send("POST", route(host, repoId, "add"), form("Photos", dir.toString))) should include("Photos added")
        val photos = externalFolders.all().head
        def shown: Map[String, Int] = {
          val tree = ujson.read(get(s"$host/api/folder/r/$repoId/tree").text())
          def in(folder: ujson.Value): Map[String, Int] =
            Map(folder("name").str -> folder("numOfAssets").num.toInt) ++ folder("children").arr.flatMap(in)
          tree("children").arr.map(in).foldLeft(Map.empty[String, Int])(_ ++ _)
        }
        eventually(shown shouldBe Map("Photos" -> 1))

        val second = image(Files.createDirectory(dir.resolve("May")), "b.png", size = 50)
        val before = look(first, second)
        eventually(shown shouldBe Map("Photos" -> 2, "May" -> 1))
        look(first, second) shouldBe before
        Files.walk(dir).filter(Files.isRegularFile(_)).count() shouldBe 2
        (textOf(get(route(host, repoId, s"dialogs/external-folder?${F.EXTERNAL_FOLDER_ID}=${photos.persistedId}"))) should not)
          .include("Noticed by the scan")
    }
  }

  test("Once a part of a hold is decided, the dialog says of a rest that no rule would hold that it waits for the Admin") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, with the removal limit at 3 files, and the External folder "Archive" on a directory with
     * eight images. One is deleted and two are overwritten with other pictures, and the scans have it on hold. Then the Admin
     * accepts the two.
     *
     * Assertions:
     *
     * Before the decision the dialog says that 3 files are what the scans ask for. After it one file is left on hold, which the
     * scans would not ask about, and the dialog says that and that it waits for the Admin.
     *
     * Edge cases:
     *
     * It does not say that it cannot be told whether the file was deleted, since nothing is there that may be it.
     */
    limit(3)
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", (1 to 8).map(n => s"$n.png")*)
    val dir = Path.of(archive.path)
    for (n <- 2 to 3) image(dir, s"$n.png", size = 80 + n)
    lose(archive, "1.png")
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold

    withServer(App) {
      host =>
        def words: String =
          textOf(get(route(host, repoId, s"dialogs/external-folder?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}")))
        words should include("the scans ask before they remove or replace 3 files or more")

        val shown = externalFolders.removalHold(archive.persistedId).get.bound
        messageOf(send("PUT", route(host, repoId, "accept-changes"), named(archive.persistedId, F.SHOWN -> shown))) shouldBe
          "2 changed files of Archive accepted"
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        words should include("The file of 1 asset is gone")
        // The scan that follows the decision finds that
        eventually(
          words should include("The scans would not ask about this one file any more, but what is on hold waits for you."))
        (words should not).include("It cannot be told")
    }
    limit(50)
  }

  test("An Admin who accepts changed files is told of the people on the assets that are made anew, and of no other's") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive", on a directory with three images, two of whose assets
     * have a named Person on them. The file of one of these two is overwritten with another picture, and that of the other with
     * what the third has, so both are on hold.
     *
     * Assertions:
     *
     * The dialog asks about 2 changed files. The confirmation says that 1 asset is made anew, that 1 named person is on it, and
     * that the asset of the copy stays as it was.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", "a.png", "b.png", "c.png")
    val dir = Path.of(archive.path)
    for (path <- List("a.png", "b.png")) workOn(assetAt(archive, path))
    image(dir, "a.png", size = 90)
    Files.copy(dir.resolve("c.png"), dir.resolve("b.png"), StandardCopyOption.REPLACE_EXISTING)
    for (_ <- 1 to 2) scan(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold

    withServer(App) {
      host =>
        def dialog(path: String) =
          get(route(host, repoId, s"dialogs/$path?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}"))
        dialog("external-folder").text() should include(">Accept 2 changed files…</button>")
        val acceptance = textOf(dialog("accept-changes"))
        acceptance should include("Make 1 asset anew from its file")
        acceptance should include("1 named person is on it now")
        acceptance should include("1 file is a copy of another asset's now, so its asset stays as it was")
    }
  }

  test("The delete of an External folder says what leaves the Library and that the files stay, and then it is gone") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive", on a directory with three images. One of its assets is
     * in an album, is edited and has a named Person on it.
     *
     * Assertions:
     *
     * The Delete dialog says that 3 assets leave the Library, what people made of them, and that the files in the directory are
     * not touched, and leaves the initial focus on its close control. The delete says how many went and tells the page that
     * assets left. The folder tree has no folder of it at once, and the files are as they were.
     *
     * Edge cases:
     *
     * Of one with no asset it says so. What was deleted is a 404 to each route.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", "a.png", "b.png", "c.png")
    workOn(assetAt(archive, "a.png"))
    val empty = externalFolders.add(ExternalFolderSpec("Empty", directory().toString))
    val bytes = Files.readAllBytes(Path.of(archive.path, "a.png")).toList

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        def dialog(externalFolder: ExternalFolder) =
          get(at(s"dialogs/delete?${F.EXTERNAL_FOLDER_ID}=${externalFolder.persistedId}"))
        def delete(externalFolder: ExternalFolder) =
          send("DELETE", at(s"external-folder?${F.EXTERNAL_FOLDER_ID}=${externalFolder.persistedId}"))
        def tree: String = get(s"$host/api/folder/r/$repoId/tree").text()

        val confirmation = dialog(archive)
        confirmation.text() should include("""data-app-modal-title="Delete Archive"""")
        confirmation.text() should include("""data-app-dialog-return-focus="#addExternalFolderBtn"""")
        (confirmation.text() should not).include("autofocus")
        textOf(confirmation) should include("Remove its 3 assets from the Library permanently, not into the Trash")
        textOf(confirmation) should include("1 is in an album, 1 is edited and 1 named person is on them")
        textOf(confirmation) should include(s"The files in ${archive.path} are not touched")
        textOf(dialog(empty)) should include("It has no assets")

        tree should include(archive.persistedId)
        val deleted = delete(archive)
        (messageOf(deleted), detailOf(deleted)(F.ASSETS_LEFT).bool) shouldBe ("Archive deleted, with its 3 assets", true)
        (tree should not).include(archive.persistedId)
        Files.readAllBytes(Path.of(archive.path, "a.png")).toList shouldBe bytes
        messageOf(delete(empty)) shouldBe "Empty deleted"
        detailOf(delete(externalFolders.add(ExternalFolderSpec("Empty", empty.path)))).value.contains(F.ASSETS_LEFT) shouldBe true

        answersOf(archive.persistedId)(at).map(_.statusCode) shouldBe List.fill(13)(404)
    }
  }

  test("An Admin naming another Library's External folder is answered as for one that does not exist") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a second Library with an External folder that is on a Removal hold.
     *
     * Assertions:
     *
     * Through the first Library, every dialog and action on the second Library's External folder is a 404, as for an unknown ID,
     * and no answer names it. The second Library's rows are unchanged, and the first has no External folder.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val mine = testContext.repository
    val theirs = addLibrary(TestContext.nextRepositoryName(), testContext.user)
    testApp.service.repository.switchContextToRepository(theirs)
    val archive = withImages("Quxtheirs", "a.png")
    Files.writeString(Path.of(archive.path, "notes.txt"), "no image")
    lose(archive, "a.png")
    val shown = externalFolders.removalHold(archive.persistedId).get.bound
    testApp.service.repository.switchContextToRepository(mine)
    val before = testContext.rowsOf(theirs)

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        for (id <- List(archive.persistedId, UUID.randomUUID.toString)) {
          val answers = answersOf(id, shown)(at)
          answers.map(_.statusCode) shouldBe List.fill(13)(404)
          answers.foreach(answer => (answer.text() should not).include("Quxtheirs"))
        }
    }

    testContext.rowsOf(theirs) shouldBe before
    externalFolders.all() shouldBe empty
  }
}
