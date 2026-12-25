package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.StatementCall
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ContentImportedMeanwhileException
import altitude.core.models.Asset
import altitude.core.models.Face
import altitude.core.models.Person
import altitude.core.models.Stats
import altitude.core.service.LiveAssets
import altitude.core.service.LiveAssets.Leaving
import altitude.core.service.LiveAssets.Rejoined
import altitude.core.service.LiveAssets.Rejoining
import altitude.core.util.Util

/**
 * What every way out of a Library's live assets and every way back among them does alike, in `LiveAssets`: the stats, the
 * people's counts and covers, the albums and Locations, where a Recoverable asset's file was, and the one live asset that a
 * content may have. What is an operation's own is tested in that operation's suite.
 */
@DoNotDiscover class LiveAssetsTests(override val testApp: Altitude) extends IntegrationTestCore with ExternalDirectories {

  private val module = testApp.service.liveAssets
  private def people = testApp.service.person

  /** A Person whose cover is their Face on an asset that leaves, and who has another Face on the control */
  private case class Covered(person: Person, asset: Asset, cover: Face, onControl: Face)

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

  private val (toTrash, asRecoverable) = (Leaving.ToTrash(Util.utcNow), Leaving.AsRecoverable(Util.utcNow))

  /** Names no asset yet: [[leave]] fills in those that it hands over */
  private val backToTrash = Leaving.BackToTrash(Nil, Map.empty)

  /** Each way back, by the name of its case, with the way out that it brings assets back from */
  private val waysBack = List[(String, Leaving)](
    "OutOfTrash" -> toTrash,
    "OutOfTrash" -> backToTrash,
    "OutOfTrashInto" -> toTrash,
    "WithItsFile" -> asRecoverable,
    "WithItsExternalFolder" -> asRecoverable)

  /** A live asset of the store, with the content given if any */
  private def stored(isTriaged: Boolean = false, checksum: Option[String] = None): Asset = {
    val made = testContext.makeAsset(user = Some(admin), isTriaged = isTriaged)
    testContext.insertAsset(checksum.fold(made)(content => made.copy(checksum = content)))
  }

  /**
   * `count` assets that the way out takes, and a control: for the Trash, assets of the store, the first of them triaged; for
   * Recoverable assets, External assets of one External folder. All are in two albums and at two Locations. Each asset but the
   * control has the covers of two people of its own, who each have a second Face, on the control.
   */
  private def fixtureOf(how: Leaving, count: Int): Fixture = {
    val (assets, control) = how match {
      case _: Leaving.ToTrash | _: Leaving.BackToTrash => (stored(isTriaged = true) :: List.fill(count - 1)(stored()), stored())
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
      Covered(person, asset, cover, onControl)
    }
    Fixture(how, assets, control, albums, locations, covered)
  }

  /**
   * Takes the fixture's assets out, their rows locked as the operation of that way locks them, in a transaction of its own unless
   * the test has one; how many statements the module ran
   */
  private def leave(fixture: Fixture): Int = testApp.txManager.withTransaction {
    val (locked, how) = fixture.how match {
      case _: Leaving.ToTrash => (assets.getAssetsToRecycle(fixture.ids), fixture.how)
      case _: Leaving.BackToTrash =>
        testApp.service.folder.lockTree()
        val live = assets.getAssetsToMove(fixture.ids, isRecycled = None)
        (live, Leaving.BackToTrash(live.map(_.copy(isRecycled = true)), fixture.ids.map(_ -> Util.utcNow.toLocalDateTime).toMap))
      case _: Leaving.AsRecoverable =>
        testApp.service.folder.lockTree()
        (testApp.DAO.asset.lockCompleted(fixture.ids), fixture.how)
    }
    StatementCall.during(module.leave(locked, how)).count(_.isRun)
  }

