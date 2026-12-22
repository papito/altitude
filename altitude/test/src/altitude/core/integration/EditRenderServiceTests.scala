package altitude.core.integration

import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.nio.file.Files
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

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe
import altitude.core.service.EditRenderService
import altitude.core.service.EditRenderService.Outcome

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

  /** The kinds of the asset's edited images on disk: its edited Preview and its Display image */
  private def editedImages(assetId: String): Set[String] =
    Set(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)
      .filter(kind => Files.isRegularFile(testApp.service.fileStore.editedImagePath(assetId, kind)))

  private val BOTH = Set(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)

  private def bytesOf(assetId: String, kind: String): Array[Byte] =
    Files.readAllBytes(testApp.service.fileStore.editedImagePath(assetId, kind))

  /** The temporary files a render stages its two edited images in before publishing them */
  private def stagedFiles(assetId: String): List[java.nio.file.Path] =
    List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY).map {
      kind =>
        val path = testApp.service.fileStore.editedImagePath(assetId, kind)
        path.resolveSibling(s".${path.getFileName}.tmp")
    }

  /** An edited image, decoded as stored */
  private def decoded(assetId: String, kind: String): Mat =
    Imgcodecs.imdecode(new MatOfByte(bytesOf(assetId, kind)*), Imgcodecs.IMREAD_UNCHANGED)

  /** An asset imported through the whole pipeline from a gray JPEG of `width` × `height` */
  private def importedJpeg(width: Int, height: Int): Asset =
    val image = new Mat(height, width, CvType.CV_8UC3, new Scalar(90, 120, 150))
    val bytes = new MatOfByte()
    Imgcodecs.imencode(".jpg", image, bytes)
    val staged = testApp.service.staging.stage(bytes.toArray)
    testApp.service.library.addAsset(AssetWithData(testContext.makeAsset(), staged))

  test("Rendering an Edit replaces both edited images at the next revision") {

    /**
     * Setup:
     *
     * An imported image saved once and rendered; then saved again and rendered.
     *
     * Assertions:
     *
     * The first render stores both edited images as revision 1, named by the asset's `edit_rev` and the Edit's `rev`. The second
     * stores revision 2 with version 2 rendered, and the asset still has one file of each kind, now the second render's.
     *
     * Edge cases:
     *
     * A render of an Edit rendered already stores nothing: the state stays as it is.
     */
    withDebounce {
      val asset = testContext.persistAsset()
      val assetId = asset.persistedId

      edits.save(assetId, 0, brighter, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      val first = edits.status(assetId)
      (first.editVersion, first.renderedVersion, first.rev) shouldBe (1, Some(1), 1)
      testApp.service.asset.getById(assetId).editRev shouldBe 1
      editedImages(assetId) shouldBe BOTH
      val firstPreview = bytesOf(assetId, Const.DataStore.PREVIEW)

      edits.save(assetId, 1, warmer, testContext.user)
      renders.render(assetId) shouldBe Outcome.Rendered(2, 2)
      val second = edits.status(assetId)
      (second.editVersion, second.renderedVersion, second.rev) shouldBe (2, Some(2), 2)
      editedImages(assetId) shouldBe BOTH
      bytesOf(assetId, Const.DataStore.PREVIEW).sameElements(firstPreview) shouldBe false

      renders.render(assetId) shouldBe Outcome.UpToDate
      edits.status(assetId).rev shouldBe 2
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
     * The identity's render sets `edit_rev` to 0 with version 2 rendered and deletes both edited images, while `last_rev` keeps
     *   1. The Edit saved again is rendered as revision 2, never 1 again, so no URL of the old images ever names the new ones.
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
      editedImages(assetId) shouldBe BOTH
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
     * The identity's render is `Original`, yet the later render's images stay at revision 2: the delete runs under the asset's
     * lock and only while the asset shows its original.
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

      editedImages(assetId) shouldBe BOTH
      edits.status(assetId).rev shouldBe 2
    }
  }

  test("Saving an Edit during rendering discards the stale render and queues the asset again") {

    /**
     * Setup:
     *
     * An imported image saved once, whose render sees a second save between its read and its write.
     *
     * Assertions:
     *
     * The render is discarded: nothing is stored or left staged, and version 1 is never recorded rendered. The asset is queued
     * again, and the queue renders version 2 as revision 1.
     */
    val assetId = testContext.persistAsset().persistedId
    withDebounce(edits.save(assetId, 0, brighter, testContext.user))

    renders.render(assetId, beforeWrite = () => edits.save(assetId, 1, warmer, testContext.user): Unit) shouldBe
      Outcome.Discarded
    editedImages(assetId) shouldBe Set.empty
    stagedFiles(assetId).filter(Files.exists(_)) shouldBe Nil
    edits.status(assetId).renderedVersion shouldBe None

    eventually {
      val state = edits.status(assetId)
      (state.editVersion, state.renderedVersion, state.rev) shouldBe (2, Some(2), 1)
    }
    editedImages(assetId) shouldBe BOTH
  }

  test("Storing a render waits for a concurrent save and discards the stale Edit's images") {

    /**
     * Setup:
     *
     * An imported image saved twice. A transaction saving a third Edit, held open until a render of the asset waits for it.
     *
     * Assertions:
     *
     * The render never records version 2 rendered: on PostgreSQL, having read version 2 before the commit, it is discarded once
     * its locks are granted; on SQLite, which waits before the read, it renders version 3.
     */
    withDebounce {
      val assetId = testContext.persistAsset().persistedId
      edits.save(assetId, 0, brighter, testContext.user)
      edits.save(assetId, 1, warmer, testContext.user)

      val outcome = new java.util.concurrent.atomic.AtomicReference[Outcome]()
      contend(
        first = edits.save(assetId, 2, contrasty, testContext.user): Unit,
        second = outcome.set(renders.render(assetId))
      )
      outcome.get should (be(Outcome.Discarded).or(be(Outcome.Rendered(3, 1))))
      edits.status(assetId).renderedVersion should not be Some(2)
    }
  }

  /**
   * Runs `firstLocks` in a transaction on its own thread, then `second` in a transaction on another, and once `second` waits for
   * the first (a lock on PostgreSQL, the write connection on SQLite) or has ended, `firstThen` in the first's transaction, which
   * then commits. What either throws, a deadlock the database broke included, is rethrown here.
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
     * An imported image saved and rendered by the queue, its rendered version then cleared as a stop before the render leaves it,
     * and the startup's requeue.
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
     * Three imported images, each saved and rendered, their rendered versions then cleared as a stop before the renders leaves
     * them, and a render service of its own, shut down as at a stop, queueing what is pending.
     *
     * Assertions:
     *
     * Of the three, the queue refuses the first, and the rest are not offered: two lines at WARN of this Library's Edits, the
     * refusal and how many of the three are not queued, naming the Library.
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
          // Whatever else is logged comes meanwhile, as a closed queue refuses each offer at once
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

  test("Rendering skips purged assets and resets the render revision for missing or unreadable originals") {

    /**
     * Setup:
     *
     * Three imported images saved once each: one recycled and purged; one, rendered once, then saved again and its stored
     * original deleted; and one whose stored original is overwritten with bytes no decoder reads.
     *
     * Assertions:
     *
     * The purged asset's render stores nothing. The others are each recorded rendered at their version with revision 0, so they
     * show their original, keep no edited image (the first render's are deleted) and are not queued again at the next start. The
     * WARN line of the original no decoder reads carries the decoder's failure, so its stack trace is in the log.
     */
    val purged = testContext.persistAsset().persistedId
    val gone = testContext.persistAsset().persistedId
    val corrupt = testContext.persistAsset().persistedId
    withDebounce {
      for (assetId <- List(purged, gone, corrupt)) edits.save(assetId, 0, brighter, testContext.user)
      renders.render(gone) shouldBe Outcome.Rendered(1, 1)

      testApp.service.library.recycleAssets(Set(purged))
      testApp.service.library.purgeSelectedAssets(Set(purged))
      eventually(testApp.txManager.asReadOnly(query("SELECT id FROM asset WHERE id = ?", purged)) shouldBe Nil)
      renders.render(purged) shouldBe Outcome.Gone
      editedImages(purged) shouldBe Set.empty

      edits.save(gone, 1, warmer, testContext.user)
      Files.delete(testApp.service.fileStore.assetFile(gone))
      Files.write(testApp.service.fileStore.assetFile(corrupt), "not an image".getBytes): Unit
      renders.render(gone) shouldBe Outcome.Unrenderable(2)
      val corruptLines = LoggedLine.during(renders.render(corrupt) shouldBe Outcome.Unrenderable(1))
      corruptLines.filter(line => line.level == Level.WARN && line.message.contains(corrupt)).map(_.throwable.isDefined) shouldBe
        Seq(true)
      for ((assetId, version) <- List(gone -> 2, corrupt -> 1)) {
        val state = edits.status(assetId)
        (state.editVersion, state.renderedVersion, state.rev) shouldBe (version, Some(version), 0)
        editedImages(assetId) shouldBe Set.empty
      }
      testApp.txManager.asReadOnly(testApp.DAO.assetEdit.pendingRenders()) should contain noneOf (gone, corrupt)
    }
  }

  test("The next render replaces images left by a failed render") {

    /**
     * Setup:
     *
     * An imported image saved once, never rendered, with non-image bytes at its edited images' paths, as a render whose
     * transaction failed after storing them leaves them; then the Edit rendered.
     *
     * Assertions:
     *
     * The render takes revision 1, the next after `last_rev`, and both files now hold images it rendered.
     */
    val assetId = testContext.persistAsset().persistedId
    withDebounce {
      edits.save(assetId, 0, brighter, testContext.user)
      for (kind <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)) {
        testApp.service.fileStore.stageEditedImage(assetId, kind, "left behind".getBytes)
        testApp.service.fileStore.publishEditedImage(assetId, kind)
      }
      renders.render(assetId) shouldBe Outcome.Rendered(1, 1)
      edits.status(assetId).rev shouldBe 1
      for (kind <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)) withClue(s"$kind: ") {
        decoded(assetId, kind).empty shouldBe false
      }
    }
  }

  test("A failed render retries after a delay and stores its images once the failure clears") {

    /**
     * Setup:
     *
     * An imported image whose Display image cannot be staged (a non-empty directory stands at its temporary path), saved with the
     * render delay at 100 ms; the directory removed a second later.
     *
     * Assertions:
     *
     * Nothing is rendered while the directory stands; once it is gone, a retry after a growing delay renders the Edit as revision
     * 1 with both edited images.
     */
    val assetId = testContext.persistAsset().persistedId
    val blocking = stagedFiles(assetId).last
    // Not empty, so the render's cleanup of what it staged cannot delete it
    Files.createDirectories(blocking)
    Files.write(blocking.resolve("in-the-way"), Array[Byte](1)): Unit
    renders.debounce = scala.concurrent.duration.DurationInt(100).millis
    try {
      edits.save(assetId, 0, brighter, testContext.user)
      Thread.sleep(1000)
      edits.status(assetId).renderedVersion shouldBe None
      Files.delete(blocking.resolve("in-the-way"))
      Files.delete(blocking)

      eventually {
        val state = edits.status(assetId)
        (state.renderedVersion, state.rev) shouldBe (Some(1), 1)
      }
      editedImages(assetId) shouldBe BOTH
    } finally renders.debounce = EditRenderService.DEBOUNCE
  }

  test("A fatal error in one queued render leaves the queue running") {

    /**
     * Setup:
     *
     * As many imported images as the queue renders at once, saved with the render delay at 10 ms, whose queued renders throw an
     * `OutOfMemoryError`, as a render of a huge original may. Then one more image saved, and one of the first saved again with
     * nothing thrown.
     *
     * Assertions:
     *
     * The new image and the one saved again are rendered, so no render that threw kept its place in the queue. The others are
     * left unrendered, for the next startup.
     */
    val doomed = (1 to testApp.editRenderParallelism).map(_ => testContext.persistAsset().persistedId).toSet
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
}
