package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestContext
import altitude.test.TestVideos
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.sql.SQLException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.convertToCollectionLoneElementWrapper
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.SamePersonDetectedTwiceException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.dao.jdbc.FaceDao.PeopleFilter
import altitude.core.dao.postgres.FaceDao as PostgresFaceDao
import altitude.core.dao.postgres.PostgresOverrides
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.DetectedFaces
import altitude.core.models.Face
import altitude.core.models.Person
import altitude.core.models.Settings
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.service.FaceRecognitionService

@DoNotDiscover class FaceRecognitionServiceTests(override val testApp: Altitude) extends IntegrationTestCore with SearchPlans {

  test("A recognized Face joins the existing Person", Focused) {

    /**
     * Setup:
     *
     * Two photos of the same person, each imported, and each face also extracted again to query recognition directly.
     *
     * Assertions:
     *
     * Extraction produces all four face images. Recognizing either face returns the Person the first import started, who has two
     * Faces. The second import's face joins that Person, the one Person of the second asset.
     */
    val importAsset1 = IntegrationTestUtil.getImportAsset("people/keanu1.jpg")
    testApp.service.library.addImportAsset(importAsset1)
    val (face1, faceImages) = testApp.service.faceDetection.extractFaces(importAsset1.bytes).head
    faceImages.image should not be empty
    faceImages.displayImage should not be empty
    faceImages.alignedImage should not be empty
    faceImages.alignedImageGs should not be empty
    val recognizedPerson: Person = testApp.service.faceRecognition.recognizeFace(face1).value

    val importAsset2 = IntegrationTestUtil.getImportAsset("people/keanu2.jpg")
    val importedAsset2: Asset = testApp.service.library.addImportAsset(importAsset2)
    val (face2, _) = testApp.service.faceDetection.extractFaces(importAsset2.bytes).head

    val samePerson: Person = testApp.service.faceRecognition.recognizeFace(face2).value
    samePerson.persistedId shouldBe recognizedPerson.persistedId

    val persistedPerson = testApp.service.person.getPersonById(recognizedPerson.persistedId)
    persistedPerson.numOfFaces should be(2)

    val peopleOfSecond = testApp.service.person.getPeopleForAsset(importedAsset2.persistedId)
    peopleOfSecond.map(_.persistedId) shouldBe List(recognizedPerson.persistedId)
    peopleOfSecond.head.numOfFaces should be(2)
  }

  test("Each Library's cosine distance threshold applies only to Faces imported into that Library", Focused) {

    /**
     * Setup:
     *
     * Two Libraries, the first of which overrides Cosine distance threshold with 0.01, far under the Default. The same two photos
     * of one person, imported in turn into each.
     *
     * Assertions:
     *
     * In the first Library the second photo's face starts a Person of its own. In the other, which follows the Default, it joins
     * the Person the first photo started.
     */
    val cosine = Settings.FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD
    val overriding = testContext.repository
    val other = testContext.persistRepository()
    switchContextRepo(overriding)
    testApp.settings.saveOverrides(Map(cosine -> Some("0.01")))

    def personOf(photo: String): String = {
      val asset = testApp.service.library.addImportAsset(IntegrationTestUtil.getImportAsset(photo))
      testApp.service.person.getPeopleForAsset(asset.persistedId).loneElement.persistedId
    }

    try {
      for ((library, onePerson) <- List(overriding -> false, other -> true)) withClue(s"one Person: $onePerson") {
        switchContextRepo(library)
        (personOf("people/keanu1.jpg") == personOf("people/keanu2.jpg")) shouldBe onePerson
      }
    } finally {
      switchContextRepo(overriding)
      testApp.settings.saveOverrides(Map(cosine -> None))
    }
  }

  test("Either query tier matches only enrolled Faces whose People are not bad matches") {

    /**
     * Setup:
     *
     * Three People with a Face at the same embedding: one enrolled, one match-only, and one enrolled but marked a bad match.
     *
     * Assertions:
     *
     * Both an enrolled and a match-only query at that embedding resolve to the enrolled person.
     */
    val asset = testContext.persistAsset()
    val vector = unitVector(1)
    val enrolled = testApp.service.person.addPerson(Person())
    testContext.addTestFace(enrolled, asset, vector)
    val matchOnly = testApp.service.person.addPerson(Person())
    testContext.addTestFace(matchOnly, asset, vector, isEnrolled = false)
    val badMatch = testApp.service.person.addPerson(Person())
    testContext.addTestFace(badMatch, asset, vector)
    testApp.service.person.markAsBadMatch(badMatch)

    testApp.service.faceRecognition
      .recognizeFace(TestContext.detectedFace(vector, isEnrolled = true))
      .value
      .persistedId shouldBe enrolled.persistedId
    testApp.service.faceRecognition
      .recognizeFace(TestContext.detectedFace(vector, isEnrolled = false))
      .value
      .persistedId shouldBe enrolled.persistedId
  }

