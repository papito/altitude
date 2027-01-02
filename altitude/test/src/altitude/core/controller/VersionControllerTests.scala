package altitude.core.controller

import altitude.test.IntegrationTestUtil
import altitude.test.Markup.valuesOf
import altitude.test.TestRawFiles
import java.net.HttpCookie
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.util.Using

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.Const.Msg.Err
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.EditRecipe
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.SeenVersion
import altitude.core.models.VersionSource
import altitude.core.util.RawFile

/** What is served of an asset's versions, and to whom, and the routes that change them */
@DoNotDiscover class VersionControllerTests extends ControllerTestCore {

  private val UNKNOWN_KEY = "0123456789abcdef"

  private val brighter = EditRecipe.Identity.copy(exposure = 0.4)

  /** A sorted asset with three versions, with the content of each: an imported raw file, a JPEG on top, and another raw file */
  private def withThreeVersions(): List[(Asset, Array[Byte])] = {
    val files = List(
      "photo.nef" -> TestRawFiles.nef(1400),
      "photo.jpg" -> TestRawFiles.jpeg(1300, 900),
      "photo.nef" -> TestRawFiles.nef(1500))
    val imported = testContext.addFile(files.head._1, files.head._2)
    testApp.service.triage.sortAssets(Set(imported.persistedId))
    (imported :: files.tail.map((_, content) => testContext.addVersion(imported, content))).zip(files.map(_._2))
  }

  private def png(size: Int): Array[Byte] = IntegrationTestUtil.generateRandomImagBytesBgr(size)

  private def now(asset: Asset): Asset = testContext.storedAsset(asset.persistedId).get
  private def commentsOf(asset: Asset): List[Option[String]] = testContext.storedVersions(asset.persistedId).map(_.comment)
  private def stagedFiles: Int = Option(App.altitude.service.staging.dir.toFile.listFiles).fold(0)(_.length)

  /** The route's URL for the asset in the test's first Library */
  private def urlOf(route: String => String, asset: Asset): String =
    RequestContext.repository.withValue(Some(testContext.repositories.head))(route(asset.persistedId))

  private def uploadUrl(asset: Asset, seen: SeenVersion, comment: Option[String] = None): String =
    Urls.withQuery(
      urlOf(Urls.Version.add(_), asset),
      List("seenVersion" -> seen.version.toString, "seenFileKey" -> seen.fileKey) ++ comment.map("comment" -> _)*)

  private def upload(
      host: String,
      asset: Asset,
      seen: SeenVersion,
      content: Array[Byte],
      comment: Option[String] = None): requests.Response =
    requests.post(
      host + uploadUrl(asset, seen, comment),
      headers = Map("Content-Type" -> "application/octet-stream"),
      data = content,
      cookies = testContext.cookies,
      check = false)

  private def send(method: String, url: String, body: ujson.Obj): requests.Response =
    requests.send(method)(
      url,
      headers = Map("Content-Type" -> "application/json"),
      data = ujson.write(body),
      cookies = testContext.cookies,
      check = false)

  private def makeLatest(host: String, asset: Asset, seen: SeenVersion, version: Int): requests.Response =
    send(
      "PUT",
      host + urlOf(Urls.Version.latest(_), asset),
      ujson.Obj("seenVersion" -> seen.version, "seenFileKey" -> seen.fileKey, "version" -> version))

  private def deleteLatest(host: String, asset: Asset, seen: SeenVersion): requests.Response =
    send(
      "DELETE",
      host + urlOf(Urls.Version.latest(_), asset),
      ujson.Obj("seenVersion" -> seen.version, "seenFileKey" -> seen.fileKey))

  private def setComment(host: String, asset: Asset, of: SeenVersion, comment: String): requests.Response =
    send(
      "PUT",
      host + urlOf(Urls.Version.comment(_), asset),
      ujson.Obj("version" -> of.version, "fileKey" -> of.fileKey, "comment" -> comment))

  private def saveEdit(host: String, asset: Asset, seen: SeenVersion, recipe: EditRecipe = brighter): requests.Response =
    send(
      "POST",
      host + urlOf(Urls.Version.edit(_), asset),
      ujson.Obj("seenVersion" -> seen.version, "seenFileKey" -> seen.fileKey, "recipe" -> recipe.toJson))

  /** Each of the four routes that change the latest version, asked by whoever saw `seen` */
  private def changes(host: String, asset: Asset, seen: SeenVersion): Map[String, () => requests.Response] =
    Map(
      "upload" -> (() => upload(host, asset, seen, png(60))),
      "edit" -> (() => saveEdit(host, asset, seen)),
      "make latest" -> (() => makeLatest(host, asset, seen, version = 1)),
      "delete" -> (() => deleteLatest(host, asset, seen))
    )