  /**
   * Brings the assets back by the way named, their rows locked under the tree's turn as the operation of that way locks them, in
   * a transaction of its own unless the test has one: what the module answered, and how many statements each call ran. A file
   * brings back one asset, so `WithItsFile` is a call for each, in ID order, into the folder it was in under a new name.
   */
  private def rejoin(way: String, back: List[Asset]): (Rejoined, List[Int]) = {
    val ids = back.map(_.persistedId).toSet
    val into = Option.when(way == "OutOfTrashInto")(testApp.service.folder.add(s"Into ${UUID.randomUUID}").persistedId)
    testApp.txManager.withTransaction {
      testApp.service.folder.lockTree()
      val calls: List[(List[Asset], Rejoining)] = way match {
        case "OutOfTrash" => List(assets.getAssetsToRestore(ids) -> Rejoining.OutOfTrash)
        case "OutOfTrashInto" => List(assets.getAssetsToRestore(ids) -> Rejoining.OutOfTrashInto(into.get))
        case "WithItsExternalFolder" => List(assets.lockRecoverableAmong(ids) -> Rejoining.WithItsExternalFolder)
        case "WithItsFile" =>
          ids.toList.sorted.flatMap(assets.lockRecoverable).map {
            asset => List(asset) -> Rejoining.WithItsFile(asset.folderId, s"back-${asset.fileName}")
          }
      }
      val answers = calls.map {
        (locked, how) =>
          var answer = Rejoined(Nil, Map.empty)
          val ran = StatementCall.during { answer = module.rejoin(locked, how) }.count(_.isRun)
          answer -> ran
      }
      (Rejoined(answers.flatMap(_._1.back), answers.flatMap(_._1.stayed).toMap), answers.map(_._2))
    }
  }

  private def coversOf(persons: List[Person]): List[Option[String]] =
    persons.map(person => people.getById(person.persistedId).coverFaceId)

  private def facesOf(persons: List[Person]): List[Int] = persons.map(person => people.getById(person.persistedId).numOfFaces)

  /** The assets that each of the albums and Locations lists */
  private def membersOf(albums: List[String], locations: List[String]): Set[Set[String]] =
    (albums.map(testApp.service.album.getAssetIds) ++ locations.map(testApp.service.location.getAssetIds)).toSet

  /** What tells an asset's row from another state of it: its ID, whether it is in the Trash and triaged, its folder and name */
  private def rowOf(asset: Asset) = (asset.persistedId, asset.isRecycled, asset.isTriaged, asset.folderId, asset.fileName)

  /** The Library's stored stats */
  private def statsNow: Map[String, Long] = {
    val stats = testApp.service.stats.getStats
    List(
      Stats.SORTED_ASSETS,
      Stats.SORTED_BYTES,
      Stats.TRIAGE_ASSETS,
      Stats.TRIAGE_BYTES,
      Stats.RECYCLED_ASSETS,
      Stats.RECYCLED_BYTES).map(dimension => dimension -> stats.getStatValue(dimension)).toMap
  }

  /** What the stats are to be once the fixture's assets have left, given what they were: a Recoverable asset counts nowhere */
  private def statsWithout(fixture: Fixture, before: Map[String, Long]): Map[String, Long] =
    fixture.assets.foldLeft(before) {
      (stats, asset) =>
        def moved(stats: Map[String, Long], assets: String, bytes: String, sign: Int) =
          stats.updated(assets, stats(assets) + sign).updated(bytes, stats(bytes) + sign * asset.sizeBytes)
        val left =
          if (asset.isTriaged) moved(stats, Stats.TRIAGE_ASSETS, Stats.TRIAGE_BYTES, -1)
          else moved(stats, Stats.SORTED_ASSETS, Stats.SORTED_BYTES, -1)
        if (fixture.how == asRecoverable) left else moved(left, Stats.RECYCLED_ASSETS, Stats.RECYCLED_BYTES, 1)
    }

  private def refusingCovers(isRefused: Boolean): () => Unit =
    if (isRefused) refuse("UPDATE OF cover_face_id", "person", testContext.repository.persistedId, key = "repository_id")
    else () => ()

