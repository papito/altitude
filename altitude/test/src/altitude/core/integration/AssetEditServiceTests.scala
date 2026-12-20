package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestVideos
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.pekko.stream.scaladsl.Source
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.duration.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.EditConflictException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.models.Asset
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe
import altitude.core.models.MimedPreviewData
import altitude.core.models.Permissions
import altitude.core.models.Stats
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.sinks.VoidAssetSink
import altitude.core.util.Util

@DoNotDiscover class AssetEditServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private def edits = testApp.service.assetEdit

  private val brighter = EditRecipe.Identity.copy(exposure = 0.4)
  private val contrasty = brighter.copy(contrast = 20)
  private val warmer = contrasty.copy(temperature = 15)

  /** An asset imported from a fixture file under `import/`, through the whole pipeline */
  private def imported(relPath: String): Asset =
    testApp.service.library.addAsset(
      testApp.service.library.convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset(relPath)))

  private def storedRow(assetId: String): Option[Map[String, AnyRef]] = testApp.txManager.asReadOnly {
    query("SELECT * FROM asset_edit WHERE asset_id = ?", assetId).headOption
  }

  /** The recycled assets other than this one that hold its content: its Kept originals */
  private def keptOriginalsOf(assetId: String): List[String] = testApp.txManager.asReadOnly {
    val sql = """
      SELECT kept.id
        FROM asset kept
        JOIN asset edited ON edited.repository_id = kept.repository_id AND edited.checksum = kept.checksum
       WHERE edited.id = ? AND kept.id <> edited.id AND kept.is_recycled = TRUE
    """
    query(sql, assetId).map(_("id").toString)
  }

  /** The asset's one Kept original, which its Edit names */
  private def onlyKeptOriginalOf(assetId: String): String = {
    val kept = keptOriginalsOf(assetId)
    kept should have size 1
    testContext.keptOriginalOf(assetId) shouldBe kept.headOption
    kept.head
  }

  /** The originals and Previews in the context Library's store, edited Previews and their temporary files among them */
  private def storeFiles: List[Path] = {
    val library = Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES, testContext.repository.persistedId)
    List(Const.DataStore.FILES, Const.DataStore.PREVIEW).map(library.resolve).filter(Files.isDirectory(_)).flatMap {
      dir => Using.resource(Files.walk(dir))(_.iterator.asScala.filter(Files.isRegularFile(_)).toList)
    }
  }

  /** The IDs that files in the store are named by and no asset of the Library has: files a save left behind */
  private def strayFiles: Set[String] = {
    val assets = testApp.txManager.asReadOnly {
      query("SELECT id FROM asset WHERE repository_id = ?", testContext.repository.persistedId).map(_("id").toString.trim)
    }
    // A name is the ID, with a suffix for a Preview and a leading dot for a temporary file
    storeFiles.map(_.getFileName.toString.stripPrefix(".").take(36)).toSet -- assets
  }

  /**
   * Runs `save` on a thread of its own while another transaction holds SQLite's one write connection, and interrupts it once it
   * has made files and waits for that connection, so its transaction never begins. Answers what `save` threw.
   */
  private def interruptedBeforeItsTransaction(save: => Unit): Option[Throwable] = {
    val holding = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val (holder, holderFailure) = onAnotherThread(testApp.txManager.withTransaction {
      holding.countDown()
      holdUntil(release)
    })
    val thrown =
      try {
        holding.await(30, TimeUnit.SECONDS) shouldBe true
        val (saver, failure) = onAnotherThread(save)
        Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
          strayFiles should not be empty
          saver.getState shouldBe Thread.State.TIMED_WAITING
        }
        saver.interrupt()
        joined(saver)
        failure.get
      } finally {
        release.countDown()
        joined(holder)
      }
    holderFailure.get.foreach(throw _)
    thrown
  }

  test("A first save stores the Edit as version 1, with its edited size and whether it is edited") {

    /**
     * Setup:
     *
     * An imported 150 × 150 still image, never edited.
     *
     * Assertions:
     *
     * Before any save the asset has no Edit and reads as the original: version 0, the identity, not edited, no edited size. A
     * first save cropping half its width answers version 1 with that Edit, edited, 75 × 150, not rendered yet and at revision 0.
     * The same state reads back, and the asset's one `asset_edit` row holds it.
     */
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId

    edits.editOf(asset) shouldBe None
    val original = edits.get(assetId)
    original.editVersion shouldBe 0
    original.recipe shouldBe EditRecipe.Identity
    original.edited shouldBe false
    (original.width, original.height) shouldBe (None, None)

    val halfCrop = EditRecipe.Identity.copy(crop = Some(EditCrop(0, 0, 0.5, 1)), aspect = "free", cropFitted = false)
    val state = edits.save(assetId, base = 0, recipe = halfCrop, account = testContext.user)

    state.editVersion shouldBe 1
    state.recipe shouldBe halfCrop
    state.edited shouldBe true
    (state.width, state.height) shouldBe (Some(75), Some(150))
    state.renderedVersion shouldBe None
    state.rev shouldBe 0

    edits.get(assetId) shouldBe state
    edits.editOf(asset).map(_.editVersion) shouldBe Some(1)
    val row = storedRow(assetId).get
    row("edit_version").toString.toInt shouldBe 1
    EditRecipe.parse(row("recipe").toString) shouldBe halfCrop
  }

  test("The Edit an asset's detail carries reads its revision and its versions in one snapshot") {

    /**
     * Setup:
     *
     * An imported image read once (as Asset detail reads it before it asks for the Edit), then saved and rendered, so its edited
     * images are revision 1.
     *
     * Assertions:
     *
     * `editOf` given the asset as read before the render answers the rendered state (edit version 1, rendered at 1, revision 1),
     * never the stale revision mixed with the current versions.
     */
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    testApp.service.editRender.render(assetId)

    val state = edits.editOf(asset).get
    (state.editVersion, state.renderedVersion, state.rev) shouldBe (1, Some(1), 1)
  }

  test("Each save replaces the Edit and moves its version on, keeping no earlier Edit") {

    /**
     * Setup:
     *
     * An imported image saved three times, each save built on the version the one before answered: Exposure +0.4, then Contrast
     * +20 with it, then Temperature +15 with both.
     *
     * Assertions:
     *
     * The versions are 1, 2 and 3, and the asset has one `asset_edit` row holding the third Edit, written by the account that
     * saved.
     */
    val assetId = testContext.persistAsset().persistedId

    val versions = List(brighter, contrasty, warmer).foldLeft(List(0)) {
      (versions, recipe) => versions :+ edits.save(assetId, versions.last, recipe, testContext.user).editVersion
    }

    versions shouldBe List(0, 1, 2, 3)
    val state = edits.get(assetId)
    (state.editVersion, state.recipe) shouldBe (3, warmer)
    val rows = testApp.txManager.asReadOnly(query("SELECT * FROM asset_edit WHERE asset_id = ?", assetId))
    rows.size shouldBe 1
    EditRecipe.parse(rows.head("recipe").toString) shouldBe warmer
    rows.head("updated_by_account_id") shouldBe testContext.user.persistedId
  }

  test("A save built on a stale version is a conflict carrying the current state, and writes nothing") {

    /**
     * Setup:
     *
     * An imported image saved twice, so its Edit is at version 2.
     *
     * Assertions:
     *
     * A save built on version 1 is refused with an `EditConflictException` whose state is the current one (version 2 and its
     * Edit), and the stored row is as it was.
     *
     * Edge cases:
     *
     * A save built on a version the Edit has not reached (3) is refused the same way.
     */
    val assetId = testContext.persistAsset().persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    val current = edits.save(assetId, 1, contrasty, testContext.user)
    val before = storedRow(assetId)

    for (stale <- List(1, 3)) withClue(s"built on version $stale: ") {
      intercept[EditConflictException](edits.save(assetId, base = stale, recipe = warmer, testContext.user)).state shouldBe
        current
    }
    storedRow(assetId) shouldBe before
  }

  test("A save equal to the current Edit writes nothing") {

    /**
     * Setup:
     *
     * An imported image saved once; and another imported image, never edited.
     *
     * Assertions:
     *
     * Saving the current Edit again answers the current state, still at version 1, and leaves the row as it was.
     *
     * Edge cases:
     *
     * Saving the identity for an asset never edited creates no Edit for it: version 0, and no row.
     */
    val assetId = testContext.persistAsset().persistedId
    val current = edits.save(assetId, 0, brighter, testContext.user)
    val before = storedRow(assetId)

    edits.save(assetId, base = 1, recipe = brighter, account = testContext.user) shouldBe current
    storedRow(assetId) shouldBe before

    val untouched = testContext.persistAsset().persistedId
    edits.save(untouched, base = 0, recipe = EditRecipe.Identity, account = testContext.user).editVersion shouldBe 0
    storedRow(untouched) shouldBe None
  }

  test("Revert to original saves the identity as the next version, and the Edit before it can be saved again") {

    /**
     * Setup:
     *
     * An imported image saved twice, the second turning it a quarter.
     *
     * Assertions:
     *
     * Saving the identity is version 3: not edited, with the original's size. Saving the second Edit again, as the browser's Undo
     * of the revert does, is version 4, edited and turned again.
     */
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    val turned = contrasty.copy(rotate = 90)
    edits.save(assetId, 1, turned, testContext.user)

    val reverted = edits.save(assetId, base = 2, recipe = EditRecipe.Identity, account = testContext.user)
    reverted.editVersion shouldBe 3
    reverted.edited shouldBe false
    reverted.recipe shouldBe EditRecipe.Identity
    (reverted.width, reverted.height) shouldBe (Some(asset.width), Some(asset.height))

    val undone = edits.save(assetId, base = 3, recipe = turned, account = testContext.user)
    (undone.editVersion, undone.edited, undone.recipe) shouldBe (4, true, turned)
  }

  test("An animated image, a Video and an asset in the trash cannot be edited") {

    /**
     * Setup:
     *
     * An imported animated GIF of two frames, an imported Video, and an imported image in the trash, each never edited; and an
     * imported still GIF.
     *
     * Assertions:
     *
     * A save for each of the first three is refused with an `IllegalOperationException`, and none of them gets an Edit.
     *
     * Edge cases:
     *
     * The still GIF, a format with animated relatives, is saved.
     */
    val animated = imported("images/animated.gif")
    animated.durationMs should not be empty
    val video = testApp.service.library.addAsset(
      testApp.service.library.convImportAsset2dataAsset(
        IntegrationTestUtil.fileToImportAsset(TestVideos.clip(Seq(TestVideos.black(1))).toFile)))
    val recycled = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    for (asset <- List(animated, video, recycled)) withClue(s"${asset.assetType.mediaType} ${asset.fileName}: ") {
      intercept[IllegalOperationException](edits.save(asset.persistedId, 0, brighter, testContext.user))
      storedRow(asset.persistedId) shouldBe None
    }

    val still = imported("images/2.gif")
    edits.save(still.persistedId, 0, brighter, testContext.user).editVersion shouldBe 1
  }

  test("The edited size is measured in the original turned upright by its EXIF orientation") {

    /**
     * Setup:
     *
     * An imported JPEG stored 640 × 724 and tagged with EXIF orientation 6 (a quarter turn clockwise), so it shows 724 × 640.
     *
     * Assertions:
     *
     * Its upright size is 724 × 640. A save with Exposure alone has the edited size 724 × 640, and one that also turns it a
     * quarter has 640 × 724.
     *
     * Edge cases:
     *
     * Asset detail is told the upright size with each of the two Edits also where the original is unavailable, and is not read:
     * the edited size says which way it is turned.
     */
    val asset = imported("images/exif/orientation-6.jpg")
    (asset.width, asset.height) shouldBe (640, 724)
    testApp.service.asset.uprightSize(asset) shouldBe (724, 640)

    val state = edits.save(asset.persistedId, 0, brighter, testContext.user)
    (state.width, state.height) shouldBe (Some(724), Some(640))
    def uprightUnread = edits.editOf(asset, isOriginalUnavailable = true).flatMap(_.upright)
    uprightUnread shouldBe Some((724, 640))
    val turned = edits.save(asset.persistedId, 1, brighter.copy(rotate = 90), testContext.user)
    (turned.width, turned.height) shouldBe (Some(640), Some(724))
    uprightUnread shouldBe Some((724, 640))
  }

  test("Another Library's asset is not found") {

    /**
     * Setup:
     *
     * An imported image saved once in a second repository; the context in the first.
     *
     * Assertions:
     *
     * Reading its Edit, its render status and saving it are each not found, as for an unknown asset, and its Edit is unchanged.
     */
    val first = testContext.repository
    val second = testContext.persistRepository()
    switchContextRepo(second)
    val theirs = testContext.persistAsset(repository = Some(second)).persistedId
    edits.save(theirs, 0, brighter, testContext.user)
    val before = storedRow(theirs)
    switchContextRepo(first)

    intercept[NotFoundException](edits.get(theirs))
    intercept[NotFoundException](edits.status(theirs))
    intercept[NotFoundException](edits.save(theirs, 1, contrasty, testContext.user))
    storedRow(theirs) shouldBe before
  }

  test("Two saves built on the same version take turns, and the second is a conflict") {

    /**
     * Setup:
     *
     * Two imported images: one never edited, and one saved once. For each, two transactions that each save an Edit built on its
     * version, the first holding its transaction open until the second waits for it.
     *
     * Assertions:
     *
     * The second waits for the first (on the asset's row lock on PostgreSQL, the one write connection on SQLite), then is refused
     * with a conflict carrying the first's Edit, which is the one stored, one version on.
     *
     * Edge cases:
     *
     * The image never edited has no Edit row to lock: the asset's lock alone makes the second wait for the first's insert.
     */
    val fresh = testContext.persistAsset().persistedId
    val saved = testContext.persistAsset().persistedId
    edits.save(saved, 0, brighter, testContext.user)

    for ((assetId, base) <- List(fresh -> 0, saved -> 1)) withClue(s"from version $base: ") {
      contend(
        first = edits.save(assetId, base, warmer, testContext.user): Unit,
        second = {
          val conflict =
            intercept[EditConflictException](edits.save(assetId, base, contrasty.copy(grain = 5), testContext.user))
          conflict.state.recipe shouldBe warmer
        }: Unit
      )
      val stored = edits.get(assetId)
      stored.editVersion shouldBe base + 1
      stored.recipe shouldBe warmer
    }
  }

  test("An Edit save and an Admin's change of the saving account at once both commit") {

    /**
     * Setup:
     *
     * An Admin, and a User holding a grant who imported a still image. A third transaction holds the User's grant while the
     * Admin's rename of the User locks the account and waits on it; then the User's save of an Edit of the image starts and
     * waits; then the grant is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails. The Edit is stored as version 1, saved by the User, and the image's importer record names the User as
     * renamed.
     *
     * Edge cases:
     *
     * A save that locks the image before the account would hold the image while waiting on the rename's lock of the account, and
     * the rename then waits on the image to rewrite its importer record: a deadlock PostgreSQL ends by failing one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val users = testApp.service.user
    val admin = testContext.persistAdmin()
    val grants = Map(testContext.repository.persistedId -> Permissions.all)
    val account = users.create(admin.persistedId, testContext.makeUser(), "password 1", grants)
    val asset = testContext.persistAsset(user = Some(account))
    val renamed = account.copy(name = s"Renamed ${Util.randomStr(6)}")
    val opened = users.openForEdit(account.persistedId).state

    whileHolding(query("SELECT account_id FROM repository_grant WHERE account_id = ? FOR UPDATE", account.persistedId): Unit)(
      () => users.update(admin.persistedId, renamed, grants, opened): Unit,
      () => edits.save(asset.persistedId, 0, brighter, account): Unit
    )

    edits.get(asset.persistedId).editVersion shouldBe 1
    storedRow(asset.persistedId).get("updated_by_account_id") shouldBe account.persistedId
    testApp.service.asset.getById(asset.persistedId).originalOwner.name shouldBe renamed.name
  }

  test("A save that keeps the original and a delete of the asset's owner at once both end") {

    /**
     * Setup:
     *
     * Two Admins, and a User holding a grant who imported two still images. A fourth transaction holds the image of the lower ID
     * while the first Admin's delete of the User, which moves the User's images to that Admin in ID order, locks the account and
     * waits on it; then the second Admin's first save of an Edit of the other image, which keeps its original, starts and waits;
     * then the held image is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails. The Edit is stored as version 1, saved by the second Admin, and names the image's one Kept original in the
     * Trash. The image and its Kept original are the deleting Admin's. The files the save made before it found the owner changed
     * and started over are gone: the store has none that no asset has.
     *
     * Edge cases:
     *
     * A save that does not lock the owner's account before the image would hold the image while its Kept original's row waits, by
     * its key on the owner, on the delete's lock of the account, and the delete then waits on the image to move it: a deadlock
     * PostgreSQL ends by failing one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val users = testApp.service.user
    val deleter = testContext.persistAdmin()
    val saver = testContext.persistAdmin()
    val grants = Map(testContext.repository.persistedId -> Permissions.all)
    val owner = users.create(deleter.persistedId, testContext.makeUser(), "password 1", grants)
    val images = List.fill(2)(testContext.persistAsset(user = Some(owner)).persistedId).sorted
    val (held, edited) = (images.head, images.last)

    whileHolding(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", held): Unit)(
      () => users.delete(deleter.persistedId, owner.persistedId): Unit,
      () => edits.save(edited, 0, brighter, saver): Unit
    )

    edits.get(edited).editVersion shouldBe 1
    storedRow(edited).get("updated_by_account_id") shouldBe saver.persistedId
    val kept = onlyKeptOriginalOf(edited)
    List(edited, kept).map(testApp.service.asset.getById(_).ownerUserId) shouldBe List.fill(2)(deleter.persistedId)
    strayFiles shouldBe empty
  }

  test("A save that meets a purge's delete of its Kept original starts over, and keeps the original again") {

    /**
     * Setup:
     *
     * An imported still image saved with Exposure +0.4, which keeps its original in the Trash. A second transaction marks that
     * Kept original for purging and deletes it as the purge does, which clears the Edit's link to it, and is held open. Meanwhile
     * the image is saved with Contrast +20 too, built on version 1: the save reads the Kept original as not marked, the delete
     * being uncommitted, so it makes no other one, and waits on the Edit, which the delete holds. Then the delete commits
     * (`whileHolding`).
     *
     * Assertions:
     *
     * The save ends at version 2, and the image's Edit names a new Kept original in the Trash, of another ID.
     *
     * Edge cases:
     *
     * A save that wrote the Edit as it found it locked, without starting over, would leave it naming no Kept original, and the
     * image would have none until a later save.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val assetId = testContext.persistAsset().persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    val purged = onlyKeptOriginalOf(assetId)

    whileHolding {
      testApp.service.asset.updateById(purged, Map(FieldConst.Asset.IS_PURGED -> true)): Unit
      testApp.service.library.deletePurgedAsset(purged)
    }(() => edits.save(assetId, 1, contrasty, testContext.user): Unit)

    edits.get(assetId).editVersion shouldBe 2
    onlyKeptOriginalOf(assetId) should not be purged
  }

  test("Purging an asset removes its Edit and its edited images") {

    /**
     * Setup:
     *
     * Two imported images, each saved and rendered; one of them recycled, marked for purging and run through the purge pipeline,
     * with temporary files beside its edited images, as a write cut off by a crash leaves them.
     *
     * Assertions:
     *
     * The purged asset has no Edit row, no edited Preview, no Display image and no temporary file left. The other keeps its row
     * and its two edited images.
     */
    val purged = testContext.persistAsset().persistedId
    val kept = testContext.persistAsset().persistedId
    for (assetId <- List(purged, kept)) {
      edits.save(assetId, 0, brighter, testContext.user)
      testApp.service.editRender.render(assetId)
    }
    def editedFiles(assetId: String): List[String] =
      for {
        kind <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)
        if java.nio.file.Files.exists(testApp.service.fileStore.editedImagePath(assetId, kind))
      } yield kind
    editedFiles(purged) shouldBe List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)
    val leftovers = for (kind <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)) yield {
      val path = testApp.service.fileStore.editedImagePath(purged, kind)
      val leftover = path.resolveSibling(s".${path.getFileName}.tmp")
      java.nio.file.Files.write(leftover, Array[Byte](1))
    }
    testApp.service.library.recycleAssets(Set(purged))
    testApp.service.asset.updateById(purged, Map(FieldConst.Asset.IS_PURGED -> true))
    val toPurge = testApp.service.asset.getById(purged)

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    Await.result(
      testApp.service.purgePipeline.run(Source.single((toPurge, pipelineContext)), VoidAssetSink()),
      Duration.Inf): Unit

    storedRow(purged) shouldBe None
    editedFiles(purged) shouldBe Nil
    leftovers.filter(java.nio.file.Files.exists(_)) shouldBe Nil
    storedRow(kept) should not be empty
    editedFiles(kept) shouldBe List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)
  }

  test("An image whose original is gone is refused, and one whose metadata cannot be read is taken as upright") {

    /**
     * Setup:
     *
     * Two imported 150 × 150 images: the stored original of the first deleted, and that of the second overwritten with bytes no
     * metadata reader takes.
     *
     * Assertions:
     *
     * A save for the first is refused with an `IllegalOperationException` saying its original is missing, and it gets no Edit. A
     * save for the second is stored, its orientation taken as upright, so its edited size is the stored 150 × 150.
     */
    val gone = testContext.persistAsset().persistedId
    java.nio.file.Files.delete(testApp.service.fileStore.assetFile(gone))
    val unreadable = testContext.persistAsset().persistedId
    java.nio.file.Files.write(testApp.service.fileStore.assetFile(unreadable), "not an image".getBytes): Unit

    intercept[IllegalOperationException](edits.save(gone, 0, brighter, testContext.user)).getMessage shouldBe
      Const.Msg.Err.ORIGINAL_MISSING
    storedRow(gone) shouldBe None

    val state = edits.save(unreadable, 0, brighter, testContext.user)
    (state.width, state.height) shouldBe (Some(150), Some(150))
  }

  test("A first save that changes a pixel keeps the original in the Trash") {

    /**
     * Setup:
     *
     * An imported still image, never edited, saved with Exposure +0.4; then saved again with Contrast +20 too. And another
     * imported still image whose Preview was deleted, saved with Exposure +0.4.
     *
     * Assertions:
     *
     * The first save puts one Kept original in the Trash: a recycled asset of the image's content, file name and folder, which a
     * purge or a restore would take, whose original has the image's bytes and whose Preview is the image's own. The stats count
     * one more asset in the Trash, with its bytes, and nothing else changes in them. The image's Edit names the Kept original.
     *
     * Edge cases:
     *
     * The second save keeps no other one: the same Kept original stays, named by the Edit. The image with no Preview keeps its
     * original too, with no Preview, and one WARN names it.
     */
    val store = testApp.service.fileStore
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId
    val original = Files.readAllBytes(store.assetFile(assetId))
    val preview = store.getPreviewById(assetId).data
    val sizeBytes = testApp.service.asset.getById(assetId).sizeBytes
    val before = storedStats

    edits.save(assetId, 0, brighter, testContext.user)

    val keptId = onlyKeptOriginalOf(assetId)
    val keptOriginal = testApp.service.asset.getById(keptId)
    (keptOriginal.fileName, keptOriginal.folderId) shouldBe (asset.fileName, asset.folderId)
    testApp.service.library.idsInTrash(Set(keptId)) shouldBe Set(keptId)
    Files.readAllBytes(store.assetFile(keptId)) shouldBe original
    store.getPreviewById(keptId).data shouldBe preview
    storedStats shouldBe before
      .updated(Stats.RECYCLED_ASSETS, before(Stats.RECYCLED_ASSETS) + 1)
      .updated(Stats.RECYCLED_BYTES, before(Stats.RECYCLED_BYTES) + sizeBytes)

    edits.save(assetId, 1, contrasty, testContext.user)
    onlyKeptOriginalOf(assetId) shouldBe keptId

    val unpreviewed = testContext.persistAsset().persistedId
    Files.delete(storeFiles.find(_.getFileName.toString == s"$unpreviewed.${MimedPreviewData.FILE_EXTENSION}").value)
    val warnings = LoggedLine.during(edits.save(unpreviewed, 0, brighter, testContext.user)).filter(_.level == Level.WARN)
    val keptWithout = onlyKeptOriginalOf(unpreviewed)
    Files.readAllBytes(store.assetFile(keptWithout)) shouldBe Files.readAllBytes(store.assetFile(unpreviewed))
    intercept[NotFoundException](store.getPreviewById(keptWithout))
    warnings.map(_.message).filter(_.contains(unpreviewed)) should have size 1
  }

  test("A save that changes no pixel, or that cannot keep the original, keeps none, nor its files") {

    /**
     * Setup:
     *
     * Imported still images, each never edited and saved once: one with the identity and the Crop tool's aspect set to 1:1;
     * then, each with Exposure +0.4, one built on version 1, which it has not reached; on SQLite, one whose wait for the write
     * connection, which another transaction holds, is interrupted once it has made the Kept original's files; and one while the
     * store's Preview directory is a plain file, so the Kept original's Preview cannot be stored.
     *
     * Assertions:
     *
     * The identity and the image the store fails are stored as version 1; the save built on version 1 is a conflict, and the
     * interrupted one fails. After each, no recycled asset holds the image's content, the stats are as they were, the Edit names
     * no Kept original, and the store has no file of an ID that no asset has.
     *
     * Edge cases:
     *
     * Once the store takes Previews again, the next save of the image it failed keeps its original.
     */
    val user = testContext.user
    def image() = testContext.persistAsset().persistedId
    val (identity, ahead, interrupted, unstorable) = (image(), image(), image(), image())

    def stored(assetId: String, recipe: EditRecipe): Unit = edits.save(assetId, 0, recipe, user).editVersion shouldBe 1
    def keepsNone(name: String, assetId: String)(save: => Unit): Unit = withClue(s"$name: ") {
      val before = storedStats
      save
      keptOriginalsOf(assetId) shouldBe Nil
      storedStats shouldBe before
      testContext.keptOriginalOf(assetId) shouldBe None
      strayFiles shouldBe empty
    }

    keepsNone("an identity with another aspect", identity)(stored(identity, EditRecipe.Identity.copy(aspect = "1:1")))
    keepsNone("a conflict", ahead)(intercept[EditConflictException](edits.save(ahead, 1, brighter, user)): Unit)
    if (testApp.dataSourceType == Const.DbEngineName.SQLITE) keepsNone("a transaction that never begins", interrupted) {
      interruptedBeforeItsTransaction(edits.save(interrupted, 0, brighter, user): Unit).map(_.getClass) shouldBe
        Some(classOf[InterruptedException])
    }
    keepsNone("a store that cannot take a Preview", unstorable) {
      breakFileStore(testContext.repository, Const.DataStore.PREVIEW)
      try stored(unstorable, brighter)
      finally restoreFileStore(testContext.repository, Const.DataStore.PREVIEW)
    }
    edits.save(unstorable, 1, contrasty, user)
    onlyKeptOriginalOf(unstorable): Unit
  }

  test("A Kept original that was purged leaves its asset edited, and the next save keeps the original again") {

    /**
     * Setup:
     *
     * An imported still image saved with Exposure +0.4, which keeps its original in the Trash; that Kept original purged, through
     * to the purge queue's delete of its row. Then the image saved with Exposure +0.4 again, and then with Contrast +20 too.
     *
     * Assertions:
     *
     * After the purge the image is still edited, its original is still in the store, and its Edit names no Kept original. The
     * save with Contrast +20 keeps a new Kept original, of another ID, which the Edit names.
     *
     * Edge cases:
     *
     * The save of the Edit as it is stored writes nothing and makes no Kept original's files: its log has no line of them, where
     * the next save's has.
     */
    val assetId = testContext.persistAsset().persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    val keptId = onlyKeptOriginalOf(assetId)

    testApp.service.library.purgeSelectedAssets(Set(keptId)) shouldBe 1
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(100, Millis))) {
      testApp.txManager.asReadOnly(query("SELECT id FROM asset WHERE id = ?", keptId)) shouldBe Nil
    }

    edits.get(assetId).edited shouldBe true
    Files.exists(testApp.service.fileStore.assetFile(assetId)) shouldBe true
    testContext.keptOriginalOf(assetId) shouldBe None

    def keptLines(save: => Any): Seq[String] =
      LoggedLine.during(save).map(_.message).filter(_.contains(s"Kept the original of asset [$assetId]"))
    val before = storedRow(assetId)
    keptLines(edits.save(assetId, 1, brighter, testContext.user)) shouldBe empty
    storedRow(assetId) shouldBe before

    keptLines(edits.save(assetId, 1, contrasty, testContext.user)) should not be empty
    onlyKeptOriginalOf(assetId) should not be keptId
  }
}
