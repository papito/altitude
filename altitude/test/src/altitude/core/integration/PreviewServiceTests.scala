package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestAltitudeApp
import altitude.test.TestRawFiles
import altitude.test.TestVideos
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.BackupFormat
import altitude.core.models.EditRecipe
import altitude.core.models.SeenVersion
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.service.EditRenderService
import altitude.core.service.EditRenderService.Outcome
import altitude.core.service.PreviewService
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.ServerRestore
import altitude.core.util.Sha256

/** The Previews that a Backup leaves out, and that the server makes again after a Server restore */
@DoNotDiscover class PreviewServiceTests(override val testApp: Altitude) extends ServerBackups {

  test("A Backup without Previews is restored, and the start makes them again") {

    /**
     * Setup:
     *
     * A photo with a rendered Edit, a Video, a raw file, an asset in an External folder, and four photos whose originals are
     * lost, cut short, damaged without a change of size, and unreadable. A backup runs in each format, with the option to leave
     * out Previews. Each Backup is restored into a new server, on which an instance is then started.
     *
     * Assertions:
     *
     * Each Backup lacks the Previews of the photo, the Video and the raw file, the edited one included, and the raw file's Camera
     * picture. It has every other file that can be read. Its manifest counts the images left out apart from the files that it
     * holds and the originals that it lacks, of which the damaged one of the right size is none. Those three assets alone wait
     * for their Previews on the new server. After its start none does, and each image has the bytes that it had.
     *
     * Edge cases:
     *
     * Where the server can read any file, a second lost original stands in for the unreadable one. The asset of the lost original
     * waited for its Preview on the original server too, and does not on the new one.
     */
    val photo = imported()
    testApp.service.assetEdit.save(photo.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), admin)
    eventually(testApp.service.assetEdit.status(photo.persistedId).renderedVersion should not be empty)
    val video = imported("clip.mp4", Files.readAllBytes(TestVideos.oneFace))
    val raw = imported("photo.nef", TestRawFiles.nef(1400))
    val remade = List(photo, video, raw).map(_.persistedId)
    withImages(directory("photos"), Seq("dunes.png"))
    val List(lost, cut, damaged, unreadable) = List.fill(4)(imported()): @unchecked
    Files.delete(testContext.storedFile(lost))
    markNeedingPreview(lost.persistedId)
    Files.write(testContext.storedFile(cut), Files.readAllBytes(testContext.storedFile(cut)).dropRight(1))
    Files.write(testContext.storedFile(damaged), Files.readAllBytes(testContext.storedFile(damaged)).map(byte => (~byte).toByte))

    val stored = filesOf(storeOf(testApp.config))
    val leftOut = remakableAmong(stored).keySet.filter(path => remade.exists(path.contains(_)))
    leftOut should have size 5
    if (unreadableFiles)
      Files.setPosixFilePermissions(testContext.storedFile(unreadable), PosixFilePermissions.fromString("---------"))
    else Files.delete(testContext.storedFile(unreadable))

