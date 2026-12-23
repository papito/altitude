package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.StatementCall
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.models.Asset
import altitude.core.models.Face
import altitude.core.models.Person
import altitude.core.service.LiveAssets
import altitude.core.service.LiveAssets.Leaving
import altitude.core.util.Util

/**
 * What every way out of a Library's live assets does alike, at `LiveAssets`: the stats, the people's counts and covers, the
 * albums and Locations, and where a Recoverable asset's file was. What is an operation's own is tested in its own suite.
 */
@DoNotDiscover class LiveAssetsTests(override val testApp: Altitude) extends IntegrationTestCore with ExternalDirectories {

  private val module = LiveAssets(testApp)
  private def people = testApp.service.person

  /** A Person whose cover is their Face on an asset that leaves, and who has another Face on the control */
  private case class Covered(person: Person, cover: Face, onControl: Face)

  /** Assets for a way out, the control that stays live, the albums and Locations that all of them are in, and the people */
  private case class Fixture(
      how: Leaving,
      assets: List[Asset],
      control: Asset,
      albums: List[String],
      locations: List[String],
      covered: List[Covered]) {
    val ids: Set[String] = assets.map(_.persistedId).toSet
    val persons: List[Person] = covered.map(_.person)
  }

  private val waysOut = List[Leaving](Leaving.ToTrash(Util.utcNow), Leaving.AsRecoverable(Util.utcNow))

  /**
   * So many assets that the way out takes, and a control: for the Trash, assets of the store, the first of them triaged; for
   * Recoverable assets, External assets of one External folder. All are in two albums and at two Locations. Each asset but the
   * control has the covers of two people of its own, who each have a second Face, on the control.
   */
  private def fixtureOf(how: Leaving, count: Int): Fixture = {
    val (assets, control) = how match {
      case _: Leaving.ToTrash =>
        def stored(isTriaged: Boolean = false) =
          testContext.insertAsset(testContext.makeAsset(user = Some(admin), isTriaged = isTriaged))
        (stored(isTriaged = true) :: List.fill(count - 1)(stored()), stored())
      case _: Leaving.AsRecoverable =>
        val paths = numbered(1 to count + 1)
        val archive = withImages(directory(), paths)
        val all = paths.map(assetAt(archive, _)).toList
        (all.init, all.last)
    }
    val everyId = (control :: assets).map(_.persistedId).toSet
    val albums = List.fill(2)(testApp.service.album.add(s"Album ${UUID.randomUUID}").persistedId)
    val locations = List.fill(2)(testApp.service.location.addLocation(s"Place ${UUID.randomUUID}", 1, 2).persistedId)
    albums.foreach(testApp.service.album.addAssets(_, everyId))
    locations.foreach(testApp.service.location.addAssets(_, everyId))
    val covered = for (asset <- assets; n <- 1 to 2) yield {
      val person = people.addPerson(Person())
      val cover = testContext.addTestFace(person, asset, TestContext.unitVector(n), x1 = n)
      val onControl = testContext.addTestFace(person, control, TestContext.unitVector(n + 2))
      // Once the Person has both Faces, as a Face added may become the cover
      people.setFaceAsCover(person.persistedId, cover.persistedId)
      Covered(person, cover, onControl)
    }
    Fixture(how, assets, control, albums, locations, covered)
  }

  /**
   * Takes the fixture's assets out, their rows locked as the operation of that way locks them, in a transaction of its own unless
   * the test has one; how many statements the module ran
   */
  private def leave(fixture: Fixture): Int = testApp.txManager.withTransaction {
    val locked = fixture.how match {
      case _: Leaving.ToTrash => testApp.service.asset.getAssetsToRecycle(fixture.ids)
      case _: Leaving.AsRecoverable =>
        testApp.service.folder.lockTree()
        testApp.DAO.asset.lockCompleted(fixture.ids)
    }
    StatementCall.during(module.leave(locked, fixture.how)).count(_.isRun)
  }

  private def coversOf(fixture: Fixture): List[Option[String]] =
    fixture.persons.map(person => people.getById(person.persistedId).coverFaceId)

  /** The albums and Locations of the fixture, each with the assets that it lists */
  private def membersOf(fixture: Fixture): Map[String, Set[String]] =
    (fixture.albums.map(id => id -> testApp.service.album.getAssetIds(id)) ++
      fixture.locations.map(id => id -> testApp.service.location.getAssetIds(id))).toMap

