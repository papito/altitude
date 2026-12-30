package altitude.core.integration

import altitude.test.IntegrationTestUtil
import java.time.OffsetDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.ImageQuality
import altitude.core.models.PerceptualHash
import altitude.core.models.Repository
import altitude.core.util.Query

@DoNotDiscover class AssetServiceTests(override val testApp: Altitude) extends IntegrationTestCore {
  test("Videos retain their duration through storage, and images have none") {

    /**
     * Setup:
     *
     * Two assets stored as an import stores them, without the pipeline: one with a duration of 123456789 ms, as a video has, and
     * one without.
     *
     * Assertions:
     *
     * The duration survives both a read by ID and a query, and the asset without one reads back with none on either path.
     */
    val video: Asset = testApp.service.intake.persistAndIndex(testContext.makeAsset().copy(durationMs = Some(123456789L)))
    val image: Asset = testApp.service.intake.persistAndIndex(testContext.makeAsset())

    testApp.service.asset.getById(video.persistedId).durationMs shouldBe Some(123456789L)
    testApp.service.asset.getById(image.persistedId).durationMs shouldBe None

    val queried = testApp.service.asset.query(new Query()).records.map(asset => asset.persistedId -> asset.durationMs).toMap
    queried(video.persistedId) shouldBe Some(123456789L)
    queried(image.persistedId) shouldBe None
  }

  test("Completing an asset missing from the Library raises a not-found error") {

    /**
     * Setup:
     *
     * An asset never stored, and an asset of another Library, each completed as an import completes them.
     *
     * Assertions:
     *
     * Each completion fails with `NotFoundException`, as a write by an unknown ID does, rather than return the asset as
     * completed; the other Library's asset stays incomplete.
     */
    val repository: Repository = testContext.repository
    val foreignRepository: Repository = testContext.persistRepository()
    switchContextRepo(foreignRepository)
    val foreign: Asset = testApp.service.intake.persistAndIndex(testContext.makeAsset(repository = Some(foreignRepository)))
    switchContextRepo(repository)

    intercept[NotFoundException](
      testApp.service.asset.markAsCompleted(testContext.makeAsset(repository = Some(repository)).copy(id = Some(BaseDao.genId))))
    intercept[NotFoundException](testApp.service.asset.markAsCompleted(foreign))
    switchContextRepo(foreignRepository)
    testApp.service.asset.getById(foreign.persistedId).isPipelineProcessed shouldBe false
  }

  test("Every read of an asset gives its Image quality, perceptual hash and Sequence, and whether its Preview is missing") {

    /**
     * Setup:
     *
     * Two assets stored and completed as an import does it: a triaged one (only a triaged row takes a Sequence) carrying an Image
     * quality and a perceptual hash with the high bit set, then put in a Sequence and marked as a Server restore marks an asset
     * without a Preview, and one with none of these.
     *
     * Assertions:
     *
     * The metrics, the hash, the Sequence and the mark survive a read by ID, a query and the hand-written locking read; the other
     * asset reads back with none on every path.
     */
    val quality = ImageQuality(sharpness = 123.5, luminance = 0.45, clippedHighlights = 0.01, crushedShadows = 0.002, score = 87)
    val hash = PerceptualHash(Long.MinValue + 42)
    val measured = testApp.service.asset.markAsCompleted(
      testApp.service.intake.persistAndIndex(
        testContext.makeAsset(isTriaged = true).copy(imageQuality = Some(quality), perceptualHash = Some(hash))))
    val unmeasured = testApp.service.asset.markAsCompleted(testApp.service.intake.persistAndIndex(testContext.makeAsset()))
    val sequenceId = BaseDao.genId
    testApp.txManager.withTransaction(testApp.DAO.asset.setSequence(Set(measured.persistedId), sequenceId)) shouldBe 1
    testApp.txManager.withTransaction(update("UPDATE asset SET needs_preview = TRUE WHERE id = ?", measured.persistedId))

    def check(assets: Map[String, Asset]): Unit = {
      assets(measured.persistedId).imageQuality shouldBe Some(quality)
      assets(measured.persistedId).perceptualHash shouldBe Some(hash)
      assets(measured.persistedId).sequenceId shouldBe Some(sequenceId)
      assets(measured.persistedId).needsPreview shouldBe true
      assets(unmeasured.persistedId).imageQuality shouldBe None
      assets(unmeasured.persistedId).perceptualHash shouldBe None
      assets(unmeasured.persistedId).sequenceId shouldBe None
      assets(unmeasured.persistedId).needsPreview shouldBe false
    }

    val ids = Set(measured.persistedId, unmeasured.persistedId)
    check(ids.map(id => id -> (testApp.service.asset.getById(id): Asset)).toMap)
    check(testApp.service.asset.query(new Query()).records.map(asset => asset.persistedId -> asset).toMap)
    val locked = testApp.txManager.withTransaction(testApp.DAO.asset.getAssetsToMove(ids, isRecycled = None))
    check(locked.map(asset => asset.persistedId -> asset).toMap)
  }