  test("A Face belonging to a merged Person is excluded from matching") {

    /**
     * Setup:
     *
     * A Person with an enrolled Face, soft-deleted by hand as a merge leaves its source, with the Face left on them, and a query
     * at the Face's embedding.
     *
     * Assertions:
     *
     * The query matches nobody and starts a new Person.
     */
    val vector = unitVector(1)
    val mergedAway = testApp.service.person.addPerson(Person())
    testContext.addTestFace(mergedAway, testContext.insertAsset(), vector)
    testApp.txManager.withTransaction {
      update("UPDATE person SET is_deleted = ? WHERE id = ?", true, mergedAway.persistedId)
    }

    val recognized = testApp.service.faceRecognition.recognizeFace(TestContext.detectedFace(vector, isEnrolled = true)).value

    recognized.persistedId should not be mergedAway.persistedId
  }

  test("A Face matched during a merge joins the destination Person") {

    /**
     * Setup:
     *
     * Persons X and Y with an enrolled Face each, far apart, and an asset with one detection near X's Face. A merge of X into Y
     * holds its transaction open until the recognition of the asset's Faces waits on it: on PostgreSQL the recognition has
     * searched by then, finding X's Face still X's.
     *
     * Assertions:
     *
     * Both finish, and the new Face is Y's, who counts all three assets; X, merged away, counts none. No Face of the repository
     * belongs to a Person merged away.
     */
    val x = testApp.service.person.addPerson(Person())
    testContext.addTestFace(x, testContext.insertAsset(), unitVector(1))
    val y = testApp.service.person.addPerson(Person())
    testContext.addTestFace(y, testContext.insertAsset(), unitVector(2))
    val asset = testContext.insertAsset()

    contendOutside(testApp.service.person.merge(dest = y, source = x): Unit) {
      testApp.service.faceRecognition.recognizeAndStore(asset, detected(TestContext.between(unitVector(1), unitVector(3), 3)))
    }

    testApp.service.person.getAllAssetFaces(asset.persistedId).map(_.personId.value) shouldBe List(y.persistedId)
    testApp.service.person.getById(y.persistedId).numOfFaces shouldBe 3
    testApp.service.person.getById(x.persistedId).numOfFaces shouldBe 0
    facesOfPeopleMergedAway shouldBe empty
  }