  /** The answer's status and message */
  private def refusalOf(response: requests.Response): (Int, String) =
    (response.statusCode, ujson.read(response.text())(Api.Field.ERROR).str)

  /** What a success or a conflict tells of the latest version */
  private def seenIn(state: ujson.Value): SeenVersion = SeenVersion(state("version").num.toInt, state("fileKey").str)

  private def panelUrl(asset: Asset): String =
    s"/htmx/asset/r/${testContext.repositories.head.persistedId}/detail-panel/${asset.persistedId}"

  private def contentPath(repoId: String, kind: String, assetId: String): String =
    s"/${Const.DataStore.CONTENT}/r/$repoId/$kind/$assetId"

  test("Each version's files are served under its key, those of the import under none, and an unknown key returns 404") {

    /**
     * Setup:
     *
     * An asset with three versions: an imported raw file, a JPEG and another raw file. A User requests the original, the Preview
     * and the Camera picture of each.
     *
     * Assertions:
     *
     * Each answer has that version's own bytes, media type and size, and is cached indefinitely. The original is named after the
     * asset, with the extension of the file that is served, and a byte range of it is served too.
     *
     * Edge cases:
     *
     * A key that no version has is an uncached 404, also where it is an asset's key with more to it. So is the Camera picture of
     * the JPEG, which has none.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val versions = withThreeVersions()
    val id = versions.head._1.persistedId

    withServer(App) {
      host =>
        def get(kind: String, key: String, headers: Map[String, String] = Map.empty): requests.Response = {
          val query = if (key.isEmpty) Map.empty else Map("c" -> key)
          requests.get(
            host + contentPath(repoId, kind, id),
            params = query,
            headers = headers,
            cookies = testContext.cookies,
            check = false)
        }
        def assertServed(response: requests.Response, bytes: Array[Byte], mime: String): Unit = {
          response.statusCode shouldBe 200
          response.bytes shouldBe bytes
          response.headers("content-type") shouldBe Seq(mime)
          response.headers("content-length") shouldBe Seq(bytes.length.toString)
          response.headers("cache-control") shouldBe Seq("private, max-age=31536000, immutable")
        }
        def assertNotFound(response: requests.Response): Unit =
          (response.statusCode, response.headers("cache-control")) shouldBe (404, Seq("no-store"))

        for ((version, bytes) <- versions) withClue(s"Version ${version.version}: ") {
          val key = version.fileKey
          val original = get(Const.DataStore.FILE, key)
          assertServed(original, bytes, version.assetType.mime)
          val name = if (version.isRaw) "photo.nef" else "photo.jpg"
          original.headers("content-disposition").head should startWith(s"""inline; filename="$name";""")
          val range = get(Const.DataStore.FILE, key, Map("Range" -> "bytes=10-19"))
          (range.statusCode, range.bytes.toSeq) shouldBe (206, bytes.slice(10, 20).toSeq)

          for (image <- List(AssetImage.Preview(key), AssetImage.LargePreview(key)))
            assertServed(get(image.kind, key), testApp.service.fileStore.getImage(id, image).data, image.mimeType)
          val camera = get(Const.DataStore.CAMERA, key)
          if (version.isRaw) assertServed(camera, RawFile.cameraPicture(bytes), "image/jpeg") else assertNotFound(camera)
        }

        for {
          kind <- List(Const.DataStore.FILE, Const.DataStore.PREVIEW, Const.DataStore.LARGE_PREVIEW, Const.DataStore.CAMERA)
          key <- List(UNKNOWN_KEY, versions.last._1.fileKey + "/..", "\u0000")
        } withClue(s"$kind of [$key]: ")(assertNotFound(get(kind, key)))
    }
  }

  test("A Guest gets a 404 for an older version's file") {

    /**
     * Setup:
     *
     * An asset with three versions. A Guest requests the original, both Previews and the Camera picture of each, and by a key
     * that no version has. So does a signed URL, which stands for no account.
     *
     * Assertions:
     *
     * Only the latest version's files are served. The answers for the older versions are those for the unknown key.
     *
     * Edge cases:
     *
     * While the Library's files cannot be reached, the older versions are the same 404, and the latest a 503.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val versions = withThreeVersions().map(_._1)
    val id = versions.head.persistedId
    val kinds = List(Const.DataStore.FILE, Const.DataStore.PREVIEW, Const.DataStore.LARGE_PREVIEW, Const.DataStore.CAMERA)

    withServer(App) {
      host =>
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        def answersFor(key: String): List[(Int, Seq[String], String)] =
          for {
            kind <- kinds
            path = contentPath(repoId, kind, id)
            // Signed by the server's own signer: `testApp` is another instance, which may hold another key
            signed = App.altitude.service.contentSigner.sign(path, Instant.now.plusSeconds(3600))
            (url, cookies) <- List(path + "?" -> guest, s"$signed&" -> Map.empty)
          } yield {
            val query = if (key.isEmpty) "" else s"c=$key"
            val response = requests.get(host + url + query, cookies = cookies, maxRedirects = 0, check = false)
            (response.statusCode, response.headers("cache-control"), if (response.statusCode == 200) "" else response.text())
          }

        val notFound = List.fill(2 * kinds.size)((404, Seq("no-store"), "Not found"))
        answersFor(UNKNOWN_KEY) shouldBe notFound
        for (older <- versions.init) answersFor(older.fileKey) shouldBe notFound
        answersFor(versions.last.fileKey).map(_._1) shouldBe List.fill(2 * kinds.size)(200)

        keepOnObjectStore(library)
        for (older <- versions.init) answersFor(older.fileKey) shouldBe notFound
        answersFor(versions.last.fileKey).map(_._1) shouldBe List.fill(2 * kinds.size)(503)
    }
  }

  test("Asset detail shows a Guest no sign of older versions") {

    /**
     * Setup:
     *
     * An asset with three versions, one of them with a comment. A Guest and a User open Asset detail as a page fragment and as
     * JSON, and its Detail panel. Both open the main page, which has Asset detail's toolbar.
     *
     * Assertions:
     *
     * No answer to the Guest speaks of a version, or has the comment or the key of an older one. Show original is in none, nor on
     * the main page.
     *
     * Edge cases:
     *
     * Each answer to the User does speak of versions, and the main page has Show original.
     */
    val library = testContext.persistRepository()
    login()
    val asset = testContext.addFile("photo.png", png(40))
    testApp.service.triage.sortAssets(Set(asset.persistedId))
    val older = testContext.addVersion(asset, png(44), Some("Brighter"))
    testContext.addVersion(asset, png(48)): Unit

    withServer(App) {
      host =>
        def answersTo(accountType: AccountType): (List[String], String) = {
          val cookies = sessionOf(host, library, accountType, Permissions.none)
          def answerOf(url: String, accept: String): String =
            requests.get(host + url, headers = Map("Accept" -> accept), cookies = cookies).text()
          val detail = urlOf(Urls.AssetDetail.modal(_), asset)
          val answers = List(detail -> "text/html", detail -> "application/json", panelUrl(asset) -> "text/html")
          (answers.map(answerOf(_, _)), answerOf(Urls.Page.library(library.persistedId), "text/html"))
        }

        val (toGuest, pageOfGuest) = answersTo(AccountType.Guest)
        for (answer <- toGuest; sign <- List("version", "brighter", older.fileKey, "show-original"))
          (answer.toLowerCase should not).include(sign)
        (pageOfGuest should not).include("data-app-show-original-toggle")

        val (toUser, pageOfUser) = answersTo(AccountType.User)
        for (answer <- toUser) answer.toLowerCase should include("version")
        pageOfUser should include("data-app-show-original-toggle")
    }
  }

