package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestContext
import altitude.test.TestRawFiles
import ch.qos.logback.classic.Level
import java.nio.file.Files
import org.apache.pekko.stream.scaladsl.Source
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.Duration

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException.Reason
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.DetectedFaces
import altitude.core.models.Face
import altitude.core.models.Person
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.sinks.VoidAssetSink
import altitude.core.service.PersonService.FaceTarget
import altitude.core.service.PurgePipelineService
import altitude.core.service.filestore.StorageState
import altitude.core.util.Query
import altitude.core.util.RawFile

@DoNotDiscover class PurgePipelineServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(100, Millis)))(f)

  /** Has the database refuse to delete the asset's row, as a failing statement would, until the returned cleanup runs */
  private def refuseDeleting(assetId: String): () => Unit = refuse("DELETE", "asset", assetId)

  /** Has the database refuse to change the Person's cover, as a failing statement would, until the returned cleanup runs */
  private def refuseMovingCover(personId: String): () => Unit = refuse("UPDATE OF cover_face_id", "person", personId)

  test("Purging assets deletes their database rows, Previews, Camera pictures and original files") {

    /**
     * Setup:
     *
     * Five assets over random images and one over a raw file. Three of the five and the raw one are recycled and marked for
     * purging; those four run through the purge pipeline.
     *
     * Assertions:
     *
     * Each purged asset is gone from the database, and its Previews and file are gone from the file store, as is the Camera
     * picture of the raw one.
     */
    val totalAssets = 5
    val assets = List.fill(totalAssets)(testContext.persistAsset())

    val recycleCount = 3
    val rawAsset = testContext.addFile("photo.nef", TestRawFiles.nef(1400))
    testContext.storedImages(rawAsset.persistedId) shouldBe TestContext.previewNames() + "camera.jpg"
    val recycledAssets = rawAsset :: assets.take(recycleCount)
    markForPurging(recycledAssets*)

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source = Source.fromIterator(() => recycledAssets.iterator).map((_, pipelineContext))

    val pipelineResFuture: Future[Seq[TAssetWithContext]] = testApp.service.purgePipeline.run(source, VoidAssetSink())
    Await.result(pipelineResFuture, Duration.Inf)

    for (asset <- recycledAssets) {
      testContext.storedAsset(asset.persistedId) shouldBe None
      testContext.storedImages(asset.persistedId) shouldBe empty
      intercept[NotFoundException] {
        testApp.service.fileStore.openOriginal(asset)
      }
    }
  }

  test("A purge leaves no file of any version") {

    /**
     * Setup:
     *
     * An imported raw file that then shows a JPEG, and later another raw file. It is recycled and purged.
     *
     * Assertions:
     *
     * Before the purge the server's disk has the original, both Previews and, for the raw ones, the Camera picture of all three,
     * and the asset reads those of the last. After it, none is left.
     */
    val imported = testContext.addFile("photo.nef", TestRawFiles.nef(1400))
    val finished = testContext.addVersion(imported, TestRawFiles.jpeg(1400, 900))
    val lastFile = TestRawFiles.nef(1500)
    val latest = testContext.addVersion(finished, lastFile)
    val versions = List(imported, finished, latest)
    val id = imported.persistedId

    versions.map(_.fileKey).distinct should have size 3
    testContext.storedImages(id) shouldBe
      versions.flatMap(version => TestContext.previewNames(testContext.keyed(version))).toSet ++
      List(imported, latest).map(version => s"camera${testContext.keyed(version)}.jpg")
    versions.map(version => Files.exists(testContext.storedFile(version))) shouldBe List(true, true, true)
    testApp.service.asset.readOriginal(latest)(_.readAllBytes()) shouldBe lastFile
    testApp.service.asset.readShown(latest)(_.readAllBytes()) shouldBe RawFile.cameraPicture(lastFile)

    markForPurging(latest)
    val source = Source.single((latest, PipelineContext(testContext.repository, Some(testContext.user))))
    Await.result(testApp.service.purgePipeline.run(source, VoidAssetSink()), Duration.Inf)
    testContext.storedAsset(id) shouldBe None
    testContext.storedImages(id) shouldBe empty
    testApp.service.fileStore.namesOf(id, "files") shouldBe empty
  }

  test("Purging assets deletes their face records and images") {

    /**
     * Setup:
     *
     * Three people with a face each in three shared assets (nine faces), plus a decoy person with faces in three more assets.
     * Only the three shared assets are marked for purging and run through the purge pipeline.
     *
     * Assertions:
     *
     * Every face of the three people is gone from the database, and its image from the file store, each person's cover face
     * included. The decoy's faces, in assets outside the purge, keep their records and images.
     */
    val assetsPerPerson = 3
    val totalPeople = 3
    val people = List.fill(totalPeople)(testApp.service.person.addPerson(Person()))
    testContext.addTestFacesAndAssets(people, assetCount = assetsPerPerson)

    val assets: List[Asset] = testApp.service.asset.queryAll(new Query()).records
    markForPurging(assets*)

    val extraPerson = testApp.service.person.addPerson(Person())
    testContext.addTestFacesAndAssets(extraPerson, assetCount = assetsPerPerson)

    val personIdToFaceMap: Map[String, List[Face]] =
      people.map(person => person.persistedId -> testApp.service.person.getPersonFaces(person.persistedId)).toMap

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source = Source.fromIterator(() => assets.iterator).map((_, pipelineContext))

    val pipelineResFuture: Future[Seq[TAssetWithContext]] = testApp.service.purgePipeline.run(source, VoidAssetSink())
    Await.result(pipelineResFuture, Duration.Inf)

    for (person <- people) {
      val personFaces = personIdToFaceMap(person.persistedId)

      for (face <- personFaces) {
        intercept[NotFoundException] {
          testApp.service.person.getFaceById(face.persistedId)
        }
        intercept[NotFoundException] {
          testApp.service.fileStore.getDisplayFaceById(face.persistedId)
        }
      }
    }

    val decoyFaces = testApp.service.person.getPersonFaces(extraPerson.persistedId)
    decoyFaces should have size assetsPerPerson
    for (face <- decoyFaces) testApp.service.fileStore.getDisplayFaceById(face.persistedId)
  }

  test("Purging the same assets twice changes nothing on the second pass") {

    /**
     * Setup:
     *
     * Three people with a face each in three assets, all three recycled and marked for purging, and one more asset outside the
     * purge. The marked assets run through the purge pipeline twice.
     *
     * Assertions:
     *
     * The second purge, of assets already purged, completes and changes nothing: the purged assets and their files stay gone, and
     * the asset outside the purge keeps its record and file.
     */
    val assetsPerPerson = 3
    val totalPeople = 3
    val people = List.fill(totalPeople)(testApp.service.person.addPerson(Person()))
    testContext.addTestFacesAndAssets(people, assetCount = assetsPerPerson)

    val assets: List[Asset] = testApp.service.asset.queryAll(new Query()).records
    markForPurging(assets*)

    val survivor = testContext.persistAsset()

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source = Source.fromIterator(() => assets.iterator).map((_, pipelineContext))

    Await.result(testApp.service.purgePipeline.run(source, VoidAssetSink()), Duration.Inf)
    Await.result(testApp.service.purgePipeline.run(source, VoidAssetSink()), Duration.Inf)

    for (asset <- assets) {
      testContext.storedAsset(asset.persistedId) shouldBe None
      intercept[NotFoundException] {
        testApp.service.fileStore.openOriginal(asset)
      }
    }
    testApp.service.asset.getById(survivor.persistedId)
    testApp.service.fileStore.openOriginal(survivor).close()
  }

  /**
   * Recycles the assets and marks them for purging, as a purge request leaves them before the purge queue takes them. Covers stay
   * on their Faces, as when moving them off failed, so the purge must move them.
   */
  private def markForPurging(assets: Asset*): Unit = {
    recycledHoldingCovers(assets.map(_.persistedId).toSet)
    assets.foreach(asset => testApp.service.asset.updateById(asset.persistedId, Map(FieldConst.Asset.IS_PURGED -> true)))
  }

  /** Runs the assets through the purge pipeline, and waits for it */
  private def purge(assets: Asset*): Unit = {
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source = Source(assets.toList).map((_, pipelineContext))
    Await.result(testApp.service.purgePipeline.run(source, VoidAssetSink()), Duration.Inf)
  }

  test("Purging a Person's cover selects their best remaining Face and deletes the old cover's image") {

    /**
     * Setup:
     *
     * A Person with Faces on three assets: the first, their cover, at a detection score of 0.9, the second at 0.5 and the third
     * at 0.7, its asset marked for purging. A second Person, named, whose only Face, their cover, is on the first asset. The
     * first asset, marked for purging, goes through the purge pipeline.
     *
     * Assertions:
     *
     * The first Person's cover is their Face on the second asset, the best of those on an asset not marked for purging, and the
     * second Person has no cover. The old covers' rows are gone, and so are their images.
     *
     * Edge cases:
     *
     * The third asset's Face scores higher than the new cover, but its asset is marked for purging.
     */
    val added = testApp.service.person.addPerson(Person())
    val assets = List.fill(3)(testContext.insertAsset())
    val faces = assets.zip(List(0.9, 0.5, 0.7)).zipWithIndex.map {
      case ((asset, score), n) =>
        testContext.addTestFace(
          testApp.service.person.getById(added.persistedId),
          asset,
          TestContext.unitVector(n),
          detectionScore = score,
          withFiles = true)
    }
    val alone = testApp.service.person.addPerson(Person(name = Some("Alone")))
    val aloneCover = testContext.addTestFace(alone, assets.head, TestContext.unitVector(9), x1 = 50, withFiles = true)
    testApp.service.person.getById(added.persistedId).coverFaceId shouldBe Some(faces.head.persistedId)
    testApp.service.person.getById(alone.persistedId).coverFaceId shouldBe Some(aloneCover.persistedId)

    markForPurging(assets.head, assets(2))
    purge(assets.head)

    testApp.service.person.getById(added.persistedId).coverFaceId shouldBe Some(faces(1).persistedId)
    testApp.service.person.getById(alone.persistedId).coverFaceId shouldBe None
    List(faces.head, aloneCover).foreach {
      face =>
        intercept[NotFoundException](testApp.service.person.getFaceById(face.persistedId))
        testContext.hasFaceImage(face.persistedId) shouldBe false
    }
  }

  test("Purging a Person's last Face deletes an unnamed Person and preserves a named one") {

    /**
     * Setup:
     *
     * Three Persons with a Face on one asset: one unnamed and one named "Nora", each with no other Face, and an unnamed one with
     * a Face on a second asset too. The first asset is recycled and goes through the purge pipeline.
     *
     * Assertions:
     *
     * The unnamed Person left with no Face is gone, and is no longer a Person a Face can be given to. Nora stays live, holding
     * her name, with no cover and a count of zero. The Person with a Face left keeps it as their cover.
     */
    val asset = testContext.insertAsset()
    val unnamed = testApp.service.person.addPerson(Person())
    testContext.addTestFace(unnamed, asset, TestContext.unitVector(1))
    val nora = testApp.service.person.addPerson(Person(name = Some("Nora")))
    testContext.addTestFace(nora, asset, TestContext.unitVector(2), x1 = 30)
    val elsewhere = testApp.service.person.addPerson(Person())
    testContext.addTestFace(elsewhere, asset, TestContext.unitVector(3), x1 = 60)
    val kept = testContext.addTestFace(
      testApp.service.person.getById(elsewhere.persistedId),
      testContext.insertAsset(),
      TestContext.unitVector(4))

    markForPurging(asset)
    purge(asset)

    intercept[NotFoundException](testApp.service.person.getById(unnamed.persistedId))
    (testApp.service.person.getAssignable.map(_.persistedId) should not).contain(unnamed.persistedId)

    val noraAfter = testApp.service.person.getLiveInRepository(nora.persistedId)
    testApp.service.person.getLiveByNameKey("nora").map(_.persistedId) shouldBe Some(nora.persistedId)
    noraAfter.coverFaceId shouldBe None
    noraAfter.numOfFaces shouldBe 0

    testApp.service.person.getById(elsewhere.persistedId).coverFaceId shouldBe Some(kept.persistedId)
  }

  test("A purge and a concurrent merge involving one of its Faces both commit") {

    /**
     * Setup:
     *
     * Persons T, S and D, T first in ID order. An asset marked for purging holds a Face of T and one of S; D has a Face on
     * another asset. A third transaction locks T. The asset's row is deleted, as the purge's last step does, until that waits on
     * it; then a merge of S into D starts and ends, waiting on none of the purge's locks (`ends`); then T is let go
     * (`whileHolding`).
     *
     * Assertions:
     *
     * Neither the purge nor the merge fails. The asset is gone with its Faces, and so is T, unnamed and left with none. D, who
     * had S's Face on it by then, stays live with their other Face; S stays a Person merged away.
     *
     * Edge cases:
     *
     * Deleting the row before locking its people would hold S's Face and wait on S, while the merge holds S and waits on the
     * Face: a deadlock. The people locked are those who have the Faces once locked, so D, given S's Face meanwhile, is locked
     * too.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)

    val List(t, s, d) = List.fill(3)(testApp.service.person.addPerson(Person())).sortBy(_.persistedId)
    val asset = testContext.insertAsset()
    testContext.addTestFace(t, asset, TestContext.unitVector(1))
    testContext.addTestFace(s, asset, TestContext.unitVector(2), x1 = 50)
    val dFace = testContext.addTestFace(d, testContext.insertAsset(), TestContext.unitVector(3))
    markForPurging(asset)

    whileHolding(query("SELECT id FROM person WHERE id = ? FOR UPDATE", t.persistedId): Unit)(
      () => testApp.service.purge.deletePurgedAsset(asset.persistedId),
      ends(testApp.service.person.merge(dest = testApp.service.person.getById(d.persistedId), source = s): Unit)
    )

    testContext.storedAsset(asset.persistedId) shouldBe None
    intercept[NotFoundException](testApp.service.person.getById(t.persistedId))
    testApp.service.person.getLiveInRepository(d.persistedId).persistedId shouldBe d.persistedId
    testApp.service.person.getPersonFaces(d.persistedId).map(_.persistedId) shouldBe List(dFace.persistedId)
    testApp.txManager.asReadOnly(query("SELECT is_deleted FROM person WHERE id = ?", s.persistedId)).map(_("is_deleted")) shouldBe
      List(true)
  }

  test("A Face recognized during a purge is assigned to a live Person") {

    /**
     * Setup:
     *
     * An unnamed Person whose only Face is on an asset marked for purging, and a new asset with one detection near that Face. The
     * purge's last step holds its transaction open, the Person deleted, until the recognition of the new asset waits on it.
     *
     * Assertions:
     *
     * Both finish: the Person is gone, and the new Face belongs to another, live Person, as nobody's Face is near it now.
     */
    val gone = testApp.service.person.addPerson(Person())
    val purged = testContext.insertAsset()
    testContext.addTestFace(gone, purged, TestContext.unitVector(1))
    markForPurging(purged)
    val asset = testContext.insertAsset()
    val detected = TestContext.detection(TestContext.between(TestContext.unitVector(1), TestContext.unitVector(2), 3))

    contendOutside(testApp.service.purge.deletePurgedAsset(purged.persistedId)) {
      testApp.service.faceRecognition.recognizeAndStore(asset, DetectedFaces(List(detected)))
    }

    intercept[NotFoundException](testApp.service.person.getById(gone.persistedId))
    val owner = testApp.service.person.getAllAssetFaces(asset.persistedId).map(_.personId.value)
    owner should have size 1
    owner.head should not be gone.persistedId
    testApp.service.person.getLiveInRepository(owner.head).persistedId shouldBe owner.head
  }

  test("When purging several assets, a new cover is chosen from assets outside the purge") {

    /**
     * Setup:
     *
     * A Person with Faces on three assets at detection scores of 0.9 (their cover), 0.8 and 0.3. The first two assets are marked
     * for purging together, and the first goes through the purge pipeline, then the second.
     *
     * Assertions:
     *
     * Once the first asset is purged, while the second still waits for the queue, the Person's cover is their Face on the third
     * asset, not the better one on the second; it stays there once the second is purged.
     */
    val added = testApp.service.person.addPerson(Person())
    val assets = List.fill(3)(testContext.insertAsset())
    val faces = assets.zip(List(0.9, 0.8, 0.3)).zipWithIndex.map {
      case ((asset, score), n) =>
        testContext.addTestFace(
          testApp.service.person.getById(added.persistedId),
          asset,
          TestContext.unitVector(n),
          detectionScore = score)
    }

    markForPurging(assets.head, assets(1))
    purge(assets.head)
    testApp.service.person.getById(added.persistedId).coverFaceId shouldBe Some(faces(2).persistedId)

    purge(assets(1))
    testApp.service.person.getById(added.persistedId).coverFaceId shouldBe Some(faces(2).persistedId)
  }

  test("Purging assets deletes face data only for the purged assets") {

    /**
     * Setup:
     *
     * Three images of one face (people/keanu1.jpg, keanu2.jpg, keanu3.jpg) imported. The first is recycled, marked for purging
     * and run straight through the purge pipeline.
     *
     * Assertions:
     *
     * The two assets that were not purged still have their faces, and the images of those faces are still in the file store.
     */
    val assets = List("people/keanu1.jpg", "people/keanu2.jpg", "people/keanu3.jpg").map {
      path => testContext.addImportAsset(IntegrationTestUtil.getImportAsset(path))
    }

    val recycledAsset = assets.head
    markForPurging(recycledAsset)

    // purgeRecycleBin() only queues the purge, so the asset runs straight through the pipeline, which can be awaited
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val purgeSource = Source.single((recycledAsset, pipelineContext))
    Await.result(testApp.service.purgePipeline.run(purgeSource, VoidAssetSink()), Duration.Inf)

    for (asset <- assets.tail) {
      val faces = testApp.service.person.getAssetFaces(asset.persistedId)
      faces should not be empty

      for (face <- faces) testApp.service.fileStore.getDisplayFaceById(face.persistedId)
    }
  }

  test("A purge, a rename of its asset's importer and a recycle of their other asset all commit") {

    /**
     * Setup:
     *
     * A User who imported two assets, a Person with a Face on each, and the asset of the lower ID marked for purging. A third
     * transaction holds the Library's stat rows; then a recycle of the other asset starts and waits on them; then an Admin's
     * rename of the User, which rewrites both importer records in ID order, starts and waits on the recycle; then the purge's
     * delete of the marked asset starts and waits; then the stat rows are let go (`whileHolding`).
     *
     * Assertions:
     *
     * None fails. The marked asset is gone, the other is recycled, and its importer record names the User as renamed.
     *
     * Edge cases:
     *
     * A delete that locks the Person before the asset would hold the Person while waiting on the rename, which holds the asset
     * and waits on the recycle, which waits on the Person to take the recycled asset from its count: a deadlock of three.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val users = testApp.service.user
    val admin = testContext.persistAdmin()
    val grants = Map(testContext.repository.persistedId -> altitude.core.models.Permissions.all)
    val importer = users.create(admin.persistedId, testContext.makeUser(), "password 1", grants)
    val List(marked, other) =
      List.fill(2)(testContext.insertAsset(testContext.makeAsset(user = Some(importer)))).sortBy(_.persistedId)
    val person = testApp.service.person.addPerson(Person())
    testContext.addTestFace(person, marked, TestContext.unitVector(1))
    testContext.addTestFace(testApp.service.person.getById(person.persistedId), other, TestContext.unitVector(2))
    markForPurging(marked)
    val renamed = importer.copy(name = s"Renamed ${altitude.core.util.Util.randomStr(6)}")
    val opened = users.openForEdit(importer.persistedId).state

    whileHolding(
      query("SELECT dimension FROM stats WHERE repository_id = ? FOR UPDATE", testContext.repository.persistedId): Unit)(
      () => testApp.service.library.recycleAssets(Set(other.persistedId)),
      () => users.update(admin.persistedId, renamed, grants, opened): Unit,
      () => testApp.service.purge.deletePurgedAsset(marked.persistedId)
    )

    testContext.storedAsset(marked.persistedId) shouldBe None
    val kept = testApp.service.asset.getById(other.persistedId)
    (kept.isRecycled, kept.originalOwner.name) shouldBe (true, renamed.name)
  }

  test("Purging the Trash leaves assets outside the Trash alone") {

    /**
     * Setup:
     *
     * Three portraits (people/smiling-man.jpg, woman-in-park.jpg, woman-on-grass.jpg) imported. The first two are recycled and
     * the recycle bin is purged, which only queues them, so the test polls for up to a minute until the purge has deleted their
     * records.
     *
     * Assertions:
     *
     * The asset that was not recycled is still in the database, with its preview, its file and its faces, their images included.
     */
    val assets = List("people/smiling-man.jpg", "people/woman-in-park.jpg", "people/woman-on-grass.jpg").map {
      path => testContext.addImportAsset(IntegrationTestUtil.getImportAsset(path))
    }

    val (recycledAssets, nonRecycledAssets) = assets.splitAt(2)
    testApp.service.library.recycleAssets(recycledAssets.map(_.persistedId).toSet)

    testApp.service.purge.purgeRecycleBin()

    // Deleting the records is the purge pipeline's last stage, so the files are gone by then too
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(200, Millis))) {
      recycledAssets.flatMap(asset => testContext.storedAsset(asset.persistedId)) shouldBe empty
    }

    for (asset <- nonRecycledAssets) {
      testApp.service.asset.getById(asset.persistedId)
      testContext.storedImages(asset.persistedId) shouldBe TestContext.previewNames()
      testApp.service.fileStore.openOriginal(asset).close()

      val faces = testApp.service.person.getAssetFaces(asset.persistedId)
      faces should not be empty

      for (face <- faces) testApp.service.fileStore.getDisplayFaceById(face.persistedId)
    }
  }

  test("Files deleted while the purge queue is held stay until the hold ends") {

    /**
     * Setup:
     *
     * Two assets in the Trash, the second with a Face, a Video outside it with a Face of each of two people, and a listener that
     * collects the reports of the Library's purging tasks. The first asset is purged. Then the purge queue is held, the second
     * asset is purged with another, whose row is then deleted, and the Video's worse Face lost to the better one by a move
     * meanwhile, and the work under the hold fails.
     *
     * Assertions:
     *
     * The second asset is out of the Trash at once, while its row, its original file and the image of its Face stay for as long
     * as the queue is held. So does the image of the lost Face, whose row is gone at once. All of them are gone after the hold,
     * though the work under it failed.
     *
     * Edge cases:
     *
     * The first asset, queued before the hold, is purged during it. The Background tasks count each asset once, but not the one
     * whose row is gone, and all of them end, with none started for the second asset while it is held back.
     */
    val queued = testContext.persistAsset()
    val held = testContext.persistAsset()
    val gone = testContext.insertAsset()
    val face =
      testContext.addTestFace(testApp.service.person.addPerson(Person()), held, TestContext.unitVector(1), withFiles = true)
    val video = testContext.insertAsset()
    testContext.setAssetType(video.persistedId, AssetType("video", "mp4", "video/mp4"))
    val keeper = testApp.service.person.addPerson(Person())
    testContext.addTestFace(keeper, video, TestContext.unitVector(2), quality = 25.0)
    val lost = testContext.addTestFace(
      testApp.service.person.addPerson(Person()),
      video,
      TestContext.unitVector(3),
      quality = 15.0,
      withFiles = true)
    testApp.service.library.recycleAssets(Set(queued.persistedId, held.persistedId, gone.persistedId))
    val reports = reportsOf(TaskPhase.Purging)
    def latest = reports().groupBy(_.id).values.map(_.last).toList

    testApp.service.purge.purgeSelectedAssets(Set(queued.persistedId))
    intercept[IllegalStateException] {
      testApp.service.purgePipeline.holding {
        testApp.service.purge.purgeSelectedAssets(Set(held.persistedId, gone.persistedId)) shouldBe 2
        testApp.txManager.withTransaction(update("DELETE FROM asset WHERE id = ?", gone.persistedId))
        testApp.service.person.moveFace(lost.persistedId, FaceTarget.ExistingPerson(keeper.persistedId))

        testApp.service.asset.getIdsInTrash(Set(held.persistedId)) shouldBe empty
        eventually {
          testContext.storedAsset(queued.persistedId) shouldBe None
        }
        // Nothing signals that a purge does not happen; an unheld one is over well within this
        Thread.sleep(500)
        testContext.storedAsset(held.persistedId) should not be None
        Files.exists(testContext.storedFile(held)) shouldBe true
        testContext.hasFaceImage(face.persistedId) shouldBe true
        intercept[NotFoundException](testApp.service.person.getFaceById(lost.persistedId))
        testContext.hasFaceImage(lost.persistedId) shouldBe true
        latest.map(report => (report.state, report.total)) shouldBe List((TaskState.Finished, Some(1)))

        throw new IllegalStateException("The work under the hold failed")
      }
    }

    eventually {
      testContext.storedAsset(held.persistedId) shouldBe None
      latest.map(_.state).distinct shouldBe List(TaskState.Finished)
    }
    Files.exists(testContext.storedFile(held)) shouldBe false
    testContext.hasFaceImage(face.persistedId) shouldBe false
    testContext.hasFaceImage(lost.persistedId) shouldBe false
    latest.flatMap(_.total).sum shouldBe 2
  }

  test("A purge asked for twice while the purge queue is held runs once") {

    /**
     * Setup:
     *
     * An asset in the Trash. While the purge queue is held, it is purged, and the daily job queues what is marked for purging.
     *
     * Assertions:
     *
     * The asset is purged once: its Library's Background tasks count one asset.
     */
    val purged = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(purged.persistedId))
    val reports = reportsOf(TaskPhase.Purging)

    testApp.service.purgePipeline.holding {
      testApp.service.purge.purgeSelectedAssets(Set(purged.persistedId)) shouldBe 1
      testApp.service.purge.requeuePurgePending()
    }

    eventually(testContext.storedAsset(purged.persistedId) shouldBe None)
    eventually(reports().groupBy(_.id).values.map(_.last.state).toList shouldBe List(TaskState.Finished))
    reports().last.total shouldBe Some(1)
  }

  test("A Trash larger than the purge queue buffers is emptied completely", SkipCi) {

    /**
     * Setup:
     *
     * Twice as many recycled assets as the purge queue buffers (it buffers `parallelism` times two), persisted and completed
     * without files, and the recycle bin emptied.
     *
     * Assertions:
     *
     * The purge queue deletes every one of them.
     */
    val binSize = testApp.parallelism * 4
    // Each made asset has a random checksum of its own, as it must: only one live asset per content is allowed
    val ids = (1 to binSize).map {
      _ =>
        val asset = testApp.service.intake.persistAndIndex(testContext.makeAsset())
        testApp.service.intake.completeImport(asset).persistedId
    }.toSet
    testApp.service.library.recycleAssets(ids)

    testApp.service.purge.purgeRecycleBin()

    eventually {
      testApp.service.asset.queryAll(new Query()).total shouldBe 0
    }
  }

  test("Purging stops offering assets after the first queue refusal and logs the refusal once") {

    /**
     * Setup:
     *
     * The test's own purge service, shut down as at a server stop, is handed fifty assets to purge.
     *
     * Assertions:
     *
     * The queue refuses the first, and the rest are not offered: two lines at WARN, the refusal and how many of the fifty are not
     * queued, and none at ERROR.
     */
    val stopped = new PurgePipelineService(testApp)
    stopped.shutdown()
    val context = PipelineContext(testContext.repository, account = None)
    val assets = List.fill(50)(testContext.makeAsset().copy(id = Some(java.util.UUID.randomUUID.toString)))

    LoggedLine.capturing {
      lines =>
        stopped.enqueue(assets.map((_, context)))
        def ofQueue = lines().filter(line => line.message.contains("purge queue") && line.level.isGreaterOrEqual(Level.WARN))
        Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(50, Millis))) {
          ofQueue should not be empty
        }
        // Whatever else is logged comes meanwhile, as a closed queue refuses each offer at once
        Thread.sleep(500)
        ofQueue.map(_.level) shouldBe List(Level.WARN, Level.WARN)
        ofQueue.head.message should include(s"refused asset [${assets.head.persistedId}]")
        ofQueue.last.message should include("50 of 50 offered to the purge queue are not queued")
        lines().filter(_.level == Level.ERROR) shouldBe empty
    }
  }

  test("A purge refused by a stopped queue ends its Background task with nothing to count") {

    /**
     * Setup:
     *
     * The test's own purge service, shut down as when the server stops, and a listener that collects the reports of the Library's
     * purging tasks. The service is handed three assets to purge.
     *
     * Assertions:
     *
     * The three are reported as one task, which ends as finished with nothing done and a total of 0: none was queued, so there is
     * nothing to wait for.
     */
    val stopped = new PurgePipelineService(testApp)
    stopped.shutdown()
    val context = PipelineContext(testContext.repository, account = None)
    val assets = List.fill(3)(testContext.makeAsset().copy(id = Some(java.util.UUID.randomUUID.toString)))
    val reports = reportsOf(TaskPhase.Purging)

    stopped.enqueue(assets.map((_, context)))

    eventually {
      reports().lastOption.map(report => (report.state, report.done, report.total)) shouldBe
        Some((TaskState.Finished, 0, Some(0)))
    }
    reports().map(_.id).distinct should have size 1
  }

  test("An asset whose row cannot be deleted does not stop the purge queue") {

    /**
     * Setup:
     *
     * Two recycled assets, the database refusing to delete the first one's row. The first is purged and, once the queue has
     * deleted its files, so it is ahead of the second, the second is purged.
     *
     * Assertions:
     *
     * The queue goes on to delete the second asset's row and file. The first asset's row stays, still marked for purging, for the
     * startup job to queue again.
     */
    val refused = testContext.persistAsset()
    val next = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(refused.persistedId, next.persistedId))

    val allowDeleting = refuseDeleting(refused.persistedId)
    try {
      testApp.service.purge.purgeSelectedAssets(Set(refused.persistedId))
      eventually {
        intercept[NotFoundException](testApp.service.fileStore.openOriginal(refused))
      }

      testApp.service.purge.purgeSelectedAssets(Set(next.persistedId))
      eventually(testContext.storedAsset(next.persistedId) shouldBe None)
    } finally allowDeleting()

    intercept[NotFoundException](testApp.service.fileStore.openOriginal(next))
    val left = testApp.service.asset.queryRecycled(new Query().add(FieldConst.Asset.IS_PURGED -> true)).records
    left.map(_.persistedId) shouldBe List(refused.persistedId)
  }

  test("An asset whose cover updates fail stays marked for purging and is purged on retry") {

    /**
     * Setup:
     *
     * A Person with Faces on two assets: the first, their cover, at a detection score of 0.9, with its files, on an asset that is
     * recycled and marked for purging; the second at 0.5. The database refuses to change the Person's cover while the first asset
     * goes through the purge pipeline; then the refusal is lifted and the startup job queues the purge-pending assets again.
     *
     * Assertions:
     *
     * While the cover cannot move, the purge leaves the asset whole: its row, still marked for purging, its file, and the cover
     * Face's row and image, with the Person's cover still on it. Once queued again, the Person's cover is their Face on the
     * second asset, and the asset's row and file and the old cover's row and image are gone.
     */
    val added = testApp.service.person.addPerson(Person())
    val purged = testContext.persistAsset()
    val cover = testContext.addTestFace(added, purged, TestContext.unitVector(1), detectionScore = 0.9, withFiles = true)
    val next = testContext.addTestFace(
      testApp.service.person.getById(added.persistedId),
      testContext.insertAsset(),
      TestContext.unitVector(2),
      detectionScore = 0.5)
    testApp.service.person.getById(added.persistedId).coverFaceId shouldBe Some(cover.persistedId)
    markForPurging(purged)

    val allowMovingCover = refuseMovingCover(added.persistedId)
    try purge(purged)
    finally allowMovingCover()

    val pending = new Query().add(FieldConst.ID -> purged.persistedId).add(FieldConst.Asset.IS_PURGED -> true)
    testApp.service.asset.queryAll(pending).records.map(_.persistedId) shouldBe List(purged.persistedId)
    testApp.service.fileStore.openOriginal(purged).close()
    testApp.service.person.getAllAssetFaces(purged.persistedId).map(_.persistedId) shouldBe List(cover.persistedId)
    testContext.hasFaceImage(cover.persistedId) shouldBe true
    testApp.service.person.getById(added.persistedId).coverFaceId shouldBe Some(cover.persistedId)

    testApp.service.purge.requeuePurgePending()

    eventually(testContext.storedAsset(purged.persistedId) shouldBe None)
    intercept[NotFoundException](testApp.service.fileStore.openOriginal(purged))
    testApp.service.person.getAllAssetFaces(purged.persistedId) shouldBe empty
    testContext.hasFaceImage(cover.persistedId) shouldBe false
    testApp.service.person.getById(added.persistedId).coverFaceId shouldBe Some(next.persistedId)
  }

  test("An asset left marked for purging is purged once the startup job queues it again") {

    /**
     * Setup:
     *
     * A recycled asset marked for purging directly, as a purge leaves it when the app stops before the queue deletes it; then the
     * startup job that queues such assets again.
     *
     * Assertions:
     *
     * The asset's row, file and preview are deleted.
     *
     * Edge cases:
     *
     * The job queues the asset with no account, since no request did and a Library has no owner, and the purge needs none.
     */
    val asset = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(asset.persistedId))
    testApp.service.asset.updateById(asset.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))

    testApp.service.purge.requeuePurgePending()

    eventually(testContext.storedAsset(asset.persistedId) shouldBe None)
    intercept[NotFoundException](testApp.service.fileStore.openOriginal(asset))
    testContext.storedImages(asset.persistedId) shouldBe empty
  }

  test("A Library whose Object store cannot be reached holds up no other Library's purges") {

    /**
     * Setup:
     *
     * Two Libraries with three recycled assets marked for purging each. The first keeps its files on an Object store at a port
     * where nothing listens. The startup job queues what is marked, and then the assets of the first are queued on their own, as
     * a person's purge does.
     *
     * Assertions:
     *
     * The assets of the second Library are deleted. The first Library is Unreachable, and its assets stay marked for purging,
     * each with one line at WARN.
     *
     * Edge cases:
     *
     * The startup job queues none of the first Library's.
     */
    val cutOff = testContext.keepOnObjectStore(testContext.repository, isMarked = false)
    val other = testContext.persistRepository()
    val List(left, purged) = List(cutOff, other).map {
      library =>
        switchContextRepo(library)
        val assets = List.fill(3)(testContext.insertAsset(testContext.makeAsset(repository = Some(library))))
        testApp.service.library.recycleAssets(assets.map(_.persistedId).toSet)
        assets.foreach(asset => testApp.service.asset.updateById(asset.persistedId, Map(FieldConst.Asset.IS_PURGED -> true)))
        assets
    }: @unchecked
    def warnings(lines: Seq[LoggedLine]) =
      left.map(asset => lines.count(line => line.level == Level.WARN && line.message.contains(asset.persistedId)))

    LoggedLine.capturing {
      lines =>
        testApp.service.purge.requeuePurgePending()
        switchContextRepo(other)
        eventually(purged.flatMap(asset => testContext.storedAsset(asset.persistedId)) shouldBe empty)
        warnings(lines()) shouldBe List(0, 0, 0)

        switchContextRepo(cutOff)
        val source = Source(left).map((_, PipelineContext(cutOff, account = None)))
        Await.result(testApp.service.purgePipeline.run(source, VoidAssetSink()), Duration.Inf)
        warnings(lines()) shouldBe List(1, 1, 1)
    }
    fileStores.stateOf(cutOff) should matchPattern {
      case StorageState.Unreachable(Reason.Unreachable, _) =>
    }
    testApp.service.asset.getPurgePending().map(_.persistedId).toSet shouldBe left.map(_.persistedId).toSet
  }

  test("An asset that is still in the purge queue is not queued again") {

    /**
     * Setup:
     *
     * A recycled asset marked for purging, whose row a transaction holds, so that the purge queue cannot be done with it. The job
     * that queues such assets again runs twice meanwhile.
     *
     * Assertions:
     *
     * The Library's purge is one Background task of one asset, and the asset is gone once the transaction has ended.
     */
    val asset = testContext.persistAsset()
    markForPurging(asset)
    val reports = reportsOf(TaskPhase.Purging)

    testApp.txManager.withTransaction {
      testApp.DAO.asset.lockPurged(asset.persistedId) shouldBe true
      testApp.service.purge.requeuePurgePending()
      testApp.service.purge.requeuePurgePending()
    }

    eventually(testContext.storedAsset(asset.persistedId) shouldBe None)
    eventually {
      reports().lastOption.map(report => (report.state, report.done, report.total)) shouldBe
        Some((TaskState.Finished, 1, Some(1)))
    }
    reports().map(_.id).distinct should have size 1
  }

  test("An asset whose files cannot all be deleted stays marked for purging, and the daily job purges it") {

    /**
     * Setup:
     *
     * Three recycled assets with files, two of them with a Face that has its image. The image of the first asset's Face cannot be
     * deleted, nor can the second asset's original. All three are purged. Then the files can be deleted, and the daily job runs.
     *
     * Assertions:
     *
     * The purge ends its Background task with all three counted. The third asset is gone. The other two keep their rows, still
     * marked for purging, and their Faces' rows, and one line at WARN for each names its file. The daily job then purges them: no
     * row, original or image is left of either.
     */
    val List(first, second, third) = List.fill(3)(testContext.persistAsset()): @unchecked
    val faces = List(first, second).zipWithIndex.map {
      (asset, n) =>
        val person = testApp.service.person.addPerson(Person())
        testContext.addTestFace(person, asset, TestContext.unitVector(n), withFiles = true)
    }
    val faceImage = testContext.storedFaceImage(faces.head.persistedId)
    val original = testContext.storedFile(second)
    val ids = Set(first, second, third).map(_.persistedId)
    val left = Set(first, second).map(_.persistedId)
    testApp.service.library.recycleAssets(ids)
    val reports = reportsOf(TaskPhase.Purging)

    val lines = testContext.whileUndeletable(faceImage, original) {
      LoggedLine.during {
        testApp.service.purge.purgeSelectedAssets(ids)
        eventually {
          reports().lastOption.map(report => (report.state, report.done, report.total)) shouldBe
            Some((TaskState.Finished, 3, Some(3)))
        }
      }
    }

    testApp.service.asset.queryAll(new Query()).records.map(_.persistedId).toSet shouldBe left
    testApp.service.asset.getPurgePending().map(_.persistedId).toSet shouldBe left
    left.flatMap(testApp.service.person.getAllAssetFaces).map(_.persistedId) shouldBe faces.map(_.persistedId).toSet
    for ((asset, file) <- List(first -> faceImage, second -> original)) {
      val ofAsset = lines.filter(line => line.level.isGreaterOrEqual(Level.WARN) && line.message.contains(asset.persistedId))
      ofAsset.map(_.level) shouldBe List(Level.WARN)
      ofAsset.head.message should include(file.getFileName.toString)
    }

    testApp.runDailyTasks()

    eventually(testApp.service.asset.queryAll(new Query()).records shouldBe empty)
    for (asset <- List(first, second)) {
      intercept[NotFoundException](testApp.service.fileStore.openOriginal(asset))
      testContext.storedImages(asset.persistedId) shouldBe empty
    }
    testContext.faceFiles shouldBe empty
  }
}
