package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestVideos
import org.apache.pekko.stream.scaladsl.Source
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.Duration

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.EditConflictException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.StorageException
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe
import altitude.core.models.Permissions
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
    testContext.addAsset(testContext.convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset(relPath)))

  private def storedRow(assetId: String): Option[Map[String, AnyRef]] = testApp.txManager.asReadOnly {
    query("SELECT * FROM asset_edit WHERE asset_id = ?", assetId).headOption
  }

  test("The first save stores version 1, the edited dimensions and the edited flag") {

    /**
     * Setup:
     *
     * An imported 150 × 150 still image, never edited.
     *
     * Assertions:
     *
     * Before any save the asset has no Edit and reads as the original: version 0, the identity, not edited, no edited size. A
     * first save cropping half its width returns version 1 with that Edit, marked edited, at 75 × 150, not rendered yet and at
     * revision 0. The same state reads back, and the asset's one `asset_edit` row holds it.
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

  test("Asset detail reads the Edit revision and versions from one snapshot") {

    /**
     * Setup:
     *
     * An imported image read once (as Asset detail reads it before it asks for the Edit), then saved and rendered, so its edited
     * images are revision 1.
     *
     * Assertions:
     *
     * Given the asset as read before the render, `editOf` returns the rendered state (edit version 1, rendered at 1, revision 1),
     * never the stale revision mixed with the current versions.
     */
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId
    edits.save(assetId, 0, brighter, testContext.user)
    testApp.service.editRender.render(assetId)

    val state = edits.editOf(asset).get
    (state.editVersion, state.renderedVersion, state.rev) shouldBe (1, Some(1), 1)
  }

  test("Each save replaces the previous Edit and increments its version") {

    /**
     * Setup:
     *
     * An imported image saved three times, each save built on the version the previous one returned: Exposure +0.4, then Contrast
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

  test("Saving with a stale version returns a conflict with the current state and changes nothing") {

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

  test("Saving an unchanged Edit writes nothing") {

    /**
     * Setup:
     *
     * An imported image saved once; and another imported image, never edited.
     *
     * Assertions:
     *
     * Saving the current Edit again returns the current state, still at version 1, and leaves the row as it was.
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

  test("Revert to original saves an identity Edit as the next version and allows the earlier Edit to be saved again") {

    /**
     * Setup:
     *
     * An imported image saved twice, the second turning it a quarter.
     *
     * Assertions:
     *
     * Saving the identity creates version 3: not edited, with the original's size. Saving the second Edit again, as the browser's
     * Undo of the revert does, creates version 4, edited and turned again.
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

  test("An animated image, a Video and an asset in the Trash cannot be edited") {

    /**
     * Setup:
     *
     * An imported animated GIF of two frames, an imported Video, and an imported image in the Trash, each never edited; and an
     * imported still GIF.
     *
     * Assertions:
     *
     * A save for each of the first three is refused with an `IllegalOperationException`, and none of them gets an Edit.
     *
     * Edge cases:
     *
     * The still GIF's Edit is saved, though GIFs can be animated.
     */
    val animated = imported("images/animated.gif")
    animated.durationMs should not be empty
    val video = testContext.addAsset(
      testContext.convImportAsset2dataAsset(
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

  test("Edited dimensions use the original after applying its EXIF orientation") {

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
     * With each of the two Edits, Asset detail gets the upright size even if the original is unavailable, without reading it: the
     * edited size shows which way it is turned.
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
     * An imported image saved once in a second repository; the context is the first.
     *
     * Assertions:
     *
     * Reading its Edit or its render status and saving an Edit each fail as not found, as for an unknown asset, and its Edit is
     * unchanged.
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

  test("Concurrent saves based on the same version are serialized, and the second returns a conflict") {

    /**
     * Setup:
     *
     * Two imported images: one never edited, and one saved once. For each, two transactions that each save an Edit built on its
     * version, the first holding its transaction open until the second waits for it.
     *
     * Assertions:
     *
     * The second waits for the first (on the asset's row lock on PostgreSQL, the one write connection on SQLite), then is refused
     * with a conflict carrying the first's Edit, which is the one stored, one version higher.
     *
     * Edge cases:
     *
     * The never-edited image has no Edit row to lock: the asset's lock alone makes the second wait for the first's insert.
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

  test("Saving an Edit and updating its author's account can commit concurrently") {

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

  test("Purging an asset removes its Edit and its edited images") {

    /**
     * Setup:
     *
     * Two imported images, each saved and rendered; one of them recycled, marked for purging and run through the purge pipeline.
     * The store has more of that one: images of a revision that no render ended with, as a crash leaves them, the file of a write
     * that a crash cut off, and a file whose name goes on after the asset's ID in a way that no version's does.
     *
     * Assertions:
     *
     * The purged asset has no Edit row, and the store has no file left whose name begins with its ID. The other keeps its row,
     * its Preview and its two edited images.
     */
    val purged = testContext.persistAsset().persistedId
    val kept = testContext.persistAsset().persistedId
    for (assetId <- List(purged, kept)) {
      edits.save(assetId, 0, brighter, testContext.user)
      testApp.service.editRender.render(assetId)
    }
    val images = Set("preview.webp", "preview-r1.webp", "display-r1.webp")
    AssetImage.editedAt(2).foreach(testApp.service.fileStore.addImage(purged, _, Array[Byte](1)))
    val display = testContext.storedImage(purged, AssetImage.Edited(Const.DataStore.DISPLAY, 1))
    for (suffix <- List("-r3.webp.tmp", "-other.jpg"))
      java.nio.file.Files.write(display.resolveSibling(purged + suffix), Array[Byte](1))
    testContext.storedImages(purged) shouldBe
      images ++ Set("preview-r2.webp", "display-r2.webp", "display-r3.webp.tmp", "display-other.jpg")
    testApp.service.library.recycleAssets(Set(purged))
    testApp.service.asset.updateById(purged, Map(FieldConst.Asset.IS_PURGED -> true))
    val toPurge = testContext.storedAsset(purged).get

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    Await.result(
      testApp.service.purgePipeline.run(Source.single((toPurge, pipelineContext)), VoidAssetSink()),
      Duration.Inf): Unit

    storedRow(purged) shouldBe None
    testContext.storedImages(purged) shouldBe empty
    storedRow(kept) should not be empty
    testContext.storedImages(kept) shouldBe images
  }

  test("An Edit requires the original image and assumes it is upright when its metadata is unreadable") {

    /**
     * Setup:
     *
     * Two imported 150 × 150 images: the stored original of the first deleted, and that of the second overwritten with bytes that
     * no metadata reader accepts.
     *
     * Assertions:
     *
     * A save for the first is refused with an `IllegalOperationException` saying its original is missing, and it gets no Edit. A
     * save for the second is stored, its orientation taken as upright, so its edited size is the stored 150 × 150.
     */
    val List(goneAsset, unreadableAsset) = List.fill(2)(testContext.persistAsset()): @unchecked
    val (gone, unreadable) = (goneAsset.persistedId, unreadableAsset.persistedId)
    java.nio.file.Files.delete(testContext.storedFile(goneAsset))
    java.nio.file.Files.write(testContext.storedFile(unreadableAsset), "not an image".getBytes): Unit

    intercept[IllegalOperationException](edits.save(gone, 0, brighter, testContext.user)).getMessage shouldBe
      Const.Msg.Err.ORIGINAL_MISSING
    storedRow(gone) shouldBe None

    val state = edits.save(unreadable, 0, brighter, testContext.user)
    (state.width, state.height) shouldBe (Some(150), Some(150))
  }

  test("A save fails when the store cannot read the original, instead of taking it as missing or upright") {

    /**
     * Setup:
     *
     * An imported image whose stored original is there and cannot be read.
     *
     * Assertions:
     *
     * A save fails with a `StorageException` and stores no Edit. The Edit can still be read, without the upright size.
     */
    val asset = testContext.persistAsset()
    val assetId = asset.persistedId
    testContext.makeUnreadable(testContext.storedFile(asset))

    intercept[StorageException](edits.save(assetId, 0, brighter, testContext.user))
    storedRow(assetId) shouldBe None
    edits.get(assetId).upright shouldBe None
  }
}