    val destination = directory("backups")
    val backups = new BackupService(testApp)
    for (format <- BackupFormat.values) withClue(s"$format: ") {
      backups.save(entered(destination, format, leavesOutPreviews = true))
      completed(backups.start())
      val backup = Backup.allIn(destination).head
      backup.format shouldBe format
      val held = contentOf(backup)
      held shouldBe stored -- leftOut - testContext.storedOriginal(unreadable)
      val manifest = Backup.read(backup.path)(_.manifest)
      (manifest.leftOutPreviews, manifest.files, manifest.lackedOriginals) shouldBe (leftOut.size, held.size, 3)

      withNewServer {
        server =>
          ServerRestore(server, backup.path).run()
          onDatabaseOf(server)(needingPreview()) shouldBe remade.toSet

          val restored = TestAltitudeApp.build(server)
          try {
            restored.service.editRender.requeuePendingRenders()
            restored.service.preview.queueMissing()
            eventually {
              restored.txManager.asReadOnly(needingPreview()) shouldBe empty
              withoutRevisions(remakableAmong(filesOf(storeOf(server)))) shouldBe withoutRevisions(remakableAmong(stored))
            }
          } finally TestAltitudeApp.shutDown(restored)
      }
    }
  }

  test("An original that cannot be decoded is given up on, and one that cannot be read is tried again at the next start") {

    /**
     * Setup:
     *
     * Three assets that wait for their Previews: a photo whose original is no image any more, and a photo and a Video whose
     * originals cannot be read. The Previews are queued as at a start, then once more after both originals can be read again.
     *
     * Assertions:
     *
     * The first start warns of each of the three and stores no Preview. Only the two whose originals it could not read go on
     * waiting. The second start makes their Previews with the bytes that they had.
     *
     * Each start is one Background task under the Library's name. It counts every Preview that was dealt with, made or not, and
     * ends as finished.
     */
    val List(broken, photo, video) =
      List(imported(), imported(), imported("clip.mp4", Files.readAllBytes(TestVideos.oneFace))): @unchecked
    val waiting = List(broken, photo, video)
    val previews = waiting.map(asset => Sha256.hex(previewOf(asset)))
    waiting.foreach {
      asset =>
        Files.delete(previewOf(asset))
        markNeedingPreview(asset.persistedId)
    }
    Files.writeString(testContext.storedFile(broken), "no image")
    val unreadable = List(photo, video).map(asset => testContext.storedFile(asset))
    val contents = unreadable.map(Files.readAllBytes)
    unreadable.foreach(testContext.makeUnreadable)
    val reports = reportsOf(TaskPhase.RestoringPreviews)
    // A finished task has no more reports, so the last one of each task is its end
    def ended = reports().filter(_.state != TaskState.Running).map(report => (report.state, report.done, report.total))

    LoggedLine.capturing {
      lines =>
        testApp.service.preview.queueMissing()
        eventually {
          val warnings = lines().filter(_.level == Level.WARN).map(_.message)
          waiting.filterNot(asset => warnings.exists(_.contains(asset.persistedId))) shouldBe empty
        }
    }
    eventually(ended shouldBe List((TaskState.Finished, 3, Some(3))))
    marked() shouldBe Set(photo.persistedId, video.persistedId)
    waiting.map(previewOf).filter(Files.exists(_)) shouldBe empty

    unreadable.zip(contents).foreach {
      (file, bytes) =>
        Files.delete(file)
        Files.write(file, bytes)
    }
    testApp.service.preview.queueMissing()
    eventually(ended.tail shouldBe List((TaskState.Finished, 2, Some(2))))
    marked() shouldBe empty
    waiting.map(previewOf).filter(Files.exists(_)).map(Sha256.hex(_)) shouldBe previews.tail
    reports().map(report => (report.taskClass, report.label)).distinct shouldBe
      List((TaskClass.Preview, Some(testContext.repository.name)))
  }

  test("Previews that a stopped queue refuses are taken off their Background task, which then ends") {

    /**
     * Setup:
     *
     * An asset that waits for its Preview, and a service of the test's own that is shut down, as when the server stops.
     *
     * Assertions:
     *
     * The task of the Previews that the service is told to queue ends as finished, with a total of 0. The asset goes on waiting.
     */
    val asset = imported()
    markNeedingPreview(asset.persistedId)
    val services = testApp.service
    val stopped = new PreviewService(
      testApp.txManager,
      testApp.DAO.asset,
      services.asset,
      services.version,
      services.editRender,
      services.progress,
      services.repository,
      services.fileStores,
      testApp.renderPool
    )
    stopped.shutdown()
    val reports = reportsOf(TaskPhase.RestoringPreviews)

    stopped.queueMissing()
    eventually {
      reports().lastOption.map(report => (report.state, report.done, report.total)) shouldBe
        Some((TaskState.Finished, 0, Some(0)))
    }
    marked() shouldBe Set(asset.persistedId)
  }

  test("A Preview is not kept if its asset is marked for purging while it is made") {

    /**
     * Setup:
     *
     * An asset that waits for its Preview. A transaction that marks it for purging is held open until the Preview is made and
     * waits to be recorded. No purge follows, so nothing else deletes files.
     *
     * Assertions:
     *
     * The Preview is deleted, as a purge may have deleted the files of the asset by then.
     */
    val asset = imported()
    Files.delete(previewOf(asset))
    markNeedingPreview(asset.persistedId)

    contendOutside(update("UPDATE asset SET is_recycled = TRUE, is_purged = TRUE WHERE id = ?", asset.persistedId)) {
      testApp.service.preview.make(asset.persistedId)
    }
    testContext.storedImages(asset.persistedId) shouldBe empty
  }

  test("An edited asset waits for its Preview until its edited one is there too") {

    /**
     * Setup:
     *
     * A photo with a rendered Edit, as a Server restore leaves it: with no image but its original, its Edit to be rendered, and
     * waiting for its Preview. The Display image cannot be stored at first.
     *
     * Assertions:
     *
     * The photo goes on waiting although its unedited Preview is made, as it shows the edited one. Once the images can be stored,
     * the next attempt makes the edited Preview, and the photo no longer waits.
     */
    val assetId = imported().persistedId
    testApp.service.assetEdit.save(assetId, 0, EditRecipe.Identity.copy(exposure = 1), admin)
    eventually(testApp.service.assetEdit.status(assetId).renderedVersion should not be empty)
    testApp.service.fileStore.namesOf(assetId, Const.DataStore.PREVIEW) should have size 2
    FileUtils.deleteDirectory(testContext.storedImage(assetId, AssetImage.Preview("")).getParent.toFile)
    testApp.txManager.withTransaction(update("UPDATE asset_edit SET rendered_version = NULL WHERE asset_id = ?", assetId))
    markNeedingPreview(assetId)

    breakFileStore(testContext.repository, Const.DataStore.DISPLAY)
    testApp.service.preview.make(assetId)
    Files.exists(testContext.storedImage(assetId, AssetImage.Preview(""))) shouldBe true
    marked() shouldBe Set(assetId)

    restoreFileStore(testContext.repository, Const.DataStore.DISPLAY)
    testApp.service.preview.make(assetId)
    testContext.editedImage(assetId, Const.DataStore.PREVIEW) should not be empty
    marked() shouldBe empty
  }

  test("The Edit of a raw file waits until its Camera picture is made again") {

    /**
     * Setup:
     *
     * A raw file with an Edit that was never rendered, as a Server restore without Previews leaves it: with no image but its
     * original, and waiting for its Preview. Only the renders that the test asks for run.
     *
     * Assertions:
     *
     * Without the Camera picture, a save is refused as it is when the original is missing. A render waits, and the Edit still
     * counts as not rendered. Making the Preview makes the Camera picture too and renders the Edit.
     */
    val assetId = imported("photo.nef", TestRawFiles.nef(1400)).persistedId
    val edits = testApp.service.assetEdit
    val renders = testApp.service.editRender
    val brighter = EditRecipe.Identity.copy(exposure = 1)
    renders.debounce = 1.hour
    try {
      edits.save(assetId, 0, brighter, admin)
      AssetImage.uneditedAt("").foreach(testApp.service.fileStore.deleteImage(assetId, _))
      markNeedingPreview(assetId)

      intercept[IllegalOperationException](edits.save(assetId, 1, brighter.copy(contrast = 10), admin)).msg shouldBe
        Const.Msg.Err.ORIGINAL_MISSING
      renders.render(assetId) shouldBe Outcome.Waiting
      edits.status(assetId).renderedVersion shouldBe None

      testApp.service.preview.make(assetId)
      testContext.storedImages(assetId) shouldBe Set("preview.webp", "camera.jpg", "preview-r1.webp", "display-r1.webp")
      edits.status(assetId).renderedVersion shouldBe Some(1)
      marked() shouldBe empty
    } finally renders.debounce = EditRenderService.DEBOUNCE
  }

  test("The Previews of an asset whose version is being changed are left for the next start") {

    /**
     * Setup:
     *
     * A photo with a second version, which waits for its Previews, as a Server restore without them leaves it. As the second
     * version is about to be deleted, they are made. They are made again after the delete.
     *
     * Assertions:
     *
     * The first time none is made and the photo goes on waiting, so that no Preview of the deleted version is left. The second
     * time the first version has its Preview, and the photo no longer waits.
     */
    val asset = imported()
    val assetId = asset.persistedId
    val latest = testContext.addVersion(asset, IntegrationTestUtil.generateRandomImagBytesBgr(44))
    List(asset, latest).foreach(version => testApp.service.fileStore.deleteImage(assetId, AssetImage.Preview(version.fileKey)))
    markNeedingPreview(assetId)

    testApp.service.version.beforeCompletion = _ => {
      testApp.service.preview.make(assetId)
      marked() shouldBe Set(assetId)
      Files.exists(testContext.storedImage(assetId, AssetImage.Preview(latest.fileKey))) shouldBe false
    }
    try testApp.service.version.deleteLatest(assetId, SeenVersion.of(latest)): Unit
    finally testApp.service.version.beforeCompletion = _ => ()

    testApp.service.preview.make(assetId)
    testContext.storedFiles(assetId) shouldBe Set("files.png", "preview.webp")
    marked() shouldBe empty
  }

  private def markNeedingPreview(assetId: String): Unit =
    testApp.txManager.withTransaction(update("UPDATE asset SET needs_preview = TRUE WHERE id = ?", assetId))

  private def marked(): Set[String] = testApp.txManager.asReadOnly(needingPreview())

  private def previewOf(asset: Asset): Path = testContext.storedImage(asset.persistedId, AssetImage.Preview(""))

  /** The Previews, edited ones too, and the Camera pictures among the files by path that a store has */
  private def remakableAmong(files: Map[String, String]): Map[String, String] =
    files.filter((path, _) => List(Const.DataStore.PREVIEW, Const.DataStore.CAMERA).exists(kind => path.contains(s"/$kind/")))

  /** The files under names without the revision of an edited image, which a second render of the same Edit does not reuse */
  private def withoutRevisions(files: Map[String, String]): Map[String, String] =
    files.map((path, sha256) => path.replaceAll("-r\\d+", "-r") -> sha256)
}