  test("Importing Faces and recycling an asset shared by both People can complete concurrently") {

    /**
     * Setup:
     *
     * Persons A, B and C, in ID order. A and B have a Face on a shared asset, C one on another. A new asset's detections are near
     * B's Face, then C's, then A's. A third transaction locks C. The asset's Faces are recognized and stored until they wait on
     * it; then a recycle of the shared asset starts and waits; then C is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither the import nor the recycle fails: the new asset has a Face of each of the three, the shared asset is recycled, and
     * A and B count only the new asset, and C both of theirs.
     *
     * Edge cases:
     *
     * Storing the Faces in detection order would lock B, then wait on C; the recycle would lock A and wait on B, and the import's
     * Face of A would then wait on the recycle, a deadlock PostgreSQL ends by failing one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)

    val List(a, b, c) = List.fill(3)(testApp.service.person.addPerson(Person())).sortBy(_.persistedId)
    val shared = testContext.insertAsset()
    testContext.addTestFace(a, shared, unitVector(1))
    testContext.addTestFace(b, shared, unitVector(2), x1 = 50)
    testContext.addTestFace(c, testContext.insertAsset(), unitVector(3))
    val asset = testContext.insertAsset()
    val detections =
      DetectedFaces(List(2, 3, 1).map(seed => TestContext.detection(TestContext.between(unitVector(seed), unitVector(9), 3))))

    testApp.service.faceRecognition.withImages(asset.persistedId, detections) {
      faces =>
        whileHolding(query("SELECT id FROM person WHERE id = ? FOR UPDATE", c.persistedId): Unit)(
          () => testApp.service.faceRecognition.recognize(asset, faces),
          () => testApp.service.library.recycleAssets(Set(shared.persistedId))
        )
    }

    testApp.service.person.getAllAssetFaces(asset.persistedId).map(_.personId.value).toSet shouldBe
      Set(a, b, c).map(_.persistedId)
    testApp.service.asset.getById(shared.persistedId).isRecycled shouldBe true
    List(a, b, c).map(person => testApp.service.person.getById(person.persistedId).numOfFaces) shouldBe List(1, 1, 2)
  }

  test("Retrying face recognition releases its locks and reacquires them in ID order") {

    /**
     * Setup:
     *
     * Persons D, A and X, in ID order. D and A have a Face on a shared asset, X one on another. A new asset's detections are near
     * A's Face and near X's. A merge of X into D holds its transaction open while the asset's Faces are recognized, which lock A
     * and wait on X; then a recycle of the shared asset starts, which waits on D; then the merge commits (`whileHolding`).
     *
     * Assertions:
     *
     * Neither the import nor the recycle fails. The new asset's Faces are A's and D's, the Face near X's going to D, who has X's
     * Faces now; the shared asset is recycled, A counts the new asset, D the new asset and X's.
     *
     * Edge cases:
     *
     * Once X is found merged away, the import holds A and must lock D, which the recycle locked once the merge released it,
     * before waiting on A. Taking D while holding A would be a deadlock, which releasing A before locking A and D again avoids.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)

    val List(d, a, x) = List.fill(3)(testApp.service.person.addPerson(Person())).sortBy(_.persistedId)
    val shared = testContext.insertAsset()
    testContext.addTestFace(d, shared, unitVector(1))
    testContext.addTestFace(a, shared, unitVector(2), x1 = 50)
    testContext.addTestFace(x, testContext.insertAsset(), unitVector(3))
    val asset = testContext.insertAsset()
    val detections =
      DetectedFaces(List(2, 3).map(seed => TestContext.detection(TestContext.between(unitVector(seed), unitVector(9), 3))))

    testApp.service.faceRecognition.withImages(asset.persistedId, detections) {
      faces =>
        whileHolding(testApp.service.person.merge(dest = d, source = x): Unit)(
          () => testApp.service.faceRecognition.recognize(asset, faces),
          () => testApp.service.library.recycleAssets(Set(shared.persistedId))
        )
    }

    testApp.service.person.getAllAssetFaces(asset.persistedId).map(_.personId.value).toSet shouldBe
      Set(a, d).map(_.persistedId)
    testApp.service.asset.getById(shared.persistedId).isRecycled shouldBe true
    List(d, a, x).map(person => testApp.service.person.getById(person.persistedId).numOfFaces) shouldBe List(2, 1, 0)
    facesOfPeopleMergedAway shouldBe empty
  }

  test("A match-only detection joins a Person and is excluded from subsequent matches") {

    /**
     * Setup:
     *
     * A Person P with an enrolled Face. A new asset's first detection is match-only and near P's Face; its second is enrolled,
     * near the first and far from P's Face.
     *
     * Assertions:
     *
     * The first detection is P's Face. The second starts a new Person: an asset's own match-only Face does not vote, as it would
     * not once stored.
     */
    val p = testApp.service.person.addPerson(Person())
    testContext.addTestFace(p, testContext.insertAsset(), unitVector(1))
    val asset = testContext.insertAsset()
    val first = TestContext.detection(TestContext.between(unitVector(1), unitVector(2), 1), isEnrolled = false)
    val second = TestContext.detection(TestContext.between(unitVector(2), unitVector(3), 4))

    testApp.service.faceRecognition.recognizeAndStore(asset, DetectedFaces(List(first, second)))

    val owners =
      testApp.service.person.getAllAssetFaces(asset.persistedId).map(face => face.checksum -> face.personId.value).toMap
    owners(first._1.checksum) shouldBe p.persistedId
    owners(second._1.checksum) should not be p.persistedId
  }

  test("With one vote, a detection chooses whichever is closer, the stored Face or an earlier Face on the same asset") {

    /**
     * Setup:
     *
     * One Face votes (`face.recognition.match_count` 1). A Person Q with an enrolled Face. Two new assets, each with a first
     * detection far from everyone, which starts a Person, and a second within the threshold of both that Person's detection and
     * Q's Face: on the first asset nearer Q's Face, on the second nearer its own first detection.
     *
     * Assertions:
     *
     * On the first asset the second detection is Q's; on the second it is the Person the first detection started.
     */
    def mix(near: Array[Float], far: Array[Float]): Array[Float] =
      FaceRecognitionService.meanNormalized(Seq(near, near, near, far, far))

    val q = testApp.service.person.addPerson(Person())
    testContext.addTestFace(q, testContext.insertAsset(), unitVector(5))

    withSetting(Settings.FACE_RECOGNITION_MATCH_COUNT, "1") {
      List((unitVector(6), true), (unitVector(7), false)).foreach {
        case (alone, nearerQ) =>
          val asset = testContext.insertAsset()
          val first = TestContext.detection(alone)
          val second = TestContext.detection(if (nearerQ) mix(unitVector(5), alone) else mix(alone, unitVector(5)))

          testApp.service.faceRecognition.recognizeAndStore(asset, DetectedFaces(List(first, second)))

          val owners =
            testApp.service.person.getAllAssetFaces(asset.persistedId).map(face => face.checksum -> face.personId.value).toMap
          withClue(s"nearer Q: $nearerQ") {
            (owners(first._1.checksum) should not).be(q.persistedId)
            owners(second._1.checksum) shouldBe (if (nearerQ) q.persistedId else owners(first._1.checksum))
          }
      }
    }
  }

