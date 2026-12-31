package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestAltitudeApp
import ch.qos.logback.classic.Level
import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigValueFactory
import java.nio.file.Files
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.WatchFolderSpec
import altitude.core.service.scan.ScanResult
import altitude.core.util.NoSceneEmbedder

/** A server that starts with Import off in its config (`import.enabled`), on the data that a server with Import on has left */
@DoNotDiscover class ImportOffTests(override val testApp: Altitude) extends IntegrationTestCore with ExternalDirectories {

  private def configWith(isImportEnabled: String): Config =
    testApp.config.withValue(Const.Conf.IMPORT_ENABLED, ConfigValueFactory.fromAnyRef(isImportEnabled))

  /** Starts a server with this `import.enabled`, runs `work` once its startup scans have ended, and shuts it down */
  private def withServer[T](isImportEnabled: String)(work: Altitude => T): T = {
    val server = TestAltitudeApp.build(configWith(isImportEnabled))
    try {
      server.service.faceScan.startAll()
      server.service.nearDuplicateCheck.startAll()
      server.service.watchFolder.start((_, _) => Cancellable.alreadyCancelled)
      Await.result(server.service.externalFolder.start((_, _) => Cancellable.alreadyCancelled), 60.seconds)
      work(server)
    } finally TestAltitudeApp.shutDown(server)
  }

  test(
    "A server with Import off scans no folder, looks for no faces or duplicates, loads no Scene model and says so in the log") {

    /**
     * Setup:
     *
     * A Watch folder and an External folder, each on a directory of one image, and an asset in which nobody has looked for faces
     * and which waits for its duplicate check.
     *
     * Assertions:
     *
     * After the start neither directory has been looked at, and the asset is as it was. No scan starts, asked for or not. The
     * External folder shows as paused, which its row does not say, so it is scanned again by a server with Import on.
     *
     * Edge cases:
     *
     * A value that is neither true nor false is refused with the rest of the config, before a Migration, and names the key.
     */
    val (watched, shown) = (directory("watched"), directory("shown"))
    List(watched, shown).foreach(image(_, "a.png"))
    val watchFolder = testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", watched.toString))
    val archive = external(shown)
    val asset = testContext.persistAsset(user = Some(admin))
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_face_scanned = FALSE WHERE id = ?", asset.persistedId)
    }

    val lines = LoggedLine.during(withServer("false") {
      server =>
        val (watchFolders, folders) = (server.service.watchFolder, server.service.externalFolder)
        Await.result(watchFolders.scan(watchFolder.persistedId), 10.seconds) shouldBe ScanResult.NotStarted
        Await.result(folders.scan(archive.persistedId), 10.seconds) shouldBe ScanResult.NotStarted
        folders.statuses()(archive.folderId) shouldBe ExternalFolderStatus.Paused
        an[IllegalOperationException] should be thrownBy folders.scanNow(archive.persistedId)
        eventually(server.service.faceScan.isIdle shouldBe true)
        eventually(server.service.nearDuplicateCheck.isIdle shouldBe true)
        server.sceneEmbedder shouldBe NoSceneEmbedder
    })

    lines.filter(_.level == Level.INFO).map(_.message).filter(_.contains(Const.Conf.IMPORT_ENABLED)) should have size 1
    testContext.watchFolderMemory(watchFolder.persistedId) shouldBe empty
    memory(archive) shouldBe empty
    testContext.isFaceScanned(asset.persistedId) shouldBe false
    testApp.txManager.asReadOnly(testApp.DAO.nearDuplicate.getWaiting) should contain(asset.persistedId)
    stored(archive).isPaused shouldBe false

    val refused = the[ConfigException] thrownBy Altitude.prepareConfig(configWith("maybe"))
    refused.getMessage should include(Const.Conf.IMPORT_ENABLED)
  }

  test("With Import off no asset of an External folder is purged or removed, and one whose file is back returns once it is on") {

    /**
     * Setup:
     *
     * An External folder with six images. The first was deleted, scans removed its asset, and its Recovery window has ended, but
     * the daily job has not run. The second is deleted too. Then the server starts with Import off, where as many scans are asked
     * for as would remove an asset, and its daily job runs. The first file comes back, and the server starts with Import on.
     *
     * Assertions:
     *
     * With Import off the first asset stays a Recoverable asset, and the second stays in the Library. With Import on the first is
     * in the Library again.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 6))
    val (gone, missed) = (assetAt(archive, "1.png"), assetAt(archive, "2.png"))
    val bytes = Files.readAllBytes(dir.resolve("1.png"))
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    letDaysPass(31)
    Files.delete(dir.resolve("2.png"))

    withServer("false") {
      server =>
        for (_ <- 1 to 2) {
          testContext.letExternalFilesRest()
          Await.result(server.service.externalFolder.scan(archive.persistedId), 60.seconds): Unit
        }
        server.runDailyTasks()
    }
    afterThePurgeQueue()
    liveAssets should contain(missed.persistedId)
    isPurged(gone) shouldBe false
    keptOf(gone.persistedId).isRecoverable shouldBe true

    Files.write(dir.resolve("1.png"), bytes)
    withServer("true") {
      server =>
        testContext.letExternalFilesRest()
        Await.result(server.service.externalFolder.scan(archive.persistedId), 60.seconds): Unit
        eventually(liveAssets should contain(gone.persistedId))
    }
  }
}
