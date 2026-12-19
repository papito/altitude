package altitude.core.controller

import altitude.test.IntegrationTestUtil
import altitude.test.Markup
import altitude.test.TestContext
import java.net.HttpCookie
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.regex.Pattern
import org.apache.commons.dbutils.QueryRunner
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.util.Try

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalHistoryCause
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFate
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.Settings
import altitude.core.util.Sha256
import altitude.core.util.Util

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

  /** A form's fields as `hx-json-enc` sends them: a name given once as a string, one given more than once as an array */
  private def jsonEncoded(fields: List[(String, String)]): ujson.Obj = {
    val byName = fields.groupMap(_._1)(_._2)
    ujson.Obj.from(fields.map(_._1).distinct.map {
      name =>
        name -> (byName(name) match {
          case List(one) => ujson.Str(one)
          case several => ujson.Arr.from(several.map(ujson.Str(_)))
        })
    })
  }

  /**
   * What the History dialog shows, as its reads and its confirmations send it: opened from the External folder `home`, or from
   * the root folder's ⋯ menu where it is empty, of its history alone or of the whole Library's (`all`), of the kinds and on the
   * days given, in the order the dialog writes them
   */
  private def historyState(
      home: String,
      all: Boolean = false,
      kinds: Set[ExternalHistoryKind] = ExternalHistoryKind.values.toSet,
      from: Option[LocalDate] = None,
      to: Option[LocalDate] = None): List[(String, String)] =
    (if (home.isEmpty) Nil else List(F.HISTORY_FOLDER_ID -> home)) ++ (if (all) List(F.ALL -> "true") else Nil) ++
      ExternalHistoryKind.values.toList.filter(kinds.contains).map(F.KIND -> _.dbValue) ++
      from.map(F.FROM -> _.toString) ++ to.map(F.TO -> _.toString)

  /** What a History dialog or its list carries of what it shows, which its confirmations send ([[historyState]]) */
  private def historyStateIn(page: String): List[(String, String)] =
    """data-app-history-state="([^"]*)"""".r
      .findFirstMatchIn(page)
      .toList
      .flatMap(_.group(1).replace("&amp;", "&").split("&"))
      .map(_.split("=", 2) match { case Array(name, value) => name -> URLDecoder.decode(value, StandardCharsets.UTF_8) })

  /** A query string of the fields, in their order, the values encoded */
  private def queryOf(fields: List[(String, String)]): String =
    fields.map((field, value) => s"$field=${URLEncoder.encode(value, StandardCharsets.UTF_8)}").mkString("&")

  /** What a page says in the answer, as it is read: its tags out, each run of spaces one */
  private def textOf(response: requests.Response): String =
    response.text().replaceAll("<[^>]*>", "").replace("&#x27;", "'").replaceAll("\\s+", " ")

  /** The success detail of an answer, which tells the page what was done */
  private def detailOf(response: requests.Response): ujson.Obj =
    ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head).obj

  private def messageOf(response: requests.Response): String = detailOf(response)("message").str

  /** The day that the Recovery window of an asset removed now ends, as a page shows a day with no script */
  private def inAWindow(): String = {
    val until = RecoveryWindow.of(App.altitude.settings.current).endOf(Util.utcNow.toLocalDateTime)
    Util.utcText(Util.instantOf(until), withTime = false)
  }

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

  // -- Who may call each route, and of what ------------------------------------------------------------------------------------

  /**
   * What a route of the External folders is asked of, as the page names it: the External folder, an entry of the history, the
   * asset of a file of it, and what the Admin was shown, of a hold or of the assets that Purge now takes
   */
  private case class Asked(externalFolderId: String, entryId: String, assetId: String, shown: String = "what was shown")

  /**
   * A route of the External folders by its method and its path in the Library, with the fields it sends of what is [[Asked]]: in
   * its body where it is a PUT or a POST, else in its query. It names the External folder, the entry, both or neither. `inWindow`
   * is its answer to an Admin of a deleted External folder within its Recovery window, asked with the entry of its deletion, its
   * asset and what was not shown, while another External folder holds its path. `whenGone` is its answer once that External
   * folder is purged and its row is gone, which its history alone names then.
   */
  private case class ExternalRoute(
      method: String,
      path: String,
      fields: Asked => List[(String, String)],
      namesFolder: Boolean = true,
      namesEntry: Boolean = false,
      inWindow: Int = 404,
      whenGone: Int = 404) {
    def names: Boolean = namesFolder || namesEntry
  }

  /** Every route of the External folders, a confirmation of Purge now and Purge now in each way the page asks them */
  private lazy val externalRoutes: List[ExternalRoute] = {
    def folder(asked: Asked) = List(F.EXTERNAL_FOLDER_ID -> asked.externalFolderId)
    def entry(asked: Asked) = folder(asked) :+ (F.ENTRY_ID -> asked.entryId)
    def shown(asked: Asked) = folder(asked) :+ (F.SHOWN -> asked.shown)
    // The History dialog opened from the External folder, of its history or of the whole Library's, where a deleted External
    // folder's Restore and Purge now are offered
    def history(asked: Asked) = historyState(asked.externalFolderId)
    def ofAll(asked: Asked) = historyState(asked.externalFolderId, all = true)
    // A directory of its own, which an add or an edit would take
    def form = List(F.NAME -> "Another", F.PATH -> directory().toString)
    // As the Library's history asks it of the deleted External folder that the entry of its deletion stands for
    def ofDeleted(asked: Asked) = entry(asked) ++ ofAll(asked) :+ (F.DELETED -> "true")
    List(
      ExternalRoute("GET", "dialogs/add", _ => Nil, namesFolder = false),
      ExternalRoute("POST", "add", _ => form, namesFolder = false),
      ExternalRoute("GET", "dialogs/edit", folder),
      ExternalRoute("PUT", "edit", asked => folder(asked) ++ form),
      ExternalRoute("GET", "dialogs/external-folder", folder),
      ExternalRoute("PUT", "scan", folder),
      ExternalRoute("PUT", "pause", folder),
      ExternalRoute("PUT", "resume", folder),
      ExternalRoute("PUT", "retry", folder),
      ExternalRoute("GET", "dialogs/remove-gone", folder),
      ExternalRoute("PUT", "remove-gone", shown),
      ExternalRoute("GET", "dialogs/accept-changes", folder),
      ExternalRoute("PUT", "accept-changes", shown),
      ExternalRoute("GET", "dialogs/delete", folder),
      ExternalRoute("DELETE", "external-folder", folder),
      ExternalRoute("GET", "history", history, inWindow = 200, whenGone = 200),
      ExternalRoute("GET", "history", ofAll, inWindow = 200, whenGone = 200),
      ExternalRoute("GET", "dialogs/history", folder, inWindow = 200, whenGone = 200),
      // As the root folder's ⋯ menu opens the History dialog, with no External folder, and its reads ask
      ExternalRoute("GET", "dialogs/history", _ => Nil, namesFolder = false, inWindow = 200),
      ExternalRoute("GET", "history", _ => historyState("", all = true), namesFolder = false, inWindow = 200),
      ExternalRoute(
        "GET",
        "history/files",
        asked => List(F.ENTRY_ID -> asked.entryId),
        namesFolder = false,
        namesEntry = true,
        inWindow = 200,
        whenGone = 200),
      // Once it is gone, each confirmation is refused as of an External folder purged already, a 409 that says so
      ExternalRoute(
        "GET",
        "dialogs/purge-now",
        asked => entry(asked) ++ history(asked),
        namesEntry = true,
        inWindow = 200,
        whenGone = 409),
      ExternalRoute(
        "GET",
        "dialogs/purge-now",
        asked => entry(asked) ++ history(asked) :+ (Api.Field.ASSET_ID -> asked.assetId),
        namesEntry = true,
        inWindow = 200,
        whenGone = 409),
      ExternalRoute("GET", "dialogs/purge-now", ofDeleted, namesEntry = true, inWindow = 200, whenGone = 409),
      // Refused as what was shown is not what it would purge, and once it is gone as purged already: the History dialog again,
      // which says why
      ExternalRoute(
        "PUT",
        "purge-now",
        asked => entry(asked) ++ history(asked) ++ List(Api.Field.ASSET_ID -> asked.assetId, F.SHOWN -> asked.shown),
        namesEntry = true,
        inWindow = 200,
        whenGone = 200
      ),
      ExternalRoute(
        "PUT",
        "purge-now",
        asked => ofDeleted(asked) :+ (F.SHOWN -> asked.shown),
        namesEntry = true,
        inWindow = 200,
        whenGone = 200),
      // Of the entry of its deletion, which is not read but to come back through it, so one the Library does not have is no 404
      ExternalRoute("GET", "dialogs/restore", asked => entry(asked) ++ ofAll(asked), inWindow = 200, whenGone = 409),
      // Refused, as another holds its path: its confirmation again, which says why; once it is gone, the History dialog again
      ExternalRoute("PUT", "restore", asked => entry(asked) ++ ofAll(asked), inWindow = 200, whenGone = 200)
    )
  }

  /** The answer of the route to what is asked, in the Library of `at` */
  private def request(
      at: String => String,
      route: ExternalRoute,
      asked: Asked,
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response = {
    val fields = route.fields(asked)
    def query = if (fields.isEmpty) "" else s"?${queryOf(fields)}"
    route.method match {
      case "GET" => get(at(route.path + query), cookies)
      case "DELETE" => send("DELETE", at(route.path + query), cookies = cookies)
      case method => send(method, at(route.path), jsonEncoded(fields), cookies)
    }
  }

  /**
   * The External folder `name` of the context Library, of two images and a text file, whose scans removed the asset of the first,
   * a Recoverable asset now, and then hold on to the second, as a directory whose images are all gone may be one that is away.
   * Asked of with the entry of the removal, that asset, and what the hold shows.
   */
  private def held(name: String): Asked = {
    limit(10)
    val archive = withImages(name, s"$name 1.png", s"$name 2.png")
    Files.writeString(Path.of(archive.path, "notes.txt"), "no image")
    lose(archive, s"$name 1.png")
    val removal = lastEntryOf(archive, ExternalHistoryKind.Removed)
    lose(archive, s"$name 2.png")
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    val shown = externalFolders.removalHold(archive.persistedId).get.bound
    Asked(archive.persistedId, removal.persistedId, firstAssetOf(removal), shown)
  }

  /**
   * The External folder `name` of the context Library, of one image, deleted; asked of with the entry of its deletion and its
   * asset
   */
  private def deleted(name: String): Asked = {
    val archive = withImages(name, s"$name.png")
    externalFolders.remove(archive.persistedId) shouldBe 1
    val deletion = deletionOf(archive)
    Asked(archive.persistedId, deletion.persistedId, firstAssetOf(deletion))
  }

  private def firstAssetOf(entry: ExternalHistoryEntry): String =
    externalFolders.entryFiles(entry.persistedId).files.head.file.assetId.get

  private def pathOf(asked: Asked): String = externalFolders.getIncludingDeleted(asked.externalFolderId).path

  test("Every route of the External folders is an Admin's, and tells nobody else of a folder, its history or its files") {

    /**
     * Setup:
     *
     * A Library with the External folder "Divorce papers" of an Admin's, whose scans removed the asset of one of its two images
     * and hold on to the other, and "Old letters", deleted. A User who holds every Permission in the Library and a Guest of it,
     * both logged in.
     *
     * Assertions:
     *
     * Every route of the External folders, sent as the page sends it of either, is a 403 to both: every dialog and write of an
     * External folder, its history and the Library's, the files of an entry, the confirmations of Purge now and of a Restore,
     * Purge now and Restore. No answer names either External folder, its directory or a file of it, and no row of the Library
     * changes.
     *
     * Edge cases:
     *
     * The table has every route that is registered under the path of the External folders, so a new one fails this until it is
     * refused here too.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val library = testContext.repository
    val asks = List(held("Divorce papers"), deleted("Old letters"))
    // Each file is named after its External folder
    val secrets = List("Divorce papers", "Old letters") ++ asks.map(pathOf)
    val before = testContext.rowsOf(library)

    val under = "/htmx/external-folders/r/:repoId/"
    val registered = for {
      routes <- App.allRoutes.toList
      metadata <- routes.caskMetadata.value
      method <- metadata.endpoint.methods
      if metadata.endpoint.path.startsWith(under)
    } yield (method.toUpperCase, metadata.endpoint.path.stripPrefix(under))
    externalRoutes.map(route => (route.method, route.path)).toSet shouldBe registered.toSet

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        for (accountType <- List(AccountType.User, AccountType.Guest)) withClue(s"$accountType: ") {
          val cookies =
            sessionOf(host, library, accountType, if (accountType == AccountType.User) Permissions.all else Permissions.none)
          for (asked <- asks; route <- externalRoutes)
            withClue(s"[${route.method} ${route.path}] of ${asked.externalFolderId}: ") {
              val answer = request(at, route, asked, cookies)
              answer.statusCode shouldBe 403
              for (secret <- secrets) (answer.text() should not).include(secret)
            }
        }
    }

    testContext.rowsOf(library) shouldBe before
  }

  test(
    "A deleted External folder is answered by the routes of its history alone, within its window, and as purged once it is gone") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folders "Gone" and "Purged", each of one image, deleted. Another External
     * folder, "Holder", is added at the path of Gone. The History dialog opened from Holder, in "All", has the confirmation of
     * Purge now of Purged open.
     *
     * Assertions:
     *
     * Within its Recovery window, the routes of the history answer Gone: its history and its History dialog, the files of the
     * entry of its deletion, the confirmations of Purge now of that entry, of its asset and of Gone, and of its Restore. Purge
     * now of what was not shown, and its Restore, as the other holds its path, are refused with why. Every other route that names
     * it is a 404, as for an External folder that does not exist: its dialog, its edit and form, scan, pause, resume, read again,
     * the decisions on a hold and their confirmations, its delete and its confirmation. Each route that names an entry is a 404
     * for one that the Library does not have, and each route a 404 for an External folder that the Library does not have. No row
     * of the Library changes. Once its window has ended and the daily job has purged its asset, and once Purged is purged now
     * from elsewhere and its asset is purged, so that the rows of both are gone, the routes that name either but those of the
     * history are a 404. The History dialog that either opened is the whole Library's, and its reads answer so. The confirmations
     * of Purge now and of a Restore are a 409 that says it was purged already. The confirmation that was open purges nothing, and
     * its answer is the History dialog as it was, read anew through the deletion of Purged, which says why; a Restore of Gone
     * from the History dialog that Gone opened is answered so too, with that dialog the whole Library's, which gives the focus
     * back to the root folder's ⋯ menu.
     *
     * Edge cases:
     *
     * The files of the entry of a deletion are read still once its External folder is gone, as the history outlives it. Between
     * the end of its window and the daily job, the confirmation of its Restore is a 409 that says why, and the Restore says it
     * too.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val library = testContext.repository
    val (gone, purged) = (deleted("Gone"), deleted("Purged"))
    val holder = externalFolders.add(ExternalFolderSpec("Holder", pathOf(gone)))
    val before = testContext.rowsOf(library)
    val naming = externalRoutes.filter(_.names)
    def unknown = UUID.randomUUID.toString

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        // Each answer by its route, so that a failure names the route
        def byRoute(statuses: List[Int]) = naming.map(route => s"${route.method} ${route.path}").zip(statuses)
        def answers(asked: Asked) = byRoute(naming.map(request(at, _, asked).statusCode))

        answers(gone) shouldBe byRoute(naming.map(_.inWindow))
        answers(gone.copy(entryId = unknown)) shouldBe byRoute(naming.map(route => if (route.namesEntry) 404 else route.inWindow))
        answers(Asked(unknown, unknown, unknown)) shouldBe byRoute(naming.map(_ => 404))
        val deletions = historyState(gone.externalFolderId, kinds = Set(ExternalHistoryKind.Deleted))
        Markup.plain(get(at(s"history?${queryOf(deletions)}")).text()) should include(
          "Deleted the folder and removed 1 asset from the Library.")
        Markup.plain(get(at(s"history/files?${F.ENTRY_ID}=${gone.entryId}")).text()) should include("Gone.png")
        testContext.rowsOf(library) shouldBe before

        deletedEarlier(gone.externalFolderId, 31)
        val restoreAsk = List(F.EXTERNAL_FOLDER_ID -> gone.externalFolderId, F.ENTRY_ID -> gone.entryId) ++
          historyState(gone.externalFolderId, all = true)
        val ended = get(at(s"dialogs/restore?${queryOf(restoreAsk)}"))
        (ended.statusCode, ended.text()) shouldBe (409, E.RECOVERY_WINDOW_ENDED)
        textOf(send("PUT", at("restore"), jsonEncoded(restoreAsk))) should include(s"${E.RECOVERY_WINDOW_ENDED}.")
        val fromHolder = historyState(holder.persistedId, all = true)
        val purgeAsk = List(F.EXTERNAL_FOLDER_ID -> purged.externalFolderId, F.ENTRY_ID -> purged.entryId, F.DELETED -> "true")
        val confirmation = get(at(s"dialogs/purge-now?${queryOf(purgeAsk ++ fromHolder)}"))
        confirmation.statusCode shouldBe 200

        externalFolders.endRecoveryWindows()
        val purgeNow = PurgeNowTarget.Deleted(purged.externalFolderId)
        externalFolders.purgeNow(purgeNow, externalFolders.toPurgeNow(purgeNow).bound) should have size 1
        // Each is deleted once the purge queue has taken its asset
        eventually(for (asked <- List(gone, purged)) Try(pathOf(asked)).isFailure shouldBe true)
        for (asked <- List(gone, purged)) answers(asked) shouldBe byRoute(naming.map(_.whenGone))
        val again = get(at(s"dialogs/purge-now?${queryOf(purgeAsk ++ fromHolder)}"))
        (again.statusCode, again.text()) shouldBe (409, E.EXTERNAL_FOLDER_PURGED)

        // Each answer, with what the History dialog shows as it comes back, whose ⋯ trigger it returns to, and the deletion
        val cameBack = List(
          (
            send("PUT", at("purge-now"), jsonEncoded(Markup.hiddenFieldsOf(confirmation.text()))),
            fromHolder,
            holder.folderId,
            purged.entryId),
          (send("PUT", at("restore"), jsonEncoded(restoreAsk)), historyState("", all = true), library.rootFolderId, gone.entryId)
        )
        for ((answer, shows, menuFolderId, deletion) <- cameBack) {
          (answer.statusCode, answer.headers("hx-retarget")) shouldBe (200, List("this"))
          answer.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
          answer.text() should include(s"""data-app-modal-title="${Const.UI.EXTERNAL_HISTORY_DIALOG_TITLE}"""")
          answer.text() should include(s"""data-app-dialog-return-focus="#folderMenuCtrl-$menuFolderId"""")
          historyStateIn(answer.text()) shouldBe shows
          entriesIn(answer.text()).last shouldBe deletion
          answer.text() should include(
            s"""<p id="externalHistoryRefused" class="notice warning" data-app-refusal>${E.EXTERNAL_FOLDER_PURGED}</p>""")
        }
    }
  }

  test("An Admin naming another Library's External folder, deleted or not, or an entry of its history, is answered a 404") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, and a second Library with an External folder whose scans removed the asset of one of its
     * two images and hold on to the other, and another External folder, deleted.
     *
     * Assertions:
     *
     * Through the first Library, every route that names an External folder or an entry of the history is a 404 when it is sent
     * either of the second Library's, with an entry and an asset of it and what its hold shows, as for an External folder that
     * does not exist, and no answer names it. The second Library's rows are unchanged, and the first has no External folder.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val mine = testContext.repository
    val theirs = addLibrary(TestContext.nextRepositoryName(), testContext.user)
    testApp.service.repository.switchContextToRepository(theirs)
    val asks = List(held("Quxtheirs"), deleted("Quxtheirs letters"))
    testApp.service.repository.switchContextToRepository(mine)
    val before = testContext.rowsOf(theirs)
    val naming = externalRoutes.filter(_.names)

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        for (asked <- asks; route <- naming) withClue(s"[${route.method} ${route.path}] of ${asked.externalFolderId}: ") {
          val answer = request(at, route, asked)
          answer.statusCode shouldBe 404
          (answer.text() should not).include("Quxtheirs")
        }
    }

    testContext.rowsOf(theirs) shouldBe before
    externalFolders.all() shouldBe empty
  }

  test("An Admin adds and edits an External folder through the form, either starts a scan, and a refusal is under its field") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the folder "Scans", and a directory on the server with an image.
     *
     * Assertions:
     *
     * The Add form says that the directory will be mirrored read-only and how often it will be scanned. An add with no name and a
     * relative path comes back as the form, with both errors and what was typed, and the first refused field to focus. So do a
     * name that Scans has, and the path of the app's own data. Nothing is added by any of them. A valid add is stored as the
     * Admin's and scanned at once. The Edit form has what is stored, and says that the asset metadata will stay if the directory
     * moved. An edit that gives it another name and another directory is stored, owned by the Admin who edits it, and scanned at
     * once too.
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
        textOf(dialog) should include(
          "Altitude will mirror this directory and its subfolders in read-only mode. Scans will run at startup and every 10 min.")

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
        messageOf(added) shouldBe "External folder NAS photos added"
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
        textOf(edit) should include("If you moved the directory, enter its new path. Asset metadata will be preserved.")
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
        messageOf(put("retry")) shouldBe "Altitude will retry 1 file in Archive when scanning resumes."
        stateOfNotes shouldBe Some(ExternalFileState.Seen)

        val paused = stored(archive).lastScanAt
        messageOf(put("resume")) shouldBe "Archive resumed"
        stored(archive).isPaused shouldBe false
        scannedSince(paused)
        eventually(stateOfNotes shouldBe Some(ExternalFileState.Final))

        Files.writeString(Path.of(archive.path, "more.txt"), "no image either")
        for (_ <- 1 to 2) scan(archive)
        messageOf(put("retry")) shouldBe "Retrying 2 files in Archive"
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
     * While it is available the dialog has its path, when it was scanned and how many files of each kind it has, with the actions
     * Scan now, Pause, Read again and Edit, and names no owner. Paused, it says that no scan will run, offers Resume in place of
     * Pause, and Scan now is disabled. Once the directory is gone it says why it is unavailable, and that the assets will stay.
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
            "2 indexed",
            "1 already in the Library",
            "1 unsupported or unreadable",
            "Scans every 10 min"
          )
        ) textOf(available) should include(words)
        for (action <- List("Scan now", "Pause", "Retry reading", "Edit…"))
          available.text() should include(s">$action</button>")
        for (absent <- List(">Resume</button>", "Remove", " disabled", "New assets belong"))
          (available.text() should not).include(absent)

        externalFolders.pause(archive.persistedId)
        val paused = dialog(archive)
        paused.text() should include(chip(ExternalFolderStatus.Paused))
        textOf(paused) should include("Scanning is paused.")
        paused.text() should include(">Resume</button>")
        (paused.text() should not).include(">Pause</button>")
        (paused.text() should include).regex("""disabled[^>]*>Scan now</button>""")

        externalFolders.resume(archive.persistedId)
        FileUtils.deleteDirectory(dir.toFile)
        scan(archive)
        val unavailable = dialog(archive)
        unavailable.text() should include(chip(ExternalFolderStatus.Unavailable))
        textOf(unavailable) should include("The path does not exist")

        val unscanned = externalFolders.add(ExternalFolderSpec("New", directory().toString))
        textOf(dialog(unscanned)) should include("Not scanned yet")
        (dialog(unscanned).text() should not).include("Retry reading")

        val editor = testContext.persistAdmin()
        testApp.service.user.deactivate(editor.persistedId, owner.persistedId)
        val another = cookiesOf(host, editor)
        val orphaned =
          get(route(host, repoId, s"dialogs/external-folder?${F.EXTERNAL_FOLDER_ID}=${unscanned.persistedId}"), another)
        textOf(orphaned) should include("The owner's account was deactivated.")
        textOf(orphaned) should include("Resuming scanning will transfer ownership of the files to you.")
    }
  }

  /** Puts the asset in an album, gives it an Edit, and a Face of a named Person */
  private def workOn(asset: Asset): Unit = {
    testApp.service.album.addAssetsToNewAlbum(s"Album ${UUID.randomUUID}", Set(asset.persistedId))
    testApp.service.assetEdit.save(asset.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), testContext.user)
    val person = testApp.service.person.addPerson(Person(name = Some(s"Person ${UUID.randomUUID}")))
    testContext.addTestFace(person, asset, TestContext.unitVector(asset.persistedId.hashCode)): Unit
  }

  test("An Admin removes the assets on a Removal hold, told until when they can come back, as they were shown them") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive", on a directory with eight images, and a removal limit
     * of 3 files. The files of four assets are deleted, one of which is in an album, is edited and has a named Person on it, and
     * the scans put them on hold.
     *
     * Assertions:
     *
     * The dialog says how many assets lost their files, that so many at once are never removed unasked, lists the files, and says
     * until when assets that are removed can come back. Its button opens a confirmation that asks whether to remove the four and
     * says until when they can come back, names no field to focus, and sends what was shown. One file is put back before it is
     * confirmed: nothing is removed, and the dialog comes again with the three that are gone now and says why. Confirmed anew,
     * the three are removed, kept as Recoverable assets, the page is told that assets left, and the hold is over.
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
        for (
          words <- List(
            "Original files are missing for 4 assets.",
            "Altitude requires confirmation before it can remove 3 or more files at once.",
            "1.png",
            "4.png")
        ) textOf(held) should include(words)
        textOf(held) should include(
          "If you remove the affected assets now, they can still be recovered if their files become available by " +
            s"${inAWindow()}.")
        held.text() should include(">Remove assets…</button>")

        val confirmation = dialog("remove-gone")
        confirmation.text() should include("""data-app-modal-title="Remove 4 assets"""")
        (confirmation.text() should not).include("autofocus")
        textOf(confirmation) should include(
          "Remove 4 assets from the Library? These assets can be restored if their original files become available by " +
            s"${inAWindow()}.")
        confirmation.text() should include(">Remove assets</button>")
        (textOf(confirmation) should not).include("named person")

        // Back with the time it had, as a file put back by hand has
        Files.copy(away.resolve("4.png"), dir.resolve("4.png"), StandardCopyOption.COPY_ATTRIBUTES): Unit
        val again = remove(shownIn(confirmation))
        (again.statusCode, again.headers("hx-retarget")) shouldBe (200, List("this"))
        again.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
        again.text() should include("""id="externalFolder"""")
        textOf(again) should include("No changes were applied.")
        assets.forall(isLive) shouldBe true

        scan(archive)
        Files.copy(away.resolve("3.png"), dir.resolve("three.png")): Unit
        val partly = remove(shownIn(dialog("remove-gone")))
        (partly.statusCode, partly.headers("hx-retarget")) shouldBe (200, List("this"))
        (messageOf(partly), detailOf(partly)(F.ASSETS_LEFT).bool, detailOf(partly)(F.KEPT).num) shouldBe
          ("2 assets removed from Archive: 1 file stays on hold", true, 1)
        textOf(partly) should include(
          s"2 assets were removed. They can be recovered if their original files become available by ${inAWindow()}.")
        textOf(partly) should include("1 file remains on hold.")
        textOf(partly) should include(s"3.png ${Const.ExternalFolder.KEPT_UNREAD.format("three.png").capitalize}")
        // Kept out of sight, so that no read by ID finds it
        testApp.service.asset.isRecoverable(assets.head.persistedId) shouldBe true
        isLive(assets(2)) shouldBe true

        for (_ <- 1 to 2) scan(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.Available
        val over = dialog("remove-gone")
        over.text() should include("""id="externalFolder"""")
        textOf(over) should include("The hold has ended")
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
     * Of Archive the dialog says that the file of 1 asset is gone, that it is more than half of what there was, and until when an
     * asset that is removed can come back. The confirmation is of 1 asset and says until when it can come back. While Archive is
     * paused the dialog offers no decision and says when there is one, and the removal is a 409 in words, with nothing removed.
     * Resumed, it removes the asset and says so. Of Scans the dialog says that 1 file has another picture, and the confirmation
     * what becomes of its asset. Accepted, the hold is over, and the scan that follows refreshes the asset.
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

        textOf(dialog("external-folder", archive)) should include("1 original file is missing")
        textOf(dialog("external-folder", archive)) should include("More than half of the files are affected")
        textOf(dialog("external-folder", archive)) should include(
          "If you remove the affected assets now, they can still be recovered if their files become available by " +
            s"${inAWindow()}.")
        dialog("external-folder", archive).text() should include(">Remove assets…</button>")
        for ((path, externalFolder) <- List("accept-changes" -> archive, "remove-gone" -> scans)) withClue(s"$path: ") {
          val rest = dialog(path, externalFolder)
          rest.text() should include("""<section class="hold">""")
          textOf(rest) should include("Some changes have been resolved. Review the remaining changes below.")
          (textOf(rest) should not).include("The hold has ended")
        }
        val confirmation = textOf(dialog("remove-gone", archive))
        confirmation should include(
          "Remove 1 asset from the Library? This asset can be restored if its original file becomes available by " +
            s"${inAWindow()}.")

        externalFolders.pause(archive.persistedId)
        textOf(dialog("external-folder", archive)) should include("Resume scanning to decide how to handle these changes.")
        (dialog("external-folder", archive).text() should include).regex("""disabled>Remove assets…</button>""")
        val refused = decide("remove-gone", archive)
        (refused.statusCode, refused.text()) shouldBe (409, E.EXTERNAL_FOLDER_PAUSED)
        testApp.service.asset.getById(asset.persistedId).isRecycled shouldBe false
        externalFolders.resume(archive.persistedId)
        val removed = decide("remove-gone", archive)
        removed.headers.get("hx-retarget") shouldBe None
        (messageOf(removed), detailOf(removed)(F.ASSETS_LEFT).bool) shouldBe ("1 asset removed from Archive", true)

        textOf(dialog("external-folder", scans)) should include("1 file now contains a different image from the original")
        dialog("external-folder", scans).text() should include(">Accept changed files…</button>")
        val acceptance = textOf(dialog("accept-changes", scans))
        acceptance should include("Replace the image in 1 asset with the new image from its file?")
        acceptance should include("Altitude will detect Faces again")
        acceptance should include("1 named person is currently tagged in this asset")
        messageOf(decide("accept-changes", scans)) shouldBe "Accepted 1 changed file in Scans"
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
          "More than half of the original asset files are affected, including 1 asset removed in the previous 24 hours. " +
            "Altitude requires your confirmation before proceeding.")

        limit(3)
        words should include(
          "Altitude requires confirmation before it can remove 3 or more files at once, including 1 file removed in the " +
            "previous 24 hours.")
        for (n <- 4 to 5) image(dir, s"$n.png", size = 80 + n)
        for (_ <- 1 to 2) scan(archive)
        words should include("Altitude requires confirmation before it can remove or replace 3 or more files at once")

        limit(50)
        Files.copy(away, dir.resolve("3.png"), StandardCopyOption.COPY_ATTRIBUTES)
        image(dir, "2.png", size = 99)
        for (_ <- 1 to 2) scan(archive)
        words should include("3 files now contain different images")
        words should include(
          "More than half of the original asset files are affected. Altitude requires your confirmation before proceeding.")
        (words should not).include("in the previous 24 hours")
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
        words should include("Altitude requires confirmation before it can remove or replace 3 or more files at once")

        val shown = externalFolders.removalHold(archive.persistedId).get.bound
        messageOf(send("PUT", route(host, repoId, "accept-changes"), named(archive.persistedId, F.SHOWN -> shown))) shouldBe
          "Accepted 2 changed files in Archive"
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        words should include("1 original file is missing")
        // The scan that follows the decision finds that
        eventually(
          words should include(
            "This file no longer meets the threshold for confirmation, but it remains on hold until you decide."))
        (words should not).include("may have been renamed")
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
     * The dialog offers to accept the changed files. The confirmation asks whether to make 1 asset anew, says that 1 named person
     * is on it, and that the asset of the copy will stay as it was.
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
        dialog("external-folder").text() should include(">Accept changed files…</button>")
        val acceptance = textOf(dialog("accept-changes"))
        acceptance should include("Replace the image in 1 asset with the new image from its file")
        acceptance should include("1 named person is currently tagged in this asset")
        acceptance should include("1 file is a duplicate. Its asset will remain unchanged.")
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
     * The Delete dialog asks whether to delete it, says that its 3 assets will leave the Library, what people made of them, until
     * when a Restore from the External folder history can bring it back, after which they will be purged, that no Watch folder
     * will delete imported files meanwhile while its drive is away unless it is purged now, and that the files in the directory
     * will not be touched, and leaves the initial focus on its close control. The delete says how many went and tells the page
     * that assets left. The folder tree has no folder of it at once, and the files are as they were.
     *
     * Edge cases:
     *
     * Of one with no asset it says so, and until when it can be restored.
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
        textOf(confirmation) should include("Delete Archive? This will remove 3 assets from the Library.")
        textOf(confirmation) should include(
          "Of these assets, 1 belongs to an album and 1 has an Edit. 1 named person is tagged in them.")
        textOf(confirmation) should include(
          s"You can restore this folder and its assets from the External folder history until ${inAWindow()}. After that, the " +
            "assets will be permanently deleted.")
        textOf(confirmation) should include(
          "If the drive is disconnected, Watch folders will keep imported files on the server while this folder remains " +
            "recoverable. To end this restriction sooner, select Purge now in the External folder history.")
        textOf(confirmation) should include(s"The original files at ${archive.path} will remain untouched.")
        textOf(dialog(empty)) should include(
          s"Delete Empty? It has no assets. You can restore it from the External folder history until ${inAWindow()}.")

        tree should include(archive.persistedId)
        val deleted = delete(archive)
        (messageOf(deleted), detailOf(deleted)(F.ASSETS_LEFT).bool) shouldBe ("Archive deleted, with its 3 assets", true)
        (tree should not).include(archive.persistedId)
        Files.readAllBytes(Path.of(archive.path, "a.png")).toList shouldBe bytes
        messageOf(delete(empty)) shouldBe "Empty deleted"
        detailOf(delete(externalFolders.add(ExternalFolderSpec("Empty", empty.path)))).value.contains(F.ASSETS_LEFT) shouldBe true
    }
  }

  // -- Its history -------------------------------------------------------------------------------------------------------------

  /** The newest entry of the kind of the External folder's history, as the service reads it */
  private def lastEntryOf(externalFolder: ExternalFolder, kind: ExternalHistoryKind): ExternalHistoryEntry =
    externalFolders
      .history(ExternalHistoryFilter.all(Some(externalFolder.persistedId)), before = None)
      .entries
      .map(_.entry)
      .find(_.kind == kind)
      .get

  /** What became of each file of the entry, by its path */
  private def fatesOf(entry: ExternalHistoryEntry): Map[String, ExternalHistoryFate] =
    externalFolders.entryFiles(entry.persistedId).files.map(shown => shown.file.relPath -> shown.fate).toMap

  /** The entries of the history that a page has, by their IDs in their order, and how many files of an entry */
  private def entriesIn(page: String): List[String] =
    """data-app-history-entry="([^"]+)"""".r.findAllMatchIn(page).map(_.group(1)).toList
  private def filesIn(page: String): Int = """<li class="[a-z]+" tabindex="-1">""".r.findAllMatchIn(page).size

  /**
   * Whether the page has, in "All", an entry of the External folder of this name and path, deleted now or not, that says what
   * changed: its folder line, with when and who, then the words
   */
  private def hasEntry(page: String, name: String, path: String, what: String, isDeleted: Boolean = false): Boolean = {
    val deleted = if (isDeleted) " Deleted" else ""
    s"${Pattern.quote(s"$name $path$deleted")} [^·]+ · by [^·]*?${Pattern.quote(s" $what")}".r
      .findFirstIn(Markup.plain(page))
      .isDefined
  }

  /** The URL of the "Show more" of a page, as its script asks it */
  private def moreIn(page: String, attribute: String): Option[String] =
    s"""$attribute="([^"]+)"""".r.findFirstMatchIn(page).map(_.group(1).replace("&amp;", "&"))

  /** Each side of a History dialog's toggle, by its words, and whether it is pressed */
  private def scopeIn(dialog: String): List[(String, Boolean)] =
    """<button type="button" aria-pressed="(true|false)" data-app-history-all="[^"]*">([^<]*)</button>""".r
      .findAllMatchIn(dialog)
      .map(side => side.group(2) -> side.group(1).toBoolean)
      .toList

  /** A Changes chip of a History dialog: its words, the kinds it keeps by their `dbValue`s, whether it is on and is disabled */
  private case class Chip(label: String, kinds: List[String], isOn: Boolean, isDisabled: Boolean)

  private def chipsIn(dialog: String): List[Chip] =
    """<label><input type="checkbox" data-app-history-kinds="([^"]*)"( checked)?( disabled)?><span class="name"[^>]*>([^<]*)</span></label>""".r
      .findAllMatchIn(dialog)
      .map(chip => Chip(chip.group(4), chip.group(1).split(" ").toList, chip.group(2) != null, chip.group(3) != null))
      .toList

  /** The first and the last day of a History dialog's date field, each empty where it is open */
  private def datesIn(dialog: String): (String, String) = {
    def day(name: String) = s"""<input type="hidden" name="$name" value="([^"]*)"""".r.findFirstMatchIn(dialog).get.group(1)
    (day(F.FROM), day(F.TO))
  }

  test(
    "The External folder dialog has no history but a History, which opens it on its side, with an entry's files 50 at a time") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folders "Archive" and "Other". Archive's history has a scan's removal of
     * 51 files with no asset, half an hour ago, and then a pause by an Admin; Other's has a pause, after both.
     *
     * Assertions:
     *
     * The dialog of Archive shows no history and no entry, and its band is Scan now, Pause, History and Edit…. History asks for
     * the History dialog of Archive in the dialog's place, which answers with Archive's entries alone, the pause first, with who
     * made each. The removal opens to its first 50 files by their paths, each with what became of it and why, and a "Show more"
     * that asks for the page after the last of them, which has the one file left and no "Show more".
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = externalFolders.add(ExternalFolderSpec("Archive", directory().toString))
    val other = externalFolders.add(ExternalFolderSpec("Other", directory().toString))
    val admin = AccountSnapshot(BaseDao.genId, "Ada Admin", "ada", "ada@example.com")
    def ago(minutes: Int) = Some(Util.utcNow.minusMinutes(minutes).toLocalDateTime)
    def entryOf(of: ExternalFolder, name: String, kind: ExternalHistoryKind, minutes: Int, actor: Option[AccountSnapshot]) =
      ExternalHistoryEntry(Some(BaseDao.genId), of.persistedId, name, of.path, kind, actor, createdAt = ago(minutes))
    val removal = entryOf(archive, "Archive", ExternalHistoryKind.Removed, 30, actor = None)
    val pause = entryOf(archive, "Archive", ExternalHistoryKind.Paused, 20, Some(admin))
    val othersPause = entryOf(other, "Other", ExternalHistoryKind.Paused, 10, Some(admin))
    val missed = ExternalHistoryReason.of(ExternalHistoryCause.Missed(ago(40).get))
    val files = (1 to 51).map {
      n => ExternalHistoryFile(Some(BaseDao.genId), removal.persistedId, f"photo-$n%02d.png", reason = Some(missed))
    }
    testApp.txManager.withTransaction {
      testApp.DAO.externalHistory.add(removal)
      testApp.DAO.externalHistory.addFiles(files)
      List(pause, othersPause).foreach(testApp.DAO.externalHistory.add)
    }

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        val dialog = get(at(s"dialogs/external-folder?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}")).text()
        (dialog should not).include("""id="externalHistory"""")
        entriesIn(dialog) shouldBe empty
        val band = dialog.substring(dialog.lastIndexOf("""<div class="actions">"""))
        """>([^<]+)</button>""".r.findAllMatchIn(band).map(_.group(1)).toList shouldBe
          List("Scan now", "Pause", "History", "Edit…")

        val history = """<button [^>]*hx-get="([^"]+)" hx-vals='([^']+)' hx-target="#modalContent"[^>]*>History</button>""".r
          .findFirstMatchIn(band)
          .get
        history.group(1) shouldBe s"/htmx/external-folders/r/$repoId/dialogs/history"
        val vals = ujson.read(history.group(2).replace("&quot;", "\"")).obj.toList.map((field, value) => field -> value.str)
        vals shouldBe List(F.EXTERNAL_FOLDER_ID -> archive.persistedId)
        val opened = get(s"$host${history.group(1)}?${queryOf(vals)}").text()
        opened should include(s"""data-app-modal-title="${Const.UI.EXTERNAL_HISTORY_DIALOG_TITLE}"""")
        entriesIn(opened) shouldBe List(pause.persistedId, removal.persistedId)
        Markup.plain(opened) should include("Paused.")
        Markup.plain(opened) should include("by Ada Admin")
        Markup.plain(opened) should include("Removed 51 assets because their original files were missing.")
        Markup.plain(opened) should include("by a scan")

        val firstPage = get(s"$host${moreIn(opened, "data-app-files-url").get}").text()
        filesIn(firstPage) shouldBe 50
        Markup.plain(firstPage) should include("photo-01.png No asset Scans could no longer find this file from")
        (firstPage should not).include("photo-51.png")
        val next = moreIn(firstPage, "data-app-more-files").get
        next should include(s"${F.AFTER_ID}=${files(49).persistedId}")

        val lastPage = get(s"$host$next").text()
        (filesIn(lastPage), Markup.plain(lastPage).contains("photo-51.png No asset")) shouldBe (1, true)
        moreIn(lastPage, "data-app-more-files") shouldBe None
    }
  }

  test("An Admin purges now what an entry of the history keeps recoverable, once asked about how many and told until when") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folders "Archive", on a directory with five images, and "Other", and a
     * removal limit of 10 files. The files of two assets are deleted, one of which is in an album, is edited and has a named
     * Person on it, and the scans remove the assets, which are Recoverable assets then. Archive was paused a minute before the
     * removal, and after it Other was paused and Archive resumed. The History dialog opened from Archive shows the whole
     * Library's removals, pauses and Purges now from yesterday to today.
     *
     * Assertions:
     *
     * Each of the removal's files can come back until the end of its window, with a Purge now of its own asset, and the first
     * page has one of both. The confirmation of both, asked with what the dialog shows, asks whether to purge how many and says
     * until when they can be restored, names no field to focus, and sends what was shown and what the dialog shows. Sent with
     * what was shown of the one asset alone, nothing is purged, and the History dialog comes back as it was, read from the newest
     * entry that it keeps through the removal: Other's pause, then the removal, with why in the removal's entry, over its files,
     * whose control has the focus and names why as its description, and a "Show more" of the same filter after the removal.
     * Confirmed for the one asset, it alone is purged, the page is told so, and the History dialog comes back so again, with the
     * Purge now first and the removal open and focused.
     *
     * Edge cases:
     *
     * The pause before the removal is not shown, nor the resume after it, which the dialog leaves out. The confirmation of what
     * was purged already is a 409 that says why, and leaves the dialog as it is.
     */
    limit(10)
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", (1 to 5).map(n => s"$n.png")*)
    val other = externalFolders.add(ExternalFolderSpec("Other", directory().toString))
    val (one, two) = (assetAt(archive, "1.png"), assetAt(archive, "2.png"))
    workOn(one)
    lose(archive, "1.png", "2.png")
    val removal = lastEntryOf(archive, ExternalHistoryKind.Removed)
    fatesOf(removal).values.forall(_.isRecoverable) shouldBe true
    val removedAt = removal.createdAt.get
    def entryOf(of: ExternalFolder, name: String, kind: ExternalHistoryKind, at: LocalDateTime) =
      ExternalHistoryEntry(Some(BaseDao.genId), of.persistedId, name, of.path, kind, createdAt = Some(at))
    val before = entryOf(archive, "Archive", ExternalHistoryKind.Paused, removedAt.minusMinutes(1))
    val after = entryOf(other, "Other", ExternalHistoryKind.Paused, removedAt.plusNanos(1000000))
    val leftOut = entryOf(archive, "Archive", ExternalHistoryKind.Resumed, removedAt.plusNanos(2000000))
    testApp.txManager.withTransaction(List(before, after, leftOut).foreach(testApp.DAO.externalHistory.add))
    val today = LocalDate.now(ZoneId.systemDefault)
    val shows = historyState(
      archive.persistedId,
      all = true,
      kinds = Set(ExternalHistoryKind.Removed, ExternalHistoryKind.Paused, ExternalHistoryKind.PurgedNow),
      from = Some(today.minusDays(1)),
      to = Some(today)
    )

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        def confirmation(assetId: Option[String]) = get(
          at(s"dialogs/purge-now?${queryOf(List(F.EXTERNAL_FOLDER_ID -> archive.persistedId, F.ENTRY_ID -> removal.persistedId) ++
              assetId.map(Api.Field.ASSET_ID -> _) ++ shows)}"))
        def shownIn(confirmation: requests.Response): String = Markup.hiddenFieldsOf(confirmation.text()).toMap.apply(F.SHOWN)
        // The confirmation's form as it sends itself, with what was shown in another
        def purge(confirmation: requests.Response, shown: String) = send(
          "PUT",
          at("purge-now"),
          jsonEncoded(
            Markup.hiddenFieldsOf(confirmation.text()).map((field, value) => field -> (if (field == F.SHOWN) shown else value)))
        )
        // The History dialog as it came back, as it was: through the removal, open and focused, and from after it on request
        def cameBackThroughRemoval(answer: requests.Response, newer: List[String]) = {
          answer.text() should include(s"""data-app-modal-title="${Const.UI.EXTERNAL_HISTORY_DIALOG_TITLE}"""")
          historyStateIn(answer.text()) shouldBe shows
          entriesIn(answer.text()) shouldBe newer :+ removal.persistedId
          answer.text() should include(
            s"""data-app-dialog-autofocus-selector="#${Const.ExternalHistory.filesId(removal.persistedId)}"""")
          s"""<details data-app-files-url="[^"]+${removal.persistedId}" open""".r.findFirstIn(answer.text()) should not be empty
          moreIn(answer.text(), "data-app-more-entries") shouldBe Some(
            s"/htmx/external-folders/r/$repoId/history?${queryOf(shows)}&${F.BEFORE_AT}=" +
              s"${URLEncoder.encode(removedAt.toString, StandardCharsets.UTF_8)}&${F.BEFORE_ID}=${removal.persistedId}")
        }

        val files = get(at(s"history/files?${F.ENTRY_ID}=${removal.persistedId}")).text()
        for (path <- List("1.png", "2.png")) Markup.plain(files) should include(s"$path Recoverable until")
        for (asset <- List(one, two)) files should include(s"&quot;${Api.Field.ASSET_ID}&quot;:&quot;${asset.persistedId}&quot;")
        files should include("""class="purge-all"""")

        val both = confirmation(None)
        both.text() should include("""data-app-modal-title="Purge now"""")
        both.text() should include(s"""data-app-dialog-return-focus="#folderMenuCtrl-${archive.folderId}"""")
        (both.text() should not).include("autofocus")
        textOf(both) should include("Permanently delete 2 assets now?")
        textOf(both) should include(
          "Each asset can still be recovered if its original file becomes available within its Recovery window. The last " +
            "Recovery window ends on")
        (textOf(both) should not).include("named person")
        both.text() should include(">Purge now</button>")
        Markup.hiddenFieldsOf(both.text()).filterNot((field, _) => field == F.SHOWN) shouldBe
          List(F.EXTERNAL_FOLDER_ID -> archive.persistedId, F.ENTRY_ID -> removal.persistedId) ++ shows

        val stale = purge(both, shownIn(confirmation(Some(one.persistedId))))
        (stale.statusCode, stale.headers("hx-retarget")) shouldBe (200, List("this"))
        stale.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
        cameBackThroughRemoval(stale, newer = List(after.persistedId))
        textOf(stale) should include("Nothing was purged.")
        // By which the page finds the words where the dialog has closed by then
        "data-app-refusal>[^<]+Nothing was purged".r.findFirstIn(stale.text()) should not be empty
        val filesControl = Const.ExternalHistory.filesId(removal.persistedId)
        stale.text() should include(s"""<summary id="$filesControl" aria-describedby="externalHistoryRefused">""")
        val entryAt = stale.text().indexOf(Const.ExternalHistory.entryElementId(removal.persistedId))
        (entryAt >= 0 && stale.text().indexOf("externalHistoryRefused") > entryAt) shouldBe true
        fatesOf(removal).values.forall(_.isRecoverable) shouldBe true

        val oneOnly = confirmation(Some(one.persistedId))
        val purged = purge(oneOnly, shownIn(oneOnly))
        (purged.statusCode, messageOf(purged), detailOf(purged)(F.ASSETS_LEFT).bool) shouldBe
          (200, "Permanently deleted 1 asset from Archive", false)
        val purgedNow = lastEntryOf(archive, ExternalHistoryKind.PurgedNow)
        cameBackThroughRemoval(purged, newer = List(purgedNow.persistedId, after.persistedId))
        hasEntry(purged.text(), "Archive", archive.path, "Manually purged 1 asset.") shouldBe true
        fatesOf(removal)("1.png") shouldBe a[ExternalHistoryFate.PurgedNow]
        fatesOf(removal)("2.png").isRecoverable shouldBe true

        val over = confirmation(Some(one.persistedId))
        (over.statusCode, over.text()) shouldBe
          (409, "These assets have already been recovered or permanently deleted.")
    }
  }

  // -- The Library's history, and Restore -----------------------------------------------------------------------------------------

  /** The entry of the External folder's deletion that stands, as the Library's history reads it */
  private def deletionOf(externalFolder: ExternalFolder): ExternalHistoryEntry =
    externalFolders
      .history(ExternalHistoryFilter.all(None), before = None)
      .entries
      .map(_.entry)
      .find(entry => entry.kind == ExternalHistoryKind.Deleted && entry.externalFolderId == externalFolder.persistedId)
      .get

  /**
   * Has the External folder deleted so many days earlier than it was, and its Recoverable assets removed so much earlier, as
   * their Recovery windows count, on SQLite as these run
   */
  private def deletedEarlier(externalFolderId: String, days: Int): Unit = testApp.txManager.withTransaction {
    def earlier(column: String) = s"$column = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', $column, '-$days days'), '0'), '.')"
    val runner = new QueryRunner()
    runner.update(
      RequestContext.getConn,
      s"UPDATE external_folder SET ${earlier("removed_at")} WHERE id = ?",
      externalFolderId): Unit
    runner.update(
      RequestContext.getConn,
      s"UPDATE asset SET ${earlier("recycled_at")} WHERE external_folder_id = ? AND is_recoverable = TRUE",
      externalFolderId): Unit
  }

  test(
    "The History dialog of the root folder lists every External folder's entries with no toggle, and a deleted one's Restore") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive", paused and resumed 11 times by the Admin; "Gone", with
     * an image, deleted; and "Old", with none, deleted 31 days ago, whose purge is not done yet.
     *
     * Assertions:
     *
     * The History dialog opened from Archive returns the focus to Archive's menu. Opened from the root folder's ⋯ menu, with no
     * External folder, it has no toggle, returns the focus to the root folder's menu, and carries the whole Library's history of
     * every kind on any day, which a read in "All" from Archive's History dialog has too. It shows all 24 entries, fewer than a
     * page, the last change first, each naming its External folder and its path as they were, Gone's and Old's as deleted now, then
     * when and by whom, then what changed, and no "Show more". The deletion of
     * "Gone" says until when it can be restored, with its Restore and its Purge now, which ask for their confirmations of the
     * deleted External folder through the entry of its deletion, with what the dialog shows, which the list carries; the
     * confirmation of its Restore, so asked, returns the focus to the root folder's menu too. The deletion of "Old" says that it
     * can no longer be restored, and offers neither.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = externalFolders.add(ExternalFolderSpec("Archive", directory().toString))
    for (_ <- 1 to 11) { externalFolders.pause(archive.persistedId); externalFolders.resume(archive.persistedId) }
    val gone = withImages("Gone", "a.png")
    externalFolders.remove(gone.persistedId) shouldBe 1
    val old = externalFolders.add(ExternalFolderSpec("Old", directory().toString))
    externalFolders.remove(old.persistedId) shouldBe 0
    deletedEarlier(old.persistedId, 31)
    val (goneDeletion, oldDeletion) = (deletionOf(gone), deletionOf(old))

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        val returnsTo = (folderId: String) => s"""data-app-dialog-return-focus="#folderMenuCtrl-$folderId""""
        get(at(s"dialogs/history?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}")).text() should include(
          returnsTo(archive.folderId))
        val toRoot = returnsTo(testContext.repository.rootFolderId)
        val dialog = get(at("dialogs/history")).text()
        dialog should include(s"""data-app-modal-title="${Const.UI.EXTERNAL_HISTORY_DIALOG_TITLE}"""")
        dialog should include(toRoot)
        scopeIn(dialog) shouldBe empty
        val ofAll = historyState("", all = true)
        historyStateIn(dialog) shouldBe ofAll
        entriesIn(get(at(s"history?${queryOf(historyState(archive.persistedId, all = true))}")).text()) shouldBe entriesIn(dialog)
        entriesIn(dialog) should have size 24
        entriesIn(dialog).take(2) shouldBe List(oldDeletion.persistedId, goneDeletion.persistedId)
        hasEntry(dialog, "Old", old.path, "Deleted the folder. It had no assets.", isDeleted = true) shouldBe true
        hasEntry(
          dialog,
          "Gone",
          gone.path,
          "Deleted the folder and removed 1 asset from the Library.",
          isDeleted = true) shouldBe true
        hasEntry(dialog, "Archive", archive.path, "Resumed.") shouldBe true
        hasEntry(dialog, "Archive", archive.path, "Paused.") shouldBe true
        moreIn(dialog, "data-app-more-entries") shouldBe None

        def confirmations(entry: ExternalHistoryEntry): List[String] =
          s"""(?s)id="${Const.ExternalHistory.entryElementId(entry.persistedId)}".*?</li>""".r
            .findFirstIn(dialog)
            .toList
            .flatMap("""data-app-confirm-url="([^"]+)" data-app-confirm='([^']+)'""".r.findAllMatchIn(_))
            .map(found => s"${found.group(1)} ${found.group(2).replace("&quot;", "\"")}")
        val named = s""""${F.EXTERNAL_FOLDER_ID}":"${gone.persistedId}","${F.ENTRY_ID}":"${goneDeletion.persistedId}""""
        confirmations(goneDeletion) shouldBe List(
          s"/htmx/external-folders/r/$repoId/dialogs/restore {$named}",
          s"""/htmx/external-folders/r/$repoId/dialogs/purge-now {$named,"${F.DELETED}":"true"}"""
        )
        Markup.plain(dialog) should include("It can be restored until")
        val restoreAsk = List(F.EXTERNAL_FOLDER_ID -> gone.persistedId, F.ENTRY_ID -> goneDeletion.persistedId) ++ ofAll
        get(at(s"dialogs/restore?${queryOf(restoreAsk)}")).text() should include(toRoot)
        confirmations(oldDeletion) shouldBe empty
        Markup.plain(dialog) should include("Its Recovery window ended on")
    }
  }

  test("History opens on its External folder's side, is read by kinds, days and a cursor, 500 at a time; a bad read is a 400") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folders "Archive" and "Other". Archive was paused and resumed 501 times
     * in the last minutes, became unavailable after that, and was paused ten days ago too; Other became available again after all
     * of them.
     *
     * Assertions:
     *
     * The History dialog opened from Archive is on its side, of every kind and on any day: its toggle offers "All" and "Archive
     * only", the latter pressed; its eight Changes chips are all on, none disabled, and keep every kind between them, each in one
     * chip alone; its date field is empty. It shows Archive's newest 500 entries, newest first, none of them Other's, with a
     * "Show more" of Archive that names every kind and no day. One opened from no UUID is a 400. Archive's history of pauses and
     * resumes from yesterday to today, by the server's time zone, is its newest 500 of them, newest first, none naming its
     * External folder, and a "Show more" that asks for the same with the cursor of the last one shown, which answers the one left
     * and no "Show more". The whole Library's history of availability, as Archive's History dialog reads it in "All", has Other's
     * entry, then Archive's, each naming its External folder. That of pauses until five days ago has the pause of ten days ago
     * alone, and Archive's of deletions has none, which it says. A read is a 400 that says why, as a table: an unknown kind, no
     * kind, a reversed range, a day that the calendar does not have, half a cursor either way, and a cursor at no time.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = externalFolders.add(ExternalFolderSpec("Archive", directory().toString))
    val other = externalFolders.add(ExternalFolderSpec("Other", directory().toString))
    val now = Util.utcNow.toLocalDateTime.withNano(0)
    def entryOf(of: ExternalFolder, name: String, kind: ExternalHistoryKind, at: LocalDateTime) =
      ExternalHistoryEntry(Some(BaseDao.genId), of.persistedId, name, of.path, kind, createdAt = Some(at))
    val changes = (1 to 501).map {
      n =>
        val kind = if (n % 2 == 1) ExternalHistoryKind.Resumed else ExternalHistoryKind.Paused
        entryOf(archive, "Archive", kind, now.minusSeconds(n + 10))
    }
    val unavailable = entryOf(archive, "Archive", ExternalHistoryKind.Unavailable, now.minusSeconds(5))
    val available = entryOf(other, "Other", ExternalHistoryKind.Available, now.minusSeconds(3))
    val earlier = entryOf(archive, "Archive", ExternalHistoryKind.Paused, now.minusDays(10))
    testApp.txManager.withTransaction {
      (changes :+ unavailable :+ available :+ earlier).foreach(testApp.DAO.externalHistory.add)
    }
    val today = LocalDate.now(ZoneId.systemDefault)
    val archiveOnly = s"${F.HISTORY_FOLDER_ID}=${archive.persistedId}"

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        val dialog = get(at(s"dialogs/history?${F.EXTERNAL_FOLDER_ID}=${archive.persistedId}")).text()
        scopeIn(dialog) shouldBe List("All" -> false, "Archive only" -> true)
        val chips = chipsIn(dialog)
        chips.map(_.label) shouldBe
          List("Removals", "Removal holds", "Path edits", "Pauses", "Availability", "Deletions", "Returns", "Purges")
        chips.filterNot(chip => chip.isOn && !chip.isDisabled) shouldBe empty
        chips.flatMap(_.kinds).sorted shouldBe ExternalHistoryKind.values.map(_.dbValue).toList.sorted
        datesIn(dialog) shouldBe ("", "")
        entriesIn(dialog) shouldBe (unavailable +: changes.take(499)).map(_.persistedId)
        val ofDialog = moreIn(dialog, "data-app-more-entries").get
        ofDialog should include(archiveOnly)
        for (kind <- ExternalHistoryKind.values) ofDialog should include(s"${F.KIND}=${kind.dbValue}&")
        (ofDialog should not).include(s"&${F.FROM}=")
        (ofDialog should not).include(s"&${F.TO}=")
        get(at(s"dialogs/history?${F.EXTERNAL_FOLDER_ID}=archive")).statusCode shouldBe 400

        val pauses = s"$archiveOnly&${F.KIND}=paused&${F.KIND}=resumed&${F.FROM}=${today.minusDays(1)}&${F.TO}=$today"
        val first = get(at(s"history?$pauses")).text()
        entriesIn(first) shouldBe changes.take(500).map(_.persistedId)
        (Markup.plain(first) should not).include(s"Archive ${archive.path}")
        val more = moreIn(first, "data-app-more-entries").get
        for (asked <- pauses.split("&"))
          more should include(asked)
        more should include(s"${F.BEFORE_ID}=${changes(499).persistedId}")
        val next = get(s"$host$more").text()
        entriesIn(next) shouldBe List(changes(500).persistedId)
        moreIn(next, "data-app-more-entries") shouldBe None

        val availability = get(at(s"history?$archiveOnly&${F.ALL}=true&${F.KIND}=available&${F.KIND}=unavailable")).text()
        entriesIn(availability) shouldBe List(available.persistedId, unavailable.persistedId)
        hasEntry(availability, "Other", other.path, "Available again.") shouldBe true
        hasEntry(availability, "Archive", archive.path, "Unavailable.") shouldBe true

        entriesIn(get(at(s"history?$archiveOnly&${F.ALL}=true&${F.KIND}=paused&${F.TO}=${today.minusDays(5)}")).text()) shouldBe
          List(earlier.persistedId)
        val deletions = get(at(s"history?$archiveOnly&${F.KIND}=deleted&${F.KIND}=restored")).text()
        entriesIn(deletions) shouldBe empty
        Markup.plain(deletions) should include("No entries match.")

        val time = "2024-06-01T10:15:30.123456"
        val id = UUID.randomUUID.toString
        val halfCursor = s"${F.BEFORE_AT} and ${F.BEFORE_ID} are given together or not at all"
        val refusals = List(
          s"${F.KIND}=paused&${F.KIND}=gone" -> s"Unknown ${F.KIND} value",
          "" -> s"A read of the history names one ${F.KIND} or more",
          s"${F.KIND}=paused&${F.FROM}=2024-06-02&${F.TO}=2024-06-01" ->
            s"Invalid ${F.FROM} and ${F.TO}: A date range's first day must not be after its last",
          s"${F.KIND}=paused&${F.FROM}=2024-02-30" -> s"${F.FROM} must be a date, as 2024-06-01",
          s"${F.KIND}=paused&${F.BEFORE_AT}=$time" -> halfCursor,
          s"${F.KIND}=paused&${F.BEFORE_ID}=$id" -> halfCursor,
          s"${F.KIND}=paused&${F.BEFORE_AT}=yesterday&${F.BEFORE_ID}=$id" -> s"${F.BEFORE_AT} must be a time, as $time"
        )
        for ((query, why) <- refusals) withClue(s"[$query]: ") {
          val refused = get(at(s"history?$archiveOnly&$query"))
          (refused.statusCode, refused.text()) shouldBe (400, why)
        }
    }
  }

  test("An Admin restores a deleted External folder, told what comes back, and then which assets have the contents of the rest") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folders "Home"; "Archive" of three images, deleted; and "Empty", with
     * none, deleted after it, the entry of whose deletion is pruned. Then an upload has the content of one of Archive's images.
     * Home was paused a minute before Archive's deletion, and paused and resumed after it. The History dialog opened from Home
     * shows the whole Library's deletions and pauses from yesterday to today.
     *
     * Assertions:
     *
     * The confirmation of Archive's Restore, asked through the entry of its deletion with what the dialog shows, asks whether to
     * restore it with the three assets that come back with it, and says neither that a scan follows nor until when, names no
     * field to focus, returns the focus to Home's menu, and sends the External folder, the entry and what the dialog shows.
     * Confirmed, the External folder is in the Library again with two of its assets, the page is told so, to read the folders
     * again and, as assets came back, the results, and the History dialog comes back as it was, its date field from yesterday to
     * today, read from the newest entry that it keeps through the deletion: Home's pause after it, then the deletion, and a "Show
     * more" of the same filter after it. It opens with what came of the Restore, which has the focus: the two that came back,
     * that a scan will catch up, and the file of the one that will stay a Recoverable asset, with a link to the upload, which has
     * its content.
     *
     * Edge cases:
     *
     * The entries of the Restores are not shown, as the dialog leaves them out, nor Home's pause before the deletion, nor its
     * resume. Empty's Restore, whose deletion's entry is gone, comes back to the first page of the same filter, with what came of
     * it first and focused.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val home = externalFolders.add(ExternalFolderSpec("Home", directory().toString))
    val archive = withImages("Archive", "1.png", "2.png", "3.png")
    externalFolders.remove(archive.persistedId) shouldBe 3
    val deletion = deletionOf(archive)
    val deletedAt = deletion.createdAt.get
    def entryOf(kind: ExternalHistoryKind, at: LocalDateTime) =
      ExternalHistoryEntry(Some(BaseDao.genId), home.persistedId, "Home", home.path, kind, createdAt = Some(at))
    val before = entryOf(ExternalHistoryKind.Paused, deletedAt.minusMinutes(1))
    val after = entryOf(ExternalHistoryKind.Paused, deletedAt.plusNanos(1000000))
    val leftOut = entryOf(ExternalHistoryKind.Resumed, deletedAt.plusNanos(2000000))
    testApp.txManager.withTransaction(List(before, after, leftOut).foreach(testApp.DAO.externalHistory.add))
    val empty = externalFolders.add(ExternalFolderSpec("Empty", directory().toString))
    externalFolders.remove(empty.persistedId) shouldBe 0
    val pruned = deletionOf(empty)
    testApp.txManager.withTransaction {
      new QueryRunner().update(RequestContext.getConn, "DELETE FROM external_history WHERE id = ?", pruned.persistedId): Unit
    }
    val upload = testContext.insertAsset(
      testContext.makeAsset(user = Some(testContext.user)).copy(checksum = Sha256.hex(Path.of(archive.path, "1.png"))))
    val today = LocalDate.now(ZoneId.systemDefault)
    val shows = historyState(
      home.persistedId,
      all = true,
      kinds = Set(ExternalHistoryKind.Deleted, ExternalHistoryKind.Paused),
      from = Some(today.minusDays(1)),
      to = Some(today))

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        def confirmation(externalFolder: ExternalFolder, entryId: String) = get(at(
          s"dialogs/restore?${queryOf(List(F.EXTERNAL_FOLDER_ID -> externalFolder.persistedId, F.ENTRY_ID -> entryId) ++ shows)}"))
        // Confirmed as its form sends itself, and answered with the History dialog as it was, opening with what came of it
        def restore(confirmation: requests.Response): requests.Response = {
          val restored = send("PUT", at("restore"), jsonEncoded(Markup.hiddenFieldsOf(confirmation.text())))
          (restored.statusCode, restored.headers("hx-retarget")) shouldBe (200, List("this"))
          restored.text() should include(s"""data-app-modal-title="${Const.UI.EXTERNAL_HISTORY_DIALOG_TITLE}"""")
          restored.text() should include("""data-app-dialog-autofocus-selector="#externalRestored"""")
          historyStateIn(restored.text()) shouldBe shows
          restored
        }

        val asked = confirmation(archive, deletion.persistedId)
        asked.statusCode shouldBe 200
        asked.text() should include(s"""data-app-modal-title="Restore Archive"""")
        asked.text() should include(s"""data-app-dialog-return-focus="#folderMenuCtrl-${home.folderId}"""")
        (asked.text() should not).include("autofocus")
        textOf(asked) should include("Restore Archive, deleted on")
        textOf(asked) should include(", with its 3 assets and their albums, Locations, Edits and Faces?")
        (textOf(asked) should not).include("A scan follows")
        (textOf(asked) should not).include("It can be restored until")
        Markup.hiddenFieldsOf(asked.text()) shouldBe
          List(F.EXTERNAL_FOLDER_ID -> archive.persistedId, F.ENTRY_ID -> deletion.persistedId) ++ shows

        val restored = restore(asked)
        (messageOf(restored), detailOf(restored)(F.ASSETS_LEFT).bool, detailOf(restored)(F.ASSETS_CAME).bool) shouldBe
          ("Archive restored, with 2 assets: 1 additional asset remains recoverable", false, true)
        val answer = restored.text()
        datesIn(answer) shouldBe (today.minusDays(1).toString, today.toString)
        Markup.plain(answer) should include(
          "Archive and its 2 assets have been restored. A scan will check for changes made to the directory since it was " +
            "deleted.")
        Markup.plain(answer) should include(
          "1 additional asset could not be restored because another asset in the Library has identical content. It will be " +
            "restored automatically if the duplicate is removed before its Recovery window expires.")
        Markup.plain(answer) should include(
          "1.png The asset remains recoverable because another asset (opens in a new tab) has identical content.")
        answer should include(s"""href="/r/$repoId/asset/${upload.persistedId}"""")
        entriesIn(answer) shouldBe List(after.persistedId, deletion.persistedId)
        moreIn(answer, "data-app-more-entries") shouldBe Some(
          s"/htmx/external-folders/r/$repoId/history?${queryOf(shows)}&${F.BEFORE_AT}=" +
            s"${URLEncoder.encode(deletedAt.toString, StandardCharsets.UTF_8)}&${F.BEFORE_ID}=${deletion.persistedId}")

        val firstPage = restore(confirmation(empty, pruned.persistedId)).text()
        Markup.plain(firstPage) should include("Empty has been restored.")
        entriesIn(firstPage) shouldBe List(after.persistedId, deletion.persistedId, before.persistedId)
        moreIn(firstPage, "data-app-more-entries") shouldBe None
    }

    externalFolders.getById(archive.persistedId).isRemoved shouldBe false
    externalFolders.getById(empty.persistedId).isRemoved shouldBe false
  }

  test(
    "A refused Restore says why under its Restore, which keeps the focus, and Purge now of a deleted one comes back to History") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with the External folder "Archive" of two images, one of which is in an album, is edited
     * and has a named Person on it, deleted. Then another External folder, "Other", is added at its path, whose History dialog
     * shows the whole Library's history.
     *
     * Assertions:
     *
     * The Restore is refused, and its confirmation comes back with the words of the refusal under the Restore, which has the
     * focus and is described by them: which External folder has the path, and to free it first. The External folder is still
     * deleted. The confirmation of its Purge now from the Library's history asks whether to purge it with its two Recoverable
     * assets, says nothing of what people made of them, and returns the focus to Other's menu. Confirmed, the page is told what
     * was purged, and the History dialog comes back as it was, its toggle on "All", read anew, with the Purge now first and the
     * focus on the deletion, which offers no Restore any more.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val archive = withImages("Archive", "1.png", "2.png")
    workOn(assetAt(archive, "1.png"))
    externalFolders.remove(archive.persistedId) shouldBe 2
    val deletion = deletionOf(archive)
    val other = externalFolders.add(ExternalFolderSpec("Other", archive.path))
    val ofAll = historyState(other.persistedId, all = true)
    val asked = List(F.EXTERNAL_FOLDER_ID -> archive.persistedId, F.ENTRY_ID -> deletion.persistedId) ++ ofAll

    withServer(App) {
      host =>
        def at(path: String) = route(host, repoId, path)
        val refused = send("PUT", at("restore"), jsonEncoded(asked))
        (refused.statusCode, refused.headers("hx-retarget")) shouldBe (200, List("this"))
        refused.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
        refused.text() should include("""data-app-dialog-autofocus-selector="#restoreExternalFolderBtn"""")
        refused.text() should include("""aria-describedby="restoreExternalFolderRefused"""")
        """(?s)<div id="restoreExternalFolderRefused" class="error">(.*?)</div>""".r
          .findFirstMatchIn(refused.text())
          .map(found => Markup.plain(found.group(1))) shouldBe
          Some(s"${E.EXTERNAL_PATH_SAME.format("Other", "")}. Edit or delete the other one first, then restore this one.")
        Markup.hiddenFieldsOf(refused.text()) shouldBe asked
        externalFolders.statusIfAny(archive.persistedId) shouldBe None

        val confirmation = get(at(s"dialogs/purge-now?${queryOf(asked :+ (F.DELETED -> "true"))}"))
        confirmation.statusCode shouldBe 200
        confirmation.text() should include(s"""data-app-dialog-return-focus="#folderMenuCtrl-${other.folderId}"""")
        textOf(confirmation) should include("Purge Archive (deleted on")
        textOf(confirmation) should include("and its 2 Recoverable assets now?")
        (textOf(confirmation) should not).include("named person")
        confirmation.text() should include(">Purge Archive now</button>")
        val fields = Markup.hiddenFieldsOf(confirmation.text())
        fields.toMap.apply(F.DELETED) shouldBe "true"

        val purged = send("PUT", at("purge-now"), jsonEncoded(fields))
        (purged.statusCode, messageOf(purged)) shouldBe (200, "Archive purged now, with 2 assets")
        val answer = purged.text()
        answer should include(s"""data-app-modal-title="${Const.UI.EXTERNAL_HISTORY_DIALOG_TITLE}"""")
        historyStateIn(answer) shouldBe ofAll
        scopeIn(answer) shouldBe List("All" -> true, "Other only" -> false)
        answer should include(
          s"""data-app-dialog-autofocus-selector="#${Const.ExternalHistory.entryElementId(deletion.persistedId)}"""")
        Markup.plain(answer) should include("Manually purged 2 assets.")
        Markup.plain(answer) should include("The deleted External folder was purged with them, so it can no longer be restored.")
        (answer should not).include("dialogs/restore")
    }
  }
}
