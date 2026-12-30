package altitude.core.integration

import altitude.test.InterceptedHttp
import altitude.test.LoggedLine
import altitude.test.TestRawFiles
import ch.qos.logback.classic.Level
import java.net.ConnectException
import java.nio.file.Files
import java.sql.SQLException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span
import software.amazon.awssdk.http.HttpExecuteResponse
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ObjectStoreException.Reason
import altitude.core.StorageException
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe
import altitude.core.models.Repository
import altitude.core.service.AssetEditService.EditedImage
import altitude.core.service.EditRenderService
import altitude.core.service.EditRenderService.Outcome
import altitude.core.service.filestore.StorageState

@DoNotDiscover class EditRenderServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private def edits = testApp.service.assetEdit
  private def renders = testApp.service.editRender

  private val brighter = EditRecipe.Identity.copy(exposure = 0.4)
  private val warmer = brighter.copy(temperature = 15)
  private val contrasty = warmer.copy(contrast = 20)
  private val halfCrop = EditRecipe.Identity.copy(crop = Some(EditCrop(0, 0, 0.5, 1)), aspect = "free", cropFitted = false)

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(100, Millis)))(f)

  /** Runs `f` with the render delay at an hour, so a queued render never races the one the test runs itself */
  private def withDebounce[T](f: => T): T = {
    renders.debounce = scala.concurrent.duration.DurationInt(1).hour
    try f
    finally renders.debounce = EditRenderService.DEBOUNCE
  }

  private def lastRev(assetId: String): Int = testApp.txManager.asReadOnly {
    query("SELECT last_rev FROM asset_edit WHERE asset_id = ?", assetId).head("last_rev").toString.toInt
  }

  /** Every file that the store has of the asset's edited images, of whatever revision */
  private def editedImages(assetId: String): Set[String] = testContext.storedImages(assetId) - "preview.webp"

  private def bothOf(rev: Int): Set[String] = Set(s"preview-r$rev.webp", s"display-r$rev.webp")

  /** The edited image that the asset shows, as it is served */
  private def bytesOf(assetId: String, kind: String): Array[Byte] =
    edits.editedImage(assetId, edits.status(assetId).rev, kind) match {
      case EditedImage.Current(image) => image.data
      case EditedImage.Moved(rev) => fail(s"Moved on to revision $rev")
    }

  private def decoded(assetId: String, kind: String): Mat =
    Imgcodecs.imdecode(new MatOfByte(bytesOf(assetId, kind)*), Imgcodecs.IMREAD_UNCHANGED)

  /** An asset imported through the whole pipeline from a gray JPEG of `width` × `height` */
  private def importedJpeg(width: Int, height: Int): Asset =
    val image = new Mat(height, width, CvType.CV_8UC3, new Scalar(90, 120, 150))
    val bytes = new MatOfByte()
    Imgcodecs.imencode(".jpg", image, bytes)
    val staged = testApp.service.staging.stage(bytes.toArray)
    testContext.addAsset(AssetWithData(testContext.makeAsset(), staged))

  test("Rendering an Edit replaces both edited images at the next revision") {

    /**
     * Setup:
     *
     * An imported image saved once and rendered; then saved again and rendered.
     *
     * Assertions:
     *
     * The first render stores both edited images as revision 1, named by the asset's `edit_rev` and the Edit's `rev`. The second
     * stores revision 2 with version 2 rendered, and the images of revision 1 are deleted.
     *
     * Edge cases:
     *
     * Rendering an already rendered Edit stores nothing: the state stays as it is.
     */
    withDebounce {
      val asset = testContext.persistAsset()
      val assetId = asset.persistedId

      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      val first = edits.status(assetId)
      (first.editVersion, first.renderedVersion, first.rev) shouldBe (1, Some(1), 1)
      testApp.service.asset.getById(assetId).editRev shouldBe 1
      editedImages(assetId) shouldBe bothOf(1)
      val firstPreview = bytesOf(assetId, Const.DataStore.PREVIEW)

      edits.save(assetId, 1, warmer, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(2, 2)
      val second = edits.status(assetId)
      (second.editVersion, second.renderedVersion, second.rev) shouldBe (2, Some(2), 2)
      editedImages(assetId) shouldBe bothOf(2)
      bytesOf(assetId, Const.DataStore.PREVIEW).sameElements(firstPreview) shouldBe false

      renders.render(assetId) shouldBe Outcome.UpToDate
      edits.status(assetId).rev shouldBe 2
    }
  }

  test("Edited images that are replaced during a backup stay until the asset is purged") {

    /**
     * Setup:
     *
     * An imported image saved once and rendered. While the purge queue is held, as during a backup, it is saved again and
     * rendered. After the hold the asset is purged.
     *
     * Assertions:
     *
     * The images of revision 1 stay beside those of revision 2, as the backup's copy of the database may name them. The purge
     * deletes them all.
     */
    withDebounce {
      val assetId = testContext.persistAsset().persistedId
      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)

      testApp.service.purgePipeline.holding {
        edits.save(assetId, 1, warmer, testContext.user)
        renders.render(assetId) shouldBe Outcome.Rendered(2, 2)
      }
      editedImages(assetId) shouldBe bothOf(1) ++ bothOf(2)

      testApp.service.library.recycleAssets(Set(assetId))
      testApp.service.purge.purgeSelectedAssets(Set(assetId)) shouldBe 1
      eventually(testContext.storedAsset(assetId) shouldBe None)
      testContext.storedImages(assetId) shouldBe empty
    }
  }

  test("Rendering an identity Edit clears the revision and removes its images without reusing a prior revision") {

    /**
     * Setup:
     *
     * An imported image saved and rendered; then reverted to the identity and rendered; then saved with its Edit again and
     * rendered.
     *
     * Assertions:
     *
     * The identity's render sets `edit_rev` to 0 with version 2 rendered and deletes both edited images, while `last_rev` stays
     * at 1, so the Edit saved again is rendered as revision 2 and no URL of the old images ever names the new ones.
     */
    withDebounce {
      val assetId = testContext.persistAsset().persistedId
      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)

      edits.save(assetId, 1, EditRecipe.Identity, testContext.user)
      renders.render(assetId) shouldBe Outcome.Original(2)
      val original = edits.status(assetId)
      (original.editVersion, original.renderedVersion, original.rev) shouldBe (2, Some(2), 0)
      testApp.service.asset.getById(assetId).editRev shouldBe 0
      editedImages(assetId) shouldBe Set.empty
      lastRev(assetId) shouldBe 1

      edits.save(assetId, 2, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(3, 2)
      editedImages(assetId) shouldBe bothOf(2)
    }
  }

  test("Rendering an identity Edit preserves images already stored by a newer render") {

    /**
     * Setup:
     *
     * An imported image saved and rendered, then reverted to the identity; the identity's render, between its commit and its
     * delete of the edited images, sees the Edit saved again and that save rendered.
     *
     * Assertions:
     *
     * The identity's render is `Original` and deletes the images of revision 1 alone: the later render's, of revision 2, stay.
     */
    withDebounce {
      val assetId = testContext.persistAsset().persistedId
      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      edits.save(assetId, 1, EditRecipe.Identity, testContext.user)

      renders.render(
        assetId,
        beforeDelete = () => {
          edits.save(assetId, 2, warmer, testContext.user)
          renders.render(assetId) shouldBe Outcome.Rendered(3, 2): Unit
        }) shouldBe Outcome.Original(2)

      editedImages(assetId) shouldBe bothOf(2)
      edits.status(assetId).rev shouldBe 2
    }
  }

  test("Saving an Edit during rendering discards the stale render and queues the asset again") {

    /**
     * Setup:
     *
     * An imported image saved once, and saved again between its render's read and write.
     *
     * Assertions:
     *
     * The render is discarded: none of its images are left in the store, and version 1 is never recorded rendered. The asset is
     * queued again, and the queue renders version 2, under a revision of its own.
     */
    val assetId = testContext.persistAsset().persistedId
    withDebounce(edits.save(assetId, 0, brighter, testContext.user))

    renders.render(assetId, beforeWrite = () => edits.save(assetId, 1, warmer, testContext.user): Unit) shouldBe
      Outcome.Discarded
    editedImages(assetId) shouldBe Set.empty
    edits.status(assetId).renderedVersion shouldBe None

    eventually {
      val state = edits.status(assetId)
      (state.editVersion, state.renderedVersion, state.rev) shouldBe (2, Some(2), 2)
    }
    editedImages(assetId) shouldBe bothOf(2)
  }

  test("Storing a render waits for a concurrent save and discards the stale Edit's images") {

    /**
     * Setup:
     *
     * An imported image saved twice. A transaction saving a third Edit, held open until a render of the asset waits for it.
     *
     * Assertions:
     *
     * The render, which has read version 2, is discarded once the save has committed: version 2 is never recorded rendered, and
     * its images are not left in the store.
     */
    withDebounce {
      val assetId = testContext.persistAsset().persistedId
      edits.save(assetId, 0, brighter, testContext.user)
      edits.save(assetId, 1, warmer, testContext.user)

      val outcome = new java.util.concurrent.atomic.AtomicReference[Outcome]()
      contendOutside(edits.save(assetId, 2, contrasty, testContext.user): Unit)(outcome.set(renders.render(assetId)))
      outcome.get shouldBe Outcome.Discarded
      edits.status(assetId).renderedVersion shouldBe None
      editedImages(assetId) shouldBe Set.empty
    }
  }

  /**
   * Runs `firstLocks` in a transaction on its own thread, then `second` in a transaction on another, and once `second` waits for
   * the first (a lock on PostgreSQL, the write connection on SQLite) or has ended, `firstThen` in the first's transaction, which
   * then commits. What either throws, including a deadlock the database broke, is rethrown here.
   */
  private def interleave(firstLocks: => Unit, second: => Unit, firstThen: => Unit): Unit = {
    val held = new java.util.concurrent.CountDownLatch(1)
    val go = new java.util.concurrent.CountDownLatch(1)
    val secondBackend = new java.util.concurrent.atomic.AtomicReference[Option[AnyRef]](None)
    val (firstThread, firstFailure) = onAnotherThread {
      testApp.txManager.withTransaction {
        firstLocks
        held.countDown()
        go.await(30, java.util.concurrent.TimeUnit.SECONDS): Unit
        firstThen
      }
    }
    try {
      held.await(30, java.util.concurrent.TimeUnit.SECONDS) shouldBe true
      val (secondThread, secondFailure) = onAnotherThread {
        testApp.txManager.withTransaction {
          if (testApp.dataSourceType == Const.DbEngineName.POSTGRES)
            secondBackend.set(Some(query("SELECT pg_backend_pid() AS pid").head("pid")))
          second
        }
      }
      def secondIsWaiting: Boolean = testApp.dataSourceType match {
        case Const.DbEngineName.POSTGRES =>
          secondBackend.get.exists(
            pid =>
              testApp.txManager.asReadOnly {
                query("SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", pid).exists(_("wait_event_type") == "Lock")
              })
        case _ => secondThread.getState == Thread.State.WAITING || secondThread.getState == Thread.State.TIMED_WAITING
      }
      eventually((secondIsWaiting || !secondThread.isAlive) shouldBe true)
      go.countDown()
      secondThread.join()
      firstThread.join()
      firstFailure.get.foreach(throw _)
      secondFailure.get.foreach(throw _)
    } finally {
      go.countDown()
      firstThread.join()
    }
  }

  test("Render writes and Edit saves acquire the asset and Edit locks in the same order") {

    /**
     * Setup:
     *
     * An imported image saved once and rendered. A transaction takes the locks a render's write takes, in its order: the asset's,
     * then, once a second save waits for it or is done, the Edit's.
     *
     * Assertions:
     *
     * Both commit, and the save is version 2. A save locking the Edit before the asset would deadlock against the render's write
     * on PostgreSQL, which breaks it by failing one of them.
     */
    val assetId = testContext.persistAsset().persistedId
    withDebounce {
      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId)
    }

    interleave(
      firstLocks = testApp.DAO.asset.lockUnpurged(assetId) shouldBe true,
      second = edits.save(assetId, 1, warmer, testContext.user): Unit,
      firstThen = testApp.DAO.assetEdit.getForUpdate(assetId).map(_.editVersion) should not be empty
    )
    edits.get(assetId).editVersion shouldBe 2
  }

  test("Quick successive saves render once using the latest version") {

    /**
     * Setup:
     *
     * An imported image saved twice at once, each save queueing a render.
     *
     * Assertions:
     *
     * The queue renders once, after the last save: version 2 as revision 1, version 1 never rendered.
     */
    val assetId = testContext.persistAsset().persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    edits.save(assetId, 1, warmer, testContext.user)

    eventually {
      val state = edits.status(assetId)
      (state.editVersion, state.renderedVersion, state.rev) shouldBe (2, Some(2), 1)
    }
    lastRev(assetId) shouldBe 1
  }

  test("Startup queues every Edit with an unrendered version") {

    /**
     * Setup:
     *
     * An imported image saved and rendered by the queue, its rendered version then cleared, as if the server had stopped before
     * the render, and the startup's requeue.
     *
     * Assertions:
     *
     * The requeue renders the Edit again, as the next revision.
     */
    val assetId = testContext.persistAsset().persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    eventually(edits.status(assetId).rev shouldBe 1)

    testApp.txManager.withTransaction(update("UPDATE asset_edit SET rendered_version = NULL WHERE asset_id = ?", assetId))
    renders.requeuePendingRenders()

    eventually {
      val state = edits.status(assetId)
      (state.renderedVersion, state.rev) shouldBe (Some(1), 2)
    }
  }

  test("Startup stops offering Edits and logs once when the render queue rejects the first one") {

    /**
     * Setup:
     *
     * Three imported images, each saved and rendered, their rendered versions then cleared, as if the server had stopped before
     * the renders, and the test's own render service, already shut down, queueing what is pending.
     *
     * Assertions:
     *
     * Of the three, the queue refuses the first, and the rest are not offered. Two WARN lines cover this Library's Edits: the
     * refusal, and how many of the three are not queued, naming the Library.
     */
    val assetIds = List.fill(3)(testContext.persistAsset().persistedId)
    assetIds.foreach(edits.save(_, 0, brighter, testContext.user))
    eventually(assetIds.map(edits.status(_).rev) shouldBe List(1, 1, 1))
    val pending = assetIds.map(_ => "?").mkString(", ")
    testApp.txManager.withTransaction(
      update(s"UPDATE asset_edit SET rendered_version = NULL WHERE asset_id IN ($pending)", assetIds*))
    val stopped = new EditRenderService(testApp)
    stopped.shutdown()
    val repository = testContext.repository.name

    try
      LoggedLine.capturing {
        lines =>
          stopped.requeuePendingRenders()
          def ofThese = lines().filter(
            line =>
              line.level.isGreaterOrEqual(Level.WARN) &&
                (assetIds.exists(line.message.contains) || line.message.contains(s"Repo: $repository")))
          eventually(ofThese should not be empty)
          // Anything else would be logged by now, as a closed queue refuses each offer at once
          Thread.sleep(500)
          ofThese.map(_.level) shouldBe List(Level.WARN, Level.WARN)
          ofThese.head.message should include("edit-render queue refused the Edit of asset")
          ofThese.last.message should include("3 of 3 offered to the edit-render queue are not queued")
      }
    finally
      testApp.txManager.withTransaction(
        update(s"UPDATE asset_edit SET rendered_version = edit_version WHERE asset_id IN ($pending)", assetIds*))
  }

  test("Rendering caps the Display image at 3840 px on its long edge and letterboxes the Preview to 200 px square") {

    /**
     * Setup:
     *
     * An imported 150 × 150 image cropped to its left half, and an imported 4000 × 300 image with an Exposure change, each
     * rendered.
     *
     * Assertions:
     *
     * The first's Display image is 75 × 150, and its edited Preview 200 × 200, transparent on either side of the image. The
     * second's Display image is 3840 × 288, its long edge brought down to the cap.
     */
    withDebounce {
      val small = testContext.persistAsset().persistedId
      edits.save(small, 0, halfCrop, testContext.user)
      renders.render(small) shouldBe Outcome.Rendered(1, 1)

      val display = decoded(small, Const.DataStore.DISPLAY)
      (display.width, display.height) shouldBe (75, 150)
      val preview = decoded(small, Const.DataStore.PREVIEW)
      (preview.width, preview.height, preview.channels) shouldBe (200, 200, 4)
      preview.get(100, 10)(3) shouldBe 0.0
      preview.get(100, 190)(3) shouldBe 0.0

      val large = importedJpeg(4000, 300).persistedId
      edits.save(large, 0, brighter, testContext.user)
      renders.render(large) shouldBe Outcome.Rendered(1, 1)
      val wide = decoded(large, Const.DataStore.DISPLAY)
      (wide.width, wide.height) shouldBe (3840, 288)
    }
  }

  test("An Edit of a raw file is measured and rendered from its Camera picture") {

    /**
     * Setup:
     *
     * An imported raw file, shot in portrait, that contains a thumbnail and a black photo stored 1400 × 900. An Edit keeps the
     * left half.
     *
     * Assertions:
     *
     * The upright size is 900 × 1400, and the edited size and the Display image are 450 × 1400. Auto-straighten reads the photo
     * too, and finds no lines in it.
     */
    val content = TestRawFiles.portrait(TestRawFiles.jpeg(160, 120), TestRawFiles.jpeg(1400, 900))
    withDebounce {
      val assetId = testContext.addFile("photo.rw2", content).persistedId

      val state = edits.save(assetId, 0, halfCrop, testContext.user)
      (state.upright, state.width, state.height) shouldBe (Some((900, 1400)), Some(450), Some(1400))
      edits.get(assetId).upright shouldBe Some((900, 1400))
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      val display = decoded(assetId, Const.DataStore.DISPLAY)
      (display.width, display.height) shouldBe (450, 1400)
      edits.autoStraighten(assetId, EditRecipe.Identity) shouldBe None
    }
  }

  test("Rendering skips purged assets and resets the render revision for missing or unreadable originals") {

    /**
     * Setup:
     *
     * Three imported images saved once each: one recycled and purged; one rendered, saved again, and its stored original deleted;
     * and one whose stored original is overwritten with bytes no decoder reads.
     *
     * Assertions:
     *
     * The purged asset's render stores nothing. The others are each recorded rendered at their version with revision 0, so they
     * show their original, keep no edited image (the first render's are deleted) and are not queued again at the next start. The
     * WARN line of the original no decoder reads carries the decoder's failure, so its stack trace is in the log.
     */
    val purged = testContext.persistAsset().persistedId
    val List(goneAsset, corruptAsset) = List.fill(2)(testContext.persistAsset()): @unchecked
    val (gone, corrupt) = (goneAsset.persistedId, corruptAsset.persistedId)
    withDebounce {
      for (assetId <- List(purged, gone, corrupt)) edits.save(assetId, 0, brighter, testContext.user)
      renders.render(gone) shouldBe Outcome.Rendered(1, 1)

      testApp.service.library.recycleAssets(Set(purged))
      testApp.service.purge.purgeSelectedAssets(Set(purged))
      eventually(testApp.txManager.asReadOnly(query("SELECT id FROM asset WHERE id = ?", purged)) shouldBe Nil)
      renders.render(purged) shouldBe Outcome.Gone
      editedImages(purged) shouldBe Set.empty

      edits.save(gone, 1, warmer, testContext.user)
      Files.delete(testContext.storedFile(goneAsset))
      Files.write(testContext.storedFile(corruptAsset), "not an image".getBytes): Unit
      renders.render(gone) shouldBe Outcome.Unrenderable(2)
      val corruptLines = LoggedLine.during(renders.render(corrupt) shouldBe Outcome.Unrenderable(1))
      corruptLines.filter(line => line.level == Level.WARN && line.message.contains(corrupt)).map(_.cause.isDefined) shouldBe
        Seq(true)
      for ((assetId, version) <- List(gone -> 2, corrupt -> 1)) {
        val state = edits.status(assetId)
        (state.editVersion, state.renderedVersion, state.rev) shouldBe (version, Some(version), 0)
        editedImages(assetId) shouldBe Set.empty
      }
      testApp.txManager.asReadOnly(testApp.DAO.assetEdit.pendingRenders()) should contain noneOf (gone, corrupt)
    }
  }

  test("An original that the store fails to read keeps the edited images, and the Edit renders once it can be read") {

    /**
     * Setup:
     *
     * An imported image saved and rendered, then saved again. Its stored original then cannot be read, though it is there.
     *
     * Assertions:
     *
     * The second render fails with a `StorageException`. The asset still shows the images of the first, and the Edit is still to
     * be rendered. Once the original can be read, it renders as revision 2.
     */
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId
    val stored = testContext.storedFile(asset)
    withDebounce {
      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      edits.save(assetId, 1, warmer, testContext.user)

      val original = Files.readAllBytes(stored)
      testContext.makeUnreadable(stored)
      intercept[StorageException](renders.render(assetId))
      val state = edits.status(assetId)
      (state.renderedVersion, state.rev, editedImages(assetId)) shouldBe (Some(1), 1, bothOf(1))

      Files.delete(stored)
      Files.write(stored, original)
      renders.render(assetId) shouldBe Outcome.Rendered(2, 2)
    }
  }

  test("After a render whose write fails, the former edited images are served") {

    /**
     * Setup:
     *
     * An imported image saved and rendered, then saved again. The second render stores its images, and then the write of its rows
     * fails.
     *
     * Assertions:
     *
     * The asset is still served the images of the first render, byte for byte, and the store has no others. The next render of
     * the Edit takes a revision that the failed one did not have, and the images of the first are deleted.
     *
     * Edge cases:
     *
     * Images that a crash left in the store, of a revision that no render ended with, are not served.
     */
    val assetId = testContext.persistAsset().persistedId
    withDebounce {
      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      edits.save(assetId, 1, warmer, testContext.user)
      def served = List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY).map(bytesOf(assetId, _).toSeq)
      val before = served

      // Not by `refuse`: on SQLite a trigger made before a read connection's first vector scan leaves that connection with the
      // database as it was, for the suites after this one
      intercept[SQLException](renders.render(assetId, beforeWrite = () => throw new SQLException("The write fails")))
      served shouldBe before
      editedImages(assetId) shouldBe bothOf(1)

      val leftBehind = AssetImage.Edited(Const.DataStore.PREVIEW, 2)
      testApp.service.fileStore.addImage(assetId, leftBehind, "left behind".getBytes)
      served shouldBe before
      renders.render(assetId) shouldBe Outcome.Rendered(2, 3)
      served should contain noElementsOf before
      editedImages(assetId) shouldBe bothOf(3) + "preview-r2.webp"
    }
  }

  test("A failed render retries after a delay and stores its images once the failure clears") {

    /**
     * Setup:
     *
     * An imported image whose Display image cannot be stored, though its edited Preview can, saved with the render delay at 100
     * ms; the store repaired a second later.
     *
     * Assertions:
     *
     * Nothing is rendered while the store is broken; once it is not, a retry after a growing delay renders the Edit with both
     * edited images. No image is left of the renders that failed.
     */
    val assetId = testContext.persistAsset().persistedId
    breakFileStore(testContext.repository, Const.DataStore.DISPLAY)
    renders.debounce = scala.concurrent.duration.DurationInt(100).millis
    try {
      edits.save(assetId, 0, brighter, testContext.user)
      Thread.sleep(1000)
      edits.status(assetId).renderedVersion shouldBe None
      restoreFileStore(testContext.repository, Const.DataStore.DISPLAY)

      eventually(edits.status(assetId).renderedVersion shouldBe Some(1))
      editedImages(assetId) shouldBe bothOf(edits.status(assetId).rev)
    } finally renders.debounce = EditRenderService.DEBOUNCE
  }

  test("A fatal error in one queued render leaves the queue running") {

    /**
     * Setup:
     *
     * As many imported images as the queue renders at once, saved with the render delay at 10 ms, whose queued renders throw an
     * `OutOfMemoryError`, as a render of a huge original may. Then one more image is saved, and one of the first is saved again,
     * with nothing thrown.
     *
     * Assertions:
     *
     * The new image and the one saved again are rendered, so no render that threw kept its place in the queue. The others stay
     * unrendered until the next startup.
     */
    val doomed = (1 to testApp.renderParallelism).map(_ => testContext.persistAsset().persistedId).toSet
    val healthy = testContext.persistAsset().persistedId
    val thrown = java.util.concurrent.atomic.AtomicInteger()
    renders.beforeQueuedRender = assetId =>
      if doomed.contains(assetId) then
        thrown.incrementAndGet(): Unit
        throw OutOfMemoryError("A render out of memory, as a test throws it")
    renders.debounce = scala.concurrent.duration.DurationInt(10).millis
    try {
      doomed.foreach(edits.save(_, 0, brighter, testContext.user))
      eventually(thrown.get shouldBe doomed.size)

      edits.save(healthy, 0, brighter, testContext.user)
      eventually {
        val state = edits.status(healthy)
        (state.renderedVersion, state.rev) shouldBe (Some(1), 1)
      }

      renders.beforeQueuedRender = _ => ()
      val again = doomed.head
      edits.save(again, 1, warmer, testContext.user)
      eventually(edits.status(again).renderedVersion shouldBe Some(2))
      (doomed - again).foreach(assetId => edits.status(assetId).renderedVersion shouldBe None)
    } finally {
      renders.beforeQueuedRender = _ => ()
      renders.debounce = EditRenderService.DEBOUNCE
    }
  }

  test("A stopped render service accepts no new work") {

    /**
     * Setup:
     *
     * An imported image saved once, not rendered, and a render service of its own with a delay of 10 ms, stopped.
     *
     * Assertions:
     *
     * Its `enqueue` neither fails nor renders: a second later the Edit is still not rendered.
     */
    val assetId = testContext.persistAsset().persistedId
    withDebounce(edits.save(assetId, 0, brighter, testContext.user))
    val stopped = EditRenderService(testApp)
    stopped.debounce = scala.concurrent.duration.DurationInt(10).millis
    stopped.shutdown()

    stopped.enqueue(assetId)
    Thread.sleep(1000)
    edits.status(assetId).renderedVersion shouldBe None
  }

  /**
   * Stands in for the Object store of one Library: it has the Library's marker and one original, and takes every upload, unless
   * `refusal` has another answer. Another Library finds nothing listening.
   */
  private class OneOriginalStore(libraryId: String, original: Array[Byte])
    extends (SdkHttpRequest => Option[HttpExecuteResponse]) {
    @volatile var refusal: SdkHttpRequest => Option[HttpExecuteResponse] = _ => None

    override def apply(request: SdkHttpRequest): Option[HttpExecuteResponse] = {
      if (!request.encodedPath.contains(libraryId)) throw new ConnectException("Nothing listens")
      refusal(request)
        .orElse(fileStores.markerFor(request))
        .orElse(Some(request.method match {
          case SdkHttpMethod.PUT => InterceptedHttp.response(200, Array.emptyByteArray)
          case SdkHttpMethod.DELETE => InterceptedHttp.response(204, Array.emptyByteArray)
          case _ => InterceptedHttp.response(200, original)
        }))
    }
  }

  private def isUploadOfDisplay(request: SdkHttpRequest): Boolean =
    request.method == SdkHttpMethod.PUT && request.encodedPath.contains(s"/${Const.DataStore.DISPLAY}/")

  /** What the Object store was asked for the asset, each file as `storedImages` names it */
  private def requestsFor(assetId: String): List[(SdkHttpMethod, String)] =
    for (request <- fileStores.requests if request.encodedPath.contains(assetId)) yield {
      val Array(kind, _, file) = request.encodedPath.split('/').takeRight(3): @unchecked
      request.method -> (kind + file.stripPrefix(assetId))
    }

  private val deletesOfFirst = bothOf(1).map(SdkHttpMethod.DELETE -> _)

  /**
   * An asset whose Edit is rendered as revision 1 and then saved as version 2, in a Library that is on an Object store from then
   * on and not checked yet, and what stands in for the Object store
   */
  private def editedOnObjectStore(): (String, Repository, OneOriginalStore) = {
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId
    withDebounce {
      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      edits.save(assetId, 1, warmer, testContext.user)
    }
    val original = Files.readAllBytes(testContext.storedFile(asset))
    val library = testContext.keepOnObjectStore(testContext.repository, isMarked = false)
    switchContextRepo(library)
    (assetId, library, OneOriginalStore(library.persistedId, original))
  }

  /** The edit version that is rendered, and the revision that the asset shows */
  private def shown(assetId: String): (Option[Int], Int) = {
    val state = edits.status(assetId)
    (state.renderedVersion, state.rev)
  }

  test("A render that an outage of the Object store cuts off waits, keeps the edited images, and is done after the outage") {

    /**
     * Setup:
     *
     * An Edit rendered as revision 1 and saved again, in a Library on an Object store. The Object store goes out as the queue's
     * render uploads the Display image, and is back later.
     *
     * Mocks:
     *
     * The HTTP answers of the Object store, so that the test needs none.
     *
     * Assertions:
     *
     * The Library becomes Unreachable. From then on a render waits: it asks nothing of the Object store and takes no revision.
     * The asset shows revision 1, whose images nothing has tried to delete. Once the Library is Reachable, the Edit is rendered
     * with nobody asking for it, and the images of revision 1 are deleted.
     */
    val (assetId, library, store) = editedOnObjectStore()
    val isOut = AtomicBoolean(false)
    store.refusal = request => {
      if (isUploadOfDisplay(request)) isOut.set(true)
      if (isOut.get) throw new ConnectException("Cut off by the test")
      None
    }

    renders.debounce = scala.concurrent.duration.DurationInt(100).millis
    try
      fileStores.answering(store) {
        fileStores.stateOf(library)
        eventually(fileStores.stateOf(library) should matchPattern {
          case StorageState.Unreachable(Reason.Unreachable, _) =>
        })
        // Longer than until the queue's next try
        Thread.sleep(1000)

        val (asked, taken) = (requestsFor(assetId), lastRev(assetId))
        renders.render(assetId) shouldBe Outcome.Waiting
        (requestsFor(assetId), lastRev(assetId)) shouldBe (asked, taken)
        shown(assetId) shouldBe (Some(1), 1)
        asked.toSet.intersect(deletesOfFirst) shouldBe empty

        store.refusal = _ => None
        fileStores.comeBack(library)
        eventually(shown(assetId) shouldBe (Some(2), taken + 1))
        eventually(requestsFor(assetId).toSet.intersect(deletesOfFirst) shouldBe deletesOfFirst)
      }
    finally renders.debounce = EditRenderService.DEBOUNCE
  }

  test("The renders of a Library that is not checked yet wait for the check and hold up no other Library's") {

    /**
     * Setup:
     *
     * An Edit to render in a Library on an Object store, whose check has no answer yet, and one in a Library on This server. The
     * startup's requeue.
     *
     * Mocks:
     *
     * The HTTP answers of the Object store, so that the test needs none.
     *
     * Assertions:
     *
     * A render in the first Library waits, and does not hold its thread until the check has ended. The Edit of the second is
     * rendered meanwhile, and nothing is asked of the Object store for the first. That one is rendered once the check has found
     * the Library Reachable.
     */
    val (assetId, library, store) = editedOnObjectStore()
    val other = testContext.persistRepository()
    val otherId = testContext.persistAsset(repository = Some(other)).persistedId
    switchContextRepo(other)
    withDebounce(edits.save(otherId, 0, brighter, testContext.user))
    switchContextRepo(library)
    val answered = CountDownLatch(1)
    store.refusal = request => {
      if (fileStores.markerFor(request).isDefined) answered.await()
      None
    }

    try
      fileStores.answering(store) {
        renders.render(assetId) shouldBe Outcome.Waiting
        renders.requeuePendingRenders()
        switchContextRepo(other)
        eventually(shown(otherId) shouldBe (Some(1), 1))
        fileStores.stateOf(library) shouldBe StorageState.NotChecked
        requestsFor(assetId) shouldBe empty

        answered.countDown()
        switchContextRepo(library)
        eventually(shown(assetId) shouldBe (Some(2), 2))
      }
    finally answered.countDown()
  }

  test("Uploads that a Reachable Object store goes on refusing end the retries and undo nothing") {

    /**
     * Setup:
     *
     * An Edit rendered as revision 1 and saved again, in a Library on an Object store that answers, and refuses the Display image
     * at every try.
     *
     * Mocks:
     *
     * The HTTP answers of the Object store, so that the test needs none.
     *
     * Assertions:
     *
     * After the last retry the Library is still Reachable, the asset shows revision 1, whose images nothing has tried to delete,
     * and the Edit is still to be rendered. The startup's requeue renders it, once the uploads are taken.
     */
    val (assetId, library, store) = editedOnObjectStore()
    val refused = AtomicInteger(0)
    store.refusal = request =>
      Option.when(isUploadOfDisplay(request)) {
        refused.incrementAndGet()
        InterceptedHttp.refusal(400, "InvalidRequest")
      }

    renders.debounce = scala.concurrent.duration.DurationInt(10).millis
    try
      fileStores.answering(store) {
        // The queue renders the Edit once the check that this begins has ended
        fileStores.stateOf(library)
        eventually(refused.get shouldBe EditRenderService.MAX_RETRIES + 1)
        // Longer than until one more try
        Thread.sleep(1000)
        refused.get shouldBe EditRenderService.MAX_RETRIES + 1
        fileStores.isReachable(library) shouldBe true
        shown(assetId) shouldBe (Some(1), 1)
        requestsFor(assetId).toSet.intersect(deletesOfFirst) shouldBe empty

        store.refusal = _ => None
        renders.requeuePendingRenders()
        eventually(shown(assetId)._1 shouldBe Some(2))
      }
    finally renders.debounce = EditRenderService.DEBOUNCE
  }
}