  test("Every way out takes assets from the stats, people, albums and Locations, and every way back returns them") {

    /**
     * Setup:
     *
     * For each way back, with the way out that it follows (into the Trash, or back into it as an Undo puts assets, then out of it
     * where the assets were or into a folder; as Recoverable assets, then back with their files or with their External folder):
     * two assets and then six, those for the Trash with one triaged among sorted ones, and a control that stays live. All are in
     * two albums and at two Locations. Each asset that leaves has the covers of two people, who each have another Face on the
     * control. The rows are locked as the operation of that way locks them, and handed to the module in one transaction. While
     * the assets are out, an album and a Location are deleted, and one Person is given a cover on a third asset.
     *
     * Assertions:
     *
     * Out: the assets are not live. Each has left the stat it counted in, and those in the Trash count there; the stored stats
     * are what a count of the assets gives. Each Person counts the control alone and has their Face on it as cover, each move
     * kept. Every album and Location lists the control alone, and all four memberships of each asset that left are kept aside.
     * Each Recoverable asset has a row of where its file was.
     *
     * Back: the module answers the rows as they are stored, all live, and none as having stayed. The stats are what they were
     * before, a triaged asset in Triage again, and each Person counts their Faces again. The album and the Location that are left
     * list every asset. Each Person has the cover they had, except the one given another meanwhile, who keeps it. Nothing is kept
     * of the assets any more.
     *
     * Edge cases:
     *
     * Two assets and six take the same number of statements inside the transaction, out and back, where a file brings back one
     * asset a call. The moves of the covers once it has committed are not counted.
     */
    for ((way, how) <- waysBack) withClue(s"${how.productPrefix}, $way: ") {
      val statements = for (count <- List(2, 6)) yield withClue(s"$count assets: ") {
        val fixture = fixtureOf(how, count)
        val everyId = fixture.ids + fixture.control.persistedId
        val isRecoverable = how == asRecoverable
        val elsewhere = stored()
        val before = statsNow

        val ranOut = leave(fixture)

        liveAssets.intersect(everyId) shouldBe Set(fixture.control.persistedId)
        (statsNow, testApp.service.stats.reconcile()) shouldBe (statsWithout(fixture, before), Map())
        facesOf(fixture.persons).distinct shouldBe List(1)
        coversOf(fixture.persons) shouldBe fixture.covered.map(_.onControl.id)
        coversMovedOf(fixture.persons*) shouldBe
          fixture.covered.map(of => (of.person.persistedId, of.cover.persistedId, of.onControl.id)).toSet
        membersOf(fixture.albums, fixture.locations) shouldBe Set(Set(fixture.control.persistedId))
        val kept = fixture.ids.toList.map(keptOf)
        kept.map(_.memberships).distinct shouldBe List((fixture.albums ++ fixture.locations).toSet)
        (kept.map(of => (of.isRecoverable, of.place.isDefined)).distinct, unheld) shouldBe
          (List((isRecoverable, isRecoverable)), (Set(), Set()))

        testApp.service.album.deleteById(fixture.albums.head)
        testApp.service.location.deleteById(fixture.locations.head)
        val changed = fixture.covered.head.person
        val chosen = testContext.addTestFace(people.getById(changed.persistedId), elsewhere, TestContext.unitVector(5))
        people.setFaceAsCover(changed.persistedId, chosen.persistedId)

        val (rejoined, ranBack) = rejoin(way, fixture.assets)

        val now = fixture.assets.map(asset => assets.getById(asset.persistedId))
        (rejoined.back.map(rowOf).toSet, rejoined.stayed) shouldBe (now.map(rowOf).toSet, Map())
        liveAssets.intersect(everyId) shouldBe everyId
        (statsNow, testApp.service.stats.reconcile()) shouldBe (before, Map())
        facesOf(fixture.persons) shouldBe 3 :: fixture.persons.tail.map(_ => 2)
        membersOf(fixture.albums.tail, fixture.locations.tail) shouldBe Set(everyId)
        coversOf(fixture.persons) shouldBe chosen.id :: fixture.covered.tail.map(_.cover.id)
        (coversMovedOf(fixture.persons*), fixture.ids.map(keptOf), unheld) shouldBe
          (Set(), Set(Kept(isRecoverable = false, None, Set())), (Set(), Set()))
        (ranOut, ranBack.distinct)
      }
      statements.distinct should have size 1
    }
  }