  test("Each way out takes assets from the stats, people, albums and Locations and keeps what a way back needs") {

    /**
     * Setup:
     *
     * For each way out, into the Trash and as Recoverable assets, two assets and then six, the Trash's with a triaged one among
     * sorted ones, and a control that stays live. All are in two albums and at two Locations. Each asset that leaves has the
     * covers of two people, who each have another Face on the control. The rows are locked as the operation of that way locks
     * them, and handed to the module in one transaction.
     *
     * Assertions:
     *
     * Once that has committed, the assets are out of the live ones and the stored stats are what a count of the assets gives.
     * Each Person counts the control alone and has their Face on it as cover, each move kept. Every album and Location lists the
     * control alone, and each asset that left keeps all four memberships aside. Each Recoverable asset has a row of where its
     * file was.
     *
     * Edge cases:
     *
     * Two assets and six take the same number of statements.
     */
    for (how <- waysOut) withClue(s"${how.productPrefix}: ") {
      val statements = for (count <- List(2, 6)) yield withClue(s"$count assets: ") {
        val fixture = fixtureOf(how, count)

        val ran = leave(fixture)

        (liveAssets.intersect(fixture.ids), liveAssets.contains(fixture.control.persistedId)) shouldBe (Set(), true)
        testApp.service.stats.reconcile() shouldBe empty
        fixture.persons.map(person => people.getById(person.persistedId).numOfFaces).distinct shouldBe List(1)
        coversOf(fixture) shouldBe fixture.covered.map(_.onControl.id)
        coversMovedOf(fixture.persons*) shouldBe
          fixture.covered.map(of => (of.person.persistedId, of.cover.persistedId, of.onControl.id)).toSet
        membersOf(fixture).values.toSet shouldBe Set(Set(fixture.control.persistedId))
        val kept = fixture.ids.toList.map(keptOf)
        kept.map(_.memberships).distinct shouldBe List((fixture.albums ++ fixture.locations).toSet)
        val isRecoverable = how.isInstanceOf[Leaving.AsRecoverable]
        (kept.map(of => (of.isRecoverable, of.place.isDefined)).distinct, unheld) shouldBe
          (List((isRecoverable, isRecoverable)), (Set(), Set()))
        ran
      }
      statements.distinct should have size 1
    }
  }

  test("Covers move only after the outermost commit, and a failure then leaves the assets out") {

    /**
     * Setup:
     *
     * For each way out, an asset with the covers of two people, who each have another Face on a control that stays live. The
     * module takes the asset out inside a transaction that the test opened, while the database allows or refuses a change of a
     * Person's cover.
     *
     * Assertions:
     *
     * Inside the transaction each cover is where it was and no move is kept. Where the cover can change, each Person has their
     * Face on the control as cover once the transaction has committed, and nothing is logged at ERROR.
     *
     * Edge cases:
     *
     * Where it cannot, the asset is out all the same, in the stats and in the people's counts, while the covers stay on its Faces
     * and no move is kept. That is logged at ERROR once.
     */
    for (how <- waysOut; isRefused <- List(false, true)) withClue(s"${how.productPrefix}, refused: $isRefused: ") {
      val fixture = fixtureOf(how, 1)
      val before = fixture.covered.map(_.cover.id)
      def coversAndMoves = (coversOf(fixture), coversMovedOf(fixture.persons*))

      val allow =
        if (isRefused) refuse("UPDATE OF cover_face_id", "person", testContext.repository.persistedId, key = "repository_id")
        else () => ()
      val lines =
        try
          LoggedLine.during {
            testApp.txManager.withTransaction {
              leave(fixture)
              coversAndMoves shouldBe (before, Set())
            }
          }
        finally allow()

      val errors = lines.filter(_.level == Level.ERROR)
      if (isRefused) {
        (coversAndMoves, errors.size) shouldBe ((before, Set()), 1)
        liveAssets.intersect(fixture.ids) shouldBe empty
        fixture.persons.map(person => people.getById(person.persistedId).numOfFaces) shouldBe List(1, 1)
        testApp.service.stats.reconcile() shouldBe empty
      } else {
        (coversOf(fixture), errors) shouldBe (fixture.covered.map(_.onControl.id), Nil)
      }
    }
  }
}
