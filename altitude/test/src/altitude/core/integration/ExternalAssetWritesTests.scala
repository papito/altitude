package altitude.core.integration

import altitude.test.TestContext
import java.sql.SQLException
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.IllegalOperationException
import altitude.core.models.Asset
import altitude.core.models.BatchCounts
import altitude.core.models.FieldType
import altitude.core.models.Folder
import altitude.core.models.MoveResult
import altitude.core.models.Person
import altitude.core.models.RestoreResult
import altitude.core.models.Stats
import altitude.core.models.UserMetadataField
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.SearchQuery

/**
 * What a user's writes make of External assets. A move, a recycle and a rename leave them as they are, since their directory says
 * where they are, whether they are there and what they are called. What the Library itself holds of one is changed as any asset's
 * is. And no road puts one in Triage, in a Sequence or in the Trash, which what reads those relies on.
 */
@DoNotDiscover class ExternalAssetWritesTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories
  with WholeSearches
  with BurstFrames {

  private def library = testApp.service.library
  private def folders = testApp.service.folder
  private def albums = testApp.service.album
  private def locations = testApp.service.location
  private def people = testApp.service.person
  private def metadata = testApp.service.metadata
  private def root: String = testContext.repository.rootFolderId

  private def ids(assets: Asset*): Set[String] = assets.map(_.persistedId).toSet
  private def stored(asset: Asset): Asset = assets.getById(asset.persistedId)
  private def rows: Map[String, List[String]] = testContext.rowsOf(testContext.repository)

  /** An asset whose original the Library keeps, sorted unless it is triaged */
  private def own(folder: Option[Folder] = None, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(testContext.makeAsset(user = Some(admin), folder = folder, isTriaged = isTriaged))

  /** The External assets of an External folder of its own, `count` of them, in a folder below the top one */
  private def externalAssets(count: Int): List[Asset] = {
    val paths = numbered(1 to count, in = "2026/")
    val archive = withImages(directory(), paths)
    paths.toList.map(assetAt(archive, _))
  }

  /** Everything a user may have given the asset, beside its row: its albums, Locations, values and Faces */
  private def heldOf(asset: Asset): (Asset, Map[String, Set[String]]) = (stored(asset), workOf(asset.persistedId))

  private def browse(exceptIds: Set[String] = Set.empty, totalCap: Int = 10000): SearchQuery =
    new SearchQuery(params = SearchQuery.repositoryView(withTriaged = true), exceptIds = exceptIds, totalCap = totalCap)

  private def movedInto(folder: Folder, moved: Set[String], external: Set[String]): MoveResult =
    MoveResult(folder, moved, RestoreResult(Set.empty, duplicates = Set.empty), external)

  test("A move takes the Library's own assets, leaves the External ones in their folder and names them") {

    /**
     * Setup:
     *
     * Two External assets, one with all that the Library can hold of an asset, and of the Library's own a sorted asset, a triaged
     * one and one in the Trash. All five are moved to the folder "Trips", picked, with an ID of no asset among them. Then the two
     * External ones alone are, and then one of them with the asset of the Library's own that is there already.
     *
     * Assertions:
     *
     * The first move takes the three and names the two External ones as those it left. They are as they were, in the folder that
     * mirrors their directory. The second moves nothing, leaves every row as it was, and names the two. The third takes the one
     * and names the other.
     *
     * Edge cases:
     *
     * Held to the assets in the Trash, or to those out of it, a move leaves the External ones all the same. The stats count every
     * asset where it is.
     */
    val List(worked, plain) = externalAssets(2): @unchecked
    workOn(worked)
    val before = List(worked, plain).map(heldOf)
    val (sorted, triaged, recycled) = (own(), own(isTriaged = true), own())
    library.recycleAssets(ids(recycled)): Unit
    val trips = folders.add("Trips")
    val all = ids(worked, plain, sorted, triaged, recycled) + UUID.randomUUID.toString

    for (inTrash <- List(Some(true), Some(false)))
      library.moveAssetsToFolder(ids(worked, plain), trips.persistedId, isRecycled = inTrash).moved shouldBe empty
    val result = library.moveAssetsToFolder(all, trips.persistedId)
    (result.moved, result.external) shouldBe (ids(sorted, triaged, recycled), ids(worked, plain))
    result.counts shouldBe BatchCounts(taken = 3, duplicates = 0, external = 2)
    List(worked, plain).map(heldOf) shouldBe before
    (storedStats(Stats.SORTED_ASSETS), storedStats(Stats.TRIAGE_ASSETS), storedStats(Stats.RECYCLED_ASSETS)) shouldBe (4, 1, 0)

    val settled = rows
    val external = ids(worked, plain)
    library.moveAssetsToFolder(external, trips.persistedId) shouldBe movedInto(trips, moved = Set.empty, external)
    rows shouldBe settled
    library.moveAssetsToFolder(ids(worked, sorted), trips.persistedId) shouldBe movedInto(trips, ids(sorted), ids(worked))
  }

  test("A recycle takes the Library's own assets, leaves the External ones as they are and names them") {

    /**
     * Setup:
     *
     * Two External assets, one with all that the Library can hold of an asset, and of the Library's own one in an album and one
     * in the Trash. The four are recycled, with an ID of no asset among them, and then the two External ones alone.
     *
     * Assertions:
     *
     * The first recycle takes the one asset of the Library's own that is not in the Trash, and names the two External ones as
     * those it left. They keep their albums, their Locations and their Faces, which count for their people as before. The second
     * recycles nothing: it names the two it left, but no asset it recycled, no membership and no time, and leaves every row as it
     * was.
     */
    val List(worked, plain) = externalAssets(2): @unchecked
    workOn(worked)
    val before = List(worked, plain).map(heldOf)
    def counted = people.getPeopleForAsset(worked.persistedId).map(_.numOfFaces)
    val countedBefore = counted
    val (kept, recycled) = (own(), own())
    val album = albums.add("Best")
    albums.addAssets(album.persistedId, ids(kept, worked)): Unit
    library.recycleAssets(ids(recycled)): Unit
    val heldBefore = heldOf(worked)

    val result = library.recycleAssets(ids(worked, plain, kept, recycled) + UUID.randomUUID.toString)
    (result.recycled, result.external) shouldBe (ids(kept), ids(worked, plain))
    result.counts shouldBe BatchCounts(taken = 1, external = 2)
    result.memberships.albums shouldBe Map(album.persistedId -> ids(kept))
    (heldOf(worked), heldOf(plain)) shouldBe (heldBefore, before.last)
    albums.getAssetIds(album.persistedId) shouldBe ids(worked)
    counted shouldBe countedBefore
    library.idsInTrash(ids(worked, plain, kept, recycled)) shouldBe ids(kept, recycled)

    val settled = rows
    val nothing = library.recycleAssets(ids(worked, plain))
    (nothing.recycled, nothing.memberships.isEmpty, nothing.recycledAt) shouldBe (Set.empty, true, None)
    nothing.external shouldBe ids(worked, plain)
    rows shouldBe settled
  }

  test("A move and a recycle of a whole search leave its External assets, and their confirmation counts what they take") {

    /**
     * Setup:
     *
     * Three External assets and three of the Library's own, one of them in Triage. The search is the whole of Browse with the
     * triaged assets shown, whose total would be capped at one, without an External asset and one of the Library's own, the
     * Exclusions. It is counted for a move or a recycle, moved to the folder "Trips", and recycled.
     *
     * Assertions:
     *
     * The count is exact: the two assets of the Library's own that each operation then takes, and the two External ones it
     * leaves. The Exclusions are in neither number. The search itself matches four.
     *
     * Edge cases:
     *
     * A search of the External folder alone counts nothing to take. A move and a recycle of it change no row.
     */
    val external = externalAssets(3)
    val List(first, second, excluded) = List(own(), own(isTriaged = true), own()): @unchecked
    val search = browse(ids(external.head, excluded), totalCap = 1)
    val before = (external :+ excluded).map(stored)
    val trips = folders.add("Trips")

    library.count(search) shouldBe 4
    library.countManaged(search) shouldBe BatchCounts(taken = 2, external = 2)
    library.moveMatching(search, None, trips.persistedId) shouldBe movedInto(trips, ids(first, second), ids(external.tail*))
    library.countManaged(search) shouldBe BatchCounts(taken = 2, external = 2)
    library.recycleMatching(search, None) shouldBe BatchCounts(taken = 2, external = 2)
    library.countManaged(search) shouldBe BatchCounts(taken = 0, external = 2)
    (external :+ excluded).map(stored) shouldBe before

    val archive = new SearchQuery(params = BROWSE, folderIds = Set(folders.getAncestors(external.head.folderId).head.persistedId))
    val settled = rows
    library.countManaged(archive) shouldBe BatchCounts(taken = 0, external = 3)
    library.moveMatching(archive, None, trips.persistedId).counts shouldBe BatchCounts(taken = 0, external = 3)
    library.recycleMatching(archive, None) shouldBe BatchCounts(taken = 0, external = 3)
    rows shouldBe settled
  }

  test("A move of External assets alone to a new folder adds no folder, and adopts and restores none") {

    /**
     * Setup:
     *
     * Two External assets, the Triaged folder "Drafts", and the folder "Gone" in the Trash. The assets are moved to a new folder,
     * by their IDs and as a search of their External folder, under a free name, as "Drafts", which the move would adopt, and as
     * "Gone", which it would restore.
     *
     * Assertions:
     *
     * Each is refused, saying that there is nothing to move, and leaves every row as it was: there is no folder of the free name,
     * Drafts is triaged still and Gone is in the Trash.
     *
     * Edge cases:
     *
     * With one asset of the Library's own among them the folder is made, for that one, and the External ones are counted.
     */
    val external = externalAssets(2)
    folders.add("Drafts", fromTriage = true): Unit
    library.deleteFolderById(folders.add("Gone").persistedId)
    val archive = new SearchQuery(params = BROWSE, folderIds = Set(folders.getAncestors(external.head.folderId).head.persistedId))
    val before = rows

    for (name <- List("New", "Drafts", "Gone")) withClue(s"$name: ") {
      for (
        move <- List(
          () => library.moveAssetsToNewFolder(ids(external*), name, root, fromTriage = false, isRecycled = Some(false)),
          () => library.moveMatchingToNewFolder(archive, None, name, root)
        )
      ) intercept[IllegalOperationException](move()).getMessage shouldBe E.NOTHING_TO_MOVE_BUT_EXTERNAL
      rows shouldBe before
    }

    val mine = own()
    val (added, moved) =
      library.moveAssetsToNewFolder(ids(mine :: external*), "New", root, fromTriage = false, isRecycled = Some(false))
    moved shouldBe movedInto(added.row, ids(mine), ids(external*))
    stored(mine).folderId shouldBe added.row.persistedId
  }

  test("An External asset is not renamed, and an asset of the Library's own is") {

    /**
     * Setup:
     *
     * An External asset, and an asset of the Library's own.
     *
     * Assertions:
     *
     * A rename of the External one is refused in the words of any write to an External folder, to the name it has too, and
     * changes no row. The Library's own is renamed.
     */
    val List(external) = externalAssets(1): @unchecked
    val mine = own()
    val before = rows

    for (name <- List("beach.png", external.fileName))
      intercept[IllegalOperationException](assets.rename(external.persistedId, name)).getMessage shouldBe
        E.EXTERNAL_FOLDER_READ_ONLY
    rows shouldBe before
    assets.rename(mine.persistedId, "beach.png").fileName shouldBe "beach.png"
  }

  test("What the Library itself holds of an External asset is changed as any asset's is, and its file stays as it was") {

    /**
     * Setup:
     *
     * Two External assets of one External folder, with one asset of the Library's own. The first has a Face of a nameless Person
     * and one of Ada; the Library's own has a Face of Ada's too.
     *
     * Assertions:
     *
     * The assets are put in an album and in a Location and taken out, by their IDs and as a whole search, and each count takes
     * the External ones in. A metadata value is added, changed and deleted.
     *
     * The nameless Person is named, their Face is given to Ada, and then a new Person is named by it; another Face is removed,
     * and a Face is made the cover. Each Person is left with the right count.
     *
     * Every file and directory of the External folder is as it was, and the assets' rows say the folder and the name they said.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 2))
    val external = numbered(1 to 2).toList.map(assetAt(archive, _))
    val mine = own()
    val all = ids(mine :: external*)
    val onDisk = aged(dir)
    val places = external.map(asset => (asset.folderId, asset.fileName))

    val album = albums.add("Best").persistedId
    val lisbon = locations.addLocation("Lisbon", 1, 2).persistedId
    def members = (albums.getAssetIds(album), locations.getAssetIds(lisbon))
    for (
      (add, remove) <- List(
        (
          () => (albums.addAssets(album, all), locations.addAssets(lisbon, all)),
          () => (albums.removeAssets(album, all), locations.removeAssets(lisbon, all))),
        (
          () => (albums.addMatching(album, browse(), None), locations.addMatching(lisbon, browse(), None)),
          () => (albums.removeMatching(album, browse(), None), locations.removeMatching(lisbon, browse(), None))
        )
      )
    ) {
      add() shouldBe (3, 3)
      members shouldBe (all, all)
      remove() shouldBe (3, 3)
      members shouldBe (Set.empty, Set.empty)
    }
    albums.addMatchingToNewAlbum("All", browse(), None)._2 shouldBe 3

    val id = external.head.persistedId
    val field = metadata.addField(UserMetadataField(name = "Mood", fieldType = FieldType.KEYWORD)).persistedId
    def values = metadata.getMetadata(id).get(field).toSet.flatten
    metadata.addMetadataValue(id, field, "calm")
    metadata.updateMetadataValue(id, values.head.persistedId, "wild")
    values.map(_.value) shouldBe Set("wild")
    metadata.deleteMetadataValue(id, values.head.persistedId)
    values shouldBe empty

    val (ada, nameless) = (people.addPerson(Person(name = Some("Ada"))), people.addPerson(Person()))
    def face(person: Person, asset: Asset, n: Int) =
      testContext.addTestFace(person, asset, TestContext.unitVector(n), withFiles = true)
    val (first, second, third) = (face(nameless, external.head, 1), face(ada, external.head, 2), face(ada, mine, 3))
    def faces(person: Person): Int = people.getById(person.persistedId).numOfFaces
    people.nameFacePerson(first.persistedId, nameless.persistedId, "Grace").after.name shouldBe Some("Grace")
    people.moveFace(first.persistedId, FaceTarget.ExistingPerson(ada.persistedId)): Unit
    faces(ada) shouldBe 2
    val alan = people.moveFace(first.persistedId, FaceTarget.Named("Alan")).target
    (faces(ada), faces(alan)) shouldBe (2, 1)
    people.setFaceAsCover(ada.persistedId, second.persistedId).coverFaceId shouldBe second.id
    people.removeFace(second.persistedId): Unit
    (faces(ada), faces(alan)) shouldBe (1, 1)
    people.getAssetFaces(id).map(_.persistedId) shouldBe List(first.persistedId)
    people.getById(ada.persistedId).coverFaceId shouldBe third.id

    contentsOf(dir) shouldBe onDisk
    external.map(stored).map(asset => (asset.folderId, asset.fileName)) shouldBe places
  }

  test("No road puts an External asset in Triage or in a Sequence") {

    /**
     * Setup:
     *
     * A directory with the first frame of a burst, imported by its scan. The next two frames are uploaded to Triage, and then a
     * fourth is put in the directory and scanned. All the frames are undated and the Scene models run, so each would pair with
     * any other of them that is in Triage.
     *
     * Assertions:
     *
     * As it is imported, an External asset is sorted and in no Sequence, whether the others of its burst come after it or are in
     * Triage with a Sequence already. That Sequence is of the two uploaded frames alone.
     *
     * A sort of the four takes the two uploaded, by their IDs and as a whole search of Triage, which does not match the External
     * ones. A Curation set that names all four, resolved with an External one kept and then with one of the Library's own, and
     * recycled whole, recycles only frames of the Library's own, and its Undo brings those back. The External assets are as they
     * were imported all along.
     */
    withSceneModels {
      val dir = directory()
      written(dir, "IMG-20240601-WA0001.jpg", BurstFrames.frame(0))
      val archive = external(dir)
      scanTwice(archive): Unit
      val first = assetAt(archive, "IMG-20240601-WA0001.jpg")
      val List(second, third) = List(1, 2).map(n => importUndated(BurstFrames.frame(n), n + 1)): @unchecked
      written(dir, "IMG-20240601-WA0004.jpg", BurstFrames.frame(3))
      scanTwice(archive): Unit
      val fourth = assetAt(archive, "IMG-20240601-WA0004.jpg")
      val imported = List(first, fourth).map(stored)
      def asImported(): Unit = {
        List(first, fourth).map(stored) shouldBe imported
        for (asset <- imported)
          (asset.isTriaged, asset.sequenceId, asset.perceptualHash.isDefined) shouldBe (false, None, true)
      }

      asImported()
      val sequence = stored(third).sequenceId
      sequence should not be None
      stored(second).sequenceId shouldBe sequence
      testApp.service.curation.queue().map(queued => (queued.sequenceId, queued.members)) shouldBe List((sequence.get, 2))

      val curation = testApp.service.curation
      val all = ids(first, second, third, fourth)
      for (kept <- List(first, second)) {
        val outcome = curation.resolve(ids(kept), all - kept.persistedId, sequenceId = None)
        outcome.recycled shouldBe ids(second, third) - kept.persistedId
        asImported()
        curation.reopen(outcome.undo).restored shouldBe outcome.recycled
        asImported()
      }
      val recycled = curation.recycle(all)
      recycled.recycled shouldBe ids(second, third)
      curation.reopen(recycled.undo): Unit

      library.triageTodos(all).keySet shouldBe ids(second, third)
      library.sortAssets(ids(first, second, fourth)) shouldBe 1
      library.sortMatching(new SearchQuery(params = SearchQuery.TRIAGE_VIEW), None) shouldBe 1
      library.sortAssets(all) shouldBe 0
      asImported()
    }
  }

  test("No road leaves an External asset in the Trash: one is recycled only as it is marked for purging") {

    /**
     * Setup:
     *
     * Three External assets and one of the Library's own, recycled by their IDs, as a whole search, and as a Curation recycling.
     * Then the file of one is taken for gone and its asset is removed, while the database refuses the purge its delete.
     *
     * Assertions:
     *
     * No recycle takes an External asset. The one removed is recycled and marked for purging at once, so it is never in the
     * Trash: a search of the Trash, what a purge or a restore would take, and the stats have the Library's own alone. A restore,
     * a purge, a move and a purge of the whole Trash leave the one removed as it is.
     *
     * Edge cases:
     *
     * At the next start of the server the purge it waits for is queued again, and is done.
     */
    val external = externalAssets(3)
    val archive = external.head.externalFolderId.get
    val mine = own()
    val all = ids(mine :: external*)
    val asImported = external.map(stored)

    library.recycleAssets(all).external shouldBe ids(external*)
    library.restoreRecycledAssets(all) shouldBe RestoreResult(ids(mine), duplicates = Set.empty)
    library.recycleMatching(browse(), None) shouldBe BatchCounts(taken = 1, external = 3)
    library.restoreMatching(new SearchQuery(params = TRASH), None) shouldBe BatchCounts(taken = 1)
    testApp.service.curation.recycle(all).recycled shouldBe ids(mine)
    external.map(stored) shouldBe asImported

    val removed = external.head
    val letGo = refuse("DELETE", "asset", removed.persistedId)
    try {
      library.removeExternalAssets(archive)(ids(removed))(()) shouldBe 1
      val asRemoved = stored(removed)
      (asRemoved.isRecycled, asRemoved.isTriaged, asRemoved.sequenceId) shouldBe (true, false, None)
      def marked = testApp.txManager.asReadOnly(query("SELECT id FROM asset WHERE is_purged = TRUE")).map(_("id").toString)
      marked should contain(removed.persistedId)

      library.idsInTrash(all) shouldBe ids(mine)
      library.search(new SearchQuery(params = TRASH, rpp = 10)).records.map(_.persistedId) shouldBe List(mine.persistedId)
      storedStats(Stats.RECYCLED_ASSETS) shouldBe 1
      library.restoreRecycledAssets(ids(removed)) shouldBe RestoreResult(Set.empty, Set.empty)
      library.moveAssetsToFolder(ids(removed), root).counts shouldBe BatchCounts(taken = 0)
      library.recycleAssets(ids(removed)).counts shouldBe BatchCounts(taken = 0)
      library.purgeSelectedAssets(ids(removed)) shouldBe 0
      library.purgeRecycleBin()
      eventually(isPurged(mine) shouldBe true)
      stored(removed) shouldBe asRemoved
    } finally letGo()

    library.requeuePurgePending()
    eventually(isPurged(removed) shouldBe true)
    external.tail.map(stored) shouldBe asImported.tail
  }

  test("The schema refuses an External asset that is in Triage, in a Sequence, or in the Trash and not marked for purging") {

    /**
     * Setup:
     *
     * An External asset and one of the Library's own, whose rows are written directly, as no service writes them.
     *
     * Assertions:
     *
     * The database refuses to have the External one triaged, in a Sequence, or recycled alone, and to make an asset of the
     * Library's own that is triaged an External one. It takes one that is recycled and marked for purging in one statement.
     *
     * Edge cases:
     *
     * The same writes are taken of the Library's own asset.
     */
    val List(external) = externalAssets(1): @unchecked
    val mine = own()
    def write(asset: Asset, set: String): Unit =
      testApp.txManager.withTransaction(update(s"UPDATE asset SET $set WHERE id = ?", asset.persistedId))

    for (set <- List("is_triaged = TRUE", s"sequence_id = '${UUID.randomUUID}'", "is_recycled = TRUE")) withClue(s"$set: ") {
      an[SQLException] should be thrownBy write(external, set)
      write(mine, set)
    }
    write(mine, "is_recycled = FALSE, sequence_id = NULL")
    an[SQLException] should be thrownBy write(mine, s"external_folder_id = '${external.externalFolderId.get}'")
    write(external, "is_recycled = TRUE, is_purged = TRUE")
  }
}
