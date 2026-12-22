package altitude.core.integration

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.ValidationException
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

  /** In the context's Library, of which a test can have two */
  private def newAsset(): Asset = testContext.insertAsset(testContext.makeAsset(repository = Some(RequestContext.getRepository)))

  /** A Person with a Face of the vector on an asset, by default one of their own */
  private def person(features: Array[Float], name: Option[String] = None, asset: => Asset = newAsset()): Person = {
    val added = testApp.service.person.addPerson(Person(name = name))
    testContext.addTestFace(added, asset, features)
    testApp.service.person.getById(added.persistedId)
  }

  /** Every pair of the context's Library answered to be different */
  private def distinctPairs: List[Set[String]] =
    testApp.txManager.asReadOnly {
      testApp.DAO.person
        .manyBySqlQuery(
          "SELECT person_id, other_person_id FROM person_distinct WHERE repository_id = ?",
          List(RequestContext.getRepository.persistedId))
        .map(_.values.map(_.toString).toSet)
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
    val foreign = person(vector)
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

  test("People answered to be different are not suggested to each other, whichever of the two was viewed") {

    /**
     * Setup:
     *
     * A Person with two near others. The first of these is answered to be somebody else from the Person's side, then from their
     * own, and once more.
     *
     * Assertions:
     *
     * From the first answer on, neither of the two is suggested to the other, and the second near Person still is. The pair has
     * one row, however often and whichever way round it is answered.
     */
    val viewed = person(vector)
    val different = person(alike(5))
    val near = person(alike(3))
    suggestedTo(viewed) shouldBe List(different, near).map(_.persistedId)

    testApp.service.person.markAsDistinct(viewed.persistedId, different.persistedId)
    suggestedTo(viewed) shouldBe List(near.persistedId)
    suggestedTo(different) shouldBe List(near.persistedId)

    testApp.service.person.markAsDistinct(different.persistedId, viewed.persistedId)
    testApp.service.person.markAsDistinct(viewed.persistedId, different.persistedId)
    distinctPairs shouldBe List(Set(viewed, different).map(_.persistedId))
  }

  test("Only two live people of the Library can be answered to be different") {

    /**
     * Setup:
     *
     * A Person, one merged away, a discarded one, and a Person of another Library.
     *
     * Assertions:
     *
     * The answer is a `NotFoundException` for the Person with each of the other three and with an unknown ID, whichever of the
     * two is given first, and nothing is stored.
     *
     * Edge cases:
     *
     * One Person given as both is refused as invalid.
     */
    val library = testContext.repository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = testApp.service.person.addPerson(Person())
    switchContextRepo(library)

    val live = person(vector)
    val merged = person(alike(5))
    testApp.service.person.merge(dest = person(alike(4)), source = merged)
    val discarded = person(alike(3))
    testApp.service.person.markAsBadMatch(discarded)

    for (gone <- List(merged, discarded, foreign).map(_.persistedId) :+ "no-such-person") {
      intercept[NotFoundException](testApp.service.person.markAsDistinct(live.persistedId, gone))
      intercept[NotFoundException](testApp.service.person.markAsDistinct(gone, live.persistedId))
    }
    intercept[ValidationException](testApp.service.person.markAsDistinct(live.persistedId, live.persistedId))
    distinctPairs shouldBe Nil
  }

  test("An answer goes with a deleted Person, and the Person others are merged into keeps their own") {

    /**
     * Setup:
     *
     * A Person answered to be different from two others, of whom one then loses their only Face and is deleted. A third Person,
     * answered to be different from a fourth, is merged into the first.
     *
     * Assertions:
     *
     * The answer about the deleted Person is gone and the one about the other near Person holds: they are still not suggested.
     * The fourth Person is suggested, as the answer of the Person merged away is not carried over.
     */
    val viewed = person(vector)
    val deleted = testApp.service.person.addPerson(Person())
    val onlyFace = testContext.addTestFace(deleted, testContext.insertAsset(), alike(5))
    val different = person(alike(4))
    val merged = person(alike(3))
    val fourth = person(alike(2))
    testApp.service.person.markAsDistinct(viewed.persistedId, deleted.persistedId)
    testApp.service.person.markAsDistinct(viewed.persistedId, different.persistedId)
    testApp.service.person.markAsDistinct(merged.persistedId, fourth.persistedId)

    testApp.service.person.removeFace(onlyFace.persistedId)
    testApp.service.person.merge(dest = viewed, source = merged)

    distinctPairs should contain(Set(viewed, different).map(_.persistedId))
    distinctPairs.flatten should not contain deleted.persistedId
    suggestedTo(viewed) shouldBe List(fourth.persistedId)
  }

  test("Undoing the answer suggests the two people to each other again") {

    /**
     * Setup:
     *
     * Two near people answered to be different, twice: undone the way round it was given, then the other way round.
     *
     * Assertions:
     *
     * Each time they are suggested to each other again.
     *
     * Edge cases:
     *
     * An undo of a pair with no answer changes nothing, and neither does one of another Library's pair, whose answer holds.
     */
    val library = testContext.repository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val List(theirs, alsoTheirs) = List.fill(2)(testApp.service.person.addPerson(Person()).persistedId)
    testApp.service.person.markAsDistinct(theirs, alsoTheirs)
    switchContextRepo(library)

    val viewed = person(vector)
    val near = person(alike(5))
    val pair = List(viewed.persistedId, near.persistedId)
    for (List(first, second) <- List(pair, pair.reverse)) {
      testApp.service.person.markAsDistinct(viewed.persistedId, near.persistedId)
      suggestedTo(viewed) shouldBe Nil
      testApp.service.person.unmarkAsDistinct(first, second)
      suggestedTo(viewed) shouldBe List(near.persistedId)
    }

    testApp.service.person.unmarkAsDistinct(viewed.persistedId, near.persistedId)
    testApp.service.person.unmarkAsDistinct(theirs, alsoTheirs)
    distinctPairs shouldBe Nil
    switchContextRepo(otherLibrary)
    distinctPairs shouldBe List(Set(theirs, alsoTheirs))
  }

  test("Answering that two people are different and merging them wait for each other") {

    /**
     * Setup:
     *
     * On PostgreSQL, two people. A merge of the one into the other is held open while they are answered to be different. Then,
     * for two more, the answer is held open while the one is merged into the other (`whileHolding`), each way round, so that a
     * writer that took the two in any order but their IDs' would deadlock with the other.
     *
     * Assertions:
     *
     * The answer that waited for the merge is a `NotFoundException`, and nothing is stored. The merge that waited for the answer
     * goes through.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val people = testApp.service.person

    for (isReversed <- List(false, true)) {
      def pair(): List[Person] =
        val two = List.fill(2)(person(vector)).sortBy(_.persistedId)
        if isReversed then two.reverse else two

      val List(source, dest) = pair(): @unchecked
      intercept[NotFoundException] {
        whileHolding(people.merge(dest = dest, source = source): Unit) {
          () => people.markAsDistinct(dest.persistedId, source.persistedId)
        }
      }
      distinctPairs.flatten should not contain source.persistedId

      val List(answered, other) = pair(): @unchecked
      whileHolding(people.markAsDistinct(answered.persistedId, other.persistedId)) {
        () => people.merge(dest = other, source = answered): Unit
      }
      intercept[NotFoundException](people.getLiveInRepository(answered.persistedId))
    }
  }
}