  test("The Detail panel lists the versions, and offers whoever may to delete the latest and to comment on each") {

    /**
     * Setup:
     *
     * An asset with three versions, the last one an older version made latest again. The second has a comment with markup in it,
     * and was made by an account that is then deleted. Two more assets: one with a single version and an External one.
     *
     * Assertions:
     *
     * The versions are listed newest first, each with its number, its key and its own Preview, the comment as it was typed and
     * whoever made it. With Edit images, the latest one alone can be deleted, and each can be given a comment.
     *
     * Edge cases:
     *
     * The versions of a deleted account stay, without its name. A single version is listed and cannot be deleted. An External
     * asset has no list. Without Edit images, with Import off and in the Trash the versions are listed with the comment, and none
     * can be deleted. With Import off alone their comments can still be changed. Nothing can be downloaded from the Trash.
     */
    val library = testContext.persistRepository()
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val single = testContext.addFile("single.png", png(52))
    val external = addExternalAsset(addExternalFolder("Archive"))
    val leaver = testContext.persistUser(Some(testContext.makeUser().copy(name = "Leaver")))
    testContext.grant(leaver, library, Permissions.of(Permission.EditImages))
    val second = RequestContext.account.withValue(Some(leaver)) {
      testContext.addVersion(asset, png(44), Some("Less <b>noise</b>"))
    }
    testApp.service.version.makeLatest(asset.persistedId, SeenVersion.of(second), version = 1): Unit

    withServer(App) {
      host =>
        val editor = sessionOf(host, library, AccountType.User, Permissions.of(Permission.EditImages))
        val viewer = sessionOf(host, library, AccountType.User, Permissions.none)
        def panelOf(asset: Asset, cookies: Map[String, HttpCookie] = editor): String =
          requests.get(host + panelUrl(asset), cookies = cookies).text()
        def listed(panel: String): List[String] = valuesOf(panel, "data-app-version")
        def deletable(panel: String): List[String] = valuesOf(panel, "data-app-delete-version")
        def commentable(panel: String): Int = valuesOf(panel, "data-app-version-comment").size

        val panel = panelOf(asset)
        listed(panel) shouldBe List("3", "2", "1")
        val keys = List("", second.fileKey, "")
        valuesOf(panel, "data-file-key") shouldBe keys
        val preview = contentPath(library.persistedId, Const.DataStore.PREVIEW, asset.persistedId)
        valuesOf(panel, "src") shouldBe keys.map(key => if (key.isEmpty) preview else s"$preview?c=$key")
        panel should include("Less &lt;b&gt;noise&lt;/b&gt;")
        panel should include("Leaver")
        deletable(panel) shouldBe List("3")
        commentable(panel) shouldBe 3

        listed(panelOf(single)) shouldBe List("1")
        listed(panelOf(external)) shouldBe Nil
        App.altitude.isImportEnabled = false
        val withImportOff =
          try panelOf(asset)
          finally App.altitude.isImportEnabled = true
        val withoutPermission = panelOf(asset, viewer)
        testApp.service.user.delete(testContext.persistAdmin().persistedId, leaver.persistedId): Unit
        val afterLeaving = panelOf(asset)
        listed(afterLeaving) shouldBe List("3", "2", "1")
        (afterLeaving should not).include("Leaver")
        testApp.service.library.recycleAssets(Set(asset.persistedId)): Unit

        val inTrash = panelOf(asset)
        afterLeaving should include("data-app-detail-download")
        (inTrash should not).include("data-app-detail-download")
        for ((withoutDelete, comments) <- List(withImportOff -> 3, withoutPermission -> 0, inTrash -> 0)) {
          listed(withoutDelete) shouldBe List("3", "2", "1")
          deletable(withoutDelete) shouldBe Nil
          commentable(withoutDelete) shouldBe comments
          withoutDelete should include("Less &lt;b&gt;noise&lt;/b&gt;")
        }
        val ofSingle = panelOf(single)
        deletable(ofSingle) shouldBe Nil
        commentable(ofSingle) shouldBe 1
    }
  }

