package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestObjectStore
import altitude.test.TestRawFiles
import altitude.test.TestVideos
import ch.qos.logback.classic.Level
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.*
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable.ListBuffer

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.Settings
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.migration.LargePreviews
import altitude.core.service.migration.MigrationService
import altitude.core.service.migration.StepContext
import altitude.core.util.Sha256

/** The step of schema version 10 that makes the Large Previews of what was imported before it */
@DoNotDiscover class LargePreviewsTests(override val testApp: Altitude) extends ServerBackups {

  override def afterEach(): Unit =
    try {
      // No new schema here: on PostgreSQL it gives the vector type a new ID, and the statements that the pool's connections have
      // prepared would fail in every later suite
      testApp.txManager.withTransaction {
        update("UPDATE system SET version = ?, upgrading_to = NULL, server_id = NULL", testApp.schemaVersion)
        update("DELETE FROM migration_step")
      }
      val database = Altitude.sqliteFileOf(testApp.config).getParent
      Option(database.toFile.listFiles).toList.flatten.filter(_.getName.startsWith("altitude-v")).foreach(_.delete())
    } finally super.afterEach()

  /** Takes the database and the store back to version 9: the Large Previews are deleted. They are returned, by path. */
  private def downgraded(): Map[Path, String] = {
    val made = largePreviews
    made.keys.foreach(Files.delete)
    testApp.txManager.withTransaction {
      update("UPDATE system SET version = 9")
      update("DELETE FROM migration_step")
    }
    made
  }

  private def migrate(objectStores: Map[String, ObjectStore] = Map.empty): Unit =
    MigrationService(testApp.config, testApp.txManager).migrate(objectStores)

  /** The messages of the warnings that the upgrade logs */
  private def warningsOf(upgrade: => Unit): Seq[String] =
    LoggedLine.during(upgrade).filter(_.level == Level.WARN).map(_.message)

  private def version: Int = testApp.service.system.readMetadata.version

  /** The checksum of each Large Preview in the store, by path */
  private def largePreviews: Map[Path, String] =
    filesOf(storeOf(testApp.config)).collect {
      case (path, checksum) if path.contains("/large-preview/") => storeOf(testApp.config).resolve(path) -> checksum
    }

  private def random(size: Int = 40): Array[Byte] = IntegrationTestUtil.generateRandomImagBytesBgr(size)

  private def photo(): Asset = testContext.addFile("photo.png", random())

  private def set(asset: Asset, columns: String): Unit =
    testApp.txManager.withTransaction(update(s"UPDATE asset SET $columns WHERE id = ?", asset.persistedId))

  test("An upgrade makes the Large Preview of every version as an import does, and touches no asset") {

    /**
     * Setup:
     *
     * A recycled photo with a second version, a raw file, a Video and an External asset. The Library has the Preview of a Video
     * accept dark frames, and the Video begins with one. The database and the store are then taken back to version 9.
     *
     * Assertions:
     *
     * The upgrade makes the five Large Previews with the bytes that the import gave them. No asset has another Date Updated.
     *
     * Edge cases:
     *
     * The same batch run again reports the same and leaves the same files, as after a crash between its files and its commit.
     */
    testApp.settings.saveOverrides(Map(Settings.VIDEO_PREVIEW_MIN_LUMINANCE -> Some("0")))
    val recycled = photo()
    testContext.addVersion(recycled, random(50))
    set(recycled, "is_recycled = TRUE")
    testContext.addFile("dunes.nef", TestRawFiles.nef(1400))
    testContext.addFile("clip.mp4", Files.readAllBytes(TestVideos.blackLeader))
    val dir = directory()
    image(dir, "2026/a.png")
    testContext.importExternal(external(dir), "2026/a.png")
    val made = downgraded()
    made should have size 5
    def updatedAt = testApp.txManager.asReadOnly(query("SELECT id, updated_at FROM asset ORDER BY id"))
    val before = updatedAt

    migrate()

    (version, largePreviews, updatedAt) shouldBe (testApp.schemaVersion, made, before)

    val context = StepContext(testApp.config, Map.empty)
    def batch = testApp.txManager.withTransaction(LargePreviews.nextBatch(context, after = None))
    val first = batch
    first.map(_.done) shouldBe Some(4)
    batch shouldBe first
    largePreviews shouldBe made
  }