  test("Each way back skips duplicate content and reports the matching live asset") {

    /**
     * Setup:
     *
     * For each way back, three assets that left. While they are out, the second in ID order is given the content of the first, as
     * two copies of one content can both be in the Trash, and an asset with the content of the third is imported. All three are
     * handed to the module to come back, then the second and the third again once the imported copy is in the Trash.
     *
     * Assertions:
     *
     * The first comes back. The other two are answered as having stayed, the second with the first as the live asset that has its
     * content and the third with the imported one. Their rows are as they were, they are in no album or Location, and the
     * memberships and the cover moves kept for them are still kept. The stats are what a count of the assets gives.
     *
     * Edge cases:
     *
     * Once the imported copy has left, the third comes back into its albums and Locations, and the second still stays, as the
     * first has its content.
     */
    for ((way, how) <- waysBack) withClue(s"${how.productPrefix}, $way: ") {
      val fixture = fixtureOf(how, 3)
      leave(fixture)
      val List(first, copy, taken) = fixture.assets.sortBy(_.persistedId): @unchecked
      testApp.txManager.withTransaction(update("UPDATE asset SET checksum = ? WHERE id = ?", first.checksum, copy.persistedId))
      val holder = stored(checksum = Some(taken.checksum))
      val staying = List(copy, taken).map(_.persistedId)
      def keptOfStaying = (
        allAssets.filter(asset => staying.contains(asset.persistedId)).map(rowOf).toSet,
        staying.map(keptOf),
        coversMovedOf(fixture.covered.filter(of => staying.contains(of.asset.persistedId)).map(_.person)*))
      val kept = keptOfStaying
      def inAlbumsAndLocations = membersOf(fixture.albums, fixture.locations).map(_.intersect(fixture.ids))

      val (rejoined, _) = rejoin(way, fixture.assets)

      (rejoined.back.map(_.persistedId), rejoined.stayed) shouldBe
        (List(first.persistedId), Map(copy.persistedId -> first.persistedId, taken.persistedId -> holder.persistedId))
      (liveAssets.intersect(fixture.ids), keptOfStaying) shouldBe (Set(first.persistedId), kept)
      inAlbumsAndLocations shouldBe Set(Set(first.persistedId))
      testApp.service.stats.reconcile() shouldBe empty

      testApp.service.library.recycleAssets(Set(holder.persistedId))
      val (again, _) = rejoin(way, List(copy, taken))
      (again.back.map(_.persistedId), again.stayed) shouldBe (List(taken.persistedId), Map(copy.persistedId -> first.persistedId))
      inAlbumsAndLocations shouldBe Set(Set(first.persistedId, taken.persistedId))
    }
  }

  test("Each way refuses rows that are not in the state it takes and changes nothing") {

    /**
     * Setup:
     *
     * Two assets in the Trash and two Recoverable assets, one of which is one no longer, as at the end of its Recovery window,
     * beside a live asset of each kind. The rows are handed to the module as they are stored, each to a way that does not take
     * it: on the way out an asset in the Trash, an External asset into the Trash and another asset as a Recoverable asset; on the
     * way back a live asset, a Recoverable asset out of the Trash, an asset in the Trash with an External folder and two assets
     * with one file; and the asset that is no Recoverable asset any more, with its file and with its External folder.
     *
     * Assertions:
     *
     * Each is refused with an `IllegalArgumentException`, and no row of the Library has changed.
     */
    val (trash, recoverable) = (fixtureOf(toTrash, 2), fixtureOf(asRecoverable, 2))
    List(trash, recoverable).foreach(leave)
    val ended = recoverable.assets.head.persistedId
    testApp.txManager.withTransaction(testApp.DAO.asset.endRecovery(Set(ended)): Unit)
    def asStored(ids: Set[String]): List[Asset] = allAssets.filter(asset => ids.contains(asset.persistedId))
    val (inTrash, hidden, noLonger) = (asStored(trash.ids), asStored(recoverable.ids), asStored(Set(ended)))
    val (live, liveExternal) = (asStored(Set(trash.control.persistedId)), asStored(Set(recoverable.control.persistedId)))
    val withFile = Rejoining.WithItsFile(recoverable.control.folderId, "back.png")
    val refused = List[(String, () => Any)](
      "an asset in the Trash, out" -> (() => module.leave(inTrash, toTrash)),
      "an External asset, into the Trash" -> (() => module.leave(liveExternal, toTrash)),
      "an asset that is not External, as a Recoverable asset" -> (() => module.leave(live, asRecoverable)),
      "a live asset, back" -> (() => module.rejoin(live, Rejoining.OutOfTrash)),
      "a Recoverable asset, out of the Trash" -> (() => module.rejoin(hidden, Rejoining.OutOfTrash)),
      "an asset in the Trash, with an External folder" -> (() => module.rejoin(inTrash, Rejoining.WithItsExternalFolder)),
      "two assets, with one file" -> (() => module.rejoin(hidden, withFile)),
      "an asset that is no Recoverable asset any more, with its file" -> (() => module.rejoin(noLonger, withFile)),
      "the same, with its External folder" -> (() => module.rejoin(noLonger, Rejoining.WithItsExternalFolder))
    )
    val before = testContext.rowsOf(testContext.repository)

    for ((handed, way) <- refused) withClue(s"$handed: ") {
      intercept[IllegalArgumentException](testApp.txManager.withTransaction(way()))
      testContext.rowsOf(testContext.repository) shouldBe before
    }
  }

