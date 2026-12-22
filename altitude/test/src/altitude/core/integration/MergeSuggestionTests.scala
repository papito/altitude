package altitude.core.integration

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.Person
import altitude.core.service.FaceRecognitionService

/** Who may be the same person as another, judged by their average faces (`PersonService.mergeSuggestions`) */
@DoNotDiscover class MergeSuggestionTests(override val testApp: Altitude) extends IntegrationTestCore {

  private val VIDEO = AssetType("video", "mp4", "video/mp4")

  private val vector = TestContext.unitVector(31)
  private val other = TestContext.unitVector(32)

  /** An enrolled Face's vector: the more `parts`, the nearer to every other of these */
  private def alike(parts: Int): Array[Float] = TestContext.between(vector, other, parts)

  /** A Person with a Face of the vector on an asset, by default one of their own */
  private def person(features: Array[Float], name: Option[String] = None, asset: => Asset = testContext.insertAsset()): Person = {
    val added = testApp.service.person.addPerson(Person(name = name))
    testContext.addTestFace(added, asset, features)
    testApp.service.person.getById(added.persistedId)
  }

  private def suggestedTo(person: Person): List[String] =
    testApp.service.person.mergeSuggestions(person.persistedId).map(_.persistedId)

  test("A Person's average face is the normalized mean of their enrolled Faces") {

    /**
     * Setup:
     *
     * A Person with enrolled Faces of two known vectors and a match-only Face of a third, and a Person with a match-only Face
     * alone. Another Library has a Person with an enrolled Face.
     *
     * Assertions:
     *
     * The first Person's average is the normalized mean of the two enrolled vectors, the same on both engines.
     *
     * Edge cases:
     *
     * The Person with no enrolled Face has no average, and neither has the other Library's Person.
     */
    val averaged = person(alike(3))
    testContext.addTestFace(averaged, testContext.insertAsset(), alike(1))
    testContext.addTestFace(averaged, testContext.insertAsset(), TestContext.unitVector(33), isEnrolled = false)
    val matchOnly = testApp.service.person.addPerson(Person())
    testContext.addTestFace(matchOnly, testContext.insertAsset(), vector, isEnrolled = false)

    val library = testContext.repository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = person(vector, asset = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary))))
    switchContextRepo(library)

    val averages = testApp.txManager.asReadOnly {
      testApp.DAO.face.getAverageFaces(Set(averaged, matchOnly, foreign).map(_.persistedId))
    }

    averages.keySet shouldBe Set(averaged.persistedId)
    val expected = FaceRecognitionService.meanNormalized(Seq(alike(3), alike(1)))
    averages(averaged.persistedId).zip(expected).foreach { case (actual, mean) => actual shouldBe mean +- 1e-5f }
  }

  test("Only visible people with a photo outside the Trash are suggested, closest first") {

    /**
     * Setup:
     *
     * A Person, and others whose average faces are near: one closer than the other, one hidden, one discarded, one merged away
     * into the closer one, and one whose only photo is in the Trash. Somebody else is far from all of them.
     *
     * Assertions:
     *
     * The closer and the farther one are suggested, in that order, and nobody else.
     *
     * Edge cases:
     *
     * Nothing is suggested to a Person who has been hidden or discarded, and an unknown ID is not found.
     */
    val viewed = person(vector)
    val farther = person(alike(1))
    val closer = person(alike(4))
    val hidden = person(alike(5))
    testApp.service.person.setVisibility(hidden, isHidden = true)
    val discarded = person(alike(5))
    testApp.service.person.markAsBadMatch(discarded)
    testApp.service.person.merge(dest = closer, source = person(alike(5)))
    val trashed = testContext.insertAsset()
    person(alike(5), asset = trashed)
    testApp.service.library.recycleAssets(Set(trashed.persistedId))
    person(TestContext.unitVector(34))

    suggestedTo(viewed) shouldBe List(closer, farther).map(_.persistedId)

    suggestedTo(hidden) shouldBe Nil
    suggestedTo(discarded) shouldBe Nil
    intercept[NotFoundException](testApp.service.person.mergeSuggestions("no-such-person"))
  }

  test("People who share a still image are not suggested to each other, and people who share a Video are") {

    /**
     * Setup:
     *
     * A Person on a still image with a second Person, and on a Video with a third. All three have near average faces.
     *
     * Assertions:
     *
     * The third Person alone is suggested to the first, and the first two are both suggested to the third.
     */
    val image = testContext.insertAsset()
    val video = testContext.insertAsset()
    testContext.setAssetType(video.persistedId, VIDEO)

    val viewed = person(vector, asset = image)
    val onTheImage = person(alike(5), asset = image)
    testContext.addTestFace(viewed, video, vector, frameTimeMs = Some(1000L))
    val onTheVideo = testApp.service.person.addPerson(Person())
    testContext.addTestFace(onTheVideo, video, alike(3), frameTimeMs = Some(2000L))

    suggestedTo(viewed) shouldBe List(onTheVideo.persistedId)
    suggestedTo(onTheVideo).toSet shouldBe Set(viewed, onTheImage).map(_.persistedId)
  }

  test("Merging a suggested Person takes the suggestion away") {

    /**
     * Setup:
     *
     * A named Person with a near unnamed one and a near named one.
     *
     * Assertions:
     *
     * The unnamed Person alone is suggested. Once merged into the named Person, nobody is.
     */
    val anna = person(vector, name = Some("Anna"))
    val unnamed = person(alike(4))
    person(alike(5), name = Some("Bella"))

    suggestedTo(anna) shouldBe List(unnamed.persistedId)

    testApp.service.person.merge(dest = anna, source = unnamed)
    suggestedTo(anna) shouldBe Nil
  }
}