  test("The Detail panel says where each version's picture is, which a raw one's Camera picture is") {

    /**
     * Setup:
     *
     * An asset with a raw original, a JPEG on top of it and another raw file as the latest version.
     *
     * Assertions:
     *
     * The raw versions are shown by their Camera pictures and the JPEG by its own file, each under its version's key, which the
     * original has none of.
     */
    val library = testContext.persistRepository()
    login()
    val List(raw, jpeg, latest) = withThreeVersions().map(_._1): @unchecked

    withServer(App) {
      host =>
        val panel = requests.get(host + panelUrl(raw), cookies = testContext.cookies).text()
        def path(dataType: String): String = contentPath(library.persistedId, dataType, raw.persistedId)
        valuesOf(panel, "data-shown-url") shouldBe List(
          s"${path(Const.DataStore.CAMERA)}?c=${latest.fileKey}",
          s"${path(Const.DataStore.FILE)}?c=${jpeg.fileKey}",
          path(Const.DataStore.CAMERA))
    }
  }

  test("Every place that shows an asset shows its latest version") {

    /**
     * Setup:
     *
     * A Sequence of two assets in Triage, both with coordinates and a second version: a JPEG and a raw file.
     *
     * Assertions:
     *
     * Every image of the two in the grid, Asset detail, the Detail panel, Curation's queue and its set is asked for by the key of
     * the latest version. The map's cells and Asset detail as JSON name that key.
     *
     * Edge cases:
     *
     * The first version, which is asked for by no key, is only in the Detail panel's list of versions and, for Show original, in
     * Asset detail.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val files = List(TestRawFiles.jpeg(1300, 900), TestRawFiles.nef(1500))
    val assets = files.zipWithIndex.map {
      case (content, index) =>
        val asset = testContext.persistAsset(isTriaged = true)
        testContext.setAssetCoordinates(asset.persistedId, 10.0 * index, 20.0 * index)
        testContext.addVersion(asset, content)
    }
    val sequenceId = UUID.randomUUID().toString
    testContext.setAssetSequence(assets, sequenceId)
    val keys = assets.map(asset => asset.persistedId -> asset.fileKey).toMap
    keys.values.foreach(_ should not be empty)

    withServer(App) {
      host =>
        def get(path: String, headers: (String, String)*): String =
          requests.get(host + path, headers = headers.toMap, cookies = testContext.cookies).text()
        def detailOf(asset: Asset) = s"/htmx/asset/r/$repoId/modals/asset-detail/${asset.persistedId}"

        val pages = List(
          s"/htmx/search/r/$repoId?triaged=true" -> assets,
          s"/htmx/curation/r/$repoId/sequence/$sequenceId" -> assets,
          panelUrl(assets.head) -> List(assets.head, assets.head.copy(fileKey = ""))
        ) ++ assets.map(asset => detailOf(asset) -> List(asset, asset.copy(fileKey = "")))
        val image = s"/content/r/$repoId/(?:file|preview|large-preview|camera)/([0-9a-f-]{36})([^\" ]*?)(?=\"|&quot;| \\d+w)".r
        for ((page, shown) <- pages) withClue(s"$page: ") {
          image.findAllMatchIn(get(page)).map(found => found.group(1) -> found.group(2)).toSet shouldBe
            shown.map(asset => asset.persistedId -> (if (asset.fileKey.isEmpty) "" else s"?c=${asset.fileKey}")).toSet
        }
        val covers = image.findAllMatchIn(get(s"/htmx/curation/r/$repoId/queue")).toList
        covers.map(cover => cover.group(2)) shouldBe covers.map(cover => s"?c=${keys(cover.group(1))}")
        covers should have size 1

        val cells = ujson.read(get(s"/api/map/r/$repoId/cells?viewport=-90,-180,90,180&zoom=8&triaged=true"))("cells").arr
        cells.map(cell => cell("assetId").str -> cell("fileKey").str).toMap shouldBe keys
        for (asset <- assets)
          ujson.read(get(detailOf(asset), "Accept" -> "application/json"))("file_key").str shouldBe asset.fileKey
    }
  }

  test("An upload with a comment becomes the latest version") {

    /**
     * Setup:
     *
     * A User with every Permission, and a raw file with one version. The User uploads a JPEG with a comment of two lines in
     * several scripts, with blanks around it, and then another with no comment.
     *
     * Assertions:
     *
     * Each answer describes the new latest version: what the next change names it by, its file name with its extension, its size
     * upright and the URL of its image, with that of the original, a raw file's Camera picture. The first version has the comment
     * without the blanks, the second none.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.nef", TestRawFiles.nef(1400))
    val staged = stagedFiles

    withServer(App) {
      host =>
        val first = upload(host, asset, SeenVersion.of(asset), TestRawFiles.jpeg(1300, 900), Some("  Weißer Rand\n& 空 +1 %  "))
        first.statusCode shouldBe 200
        val state = ujson.read(first.text())
        val latest = now(asset)
        latest.version shouldBe 2
        seenIn(state) shouldBe SeenVersion.of(latest)
        state("fileName").str shouldBe "photo.jpg"
        (state("uprightWidth").num.toInt, state("uprightHeight").num.toInt) shouldBe (1300, 900)
        state("shownUrl").str shouldBe
          s"${contentPath(testContext.repository.persistedId, Const.DataStore.FILE, asset.persistedId)}?c=${latest.fileKey}"
        state("originalUrl").str shouldBe
          contentPath(testContext.repository.persistedId, Const.DataStore.CAMERA, asset.persistedId)

        upload(host, asset, seenIn(state), TestRawFiles.jpeg(1200, 900)).statusCode shouldBe 200
    }

    testContext.storedVersions(asset.persistedId).map(version => (version.source, version.comment)) shouldBe List(
      (VersionSource.Import, None),
      (VersionSource.Upload, Some("Weißer Rand\n& 空 +1 %")),
      (VersionSource.Upload, None))
    stagedFiles shouldBe staged
  }

  test("An Edit is saved as the latest version, and one that changes nothing leaves the version as it is") {

    /**
     * Setup:
     *
     * A raw file and an External asset. The raw file gets an Edit that changes nothing, and then one that makes it brighter.
     *
     * Assertions:
     *
     * The first answers with the version that is there, and no other is made. The second answers with version 2, a JPEG.
     *
     * Edge cases:
     *
     * An Edit of the External asset is refused, also one that changes nothing. So is a request with no Edit, or with a value out
     * of range.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.nef", TestRawFiles.nef(1400))
    val external = addExternalAsset(addExternalFolder("Archive"))
    val seen = SeenVersion.of(asset)

    withServer(App) {
      host =>
        val unchanged = saveEdit(host, asset, seen, EditRecipe.Identity.copy(keepInside = false))
        unchanged.statusCode shouldBe 200
        seenIn(ujson.read(unchanged.text())) shouldBe seen
        testContext.storedVersions(asset.persistedId) should have size 1

        val edited = saveEdit(host, asset, seen)
        edited.statusCode shouldBe 200
        val state = ujson.read(edited.text())
        seenIn(state) shouldBe SeenVersion.of(now(asset))
        (state("version").num, state("fileName").str) shouldBe (2, "photo.jpg")

        for (recipe <- List(brighter, EditRecipe.Identity))
          refusalOf(saveEdit(host, external, SeenVersion.of(external), recipe)) shouldBe (400, Err.VERSION_EXTERNAL)
        val withoutEdit = ujson.Obj("seenVersion" -> 2, "seenFileKey" -> state("fileKey").str)
        send("POST", host + urlOf(Urls.Version.edit(_), asset), withoutEdit).statusCode shouldBe 400
        saveEdit(host, asset, seenIn(state), EditRecipe.Identity.copy(exposure = 1000)).statusCode shouldBe 400
    }
    now(asset).version shouldBe 2
  }

  test("A second Edit is a 409 while the first still waits for its render") {

    /**
     * Setup:
     *
     * An image. The test takes every slot for renders, so that an Edit of the image waits, and saves the Edit a second time.
     *
     * Assertions:
     *
     * The second is a 409 at once, though no slot is free. The first succeeds as soon as there is one.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val seen = SeenVersion.of(asset)
    val slots = App.altitude.service.editFile.renderSlots
    val first = AtomicReference[Option[Int]](None)

    withServer(App) {
      host =>
        val taken = slots.drainPermits()
        val waiting = Thread(() => first.set(Some(saveEdit(host, asset, seen).statusCode)))
        try
          waiting.start()
          eventually(slots.getQueueLength shouldBe 1)
          refusalOf(saveEdit(host, asset, seen)) shouldBe (409, Err.VERSION_UNDER_WAY)
        finally slots.release(taken)
        waiting.join(60000)
    }
    first.get shouldBe Some(200)
    now(asset).version shouldBe 2
  }

  test("An older version is made latest again, and the latest one deleted") {

    /**
     * Setup:
     *
     * An image with two versions. Version 1 is made latest again, and that third version is then deleted.
     *
     * Assertions:
     *
     * The answers describe version 3, with the file of version 1, and then version 2. Only the second has the URL of the
     * original, as version 3 shows the original itself.
     *
     * Edge cases:
     *
     * A version that the asset does not have can't be made latest, which is a 404.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val second = testContext.addVersion(asset, png(44))

    withServer(App) {
      host =>
        makeLatest(host, asset, SeenVersion.of(second), version = 7).statusCode shouldBe 404
        val restored = makeLatest(host, asset, SeenVersion.of(second), version = 1)
        restored.statusCode shouldBe 200
        val stateOfThird = ujson.read(restored.text())
        val third = seenIn(stateOfThird)
        third shouldBe SeenVersion(3, asset.fileKey)
        stateOfThird.obj.get("originalUrl") shouldBe None

        val deleted = deleteLatest(host, asset, third)
        deleted.statusCode shouldBe 200
        val stateOfSecond = ujson.read(deleted.text())
        seenIn(stateOfSecond) shouldBe SeenVersion.of(second)
        stateOfSecond("originalUrl").str shouldBe
          contentPath(testContext.repository.persistedId, Const.DataStore.FILE, asset.persistedId)
    }
    SeenVersion.of(now(asset)) shouldBe SeenVersion.of(second)
  }

  test("A comment is added to any version, changed and cleared") {

    /**
     * Setup:
     *
     * An image with two versions and no comment. Version 1 gets one, which is changed, and the latest gets one, which is cleared
     * with blanks alone.
     *
     * Assertions:
     *
     * Each answer has the comment as it was saved.
     *
     * Edge cases:
     *
     * A comment that is too long or has a control character is a 400. One for a version that has been replaced under its number
     * is a 404. None of them changes a comment.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val (first, second) = (SeenVersion.of(asset), SeenVersion.of(testContext.addVersion(asset, png(44))))
    val longest = "é" * Api.Constraints.MAX_VERSION_COMMENT_LENGTH

    withServer(App) {
      host =>
        def saved(of: SeenVersion, comment: String): ujson.Value = {
          val response = setComment(host, asset, of, comment)
          response.statusCode shouldBe 200
          ujson.read(response.text())("comment")
        }
        saved(first, "Straight off the camera") shouldBe ujson.Str("Straight off the camera")
        saved(first, s" $longest\n") shouldBe ujson.Str(longest)
        saved(second, "Brighter") shouldBe ujson.Str("Brighter")
        commentsOf(asset) shouldBe List(Some(longest), Some("Brighter"))
        saved(second, " \n ") shouldBe ujson.Null
        commentsOf(asset) shouldBe List(Some(longest), None)

        for (refused <- List(longest + "x", "a\u0000b"))
          setComment(host, asset, second, refused).statusCode shouldBe 400
        setComment(host, asset, SeenVersion(2, UNKNOWN_KEY), "Late").statusCode shouldBe 404
        commentsOf(asset) shouldBe List(Some(longest), None)
    }
  }

  test("Without Edit images every route that changes a version or a comment is a 403") {

    /**
     * Setup:
     *
     * A User with every other Permission, and an image with two versions.
     *
     * Assertions:
     *
     * Each route is a 403, and the asset's versions stay as they were.
     */
    loginAs(AccountType.User, Permissions.of(Permission.values.filterNot(_ == Permission.EditImages)*)): Unit
    val asset = testContext.addFile("photo.png", png(40))
    val seen = SeenVersion.of(testContext.addVersion(asset, png(44)))
    val before = testContext.storedVersions(asset.persistedId)

    withServer(App) {
      host =>
        for ((change, ask) <- changes(host, asset, seen)) withClue(s"$change: ")(ask().statusCode shouldBe 403)
        setComment(host, asset, seen, "Brighter").statusCode shouldBe 403
    }
    testContext.storedVersions(asset.persistedId) shouldBe before
  }