  test("Face sharpness round-trips through storage and stays absent when unmeasured") {

    /**
     * Setup:
     *
     * Two people's Faces on one asset, one with a sharpness and one without.
     *
     * Assertions:
     *
     * Each reads back as it was stored.
     */
    val asset = testContext.persistAsset()
    val sharp = testApp.service.person.addPerson(Person())
    testContext.addTestFace(sharp, asset, unitVector(1), sharpness = Some(123.5))
    val unmeasured = testApp.service.person.addPerson(Person())
    testContext.addTestFace(unmeasured, asset, unitVector(2))

    val faces = testApp.service.person.getAssetFaces(asset.persistedId).map(face => face.personId.value -> face.sharpness).toMap
    faces(sharp.persistedId) shouldBe Some(123.5)
    faces(unmeasured.persistedId) shouldBe None
  }

  test("A Face from another Library is excluded from matching") {

    /**
     * Setup:
     *
     * A Person's enrolled Face in a second repository, and a query at the same embedding in the first, which has no Faces.
     *
     * Assertions:
     *
     * The query matches nobody of the other repository and starts a Person in its own.
     */
    val vector = unitVector(1)
    val firstRepo = testContext.repository
    val secondRepo = testContext.persistRepository()
    switchContextRepo(secondRepo)
    val elsewhere = testApp.service.person.addPerson(Person())
    testContext.addTestFace(elsewhere, testContext.persistAsset(repository = Some(secondRepo)), vector)

    switchContextRepo(firstRepo)
    val recognized = testApp.service.faceRecognition.recognizeFace(TestContext.detectedFace(vector, isEnrolled = true)).value

    recognized.persistedId should not be elsewhere.persistedId
  }

  test("A Face's embedding round-trips in its own Library and is unavailable in another") {

    /**
     * Setup:
     *
     * A Person's Face at a synthetic embedding on one asset, and a second repository.
     *
     * Assertions:
     *
     * The DAO reads the vector back equal to the one stored. The model never carries it, so this goes through the engine's vector
     * store.
     *
     * Edge cases:
     *
     * An unknown Face has no vector, and neither has the Face from the other repository's context.
     */
    val asset = testContext.persistAsset()
    val vector = unitVector(8)
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, asset, vector)

    val stored = testApp.txManager.withFaceVector(testApp.DAO.face.getFeatures(face.persistedId)).value
    stored.length shouldBe vector.length
    stored.zip(vector).foreach { case (read, written) => read shouldBe written +- 1e-6f }

    testApp.txManager.withFaceVector(testApp.DAO.face.getFeatures("no-such-face")) shouldBe None

