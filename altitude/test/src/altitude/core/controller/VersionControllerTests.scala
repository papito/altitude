package altitude.core.controller

import altitude.test.TestRawFiles
import java.time.Instant
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.Permissions
import altitude.core.util.RawFile

/** What is served of an asset's versions, and to whom */
@DoNotDiscover class VersionControllerTests extends ControllerTestCore {

  private val UNKNOWN_KEY = "0123456789abcdef"

  /** A sorted asset with three versions, with the content of each: an imported raw file, a JPEG on top, and another raw file */
  private def withThreeVersions(): List[(Asset, Array[Byte])] = {
    val files = List(
      "photo.nef" -> TestRawFiles.nef(1400),
      "photo.jpg" -> TestRawFiles.jpeg(1300, 900),
      "photo.nef" -> TestRawFiles.nef(1500))
    val imported = testContext.addFile(files.head._1, files.head._2)
    testApp.service.triage.sortAssets(Set(imported.persistedId))
    (imported :: files.tail.map((name, content) => testContext.showFile(imported, name, content))).zip(files.map(_._2))
  }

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

          val preview = testApp.service.fileStore.getImage(id, AssetImage.Preview(key))
          assertServed(get(Const.DataStore.PREVIEW, key), preview.data, preview.mimeType)
          val camera = get(Const.DataStore.CAMERA, key)
          if (version.isRaw) assertServed(camera, RawFile.cameraPicture(bytes), "image/jpeg") else assertNotFound(camera)
        }

        for {
          kind <- List(Const.DataStore.FILE, Const.DataStore.PREVIEW, Const.DataStore.CAMERA)
          key <- List(UNKNOWN_KEY, versions.last._1.fileKey + "/..", "\u0000")
        } withClue(s"$kind of [$key]: ")(assertNotFound(get(kind, key)))
    }
  }

  test("A Guest gets a 404 for an older version's file") {

    /**
     * Setup:
     *
     * An asset with three versions. A Guest requests the original, the Preview and the Camera picture of each, and by a key that
     * no version has. So does a signed URL, which stands for no account.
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
    val kinds = List(Const.DataStore.FILE, Const.DataStore.PREVIEW, Const.DataStore.CAMERA)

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

        val notFound = List.fill(6)((404, Seq("no-store"), "Not found"))
        answersFor(UNKNOWN_KEY) shouldBe notFound
        for (older <- versions.init) answersFor(older.fileKey) shouldBe notFound
        answersFor(versions.last.fileKey).map(_._1) shouldBe List.fill(6)(200)

        keepOnObjectStore(library)
        for (older <- versions.init) answersFor(older.fileKey) shouldBe notFound
        answersFor(versions.last.fileKey).map(_._1) shouldBe List.fill(6)(503)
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
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val files = List("photo.jpg" -> TestRawFiles.jpeg(1300, 900), "photo.nef" -> TestRawFiles.nef(1500))
    val assets = files.zipWithIndex.map {
      case ((name, content), index) =>
        val asset = testContext.persistAsset(isTriaged = true)
        testContext.setAssetCoordinates(asset.persistedId, 10.0 * index, 20.0 * index)
        testContext.showFile(asset, name, content)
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
          s"/htmx/asset/r/$repoId/detail-panel/${assets.head.persistedId}" -> assets
        ) ++ assets.map(asset => detailOf(asset) -> List(asset))
        val image = s"/content/r/$repoId/(?:file|preview|camera)/([0-9a-f-]{36})([^\"]*)".r
        for ((page, shown) <- pages) withClue(s"$page: ") {
          image.findAllMatchIn(get(page)).map(found => found.group(1) -> found.group(2)).toSet shouldBe
            shown.map(asset => asset.persistedId -> s"?c=${asset.fileKey}").toSet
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
}