  test("An asset of another Library is a 404") {

    /**
     * Setup:
     *
     * Two Libraries of one User, who asks the first for changes of an image with two versions of the second.
     *
     * Assertions:
     *
     * Each route is a 404, and the asset's versions stay as they were.
     */
    testContext.persistRepository(): Unit
    login()
    val theirs = addLibrary(s"Other ${UUID.randomUUID.toString.take(8)}", testContext.user)
    val (asset, seen, before) = RequestContext.repository.withValue(Some(theirs)) {
      val asset = testContext.addFile("photo.png", png(40))
      val seen = SeenVersion.of(testContext.addVersion(asset, png(44)))
      (asset, seen, testContext.storedVersions(asset.persistedId))
    }

    withServer(App) {
      host =>
        for ((change, ask) <- changes(host, asset, seen)) withClue(s"$change: ")(ask().statusCode shouldBe 404)
        setComment(host, asset, seen, "Brighter").statusCode shouldBe 404
    }
    RequestContext.repository.withValue(Some(theirs)) {
      testContext.storedVersions(asset.persistedId) shouldBe before
    }
  }

  test("A change of a version that is no longer the latest is a 409 with the one that is") {

    /**
     * Setup:
     *
     * An image whose second version somebody sees. It is deleted, and another file takes its number.
     *
     * Assertions:
     *
     * Each change is a 409 that describes the latest version, and nothing changes.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val seen = SeenVersion.of(testContext.addVersion(asset, png(44)))
    testApp.service.version.deleteLatest(asset.persistedId, seen)
    val latest = testContext.addVersion(asset, png(48))
    latest.version shouldBe seen.version

    withServer(App) {
      host =>
        for ((change, ask) <- changes(host, asset, seen)) withClue(s"$change: ") {
          val response = ask()
          refusalOf(response) shouldBe (409, Err.VERSION_CONFLICT)
          seenIn(ujson.read(response.text())("state")) shouldBe SeenVersion.of(latest)
        }
    }
    SeenVersion.of(now(asset)) shouldBe SeenVersion.of(latest)
  }

  test("A second change while one is under way is a 409") {

    /**
     * Setup:
     *
     * An image with two versions. While an upload is about to complete, each change is asked for again.
     *
     * Assertions:
     *
     * Each of these is a 409, and the upload succeeds.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val seen = SeenVersion.of(testContext.addVersion(asset, png(44)))
    val meanwhile = AtomicReference(Map.empty[String, (Int, String)])
    val versions = App.altitude.service.version

    withServer(App) {
      host =>
        versions.beforeCompletion = _ => meanwhile.set(changes(host, asset, seen).view.mapValues(ask => refusalOf(ask())).toMap)
        try upload(host, asset, seen, png(48)).statusCode shouldBe 200
        finally versions.beforeCompletion = _ => ()
    }
    meanwhile.get shouldBe Map(
      "upload" -> (409, Err.VERSION_UNDER_WAY),
      "edit" -> (409, Err.VERSION_UNDER_WAY),
      "make latest" -> (409, Err.VERSION_UNDER_WAY),
      "delete" -> (409, Err.VERSION_UNDER_WAY)
    )
    now(asset).version shouldBe 3
  }

  test("What can refuse an upload is asked before its file is sent") {

    /**
     * Setup:
     *
     * An image with a second version, one in the Trash and an External asset. Each upload announces ten megabytes and sends none
     * of them, so an answer comes only if the server does not wait for the file.
     *
     * Assertions:
     *
     * An upload to a version that is no longer the latest is a 409. One to the asset in the Trash, one to the External asset and
     * one with a comment that is too long are each a 400. While the Library's files can't be reached it is a 503. No file is
     * staged.
     */
    val library = testContext.persistRepository()
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val stale = SeenVersion.of(asset)
    val seen = SeenVersion.of(testContext.addVersion(asset, png(44)))
    val recycled = testContext.addFile("old.png", png(48))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val external = addExternalAsset(addExternalFolder("Archive"))
    val tooLong = "x" * (Api.Constraints.MAX_VERSION_COMMENT_LENGTH + 1)
    val staged = stagedFiles

    withServer(App) {
      host =>
        def answerTo(url: String): Option[Int] =
          rawPostStatus(host, url, "application/octet-stream", Array.emptyByteArray, Some(10000000L), testContext.cookies)

        answerTo(uploadUrl(asset, stale)) shouldBe Some(409)
        answerTo(uploadUrl(recycled, SeenVersion.of(recycled))) shouldBe Some(400)
        answerTo(uploadUrl(external, SeenVersion.of(external))) shouldBe Some(400)
        answerTo(uploadUrl(asset, seen, Some(tooLong))) shouldBe Some(400)
        cutOff(library)
        answerTo(uploadUrl(asset, seen)) shouldBe Some(503)
    }
    stagedFiles shouldBe staged
  }