    switchContextRepo(testContext.persistRepository())
    testApp.txManager.withFaceVector(testApp.DAO.face.getFeatures(face.persistedId)) shouldBe None
  }

  test("Nearest Faces exclude the same Person, bad matches, match-only Faces and Faces past the threshold") {

    /**
     * Setup:
     *
     * Faces at known distances from an embedding: the current Person's at 0 and about 0.05, a bad match's and a match-only Face
     * at about 0.05, Person A's at about 0.11, Person B's at about 0.29, and Person C's at about 1, past the threshold.
     *
     * Assertions:
     *
     * The nearest Faces of others are A's then B's: the current Person's Faces are left out however close, as are the bad
     * match's, the match-only Face and C's.
     *
     * Edge cases:
     *
     * A limit of one keeps only A's Face.
     */
    val asset = testContext.persistAsset()
    val vector = unitVector(9)
    val other = unitVector(10)
    val current = testApp.service.person.addPerson(Person())
    testContext.addTestFace(current, asset, vector)
    testContext.addTestFace(current, asset, TestContext.between(vector, other, 3))
    val badMatch = testApp.service.person.addPerson(Person())
    testContext.addTestFace(badMatch, asset, TestContext.between(vector, other, 3))
    testApp.service.person.markAsBadMatch(badMatch)
    val matchOnly = testApp.service.person.addPerson(Person())
    testContext.addTestFace(matchOnly, asset, TestContext.between(vector, other, 3), isEnrolled = false)
    val personA = testApp.service.person.addPerson(Person())
    val faceA = testContext.addTestFace(personA, asset, TestContext.between(vector, other, 2))
    val personB = testApp.service.person.addPerson(Person())
    val faceB = testContext.addTestFace(personB, asset, TestContext.between(vector, other, 1))
    val personC = testApp.service.person.addPerson(Person())
    testContext.addTestFace(personC, asset, other)

    def nearest(limit: Int): List[String] =
      testApp.txManager
        .withFaceVector(testApp.DAO.face.searchNearestFacesOfOthers(vector, current.persistedId, limit, 0.55))
        .map(_.persistedId)

    nearest(limit = 10) shouldBe List(faceA.persistedId, faceB.persistedId)
    nearest(limit = 1) shouldBe List(faceA.persistedId)
  }

  test("On SQLite, every nearest Face is found even with statistics gathered while there were almost no Faces") {

    /**
     * Setup:
     *
     * Ten people with a Face each, close to an embedding, and the planner's statistics of a time when there was one Face. A plan
     * that repeats the vector scan for each Face is then as good as any to SQLite, but a repeated scan finds nothing.
     *
     * Assertions:
     *
     * All ten Faces are found.
     */
    assume(!isPostgres, "PostgreSQL has a vector index")
    val asset = testContext.persistAsset()
    val (vector, other) = (unitVector(9), unitVector(10))
    val faces = (1 to 10).map {
      n => testContext.addTestFace(testApp.service.person.addPerson(Person()), asset, TestContext.between(vector, other, n + 2))
    }

    val found = withStatisticsOfOneRow("face") {
      testApp.DAO.face.searchNearestFacesOfOthers(vector, BaseDao.genId, limit = 20, 0.55)
    }
    found.map(_.persistedId).toSet shouldBe faces.map(_.persistedId).toSet
  }

  test("The nearest Faces query excludes Faces from other Libraries") {

    /**
     * Setup:
     *
     * An enrolled Face in a second repository at an embedding; in the first, the current Person's Face there and another Person's
     * about 0.29 away.
     *
     * Assertions:
     *
     * Searched from the first repository, the nearest Faces of others are only the other Person's; the closer Face of the second
     * repository is not seen.
     */
    val vector = unitVector(11)
    val firstRepo = testContext.repository
    val secondRepo = testContext.persistRepository()
    switchContextRepo(secondRepo)
    val elsewhere = testApp.service.person.addPerson(Person())
    testContext.addTestFace(elsewhere, testContext.persistAsset(repository = Some(secondRepo)), vector)

    switchContextRepo(firstRepo)
    val asset = testContext.persistAsset(repository = Some(firstRepo))
    val current = testApp.service.person.addPerson(Person())
    testContext.addTestFace(current, asset, vector)
    val nearby = testApp.service.person.addPerson(Person())
    val nearbyFace = testContext.addTestFace(nearby, asset, TestContext.between(vector, unitVector(12), 1))

    val nearest =
      testApp.txManager.withFaceVector(testApp.DAO.face.searchNearestFacesOfOthers(vector, current.persistedId, 10, 0.55))

    nearest.map(_.persistedId) shouldBe List(nearbyFace.persistedId)
  }

  test("On PostgreSQL the nearest Faces are found through the vector index of the enrolled Faces") {

    /**
     * Setup:
     *
     * The nearest-Faces statements explained with the table scan and the sort ruled out, since over a handful of Faces the
     * planner would otherwise scan and sort them all.
     *
     * Assertions:
     *
     * The recognition statement, the Suggested one, which leaves a Person out, and that of the merge suggestions, which leaves
     * out whoever is never suggested, read the partial HNSW index `face_03`, so their order and predicates match the index's
     * declaration.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val vector = PostgresOverrides.vectorLiteral(unitVector(1))

    def plan(filter: PeopleFilter): String =
      testApp.txManager.withTransaction {
        List("seqscan", "sort").foreach(path => update(s"SET LOCAL enable_$path = off"))
        query(
          s"EXPLAIN ${PostgresFaceDao.nearestSql(filter)}",
          (List(vector, testContext.repository.persistedId) ++ filter.binds ++ List(vector, 20, vector, 0.55, 5))*)
          .map(_.values.head.toString)
          .mkString("\n")
      }

    val person = Person(id = Some("no-such-person"), name = Some("Anna"), isNamed = true)
    val filters = List(
      PeopleFilter.NONE,
      PeopleFilter.othersThan(person.persistedId),
      PeopleFilter.mergeableWith(person, testContext.repository.persistedId))
    for (explained <- filters.map(plan)) withClue(explained)(explained should include("Index Scan using face_03"))
  }

  test("With no candidate, an enrolled Face creates a Person and a match-only Face is discarded") {

    /**
     * Setup:
     *
     * One Person whose only Face is match-only, so its embedding has no candidate.
     *
     * Assertions:
     *
     * A match-only query there resolves to nobody, while an enrolled query starts a new Person.
     */
    val asset = testContext.persistAsset()
    val vector = unitVector(2)
    val matchOnly = testApp.service.person.addPerson(Person())
    testContext.addTestFace(matchOnly, asset, vector, isEnrolled = false)

    testApp.service.faceRecognition.recognizeFace(TestContext.detectedFace(vector, isEnrolled = false)) shouldBe None
    val started = testApp.service.faceRecognition.recognizeFace(TestContext.detectedFace(vector, isEnrolled = true)).value
    started.persistedId should not be matchOnly.persistedId
  }

  test("A tied vote goes to the closest Face") {

    /**
     * Setup:
     *
     * Two People with one enrolled Face each, about 0.29 apart, within the match threshold.
     *
     * Assertions:
     *
     * A query at either Face matches both, one vote each, and the tie goes to the Person whose Face is closer.
     */
    val asset = testContext.persistAsset()
    val vector = unitVector(3)
    val nearby = FaceRecognitionService.meanNormalized(Seq(vector, unitVector(4)))
    val personAtVector = testApp.service.person.addPerson(Person())
    testContext.addTestFace(personAtVector, asset, vector)
    val personNearby = testApp.service.person.addPerson(Person())
    testContext.addTestFace(personNearby, asset, nearby)

    testApp.service.faceRecognition
      .recognizeFace(TestContext.detectedFace(vector, isEnrolled = true))
      .value
      .persistedId shouldBe personAtVector.persistedId
    testApp.service.faceRecognition
      .recognizeFace(TestContext.detectedFace(nearby, isEnrolled = true))
      .value
      .persistedId shouldBe personNearby.persistedId
  }

  test("An unmatched match-only detection stores neither a Person nor a Face", Focused) {

    /**
     * Setup:
     *
     * A still with a blurred, match-only face imported into a library with no People.
     *
     * Assertions:
     *
     * The face has no Person to join and is dropped: the asset has no Faces and no Person exists.
     */
    val blurred: Asset = testApp.service.library.addImportAsset(
      IntegrationTestUtil.fileToImportAsset(TestVideos.frameStill("woman-in-park.jpg", TestVideos.FRAME_BLUR).toFile))

    testApp.service.person.getAssetFaces(blurred.persistedId) shouldBe empty
    testApp.service.person.getPeopleForAsset(blurred.persistedId) shouldBe empty
    testApp.service.person.getAll shouldBe empty
  }

  test("A Video with one Person yields one enrolled Face with a Frame time within the Video", Focused) {

    /**
     * Setup:
     *
     * An import of a synthesized three-second clip of `woman-in-park.jpg` (`TestVideos.oneFace`).
     *
     * Assertions:
     *
     * The clip has one enrolled Face, with a Frame time within its duration, and one Person.
     */
    val clip: Asset = testApp.service.library.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.oneFace.toFile))

    val faces = testApp.service.person.getAssetFaces(clip.persistedId)
    faces.size should be(1)
    faces.head.frameTimeMs.value should ((be >= 0L).and(be <= clip.durationMs.value))
    faces.head.isEnrolled should be(true)
    testApp.service.person.getPeopleForAsset(clip.persistedId).size should be(1)
  }

  test("A Video with two People appearing in succession yields two Faces for two People", Focused) {

    /**
     * Setup:
     *
     * An import of a synthesized clip of `woman-on-grass.jpg` for three seconds, then `smiling-man.jpg` for three seconds.
     *
     * Assertions:
     *
     * The clip has two Faces of two distinct People, each with a Frame time inside its own person's span.
     */
    val clip: Asset =
      testApp.service.library.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.twoPeopleInSequence.toFile))

    val faces = testApp.service.person.getAssetFaces(clip.persistedId)
    faces.size should be(2)
    faces.map(_.frameTimeMs.value).sorted match
      case List(first, second) =>
        first should be < 3000L
        second should be >= 3000L
    testApp.service.person.getPeopleForAsset(clip.persistedId).map(_.persistedId).distinct.size should be(2)
  }

  test("The same Person is recognized across two Videos and a photo", Focused) {

    /**
     * Setup:
     *
     * Three imports of one person: a photo, a three-second clip and a two-second clip of the same portrait.
     *
     * Assertions:
     *
     * Each asset has one Person, all three are the same Person, and that Person has three Faces.
     */
    val photo: Asset = testApp.service.library.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-in-park.jpg"))
    val clip: Asset = testApp.service.library.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.oneFace.toFile))
    val secondClip: Asset = testApp.service.library.addImportAsset(
      IntegrationTestUtil.fileToImportAsset(TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", 2))).toFile))

    val people = List(photo, clip, secondClip).map(asset => testApp.service.person.getPeopleForAsset(asset.persistedId))
    people.foreach(_.size should be(1))
    people.map(_.head.persistedId).distinct.size should be(1)
    testApp.service.person.getPersonById(people.head.head.persistedId).numOfFaces should be(3)
  }

  test("A person seen in only one Sampled frame does not start a Person", Focused) {

    /**
     * Setup:
     *
     * A clip of a sharp portrait for half a second, then black to three seconds, imported into a library with no People. Frames
     * are sampled each second, so the person is in the first one only.
     *
     * Assertions:
     *
     * With one frame of support, under the minimum of two, the Face is match-only and, with no Person to join, dropped: the clip
     * has no Faces and no Person exists.
     */
    val clip: Asset = testApp.service.library.addImportAsset(
      IntegrationTestUtil.fileToImportAsset(
        TestVideos.clip(Seq(TestVideos.person("woman-on-grass.jpg", 0.5), TestVideos.black(2.5))).toFile))

    testApp.service.person.getAssetFaces(clip.persistedId) shouldBe empty
    testApp.service.person.getAll shouldBe empty
  }

  test("A Person visible in one Sampled frame can still join a known Person as a match-only Face", Focused) {

    /**
     * Setup:
     *
     * A photo imported, then a clip with the same portrait in one sampled frame only.
     *
     * Assertions:
     *
     * The clip's single Face is match-only and joins the Person the photo started, who then has two Faces.
     */
    val photo: Asset = testApp.service.library.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-in-park.jpg"))
    val clip: Asset = testApp.service.library.addImportAsset(
      IntegrationTestUtil.fileToImportAsset(
        TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", 0.5), TestVideos.black(2.5))).toFile))

    val faces = testApp.service.person.getAssetFaces(clip.persistedId)
    faces.size should be(1)
    faces.head.isEnrolled should be(false)
    val person = testApp.service.person.getPeopleForAsset(photo.persistedId).head
    faces.head.personId.value shouldBe person.persistedId
    testApp.service.person.getPersonById(person.persistedId).numOfFaces should be(2)
  }

  test("A Video showing only a blurred Face creates no Person", Focused) {

    /**
     * Setup:
     *
     * An import of a three-second clip of `woman-in-park.jpg` blurred at FRAME_BLUR, into a library with no People.
     *
     * Assertions:
     *
     * The blurred face is match-only though it is in every sampled frame, so the clip has no Faces and no Person exists.
     */
    val clip: Asset = testApp.service.library.addImportAsset(
      IntegrationTestUtil.fileToImportAsset(
        TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", 3, TestVideos.FRAME_BLUR))).toFile))

    testApp.service.person.getAssetFaces(clip.persistedId) shouldBe empty
    testApp.service.person.getAll shouldBe empty
  }

  test("A Face's checksum is the SHA-256 of its crop as stored", Focused) {

    /**
     * Setup:
     *
     * An import of `people/keanu1.jpg`, which stores its Face and the Face's files.
     *
     * Assertions:
     *
     * The Face's checksum is the lowercase hex SHA-256 of the crop file the import wrote.
     */
    val importedAsset: Asset = testApp.service.library.addImportAsset(IntegrationTestUtil.getImportAsset("people/keanu1.jpg"))

    val face = testApp.service.person.getAssetFaces(importedAsset.persistedId).head
    val crop = testApp.service.fileStore.getDetectedFaceById(face.persistedId).data
    face.checksum shouldBe IntegrationTestUtil.jdkSha256Hex(crop)
  }

  test("Faces rolled back with their asset leave no files behind", Focused) {

    /**
     * Setup:
     *
     * An import of one portrait drawn twice side by side, so both crops are byte-identical.
     *
     * Assertions:
     *
     * The import fails because the same face was detected twice, the asset is gone with its Faces, and the repository's faces
     * directory holds no files.
     */
    val file =
      testApp.service.library
        .fileToAsset("twice.png", testApp.service.staging.stage(samePortraitTwice("people/woman-on-grass.jpg")))

    // The second crop is byte-identical to the first, which the face checksum index refuses after the first Face is stored
    val dropped = testContext
      .runImport(List((file, PipelineContext(testContext.repository, Some(testContext.user)))))
      .loneElement
      .toOption
      .value

    dropped.cause.failure shouldBe a[SamePersonDetectedTwiceException]
    testContext.storedAsset(dropped.payload.persistedId) shouldBe None
    testContext.faceFiles shouldBe empty
  }

  test("Face images are stored before the transaction, and deleted for Faces that are not stored in the end") {

    /**
     * Setup:
     *
     * Two detections, one of which starts a Person and one of which is match-only and matches nobody. They are stored for an
     * asset; for one that the database does not have, which is then given up; and for another asset in a transaction that fails
     * once it has stored them, and then again in one that ends as a deadlock's victim and runs again.
     *
     * Assertions:
     *
     * The images of both detections are there before the transaction starts, and stay after a failure until the asset is given up
     * or stored. In the end each stored Face has its four images, and there are no others.
     */
    val recognition = testApp.service.faceRecognition
    val List(asset, other) = List.fill(2)(testContext.insertAsset()): @unchecked
    val gone = testContext.makeAsset().copy(id = Some(BaseDao.genId))
    // Of each asset its own
    def detections =
      DetectedFaces(List(TestContext.detection(unitVector(1)), TestContext.detection(unitVector(2), isEnrolled = false)))

    recognition.recognizeAndStore(asset, detections)
    val ofAsset = faceIdOf(asset)
    imagesByFace shouldBe Map(ofAsset -> 4)

    val ofGone = AssetWithData(gone, Path.of("unread"), detectedFaces = Some(detections))
    intercept[SQLException](recognition.recognizeAndStore(gone, ofGone.detectedFaces.get))
    imagesByFace should have size 3
    recognition.discardDetected(ofGone)
    imagesByFace shouldBe Map(ofAsset -> 4)

    val ofOther = detections
    val before = (ofAsset :: ofOther.faces.map(_._1.persistedId)).map(_ -> 4).toMap
    intercept[IllegalStateException](recognition.withImages(other.persistedId, ofOther) {
      faces =>
        imagesByFace shouldBe before
        testApp.txManager.withTransaction {
          recognition.recognize(other, faces)
          throw IllegalStateException("The commit fails")
        }
    })
    imagesByFace shouldBe before

    var runs = 0
    recognition.withImages(other.persistedId, ofOther) {
      faces =>
        testApp.txManager.withTransactionRetryingDeadlocks("A test write", attempts = 2) {
          runs += 1
          recognition.recognize(other, faces)
          if (runs == 1) throw deadlock
        }
    }
    runs shouldBe 2
    imagesByFace shouldBe Map(ofAsset -> 4, faceIdOf(other) -> 4)
  }

  test("Discarding Face images keeps those of a Face that was stored after all") {

    /**
     * Setup:
     *
     * An asset still being imported and two detections, one of which matches nobody. The transaction that stores the other is
     * held open until a discard of the images of both waits for it. The work then fails once that has committed, as where the
     * server has lost the answer to a commit.
     *
     * Assertions:
     *
     * The stored Face keeps its images, and those of the other detection are deleted.
     */
    val recognition = testApp.service.faceRecognition
    val asset = testApp.service.library.persistAndIndex(testContext.makeAsset().copy(id = Some(BaseDao.genId)))
    val detections =
      DetectedFaces(List(TestContext.detection(unitVector(1)), TestContext.detection(unitVector(2), isEnrolled = false)))

    intercept[IllegalStateException](recognition.withImages(asset.persistedId, detections) {
      faces =>
        contendOutside(recognition.recognize(asset, faces))(recognition.discardImages(asset.persistedId, faces))
        throw IllegalStateException("The answer to the commit is lost")
    })
    imagesByFace shouldBe Map(faceIdOf(asset) -> 4)
  }

  private def faceIdOf(asset: Asset): String =
    testApp.service.person.getAllAssetFaces(asset.persistedId).loneElement.persistedId

  /** How many images the store has of each Face of the context repository, by the ID that their names begin with */
  private def imagesByFace: Map[String, Int] =
    testContext.faceFiles.groupMapReduce(_.getFileName.toString.take(BaseDao.genId.length))(_ => 1)(_ + _)

  /**
   * One portrait drawn twice side by side, offset by a multiple of the detector's largest stride in an image small enough not to
   * be resized, so both detections and crops are the same
   */
  private def samePortraitTwice(relPath: String): Array[Byte] =
    val portrait = ImageIO.read(new ByteArrayInputStream(IntegrationTestUtil.getImportAsset(relPath).bytes))
    val (width, height) = (384, 576)
    val scaled = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
    val scaling = scaled.createGraphics()
    scaling.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    scaling.drawImage(portrait, 0, 0, width, height, null)
    scaling.dispose()

    val canvas = new BufferedImage(1280, 704, BufferedImage.TYPE_3BYTE_BGR)
    val drawing = canvas.createGraphics()
    drawing.setColor(Color.WHITE)
    drawing.fillRect(0, 0, canvas.getWidth, canvas.getHeight)
    drawing.drawImage(scaled, 64, 64, null)
    drawing.drawImage(scaled, 64 + 576, 64, null)
    drawing.dispose()

    val out = new ByteArrayOutputStream()
    ImageIO.write(canvas, "png", out)
    out.toByteArray

  private def unitVector(seed: Int): Array[Float] = TestContext.unitVector(seed)

  /** An image's one detection */
  private def detected(features: Array[Float]): DetectedFaces = DetectedFaces(List(TestContext.detection(features)))
}