  test("Asset queries leave recycled assets out unless the recycled flag is queried directly") {

    /**
     * Setup:
     *
     * One live asset and one recycled asset.
     *
     * Assertions:
     *
     * A plain asset query finds the live asset alone, and a query of every asset filtered on the recycled flag finds the recycled
     * one alone.
     */
    val live = testContext.persistAsset()
    val recycled = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    val notRecycled = testApp.service.asset.query(new Query()).records
    notRecycled.map(_.persistedId) shouldBe List(live.persistedId)

    val recycledOnly = testApp.service.asset.queryAll(new Query(params = Map(FieldConst.Asset.IS_RECYCLED -> true))).records
    recycledOnly.map(_.persistedId) shouldBe List(recycled.persistedId)
  }

  test("Looking up assets by folder ID includes recycled assets and stays within the current Library") {

    /**
     * Setup:
     *
     * A folder with a child folder, an asset in each, the child's recycled; an asset in another folder and one in the root. A
     * second repository has a folder of the same name holding an asset.
     *
     * Assertions:
     *
     * The IDs in the folder, its child and the second repository's folder are those of the two assets in the folder and its
     * child.
     *
     * Edge cases:
     *
     * The recycled asset is among them, the second repository's is not, and an empty set of folders finds no assets.
     */
    val repository: Repository = testContext.repository
    val trips = testApp.service.folder.add("Trips")
    val rome = testApp.service.folder.add("Rome", Some(trips.persistedId))
    val other = testApp.service.folder.add("Other")
    val inTrips = testContext.insertAsset(testContext.makeAsset(folder = Some(trips)))
    val inRome = testContext.insertAsset(testContext.makeAsset(folder = Some(rome)))
    testContext.insertAsset(testContext.makeAsset(folder = Some(other)))
    testContext.insertAsset()
    testApp.service.library.recycleAssets(Set(inRome.persistedId))

    val secondRepository = testContext.persistRepository()
    switchContextRepo(secondRepository)
    val foreignTrips = testApp.service.folder.add("Trips")
    testContext.insertAsset(testContext.makeAsset(repository = Some(secondRepository), folder = Some(foreignTrips)))
    switchContextRepo(repository)

    testApp.service.asset.getIdsInFolders(Set(trips.persistedId, rome.persistedId, foreignTrips.persistedId)) shouldBe
      Set(inTrips.persistedId, inRome.persistedId)
    testApp.service.asset.getIdsInFolders(Set.empty) shouldBe Set.empty
  }

