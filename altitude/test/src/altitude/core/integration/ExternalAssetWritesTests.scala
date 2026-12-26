package altitude.core.integration

import altitude.test.TestContext
import java.sql.SQLException
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.models.Asset
import altitude.core.models.BatchCounts
import altitude.core.models.FieldType
import altitude.core.models.Folder
import altitude.core.models.Person
import altitude.core.models.RestoreResult
import altitude.core.models.Stats
import altitude.core.models.UserMetadataField
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.Query
import altitude.core.util.SearchQuery

/**
 * What a user's writes do to External assets. Moving, recycling and renaming leave them as they are, since their directory
 * determines where they are, whether they exist and what they are called. What the Library itself holds for one changes as for
 * any asset. No operation puts one in Triage, in a Sequence or in the Trash, which the reads of those rely on.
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
  // Every row, as no read by ID finds a Recoverable asset
  private def stored(asset: Asset): Asset = assets.queryAll(new Query().add(FieldConst.ID -> asset.persistedId)).records.head
  private def rows: Map[String, List[String]] = testContext.rowsOf(testContext.repository)

  /** An asset whose original the Library keeps, sorted unless it is triaged */
  private def own(folder: Option[Folder] = None, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(testContext.makeAsset(user = Some(admin), folder = folder, isTriaged = isTriaged))

  /** The `count` External assets of a new External folder, in a folder below the top one */
  private def externalAssets(count: Int): List[Asset] = {
    val paths = numbered(1 to count, in = "2026/")
    val archive = withImages(directory(), paths)
    paths.toList.map(assetAt(archive, _))
  }

  /** Everything a user may have given the asset, besides its row: its albums, Locations, values and Faces */
  private def heldOf(asset: Asset): (Asset, Map[String, Set[String]]) = (stored(asset), workOf(asset.persistedId))

  private def browse(exceptIds: Set[String] = Set.empty, totalCap: Int = 10000): SearchQuery =
    new SearchQuery(params = SearchQuery.repositoryView(withTriaged = true), exceptIds = exceptIds, totalCap = totalCap)

  private def movedInto(folder: Folder, moved: Set[String], external: Set[String]) =
    (folder, moved, RestoreResult(Set.empty, duplicates = Set.empty), external)

  test("Moving a selection moves stored assets and reports External assets left in place") {

    /**
     * Setup:
     *
     * Two External assets, one with everything the Library can hold for an asset, and three of the Library's own: one sorted, one
     * triaged and one in the Trash. All five are selected and moved to the folder "Trips", along with an ID that no asset has.
     * Then only the two External ones are moved, and then one of them with the Library's own sorted asset, already in "Trips".
     *
     * Assertions:
     *
     * The first move takes the three and reports the two External ones as left. They are unchanged, in the folder that mirrors
     * their directory. The second moves nothing, changes no row and reports the two. The third takes the Library's own asset and
     * reports the External one.
     *
     * Edge cases:
     *
     * A move limited to assets in the Trash, or to those outside it, also leaves the External ones. The stats count every asset
     * where it is.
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
    toldOf(library.moveAssetsToFolder(external, trips.persistedId)) shouldBe movedInto(trips, moved = Set.empty, external)
    rows shouldBe settled
    toldOf(library.moveAssetsToFolder(ids(worked, sorted), trips.persistedId)) shouldBe
      movedInto(trips, ids(sorted), ids(worked))
  }

  test("Recycling a selection recycles stored assets and reports External assets left in place") {

    /**
     * Setup:
     *
     * Two External assets, one with everything the Library can hold for an asset, and two of the Library's own: one in an album
     * and one in the Trash. The four are recycled, along with an ID that no asset has, and then only the two External ones.
     *
     * Assertions:
     *
     * The first recycle takes only the Library's own asset that is not in the Trash, and reports the two External ones as left.
     * They keep their albums, their Locations and their Faces, which count for their people as before. The second recycles
     * nothing: it reports the two it left, but no recycled asset and no time, and changes no row.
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
    (heldOf(worked), heldOf(plain)) shouldBe (heldBefore, before.last)
    albums.getAssetIds(album.persistedId) shouldBe ids(worked)
    counted shouldBe countedBefore
    testApp.service.asset.getIdsInTrash(ids(worked, plain, kept, recycled)) shouldBe ids(kept, recycled)

    val settled = rows
    val nothing = library.recycleAssets(ids(worked, plain))
    (nothing.recycled, nothing.recycledAt) shouldBe (Set.empty, None)
    nothing.external shouldBe ids(worked, plain)
    rows shouldBe settled
  }

  test("Moving or recycling a whole search leaves External assets in place and counts only affected assets in the confirmation") {

    /**
     * Setup:
     *
     * Three External assets and three of the Library's own, one of them in Triage. The search is the whole of Browse with the
     * triaged assets shown, its total capped at one, with an External asset and one of the Library's own as Exclusions. It is
     * counted for a move or a recycle, moved to the folder "Trips", and recycled.
     *
     * Assertions:
     *
     * The count is exact: the two assets of the Library's own that each operation then takes, and the two External ones it
     * leaves. The Exclusions are in neither number. The search itself matches four.
     *
     * Edge cases:
     *
     * A search of only the External folder counts nothing to take. Moving or recycling it changes no row.
     */
    val external = externalAssets(3)
    val List(first, second, excluded) = List(own(), own(isTriaged = true), own()): @unchecked
    val search = browse(ids(external.head, excluded), totalCap = 1)
    val before = (external :+ excluded).map(stored)
    val trips = folders.add("Trips")

    testApp.service.librarySearch.count(search) shouldBe 4
    testApp.service.librarySearch.countManaged(search) shouldBe BatchCounts(taken = 2, external = 2)
    toldOf(library.moveMatching(search, None, trips.persistedId)) shouldBe
      movedInto(trips, ids(first, second), ids(external.tail*))
    testApp.service.librarySearch.countManaged(search) shouldBe BatchCounts(taken = 2, external = 2)
    library.recycleMatching(search, None).counts shouldBe BatchCounts(taken = 2, external = 2)
    testApp.service.librarySearch.countManaged(search) shouldBe BatchCounts(taken = 0, external = 2)
    (external :+ excluded).map(stored) shouldBe before

    val archive = new SearchQuery(params = BROWSE, folderIds = Set(folders.getAncestors(external.head.folderId).head.persistedId))
    val settled = rows
    testApp.service.librarySearch.countManaged(archive) shouldBe BatchCounts(taken = 0, external = 3)
    library.moveMatching(archive, None, trips.persistedId).counts shouldBe BatchCounts(taken = 0, external = 3)
    library.recycleMatching(archive, None).counts shouldBe BatchCounts(taken = 0, external = 3)
    rows shouldBe settled
  }

  test("Moving only External assets to a new folder leaves the folder tree unchanged") {

    /**
     * Setup:
     *
     * Two External assets, the Triaged folder "Drafts", and the folder "Gone" in the Trash. The assets are moved to a new folder,
     * by their IDs and as a search of their External folder, under a free name, as "Drafts", which the move would adopt, or as
     * "Gone", which it would restore.
     *
     * Assertions:
     *
     * Each is refused, saying that there is nothing to move, and changes no row: no folder has the free name, Drafts is still
     * triaged and Gone is still in the Trash.
     *
     * Edge cases:
     *
     * With one of the Library's own assets among them, the folder is created for that one, and the External ones are counted.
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
    toldOf(moved) shouldBe movedInto(added.row, ids(mine), ids(external*))
    stored(mine).folderId shouldBe added.row.persistedId
  }

  test("Renaming works for stored assets and is refused for External assets") {

    /**
     * Setup:
     *
     * An External asset, and an asset of the Library's own.
     *
     * Assertions:
     *
     * Renaming the External one, even to its current name, is refused with the message for any write to an External folder, and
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

  test("Updating Library metadata on an External asset leaves its original unchanged") {

    /**
     * Setup:
     *
     * Two External assets of one External folder, with one asset of the Library's own. The first has a Face of a nameless Person
     * and one of Ada; the Library's own also has a Face of Ada.
     *
     * Assertions:
     *
     * The assets are put in an album and in a Location and taken out, by their IDs and as a whole search, and each count includes
     * the External ones. A metadata value is added, changed and deleted.
     *
     * The nameless Person is named, their Face is moved to Ada, and then to a new named Person; another Face is removed, and a
     * Face is made the cover. Each Person is left with the right count.
     *
     * Every file and directory of the External folder is as it was, and the assets' rows keep their folder and name.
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
          () => (albums.addAssets(album, all).assetIds, locations.addAssets(lisbon, all).assetIds),
          () => (albums.removeAssets(album, all).assetIds, locations.removeAssets(lisbon, all).assetIds)),
        (
          () => (albums.addMatching(album, browse(), None).assetIds, locations.addMatching(lisbon, browse(), None).assetIds),
          () => (albums.removeMatching(album, browse(), None).assetIds, locations.removeMatching(lisbon, browse(), None).assetIds)
        )
      )
    ) {
      add() shouldBe (all, all)
      members shouldBe (all, all)
      remove() shouldBe (all, all)
      members shouldBe (Set.empty, Set.empty)
    }
    albums.addMatchingToNewAlbum("All", browse(), None).assetIds.size shouldBe 3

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

  test("No operation puts an External asset in Triage or a Sequence") {

    /**
     * Setup:
     *
     * A directory with the first frame of a burst, imported by its scan. The next two frames are uploaded to Triage, and then a
     * fourth is put in the directory and scanned. All the frames are undated and the Scene models run, so each would pair with
     * any other that is in Triage.
     *
     * Assertions:
     *
     * On import, an External asset is sorted and in no Sequence, whether the rest of its burst comes later or is already in a
     * Sequence in Triage. That Sequence has only the two uploaded frames.
     *
     * Sorting the four takes only the two uploaded, both by ID and as a whole search of Triage, which does not match the External
     * ones. A Curation set that names all four, resolved keeping an External one, then keeping one of the Library's own, and
     * recycled whole, recycles only the Library's own frames, and its Undo brings those back. The External assets stay as they
     * were imported throughout.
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

      testApp.service.triage.triageTodos(all).keySet shouldBe ids(second, third)
      testApp.service.triage.sortAssets(ids(first, second, fourth)).numOfAssets shouldBe 1
      testApp.service.triage.sortMatching(new SearchQuery(params = SearchQuery.TRIAGE_VIEW), None).numOfAssets shouldBe 1
      testApp.service.triage.sortAssets(all).numOfAssets shouldBe 0
      asImported()
    }
  }

  test("Recycling an External asset requires marking it for purge in the same operation") {

    /**
     * Setup:
     *
     * Three External assets and one of the Library's own, recycled by their IDs, as a whole search, and as a Curation recycling.
     * Then the file of one is treated as gone and its asset is removed.
     *
     * Assertions:
     *
     * No recycle takes an External asset. The one removed is recycled and marked for purging at once, as a Recoverable asset, so
     * it is never in the Trash: a search of the Trash, what a purge or a restore would take, and the stats include only the
     * Library's own. A restore does not find it, and a move, a recycle, a purge and a purge of the whole Trash leave it as it is.
     */
    val external = externalAssets(3)
    val archive = external.head.externalFolderId.get
    val mine = own()
    val all = ids(mine :: external*)
    val asImported = external.map(stored)

    library.recycleAssets(all).external shouldBe ids(external*)
    library.restoreRecycledAssets(all) shouldBe RestoreResult(ids(mine), duplicates = Set.empty)
    library.recycleMatching(browse(), None).counts shouldBe BatchCounts(taken = 1, external = 3)
    library.restoreMatching(new SearchQuery(params = TRASH), None) shouldBe BatchCounts(taken = 1)
    testApp.service.curation.recycle(all).recycled shouldBe ids(mine)
    external.map(stored) shouldBe asImported

    val removed = external.head
    testApp.service.externalAsset.removeExternalAssets(archive)(ids(removed))(_ => ()) shouldBe 1
    val asRemoved = stored(removed)
    (asRemoved.isRecycled, asRemoved.isTriaged, asRemoved.sequenceId) shouldBe (true, false, None)
    def marked = testApp.txManager.asReadOnly(query("SELECT id FROM asset WHERE is_purged = TRUE")).map(_("id").toString)
    marked should contain(removed.persistedId)
    keptOf(removed.persistedId).isRecoverable shouldBe true

    testApp.service.asset.getIdsInTrash(all) shouldBe ids(mine)
    testApp.service.librarySearch.search(new SearchQuery(params = TRASH, rpp = 10)).records.map(_.persistedId) shouldBe List(
      mine.persistedId)
    storedStats(Stats.RECYCLED_ASSETS) shouldBe 1
    a[NotFoundException] should be thrownBy library.restoreRecycledAssets(ids(removed))
    library.moveAssetsToFolder(ids(removed), root).counts shouldBe BatchCounts(taken = 0)
    library.recycleAssets(ids(removed)).counts shouldBe BatchCounts(taken = 0)
    testApp.service.purge.purgeSelectedAssets(ids(removed)) shouldBe 0
    testApp.service.purge.purgeRecycleBin()
    eventually(isPurged(mine) shouldBe true)
    stored(removed) shouldBe asRemoved
    external.tail.map(stored) shouldBe asImported.tail
  }

  test("The schema rejects External assets in Triage, in a Sequence or in Trash without a purge mark") {

    /**
     * Setup:
     *
     * An External asset and one of the Library's own, whose rows are written directly, as no service writes them.
     *
     * Assertions:
     *
     * The database refuses to triage the External one, put it in a Sequence, or recycle it without a purge mark, and to make a
     * triaged asset of the Library's own External. It accepts recycling an External one and marking it for purging in one
     * statement.
     *
     * Edge cases:
     *
     * The same writes are accepted for the Library's own asset.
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