  test("An upgrade leaves out the assets that have no original, or are to have none") {

    /**
     * Setup:
     *
     * Assets whose originals are gone: one marked for purging, one whose import is unfinished, one in a deleted Library, and a
     * Recoverable asset, whose External folder was removed. And a photo that has its original.
     *
     * Assertions:
     *
     * The upgrade succeeds, and only the photo gets a Large Preview.
     */
    val List(purged, unfinished, kept) = List.fill(3)(photo()): @unchecked
    val dir = directory()
    val file = image(dir, "a.png")
    val archive = external(dir)
    testContext.importExternal(archive, "a.png")
    externalFolders.remove(archive.persistedId) shouldBe 1
    testApp.txManager.asReadOnly(query("SELECT id FROM asset WHERE is_recoverable = TRUE")) should have size 1
    set(purged, "is_recycled = TRUE, is_purged = TRUE")
    set(unfinished, "is_pipeline_processed = FALSE")
    val originals = file :: List(purged, unfinished).map(testContext.storedFile)
    val preview = testContext.storedImage(kept.persistedId, AssetImage.LargePreview(""))

    switchContextRepo(testContext.persistRepository())
    val ofDeleted = testContext.storedFile(photo())
    val made = downgraded()
    testApp.txManager.withTransaction(
      update("UPDATE repository SET is_deleted = TRUE WHERE id = ?", RequestContext.getRepository.persistedId))
    (ofDeleted :: originals).foreach(Files.delete)

    migrate()

    version shouldBe testApp.schemaVersion
    largePreviews shouldBe Map(preview -> made(preview))
  }

  test("A missing or undecodable original stops the upgrade until it is back, and the finished batches stay") {

    /**
     * Setup:
     *
     * More photos than one batch takes. In the last batch, one original is missing and one is no image any more. The upgrade
     * runs, then again after the missing original is back, and once more when the other one is too. Before the second run a Large
     * Preview of the first batch is deleted.
     *
     * Assertions:
     *
     * The first two runs fail, and the database stays at version 9. The log names each broken asset with the path of its
     * original, and the error names neither. The rest of their batch is done all the same. The third run finishes the upgrade.
     *
     * Edge cases:
     *
     * The deleted Large Preview is not made again, as the retries begin after the last finished batch.
     */
    val photos = List.fill(19)(photo()).sortBy(_.persistedId)
    val made = downgraded()
    val List(missing, undecodable) = photos.takeRight(3).take(2): @unchecked
    val originals = List(missing, undecodable).map(testContext.storedFile)
    val contents = originals.map(Files.readAllBytes)
    Files.delete(originals.head)
    Files.writeString(originals.last, "no image")
    def previewOf(asset: Asset): Path = testContext.storedImage(asset.persistedId, AssetImage.LargePreview(""))
    def putBack(index: Int): Unit = Files.write(originals(index), contents(index)): Unit

    def failed(broken: List[Asset]): Unit = {
      var message = ""
      val errors = LoggedLine
        .during { message = intercept[IllegalStateException](migrate()).getMessage }
        .filter(line => line.level == Level.ERROR)
        .map(_.message)
      for (asset <- List(missing, undecodable)) {
        val named =
          errors.exists(line => line.contains(asset.persistedId) && line.contains(testContext.storedFile(asset).toString))
        named shouldBe broken.contains(asset)
        (message should not).include(asset.persistedId)
      }
      (message should not).include(storeOf(testApp.config).toString)
      version shouldBe 9
    }

    failed(broken = List(missing, undecodable))
    largePreviews shouldBe made -- List(missing, undecodable).map(previewOf)

    Files.delete(previewOf(photos.head))
    putBack(0)
    failed(broken = List(undecodable))

    putBack(1)
    migrate()
    version shouldBe testApp.schemaVersion
    largePreviews shouldBe made - previewOf(photos.head)
  }