  test("Covers move only after the outermost commit, and a failure then leaves the assets where they went") {

    /**
     * Setup:
     *
     * For each way out and for each way back after it, an asset with the covers of two people, who each have another Face on a
     * control that stays live. The module takes the asset out, or brings it back, inside a transaction that the test opened,
     * while the database allows or refuses a change of a Person's cover.
     *
     * Assertions:
     *
     * Inside the transaction each cover is where it was and what is kept of the moves is as it was. Where a cover can change,
     * once the transaction has committed each Person has their Face on the control as cover on the way out, and the cover they
     * had on the way back, and nothing is logged at ERROR.
     *
     * Edge cases:
     *
     * Where it cannot, the asset is out, or back, all the same, in the stats and in the people's counts, while the covers stay
     * where they were. That is logged at ERROR once.
     */
    for (how <- List(toTrash, backToTrash, asRecoverable); isRefused <- List(false, true))
      withClue(s"${how.productPrefix}, refused: $isRefused: ") {
        val fixture = fixtureOf(how, 1)
        val before = fixture.covered.map(_.cover.id)
        def coversAndMoves = (coversOf(fixture.persons), coversMovedOf(fixture.persons*))

        val allow = refusingCovers(isRefused)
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
        if (isRefused) (coversAndMoves, errors.size) shouldBe ((before, Set()), 1)
        else (coversOf(fixture.persons), errors) shouldBe (fixture.covered.map(_.onControl.id), Nil)
        (liveAssets.intersect(fixture.ids), facesOf(fixture.persons)) shouldBe (Set(), List(1, 1))
        testApp.service.stats.reconcile() shouldBe empty
      }

    for ((way, how) <- waysBack; isRefused <- List(false, true)) withClue(s"${how.productPrefix}, $way, refused: $isRefused: ") {
      val fixture = fixtureOf(how, 1)
      leave(fixture)
      val out = fixture.covered.map(_.onControl.id)
      def covers = coversOf(fixture.persons)

      val allow = refusingCovers(isRefused)
      val lines =
        try
          LoggedLine.during {
            testApp.txManager.withTransaction {
              rejoin(way, fixture.assets)
              covers shouldBe out
            }
          }
        finally allow()

      val errors = lines.filter(_.level == Level.ERROR)
      if (isRefused) (covers, errors.size) shouldBe (out, 1)
      else (covers, errors) shouldBe (fixture.covered.map(_.cover.id), Nil)
      (liveAssets.intersect(fixture.ids), facesOf(fixture.persons)) shouldBe (fixture.ids, List(2, 2))
      testApp.service.stats.reconcile() shouldBe empty
    }
  }

  test("A concurrent import of matching content fails the whole way back") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each way back: two assets that left. An import of the content of one of them holds its new row
     * uncommitted while the module, asked to bring both back, waits on it.
     *
     * Assertions:
     *
     * The module did not see the import's row when it read which contents are live, so PostgreSQL refuses its write once the
     * import has committed: the way back fails because the content was imported meanwhile, and its transaction rolls back.
     * Neither asset is live, each keeps what was kept of it, and the stats are what a count of the assets gives.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for ((way, how) <- waysBack) withClue(s"${how.productPrefix}, $way: ") {
      val fixture = fixtureOf(how, 2)
      leave(fixture)
      val kept = fixture.ids.map(keptOf)
      val imported = testContext.makeAsset(user = Some(admin)).copy(checksum = fixture.assets.head.checksum)

      intercept[ContentImportedMeanwhileException] {
        contend(
          first = testApp.service.intake.persistAndIndex(imported): Unit,
          second = rejoin(way, fixture.assets): Unit
        )
      }

      (liveAssets.intersect(fixture.ids), fixture.ids.map(keptOf)) shouldBe (Set(), kept)
      testApp.service.stats.reconcile() shouldBe empty
    }
  }
}