  test("A refused file is discarded, and one that another asset has names that asset") {

    /**
     * Setup:
     *
     * An image, and another asset. The image gets the other's file, its own file, and a text.
     *
     * Assertions:
     *
     * Each is a 400 with its reason, and the first names the other asset. Nothing changes, and no file is left in staging.
     */
    testContext.persistRepository(): Unit
    login()
    val (own, others) = (png(40), png(44))
    val asset = testContext.addFile("photo.png", own)
    val other = testContext.addFile("other.png", others)
    val before = testContext.rowsOf(testContext.repository)("asset_version")
    val staged = stagedFiles

    withServer(App) {
      host =>
        val taken = upload(host, asset, SeenVersion.of(asset), others)
        refusalOf(taken) shouldBe (400, Err.VERSION_OF_ANOTHER_ASSET)
        ujson.read(taken.text())(Api.Field.ASSET_ID).str shouldBe other.persistedId
        refusalOf(upload(host, asset, SeenVersion.of(asset), own)) shouldBe (400, Err.VERSION_IS_LATEST)
        upload(host, asset, SeenVersion.of(asset), "A text".getBytes).statusCode shouldBe 400
    }
    testContext.rowsOf(testContext.repository)("asset_version") shouldBe before
    stagedFiles shouldBe staged
  }