  test("An External asset whose file is missing, or not the one it was imported from, is left out") {

    /**
     * Setup:
     *
     * An External folder with four photos. One is as it was. One is gone, as where the drive is away. The other two are replaced
     * by other pictures, as where another disk is mounted in place of the right one: one unseen by any scan, and one that a scan
     * has found changed and read.
     *
     * Assertions:
     *
     * The upgrade succeeds, and the photo that is as it was gets its Large Preview. The others get none, and one warning each,
     * with the asset and the path of the file.
     */
    val dir = directory()
    val names = List("same.png", "gone.png", "unseen.png", "scanned.png")
    names.foreach(image(dir, _))
    val archive = external(dir)
    testContext.importExternal(archive, names*)
    val List(same, gone, unseen, scanned) = names.map(assetAt(archive, _)): @unchecked
    val made = downgraded()
    Files.delete(dir.resolve("gone.png"))
    for (name <- List("unseen.png", "scanned.png")) image(dir, name, size = 60)
    val replaced = dir.resolve("scanned.png")
    testApp.txManager.withTransaction(
      update(
        "UPDATE external_file SET state = 'changed', size_bytes = ?, modified_at = ?, new_checksum = ? WHERE asset_id = ?",
        Files.size(replaced),
        Files.getLastModifiedTime(replaced).toMillis,
        Sha256.hex(replaced),
        scanned.persistedId
      ))

    val warnings = warningsOf(migrate())

    version shouldBe testApp.schemaVersion
    val preview = testContext.storedImage(same.persistedId, AssetImage.LargePreview(same.fileKey))
    largePreviews shouldBe Map(preview -> made(preview))
    for ((asset, name) <- List(gone -> "gone.png", unseen -> "unseen.png", scanned -> "scanned.png"))
      warnings.count(line => line.contains(asset.persistedId) && line.contains(s"/$name")) shouldBe 1
  }

  test("A Library whose files this server may not use is left out, and the upgrade goes on") {

    /**
     * Setup:
     *
     * A Library on an Object store with more assets than one batch takes, and a photo in a Library on This server. First the
     * server has no ID, as after a Server restore, and its config names no Object store. Then it has one, and the Library's
     * marker names another server.
     *
     * Mocks:
     *
     * The Object store is a local stub that has only the marker and refuses all else.
     *
     * Assertions:
     *
     * The upgrade succeeds each time and counts every asset. It warns once about the Library. It asks the Object store for the
     * marker alone, and only where the server has an ID. The photo on This server gets its Large Preview.
     */
    val remote = testContext.keepOnObjectStore(testContext.repository, isMarked = false)
    switchContextRepo(remote)
    for (_ <- 1 to 20) testContext.insertAsset(testContext.makeAsset(Some(remote), user = Some(admin)))
    switchContextRepo(testContext.persistRepository())
    photo()
    val marker = s"/${remote.persistedId}/library.json"
    val requests = ListBuffer[String]()
    val stub = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    stub.createContext(
      "/",
      exchange => {
        val path = exchange.getRequestURI.getPath
        requests.synchronized(requests += s"${exchange.getRequestMethod} $path")
        val body = s"""{"id": "${remote.persistedId}", "server_id": "another"}""".getBytes
        if (path.endsWith(marker)) exchange.sendResponseHeaders(200, body.length) else exchange.sendResponseHeaders(403, -1)
        if (path.endsWith(marker)) exchange.getResponseBody.write(body)
        exchange.close()
      }
    )
    stub.start()

    try {
      val store = TestObjectStore.like(TestObjectStore.closed, Some(s"http://127.0.0.1:${stub.getAddress.getPort}"))
      val cases = List(None -> Map.empty[String, ObjectStore], Some("this") -> Map(TestObjectStore.NAME -> store))
      for ((serverId, objectStores) <- cases) withClue(s"$serverId: ") {
        val made = downgraded()
        testApp.txManager.withTransaction(update("UPDATE system SET server_id = ?", serverId.orNull))

        val warnings = warningsOf(migrate(objectStores))

        version shouldBe testApp.schemaVersion
        warnings.count(_.contains(remote.persistedId)) shouldBe 1
        val step = testApp.txManager.asReadOnly(testApp.DAO.migrationStep.getAll).loneElement
        (step.done, step.total) shouldBe (21, Some(21))
        requests.toSet shouldBe serverId.map(_ => s"GET /${store.bucket}$marker").toSet
        largePreviews shouldBe made
        made should have size 1
      }
    } finally stub.stop(0)
  }
}
