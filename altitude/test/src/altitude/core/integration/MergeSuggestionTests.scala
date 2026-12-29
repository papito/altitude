package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.util.UUID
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
import altitude.core.service.PersonService

/** Who may be the same person as another, judged by their average faces (`PersonService.mergeSuggestions`) */
@DoNotDiscover class MergeSuggestionTests(override val testApp: Altitude) extends IntegrationTestCore {

  private val VIDEO = AssetType("video", "mp4", "video/mp4")

  private val vector = TestContext.unitVector(31)
  private val other = TestContext.unitVector(32)

  /** A vector that nears `vector` as `parts` grows */
  private def alike(parts: Int): Array[Float] = TestContext.between(vector, other, parts)

  /** In the context's Library; a test can use two */
  private def newAsset(): Asset = testContext.insertAsset(testContext.makeAsset(repository = Some(RequestContext.getRepository)))

  /** A Person with a Face of the vector on an asset, by default one of their own */
  private def person(features: Array[Float], name: Option[String] = None, asset: => Asset = newAsset()): Person = {
    val added = testApp.service.person.addPerson(Person(name = name))
    testContext.addTestFace(added, asset, features)
    testApp.service.person.getById(added.persistedId)
  }

  /** Stores the Person's one Face `times` more, straight into the table: through the service each would take a transaction */
  private def repeatFace(person: Person, times: Int): Unit = {
    val sql = """
      INSERT INTO face (id, checksum, repository_id, asset_id, person_id, x1, y1, width, height, detection_score, features, quality,
                        is_enrolled)
           SELECT ?, ?, repository_id, asset_id, person_id, x1, y1, width, height, detection_score, features, quality, is_enrolled
             FROM face
            WHERE id = ?
    """
    testApp.txManager.withTransaction {
      val face = query("SELECT id FROM face WHERE person_id = ?", person.persistedId).head("id")
      for (_ <- 1 to times) update(sql, UUID.randomUUID().toString, TestContext.randomChecksum, face)
    }
  }

  /** People with no Face, stored in the order of their IDs, so that whichever way a delete reads them it meets them in it */
  private def facelessPeople(count: Int): List[String] = {
    val copied = testApp.service.person.addPerson(Person()).persistedId
    val ids = List.fill(count)(UUID.randomUUID().toString).sorted
    testApp.txManager.withTransaction {
      ids.foreach {
        id =>
          update(
            """INSERT INTO person (id, name, name_key, repository_id, name_sort)
                    SELECT ?, ?, ?, repository_id, name_sort FROM person WHERE id = ?""",
            id,
            s"Unknown $id",
            s"unknown $id",
            copied
          )
      }
    }
    ids
  }

  /** What the service logs on INFO as `f` runs */
  private def announced(f: => Unit): List[String] =
    LoggedLine
      .during(f)
      .filter(line => line.level == Level.INFO && line.logger == classOf[PersonService].getName)
      .map(_.message)
      .toList

  /** The context Library's pairs marked as different */
  private def distinctPairs: List[Set[String]] =
    testApp.txManager.asReadOnly {
      testApp.DAO.person
        .manyBySqlQuery(
          "SELECT person_id, other_person_id FROM person_distinct WHERE repository_id = ?",
          List(RequestContext.getRepository.persistedId))
        .map(_.values.map(_.toString).toSet)
    }

  private def suggestedTo(person: Person): List[String] =
    testApp.service.person.mergeSuggestions(person.persistedId).suggested.map(_.person.persistedId)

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