  test("An asset cannot take the content of another live asset's older version") {

    /**
     * Setup:
     *
     * An asset that shows another file than the one it was imported from, and a second asset, which is given the content of that
     * imported file.
     *
     * Assertions:
     *
     * It is refused as a duplicate, and the second asset keeps its content.
     */
    val imported = testContext.addFile("photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(40))
    testContext.showFile(imported, "photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(44))
    val other = testContext.insertAsset(testContext.makeAsset())

    intercept[DuplicateException](testApp.service.asset.setOfFile(other.copy(checksum = imported.checksum)))
    testApp.service.asset.getById(other.persistedId).checksum shouldBe other.checksum
  }

  test("User changes advance an asset's Date Updated while internal bookkeeping leaves it intact") {

    /**
     * Setup:
     *
     * A triaged asset whose import has completed, and one whose import has not. Before each write the completed one's last update
     * is set back to a fixed past moment.
     *
     * Assertions:
     *
     * The completion of an import stamps the asset, so every asset a search finds has a last update. A rename, a change of its
     * metadata, a move to a folder, a sort out of Triage, a recycle, a restore and a render of its Edit stamp it too. The app's
     * own bookkeeping does not: joining or leaving a Sequence, rewriting the importer record when the importer's account changes,
     * and passing the asset to another owner.
     *
     * Edge cases:
     *
     * An album and a Location hold their assets in tables of their own, so adding the asset to either does not stamp it.
     */
    val past = OffsetDateTime.parse("2020-01-01T00:00:00Z")
    val unfinished = testApp.service.intake.persistAndIndex(testContext.makeAsset()).persistedId
    val asset = testContext.persistAsset(isTriaged = true)
    val id = asset.persistedId

    def lastUpdate(assetId: String): Option[AnyRef] =
      testApp.txManager
        .asReadOnly(query("SELECT updated_at FROM asset WHERE id = ?", assetId))
        .head
        .get("updated_at")
        .filter(_ != null)
    def isStampedBy(write: => Any): Boolean = {
      testContext.setAssetUpdatedAt(id, past)
      val before = lastUpdate(id)
      before should not be None
      write: Unit
      lastUpdate(id) != before
    }

    lastUpdate(unfinished) shouldBe None
    lastUpdate(id) should not be None

    val assets = testApp.DAO.asset
    val importer = testContext.user
    val folder = testApp.service.folder.add("Trips")
    val album = testApp.service.album.add("Trips")
    val location = testApp.service.location.addLocation("Paris", 48.8566, 2.3522)
    val otherOwner = testContext.persistAdmin()

    val bookkeeping = List[(String, () => Any)](
      "a Sequence joined" -> (() => testContext.setAssetSequence(List(asset), BaseDao.genId)),
      "a Sequence left" -> (() => testApp.txManager.withTransaction(assets.clearSequence(Set(id)))),
      "the importer record" -> (
        () => testApp.txManager.withTransaction(assets.rewriteImporterRecords(AccountSnapshot.of(importer)))),
      "the owner" -> (
        () => testApp.txManager.withTransaction(assets.reassignOwner(importer.persistedId, otherOwner.persistedId))),
      "an album" -> (() => testApp.service.album.addAssets(album.persistedId, Set(id))),
      "a Location" -> (() => testApp.service.location.setLocation(location.persistedId, Set(id)))
    )
    for ((name, write) <- bookkeeping) withClue(s"$name: ")(isStampedBy(write()) shouldBe false)

    val changes = List[(String, () => Any)](
      "a rename" -> (() => testApp.service.asset.rename(id, "renamed.jpg")),
      "a move" -> (() => testApp.service.library.moveAssetsToFolder(Set(id), folder.persistedId)),
      "a sort out of Triage" -> (() => testApp.service.triage.sortAssets(Set(id))),
      "a recycle" -> (() => testApp.service.library.recycleAssets(Set(id))),
      "a restore" -> (() => testApp.service.library.restoreRecycledAssets(Set(id))),
      "a rendered Edit" -> (() => testApp.service.asset.updateById(id, Map(FieldConst.Asset.EDIT_REV -> 1)))
    )
    for ((name, write) <- changes) withClue(s"$name: ")(isStampedBy(write()) shouldBe true)
  }
}