  test("An upload that breaks off changes nothing and leaves no file") {

    /**
     * Setup:
     *
     * An image. Two uploads of another one break off after all of its bytes but before the end that they announced: one stated a
     * greater length, and one is sent in chunks and lacks the last.
     *
     * Assertions:
     *
     * What arrives is staged and then discarded, and the asset has its one version. A whole upload of the image succeeds.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val content = png(200)
    val staged = stagedFiles

    withServer(App) {
      host =>
        val address = URI.create(host)
        def ascii(text: String): Array[Byte] = text.getBytes(StandardCharsets.US_ASCII)
        val chunked = ascii(s"${content.length.toHexString}\r\n") ++ content ++ ascii("\r\n")
        val bodies = List(s"Content-Length: ${content.length + 1000}" -> content, "Transfer-Encoding: chunked" -> chunked)
        for ((framing, body) <- bodies) withClue(s"$framing: ") {
          Using.resource(Socket(address.getHost, address.getPort)) {
            socket =>
              socket.getOutputStream.write(
                ascii(s"POST ${uploadUrl(asset, SeenVersion.of(asset))} HTTP/1.1\r\nHost: ${address.getAuthority}\r\n" +
                  s"Cookie: ${cookieHeader(testContext.cookies)}\r\n$framing\r\n\r\n") ++ body)
              eventually(stagedFiles shouldBe staged + 1)
          }
          eventually(stagedFiles shouldBe staged)
          now(asset).version shouldBe 1
        }

        upload(host, asset, SeenVersion.of(asset), content).statusCode shouldBe 200
    }
  }

  test("With Import off no route changes a version, and comments still work") {

    /**
     * Setup:
     *
     * An image with two versions, on a server that starts with Import off.
     *
     * Assertions:
     *
     * An upload, an Edit, a version made latest again and a delete are each a 404, and the asset stays as it was. A comment is
     * saved.
     */
    testContext.persistRepository(): Unit
    login()
    val asset = testContext.addFile("photo.png", png(40))
    val latest = testContext.addVersion(asset, png(44))

    App.altitude.isImportEnabled = false
    try
      withServer(App) {
        host =>
          for ((change, ask) <- changes(host, asset, SeenVersion.of(latest)))
            withClue(s"$change: ")(ask().statusCode shouldBe 404)
          setComment(host, asset, SeenVersion.of(latest), "Brighter").statusCode shouldBe 200
      }
    finally App.altitude.isImportEnabled = true

    SeenVersion.of(now(asset)) shouldBe SeenVersion.of(latest)
    commentsOf(asset) shouldBe List(None, Some("Brighter"))
  }
}