  test("People who are never suggested take no place from those who may be") {

    /**
     * Setup:
     *
     * A named Person and an unnamed one with a near average face. Five others are nearer, each with as many Faces as are read to
     * find people: one named, one hidden, one with no photo outside the Trash, one in a still image with the Person and one
     * marked as different from them.
     *
     * Assertions:
     *
     * The unnamed Person is suggested, and nobody else.
     */
    val asset = testContext.insertAsset()
    val viewed = person(vector, name = Some("Anna"), asset = asset)
    val near = person(alike(1))

    val named = person(alike(5), name = Some("Bella"))
    val hidden = person(alike(5))
    testApp.service.person.setVisibility(hidden, isHidden = true)
    val trashed = testContext.insertAsset()
    val inTrash = person(alike(5), asset = trashed)
    testApp.service.library.recycleAssets(Set(trashed.persistedId))
    val inTheImage = person(alike(5), asset = asset)
    val different = person(alike(5))
    testApp.service.person.markAsDistinct(viewed.persistedId, different.persistedId)
    List(named, hidden, inTrash, inTheImage, different).foreach(repeatFace(_, times = 200))

    suggestedTo(viewed) shouldBe List(near.persistedId)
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

  test("People marked as different are never suggested to each other") {

    /**
     * Setup:
     *
     * A Person with two near others. The first is marked as different from the Person's side, from their own, then from the
     * Person's again.
     *
     * Assertions:
     *
     * From the first mark on, neither of the two is suggested to the other, and the second near Person still is. The pair has one
     * row, however often and in whichever order it is marked.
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

  test("Only live people of one Library can be marked as different") {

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

  test("A deleted Person's answers go, and a merge's destination keeps its own") {

    /**
     * Setup:
     *
     * A Person marked as different from two others, of whom one then loses their only Face and is deleted. A third Person, marked
     * as different from a fourth, is merged into the first.
     *
     * Assertions:
     *
     * The answer about the deleted Person is gone and the one about the other near Person holds: they are still not suggested.
     * The fourth Person is suggested, as the answer of the Person merged away is not carried over.
     */
    val viewed = person(vector)
    val deleted = testApp.service.person.addPerson(Person())
    val onlyAsset = testContext.insertAsset()
    testContext.addTestFace(deleted, onlyAsset, alike(5))
    val different = person(alike(4))
    val merged = person(alike(3))
    val fourth = person(alike(2))
    testApp.service.person.markAsDistinct(viewed.persistedId, deleted.persistedId)
    testApp.service.person.markAsDistinct(viewed.persistedId, different.persistedId)
    testApp.service.person.markAsDistinct(merged.persistedId, fourth.persistedId)

    testApp.service.person.deleteAssetFaces(onlyAsset.persistedId)
    testApp.service.person.deleteUnnamedPeopleWithoutFaces(Set(deleted.persistedId))
    testApp.service.person.merge(dest = viewed, source = merged)

    distinctPairs should contain(Set(viewed, different).map(_.persistedId))
    distinctPairs.flatten should not contain deleted.persistedId
    suggestedTo(viewed) shouldBe List(fourth.persistedId)
  }

  test("Undoing the answer suggests the two people to each other again") {

    /**
     * Setup:
     *
     * Two near people marked as different twice, undone once in the same order and once in reverse.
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

  test("Only a change of what is kept as different is logged on INFO") {

    /**
     * Setup:
     *
     * Two people, marked as different twice, and then undone twice.
     *
     * Assertions:
     *
     * The first mark and the first undo are logged on INFO. The repeats, which change nothing, are not.
     */
    val first = person(vector).persistedId
    val second = person(alike(5)).persistedId

    announced(testApp.service.person.markAsDistinct(first, second)) should have size 1
    announced(testApp.service.person.markAsDistinct(second, first)) shouldBe empty
    announced(testApp.service.person.unmarkAsDistinct(first, second)) should have size 1
    announced(testApp.service.person.unmarkAsDistinct(first, second)) shouldBe empty
  }

  test("Marking as different and merging wait for each other") {

    /**
     * Setup:
     *
     * On PostgreSQL, two people. A merge of the one into the other is held open while they are marked as different. Then, for two
     * more, the Person of the greater ID is held while they are marked as different, and a merge of the two queues behind that
     * (`whileHolding`), with the two marked in either order.
     *
     * Assertions:
     *
     * The mark that waited for the merge is a `NotFoundException`, and nothing is stored. With the greater ID held, the mark and
     * then the merge go through. A mark that locked the greater ID first would hold nothing the merge waits for, so the merge
     * would take the lesser, and the two would deadlock.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val people = testApp.service.person
    def pair(): List[Person] = List.fill(2)(person(vector)).sortBy(_.persistedId)

    val List(source, dest) = pair(): @unchecked
    intercept[NotFoundException] {
      whileHolding(people.merge(dest = dest, source = source): Unit) {
        () => people.markAsDistinct(dest.persistedId, source.persistedId)
      }
    }
    distinctPairs shouldBe Nil

    for (isReversed <- List(false, true)) {
      val two = pair()
      val List(lesser, greater) = two: @unchecked
      val List(first, second) = (if (isReversed) two.reverse else two).map(_.persistedId): @unchecked

      whileHolding(query("SELECT id FROM person WHERE id = ? FOR UPDATE", greater.persistedId): Unit)(
        () => people.markAsDistinct(first, second),
        () => people.merge(dest = greater, source = lesser): Unit
      )

      distinctPairs should contain(two.map(_.persistedId).toSet)
      intercept[NotFoundException](people.getLiveInRepository(lesser.persistedId))
    }
  }

  test("Deleting people who share pairs marked as different does not deadlock") {

    /**
     * Setup:
     *
     * On PostgreSQL, six people with no Face, stored in the order of their IDs: 1 to 6. The pairs 1 and 5, 2 and 6, and 3 and 4
     * are marked as different. The pair of 2 and 6 is held while 1, 2 and 3 are deleted, and then 4 and 5 (`whileHolding`).
     *
     * Assertions:
     *
     * Both deletes go through, and no pair is left. Left to the cascade, the first would delete the pair of 1 and 5 and wait for
     * the one held, the second would delete that of 3 and 4, and each would then want the other's.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val people = testApp.service.person
    val List(p1, p2, p3, p4, p5, p6) = facelessPeople(6): @unchecked
    List(p1 -> p5, p2 -> p6, p3 -> p4).foreach(people.markAsDistinct)

    whileHolding(query("SELECT person_id FROM person_distinct WHERE person_id = ? FOR UPDATE", p2): Unit)(
      () => people.deletePeopleWithoutFaces(Set(p1, p2, p3)): Unit,
      () => people.deletePeopleWithoutFaces(Set(p4, p5)): Unit
    )

    distinctPairs shouldBe Nil
    people.getLive(Set(p1, p2, p3, p4, p5, p6)).map(_.persistedId) shouldBe List(p6)
  }
}
