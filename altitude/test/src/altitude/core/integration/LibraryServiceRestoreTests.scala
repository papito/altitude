package altitude.core.integration

import altitude.test.StatementCall
import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ empty, include, should, shouldBe }

import altitude.core.*
import altitude.core.models.*
import altitude.core.util.SearchQuery

@DoNotDiscover class LibraryServiceRestoreTests(override val testApp: Altitude) extends IntegrationTestCore with WholeSearches {

  test("A triaged asset recycled with its folder is restored into it") {

    /**
     * Setup:
     *
     * A folder under a parent, a triaged asset moved into it, and the parent deleted, which recycles both folders and the asset;
     * the asset is then restored.
     *
     * Assertions:
     *
     * The asset is live, still triaged and in its folder, and the folder and its parent are out of the Trash.
     */
    val parent: Folder = testApp.service.folder.add("parent")
    val folder: Folder = testApp.service.folder.add(name = "folder", parentId = parent.id)
    val asset: Asset = testContext.persistAsset(isTriaged = true)
    testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), folder.persistedId)
    testApp.service.library.deleteFolderById(parent.persistedId)

    testApp.service.library.restoreRecycledAssets(Set(asset.persistedId))

    val restored = testApp.service.asset.getById(asset.persistedId)
    (restored.folderId, restored.isTriaged, restored.isRecycled) shouldBe (folder.persistedId, true, false)
    List(parent, folder).map(f => testApp.service.folder.getById(f.persistedId).isRecycled) shouldBe List(false, false)
  }

  test("A restore brings a Triaged folder back triaged, and a folder that entered Browse back a folder of Browse") {

    /**
     * Setup:
     *
     * Added in Triage: Trips holding Beach, and Work holding Drafts. A triaged asset is moved into Beach, and another into Drafts
     * and then sorted, which takes Drafts and Work into Browse. Trips and Work are deleted, which recycles the four folders and
     * both assets; both assets are then restored.
     *
     * Assertions:
     *
     * All four folders are out of the Trash with the flag they had: Trips and Beach still triaged, holding the asset that is
     * still triaged, and Drafts and Work folders of Browse, holding the sorted asset. So a restore puts no sorted asset in a
     * Triaged folder.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips", fromTriage = true)
    val beach = folders.add("Beach", trips.id, fromTriage = true)
    val work = folders.add("Work", fromTriage = true)
    val drafts = folders.add("Drafts", work.id, fromTriage = true)
    val List(triaged, sorted) = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    library.moveAssetsToFolder(Set(triaged.persistedId), beach.persistedId)
    library.moveAssetsToFolder(Set(sorted.persistedId), drafts.persistedId)
    library.sortAssets(Set(sorted.persistedId))
    library.deleteFolderById(trips.persistedId)
    library.deleteFolderById(work.persistedId)

    library.restoreRecycledAssets(Set(triaged.persistedId, sorted.persistedId))

    val restored = List(trips, beach, work, drafts).map(folder => folders.getById(folder.persistedId))
    restored.map(_.isRecycled) shouldBe List.fill(4)(false)
    restored.map(_.isTriaged) shouldBe List(true, true, false, false)
    val inBeach = testApp.service.asset.getById(triaged.persistedId)
    (inBeach.folderId, inBeach.isTriaged, inBeach.isRecycled) shouldBe (beach.persistedId, true, false)
    val inDrafts = testApp.service.asset.getById(sorted.persistedId)
    (inDrafts.folderId, inDrafts.isTriaged, inDrafts.isRecycled) shouldBe (drafts.persistedId, false, false)
  }

  test("A move into a folder in the Trash is refused and moves nothing") {

    /**
     * Setup:
     *
     * A folder deleted into the Trash, a triaged asset and a recycled one; both are then moved into the deleted folder, as a
     * stale folder picker or a direct API call would.
     *
     * Assertions:
     *
     * The move is refused (`IllegalOperationException`, `DESTINATION_IN_TRASH`): the triaged asset stays in Triage, the recycled
     * one in the Trash, and the folder stays in the Trash.
     */
    val folder: Folder = testApp.service.folder.add("Deleted")
    testApp.service.library.deleteFolderById(folder.persistedId)
    val triaged: Asset = testContext.persistAsset(isTriaged = true)
    val recycled: Asset = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    val refused = intercept[IllegalOperationException] {
      testApp.service.library.moveAssetsToFolder(Set(triaged.persistedId, recycled.persistedId), folder.persistedId)
    }

    refused.getMessage shouldBe Const.Msg.Err.DESTINATION_IN_TRASH
    val List(stillTriaged, stillRecycled) = List(triaged, recycled).map(asset => testApp.service.asset.getById(asset.persistedId))
    (stillTriaged.isTriaged, stillTriaged.isRecycled) shouldBe (true, false)
    (stillRecycled.isRecycled, stillRecycled.folderId) shouldBe (true, recycled.folderId)
    testApp.service.folder.getById(folder.persistedId).isRecycled shouldBe true
  }

  test("Restore an asset that was imported again") {

    /**
     * Setup:
     *
     * An asset in a folder, imported and recycled, after which a second copy of the same content (the same checksum) is imported.
     *
     * Assertions:
     *
     * Restoring the recycled copy is skipped and reported as a duplicate, and the copy stays in the recycle bin.
     *
     * Edge cases:
     *
     * Importing content whose earlier copy is in the recycle bin is allowed.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    val assetWithFolder = testContext.makeAsset().copy(folderId = folder1.persistedId)
    val dataAsset = testContext.makeAssetWithData(asset = Some(assetWithFolder))
    // The pipeline consumes a staged file, so the second import needs its own copy
    val secondCopy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))
    val persistedAsset: Asset = testApp.service.library.addAsset(dataAsset)

    testApp.service.library.recycleAssets(Set(persistedAsset.persistedId))

    testApp.service.library.addAsset(secondCopy)

    val result = testApp.service.library.restoreRecycledAssets(Set(persistedAsset.persistedId))
    result.restored shouldBe Set.empty
    result.duplicates shouldBe Set(persistedAsset.persistedId)
    (testApp.service.asset.getById(persistedAsset.persistedId): Asset).isRecycled shouldBe true
  }

  test("The trash holds every recycled copy of the same content, and only one of them comes back") {

    /**
     * Setup:
     *
     * An asset imported and recycled, after which a second copy of the same content is imported and recycled too. Both copies are
     * then restored together, and a third copy of the content is imported.
     *
     * Assertions:
     *
     * Both copies are in the recycle bin. Restoring them brings one back and reports the other as a duplicate, which stays in the
     * recycle bin, and importing the content while a copy of it is live is refused as a duplicate.
     */
    val dataAsset = testContext.makeAssetWithData()
    // The pipeline consumes a staged file, so each further import needs its own copy
    val secondCopy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))
    val thirdCopy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))

    val first: Asset = testApp.service.library.addAsset(dataAsset)
    testApp.service.library.recycleAssets(Set(first.persistedId))
    val second: Asset = testApp.service.library.addAsset(secondCopy)
    testApp.service.library.recycleAssets(Set(second.persistedId))

    val copies = Set(first.persistedId, second.persistedId)
    copies.foreach(id => (testApp.service.asset.getById(id): Asset).isRecycled shouldBe true)

    val result = testApp.service.library.restoreRecycledAssets(copies)
    result.restored.size shouldBe 1
    result.duplicates shouldBe copies -- result.restored
    result.duplicates.foreach(id => (testApp.service.asset.getById(id): Asset).isRecycled shouldBe true)

    intercept[DuplicateException](testApp.service.library.addAsset(thirdCopy))
  }

  test("Restore skips an asset whose content is live again and restores the rest") {

    /**
     * Setup:
     *
     * Two assets in a folder, both recycled, after which a second copy of one of them is imported; both are restored together.
     *
     * Assertions:
     *
     * The restore is partial: the asset with no live copy is restored, the other is reported as a duplicate and stays in the
     * recycle bin, and the stats count one recycled and two sorted assets.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")
    val restorable: Asset = testContext.persistAsset(folder = Some(folder1))

    val dataAsset = testContext.makeAssetWithData(asset = Some(testContext.makeAsset(folder = Some(folder1))))
    val secondCopy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))
    val duplicate: Asset = testApp.service.library.addAsset(dataAsset)

    testApp.service.library.recycleAssets(Set(restorable.persistedId, duplicate.persistedId))
    testApp.service.library.addAsset(secondCopy)

    val result = testApp.service.library.restoreRecycledAssets(Set(restorable.persistedId, duplicate.persistedId))

    result.restored shouldBe Set(restorable.persistedId)
    result.duplicates shouldBe Set(duplicate.persistedId)
    (testApp.service.asset.getById(restorable.persistedId): Asset).isRecycled shouldBe false
    (testApp.service.asset.getById(duplicate.persistedId): Asset).isRecycled shouldBe true

    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 1
    // the restored asset and the copy imported again
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 2
  }

  test("A move out of the trash skips an asset whose content is live again, or comes back in the same move") {

    /**
     * Setup:
     *
     * Two assets in a folder, both recycled, after which a second copy of one of them is imported; and two recycled copies of a
     * third content with no live copy. All four are moved into another folder together.
     *
     * Assertions:
     *
     * The move is partial, as a restore is: the asset with no live copy and one of the two copies are moved and restored, the
     * asset whose content is live and the other copy are reported as duplicates and stay in the recycle bin, and the stats count
     * two recycled and three sorted assets.
     *
     * Edge cases:
     *
     * The second of two copies moved together is a duplicate of the first, which this very move makes live.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")
    val folder2: Folder = testApp.service.folder.add("folder2")
    val restorable: Asset = testContext.persistAsset(folder = Some(folder1))

    def withCopy(): (Asset, AssetWithData) = {
      val dataAsset = testContext.makeAssetWithData(asset = Some(testContext.makeAsset(folder = Some(folder1))))
      val copy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))
      (testApp.service.library.addAsset(dataAsset), copy)
    }

    val (duplicate, secondCopy) = withCopy()
    val (copyA, copyB) = withCopy()
    testApp.service.library.recycleAssets(Set(restorable.persistedId, duplicate.persistedId, copyA.persistedId))
    testApp.service.library.addAsset(secondCopy)
    val recycledCopyB: Asset = testApp.service.library.addAsset(copyB)
    testApp.service.library.recycleAssets(Set(recycledCopyB.persistedId))
    val copies = Set(copyA.persistedId, recycledCopyB.persistedId)

    val result = testApp.service.library
      .moveAssetsToFolder(Set(restorable.persistedId, duplicate.persistedId) ++ copies, folder2.persistedId)
      .fromTrash

    result.restored.size shouldBe 2
    result.restored.contains(restorable.persistedId) shouldBe true
    result.duplicates.size shouldBe 2
    result.duplicates.contains(duplicate.persistedId) shouldBe true
    (result.restored ++ result.duplicates).intersect(copies) shouldBe copies
    result.restored.foreach {
      id =>
        val moved: Asset = testApp.service.asset.getById(id)
        moved.isRecycled shouldBe false
        moved.folderId shouldBe folder2.persistedId
    }
    result.duplicates.foreach {
      id =>
        val left: Asset = testApp.service.asset.getById(id)
        left.isRecycled shouldBe true
        left.folderId shouldBe folder1.persistedId
    }

    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 2
    // the two moved, and the copy imported again
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 3
  }

  test("A restore and the moves of a whole search of the Trash leave a duplicate there and count it") {

    /**
     * Setup:
     *
     * Three searches of the Trash, each narrowed by a folder and a Person (`NarrowedSearch`), three assets in each, the content
     * of one of them live again. One more comes to match each search after it is counted. Then the first search's assets are
     * restored, the second's are moved into another folder, and the third's to a new one.
     *
     * Assertions:
     *
     * Each answers three assets taken and one duplicate: the three have left the Trash, the moved ones for the folder, and the
     * asset whose content is live stays in it.
     *
     * Edge cases:
     *
     * Each is refused beside a description, writing nothing. The Exclusion, and the assets that each miss one filter, stay in the
     * Trash as they were (`NarrowedSearch.run`).
     */
    val restored = new NarrowedSearch(inTrash = true)
    val leftByRestore = restored.addDuplicate()
    restored.run(testApp.service.library.restoreMatching) shouldBe BatchCounts(taken = 3, duplicates = 1)
    inTheTrash(restored.matches) shouldBe Set(leftByRestore)

    val library = testApp.service.library
    val destination: Folder = testApp.service.folder.add("destination")
    val moves: List[(String, (SearchQuery, Option[String]) => MoveResult)] = List(
      "a folder" -> (library.moveMatching(_, _, destination.persistedId)),
      "a new folder" -> (library.moveMatchingToNewFolder(_, _, "new", destination.persistedId)._2)
    )
    for ((to, move) <- moves) withClue(s"$to: ") {
      val moved = new NarrowedSearch(inTrash = true)
      val leftByMove = moved.addDuplicate()
      val result = moved.run(move)
      result.counts shouldBe BatchCounts(taken = 3, duplicates = 1)
      inTheTrash(moved.matches) shouldBe Set(leftByMove)
      testApp.service.asset.getIdsInFolders(Set(result.destination.persistedId)) shouldBe moved.matches - leftByMove
    }
  }

  test("Every way out of the Trash puts an asset back in the albums and Locations it was in, those still there") {

    /**
     * Setup:
     *
     * For each way into the Trash and out of it, an asset in a folder of its own, in two albums and two Locations, and a keeper
     * at the root, in the same albums and Locations, that stays live. The ways, in then out: a recycle by ID, then a Restore by
     * ID; a recycle of a whole search, then a Restore of a whole search of the Trash; a delete of the asset's folder, then a move
     * out of the Trash by ID; a recycle by ID, then a move of a whole search of the Trash. Each search is narrowed to the asset's
     * folder, so it leaves the keeper out. While the asset is in the Trash, one album is renamed, and the other album and one
     * Location are deleted.
     *
     * Assertions:
     *
     * In the Trash, every album and Location lists and counts the keeper alone. Out of it, the asset is in the renamed album and
     * the Location left, each listing and counting both assets.
     *
     * Edge cases:
     *
     * A second recycle and Restore of the asset end the same way: nothing kept of the first is left behind to refuse it. The
     * deleted album and Location stay deleted.
     */
    val library = testApp.service.library
    val (albums, locations) = (testApp.service.album, testApp.service.location)

    for ((way, intoTrash, outOfTrash) <- throughTheTrash) withClue(s"$way: ") {
      val folder = testApp.service.folder.add(way)
      val asset = testContext.insertAssetIn(folder)
      val keeper = testContext.insertAsset()
      val both = Set(asset.persistedId, keeper.persistedId)
      val renamed = albums.add(s"$way album").persistedId
      val deletedAlbum = albums.add(s"$way deleted album").persistedId
      val deletedLocation = locations.addLocation(s"$way deleted Location", 38.72, -9.14).persistedId
      val left = locations.addLocation(s"$way Location", 38.72, -9.14).persistedId
      List(renamed, deletedAlbum).foreach(albums.addAssets(_, both))
      List(deletedLocation, left).foreach(locations.addAssets(_, both))
      val ours = Set(renamed, deletedAlbum, deletedLocation, left)

      def listedAndCounted: Map[String, (Set[String], Int)] = {
        val inAlbums = albums.getAll
          .filter(album => ours(album.persistedId))
          .map(album => album.persistedId -> (albums.getAssetIds(album.persistedId), album.numOfAssets))
        val inLocations = locations.getAll
          .filter(location => ours(location.persistedId))
          .map(location => location.persistedId -> (locations.getAssetIds(location.persistedId), location.numOfAssets))
        (inAlbums ++ inLocations).toMap
      }

      intoTrash(asset, folder)
      (inTheTrash(Set(asset.persistedId)), listedAndCounted) shouldBe
        (Set(asset.persistedId), ours.map(_ -> (Set(keeper.persistedId), 1)).toMap)

      albums.rename(renamed, s"$way album renamed")
      albums.deleteById(deletedAlbum)
      locations.deleteById(deletedLocation)
      outOfTrash(asset, folder)
      val back = Map(renamed -> (both, 2), left -> (both, 2))
      (inTheTrash(Set(asset.persistedId)), listedAndCounted) shouldBe (Set.empty, back)

      library.recycleAssets(Set(asset.persistedId))
      library.restoreRecycledAssets(Set(asset.persistedId))
      listedAndCounted shouldBe back
    }
  }

  test("A duplicate left in the Trash by a restore keeps its albums and Locations until it leaves") {

    /**
     * Setup:
     *
     * An asset in an album and a Location, recycled, after which a live copy of its content is added and the asset is restored.
     * Then the copy is recycled, and the asset is restored again.
     *
     * Assertions:
     *
     * The first restore leaves the asset in the Trash as a duplicate, and the album and the Location hold nothing. The second
     * takes it out of the Trash and back into both.
     */
    val library = testApp.service.library
    val asset = testContext.insertAsset()
    val id = asset.persistedId
    val album = testApp.service.album.add("Best").persistedId
    val location = testApp.service.location.addLocation("Lisbon", 38.72, -9.14).persistedId
    testApp.service.album.addAssets(album, Set(id))
    testApp.service.location.addAssets(location, Set(id))
    def members = (testApp.service.album.getAssetIds(album), testApp.service.location.getAssetIds(location))

    library.recycleAssets(Set(id))
    val copy = testContext.insertAsset(testContext.makeAsset().copy(checksum = asset.checksum))

    library.restoreRecycledAssets(Set(id)) shouldBe RestoreResult(restored = Set.empty, duplicates = Set(id))
    members shouldBe (Set.empty, Set.empty)

    library.recycleAssets(Set(copy.persistedId))

    library.restoreRecycledAssets(Set(id)) shouldBe RestoreResult(restored = Set(id), duplicates = Set.empty)
    members shouldBe (Set(id), Set(id))
  }

  /**
   * Each way into the Trash and then out of it of an asset in a folder of its own, by name: a recycle by ID, then a Restore by
   * ID; a recycle of a whole search, then a Restore of a whole search of the Trash; a delete of the folder, then a move out of
   * the Trash by ID; a recycle by ID, then a move of a whole search of the Trash. Each search is narrowed to the folder.
   */
  private def throughTheTrash: List[(String, (Asset, Folder) => Any, (Asset, Folder) => Any)] = {
    val library = testApp.service.library
    val root = RequestContext.getRepository.rootFolderId
    def inFolder(view: Map[String, Any], folder: Folder) = new SearchQuery(params = view, folderIds = Set(folder.persistedId))
    val recycleById = (asset: Asset, _: Folder) => library.recycleAssets(Set(asset.persistedId))
    List(
      ("Restore by ID", recycleById, (asset, _) => library.restoreRecycledAssets(Set(asset.persistedId))),
      (
        "Restore of a whole search",
        (_, folder) => library.recycleMatching(inFolder(BROWSE, folder), None),
        (_, folder) => library.restoreMatching(inFolder(TRASH, folder), None)),
      (
        "Move by ID after a folder delete",
        (_, folder) => library.deleteFolderById(folder.persistedId),
        (asset, _) => library.moveAssetsToFolder(Set(asset.persistedId), root)),
      ("Move of a whole search", recycleById, (_, folder) => library.moveMatching(inFolder(TRASH, folder), None, root))
    )
  }

  test("Every way out of the Trash gives a Person back the cover that the way in moved off, unless it was changed meanwhile") {

    /**
     * Setup:
     *
     * For each way into the Trash and out of it, an asset in a folder of its own with the first Face, and so the cover, of each
     * of two people, and a keeper at the root with a Face of each, which stays live. The second person has a Face on a third
     * asset too, which is made their cover while the asset is in the Trash.
     *
     * Assertions:
     *
     * In the Trash, each person's cover is their Face on the keeper, the best of those left, and each move is kept. Out of it,
     * the first person's cover is their Face on the asset again, the second keeps the one made theirs meanwhile, and no move is
     * kept.
     */
    val people = testApp.service.person
    var vectors = 0
    def faceOf(person: Person, asset: Asset, score: Double): Face = {
      vectors += 1
      testContext.addTestFace(people.getById(person.persistedId), asset, TestContext.unitVector(vectors), detectionScore = score)
    }
    def coverOf(person: Person): Option[String] = people.getById(person.persistedId).coverFaceId

    for ((way, intoTrash, outOfTrash) <- throughTheTrash) withClue(s"$way: ") {
      val folder = testApp.service.folder.add(way)
      val asset = testContext.insertAssetIn(folder)
      val (keeper, third) = (testContext.insertAsset(), testContext.insertAsset())
      val List(back, changed) = List.fill(2)(people.addPerson(Person())): @unchecked
      val covers = List(back, changed).map(faceOf(_, asset, score = 0.9))
      val onKeeper = List(back, changed).map(faceOf(_, keeper, score = 0.8))
      val chosen = faceOf(changed, third, score = 0.7)
      List(back, changed).map(coverOf) shouldBe covers.map(_.id)

      intoTrash(asset, folder)
      List(back, changed).map(coverOf) shouldBe onKeeper.map(_.id)
      coversMovedOf(back, changed) shouldBe List(back, changed)
        .lazyZip(covers)
        .lazyZip(onKeeper)
        .map((person, cover, next) => (person.persistedId, cover.persistedId, next.id))
        .toSet

      people.setFaceAsCover(changed.persistedId, chosen.persistedId)
      outOfTrash(asset, folder)
      (coverOf(back), coverOf(changed), coversMovedOf(back, changed)) shouldBe (covers.head.id, chosen.id, Set.empty)
    }
  }

  test("A restore and the move of the covers off its asset's Faces take turns, in either order, and the cover ends on the asset") {

    /**
     * Setup:
     *
     * For each order, a Person with a Face on each of two assets, their cover on the first, which is recycled with its cover left
     * on it, as it is until its recycle's move of the covers runs. Then a restore of the asset and that move run at once, the
     * second waiting for the first.
     *
     * Assertions:
     *
     * Either way, once both have committed the Person's cover is their Face on the first asset, and no move is kept.
     *
     * Edge cases:
     *
     * With the restore first, the move finds the asset out of the Trash and leaves its cover; with the move first, the restore
     * gives the cover back.
     */
    val (people, library) = (testApp.service.person, testApp.service.library)
    for (restoreFirst <- List(true, false)) withClue(s"Restore first: $restoreFirst: ") {
      val person = people.addPerson(Person())
      val asset = testContext.insertAsset()
      val cover = testContext.addTestFace(person, asset, TestContext.unitVector(1))
      testContext.addTestFace(people.getById(person.persistedId), testContext.insertAsset(), TestContext.unitVector(2))
      recycledHoldingCovers(Set(asset.persistedId))
      people.getById(person.persistedId).coverFaceId shouldBe cover.id

      def restore(): Unit = library.restoreRecycledAssets(Set(asset.persistedId)): Unit
      def move(): Unit = people.moveCoversOffInTrash(Set(asset.persistedId)): Unit
      if (restoreFirst) contend(restore(), move()) else contend(move(), restore())

      (people.getById(person.persistedId).coverFaceId, coversMovedOf(person)) shouldBe (cover.id, Set.empty)
    }
  }

  test(
    "A way out of the Trash waits for the delete of an album or a Location of its asset, and then puts it back in those left") {

    /**
     * Setup:
     *
     * On PostgreSQL, an asset in two albums and at two Locations, recycled. One of the albums, or of the Locations, is deleted,
     * and the restore of the asset, or its move out of the Trash into a folder, waits for the delete to commit.
     *
     * Assertions:
     *
     * The restore or the move goes through, and puts the asset back in the albums and the Locations that are left.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val library = testApp.service.library
    val root = RequestContext.getRepository.rootFolderId
    val waysOut: List[(String, String => Set[String])] = List(
      ("Restore", id => library.restoreRecycledAssets(Set(id)).restored),
      ("Move", id => library.moveAssetsToFolder(Set(id), root).fromTrash.restored))

    for ((way, out) <- waysOut; kind <- List("album", "Location")) withClue(s"$way, $kind: ") {
      val asset = new InAlbumsAndLocations(kind)
      library.recycleAssets(Set(asset.id))

      contend(asset.delete(), out(asset.id) shouldBe Set(asset.id))
      asset.holding shouldBe asset.left
    }
  }

  /** Two recycled copies of one content in a new folder, with no live copy: either may leave the Trash, not both */
  private def recycledCopies(): (Asset, Asset, Folder) = {
    val folder: Folder = testApp.service.folder.add(s"copies-${java.util.UUID.randomUUID()}")
    val first = testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))
    testApp.service.library.recycleAssets(Set(first.persistedId))
    val second = testContext.insertAsset(testContext.makeAsset(folder = Some(folder)).copy(checksum = first.checksum))
    testApp.service.library.recycleAssets(Set(second.persistedId))
    (first, second, folder)
  }

  private def isRecycled(asset: Asset): Boolean = (testApp.service.asset.getById(asset.persistedId): Asset).isRecycled

  test("Two moves out of the trash of copies of one content take turns, and the second leaves its copy") {

    /**
     * Setup:
     *
     * Two recycled copies of one content, each moved into the root folder by its own transaction, the second while the first
     * holds its transaction open.
     *
     * Assertions:
     *
     * The second move waits for the first, then sees the first copy live and leaves its own in the Trash as a duplicate, where on
     * PostgreSQL both would see no live copy and the second fail on `asset_01`.
     */
    val (first, second, _) = recycledCopies()
    val root = RequestContext.getRepository.rootFolderId
    var secondResult: Option[RestoreResult] = None

    contend(
      first = testApp.service.library.moveAssetsToFolder(Set(first.persistedId), root): Unit,
      second = secondResult = Some(testApp.service.library.moveAssetsToFolder(Set(second.persistedId), root).fromTrash)
    )

    secondResult.map(_.duplicates) shouldBe Some(Set(second.persistedId))
    isRecycled(first) shouldBe false
    isRecycled(second) shouldBe true
  }

  test("A restore and a move out of the trash of copies of one content take turns, in either order") {

    /**
     * Setup:
     *
     * Two pairs of recycled copies of one content: a restore of one copy holds its transaction open while a move of the other
     * waits, and a move holds while a restore waits.
     *
     * Assertions:
     *
     * In both orders the second waits for the first, then leaves its copy in the Trash as a duplicate.
     */
    val root = RequestContext.getRepository.rootFolderId

    val (restored, moved, _) = recycledCopies()
    var moveResult: Option[RestoreResult] = None
    contend(
      first = testApp.service.library.restoreRecycledAssets(Set(restored.persistedId)): Unit,
      second = moveResult = Some(testApp.service.library.moveAssetsToFolder(Set(moved.persistedId), root).fromTrash)
    )
    moveResult.map(_.duplicates) shouldBe Some(Set(moved.persistedId))
    isRecycled(restored) shouldBe false

    val (movedFirst, restoredSecond, _) = recycledCopies()
    var restoreResult: Option[RestoreResult] = None
    contend(
      first = testApp.service.library.moveAssetsToFolder(Set(movedFirst.persistedId), root): Unit,
      second = restoreResult = Some(testApp.service.library.restoreRecycledAssets(Set(restoredSecond.persistedId)))
    )
    restoreResult.map(_.duplicates) shouldBe Some(Set(restoredSecond.persistedId))
    isRecycled(movedFirst) shouldBe false
  }

  test("A move out of the Trash and a rename of the account whose assets it moves at once both commit") {

    /**
     * Setup:
     *
     * On PostgreSQL, two assets of a User in the folder "From", recycled, and the folder "To". A third transaction holds "To"
     * while a move of the assets into it waits to write them; then an Admin renames the User, which rewrites the importer records
     * of their assets and waits for those the move holds; then "To" is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Both commit: the assets are out of the Trash in "To", with no recycle stamp, and their importer records have the new name.
     *
     * Edge cases:
     *
     * The move writes each asset's row once, so it share-locks no account that the rename holds (**Lock order**).
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val users = testApp.service.user
    val actor = testContext.persistAdmin()
    val grants = Map(testContext.repository.persistedId -> Permissions.all)
    val owner = users.create(actor.persistedId, testContext.makeUser(), "password 1", grants)
    val (from, to) = (testApp.service.folder.add("From"), testApp.service.folder.add("To"))
    val ids = List.fill(2)(testContext.insertAsset(testContext.makeAsset(user = Some(owner), folder = Some(from))).persistedId)
    testApp.service.library.recycleAssets(ids.toSet)
    val renamed = owner.copy(name = s"Renamed ${altitude.core.util.Util.randomStr(6)}")
    val opened = users.openForEdit(owner.persistedId).state

    whileHolding(query("SELECT id FROM folder WHERE id = ? FOR UPDATE", to.persistedId): Unit)(
      () => testApp.service.library.moveAssetsToFolder(ids.toSet, to.persistedId): Unit,
      () => users.update(actor.persistedId, renamed, grants, opened): Unit
    )

    for (id <- ids) {
      val moved = testApp.service.asset.getById(id)
      (moved.isRecycled, moved.folderId, moved.originalOwner.name) shouldBe (false, to.persistedId, renamed.name)
    }
    testApp.txManager.asReadOnly(testApp.DAO.asset.getRecycledAt(ids.toSet)) shouldBe empty
  }

  test("A copy imported while a move or a restore takes its content out of the trash refuses that operation") {

    /**
     * Setup:
     *
     * A recycled asset, and an import of the same content whose transaction holds its new row uncommitted while a move of the
     * recycled asset into the root folder waits on it; then the same with a restore.
     *
     * Assertions:
     *
     * Neither saw the import's row when it read the live copies, so PostgreSQL refuses its write on `asset_01`: the move and the
     * restore each fail with an `IllegalOperationException` that says to try again, and the recycled asset stays in the Trash.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val root = RequestContext.getRepository.rootFolderId

    def importedDuring(operation: Asset => Any): Unit = {
      val recycled = testContext.insertAsset()
      testApp.service.library.recycleAssets(Set(recycled.persistedId))
      val refused = intercept[IllegalOperationException] {
        contend(
          first = testContext.insertAsset(testContext.makeAsset().copy(checksum = recycled.checksum)): Unit,
          second = operation(recycled): Unit)
      }
      refused.getMessage shouldBe Const.Msg.Err.CONTENT_IMPORTED_MEANWHILE
      isRecycled(recycled) shouldBe true
    }

    importedDuring(asset => testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), root))
    importedDuring(asset => testApp.service.library.restoreRecycledAssets(Set(asset.persistedId)))
  }

  test("A restore that fails restores nothing") {

    /**
     * Setup:
     *
     * One recycled asset in a folder, restored together with an unknown asset ID.
     *
     * Assertions:
     *
     * The restore fails on the unknown ID and restores nothing: the asset stays recycled and the stats are unchanged.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")
    val asset: Asset = testContext.persistAsset(folder = Some(folder1))
    testApp.service.library.recycleAssets(Set(asset.persistedId))

    intercept[NotFoundException] {
      testApp.service.library.restoreRecycledAssets(Set(asset.persistedId, "00000000-0000-0000-0000-000000000000"))
    }

    (testApp.service.asset.getById(asset.persistedId): Asset).isRecycled shouldBe true
    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 1
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 0
  }

  test("Restoring an asset marked for purging restores nothing") {

    /**
     * Setup:
     *
     * One recycled asset in a folder, purged and restored in one transaction so the purge queue cannot delete its row in between.
     *
     * Assertions:
     *
     * The restore reports nothing restored and no duplicate, the row stays recycled, and every stat is back to zero.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")
    val asset: Asset = testContext.persistAsset(folder = Some(folder1))
    testApp.service.library.recycleAssets(Set(asset.persistedId))

    testApp.txManager.withTransaction {
      testApp.service.library.purgeSelectedAssets(Set(asset.persistedId))
      val result = testApp.service.library.restoreRecycledAssets(Set(asset.persistedId))

      result shouldBe RestoreResult(restored = Set.empty, duplicates = Set.empty)
      (testApp.service.asset.getById(asset.persistedId): Asset).isRecycled shouldBe true
    }

    storedStats.values.toSet shouldBe Set(0L)
  }

  test("Restoring an asset into a recycled folder should restore the full ancestor chain") {

    /**
     * Setup:
     *
     * A chain of nested folders A > B > C with an asset in C; deleting A recycles all three folders and the asset.
     *
     * Assertions:
     *
     * Restoring the asset brings back the asset and every folder on its path, not just the immediate one.
     */
    val folderA: Folder = testApp.service.folder.add("A")
    val folderB: Folder = testApp.service.folder.add(name = "B", parentId = folderA.id)
    val folderC: Folder = testApp.service.folder.add(name = "C", parentId = folderB.id)

    val asset: Asset = testContext.persistAsset(folder = Some(folderC))

    testApp.service.library.deleteFolderById(folderA.persistedId)

    (testApp.service.folder.getById(folderA.persistedId): Folder).isRecycled shouldBe true
    (testApp.service.folder.getById(folderB.persistedId): Folder).isRecycled shouldBe true
    (testApp.service.folder.getById(folderC.persistedId): Folder).isRecycled shouldBe true

    testApp.service.library.restoreRecycledAssets(Set(asset.persistedId))

    (testApp.service.folder.getById(folderA.persistedId): Folder).isRecycled shouldBe false
    (testApp.service.folder.getById(folderB.persistedId): Folder).isRecycled shouldBe false
    (testApp.service.folder.getById(folderC.persistedId): Folder).isRecycled shouldBe false

    val restoredAsset: Asset = testApp.service.asset.getById(asset.persistedId)
    restoredAsset.isRecycled shouldBe false
  }

  test("A restore runs as many statements for many assets as for few, and brings each of their folders back once") {

    /**
     * Setup:
     *
     * Two folder trees alike, each a folder that holds two others, deleted with the assets in its three folders: one asset in
     * each folder of the first tree, and four in each of the second. The assets of one tree are restored, then those of the
     * other, and the statements of each restore are counted (`StatementCall`).
     *
     * Assertions:
     *
     * Both restores run the same number of statements, so it grows with the folders and not with the assets. Every asset is live
     * in its folder, every folder is out of the Trash, and the stats count every asset sorted.
     */
    val library = testApp.service.library

    def deletedTree(name: String, assetsInEach: Int): (List[Folder], Set[String]) = {
      val top = testApp.service.folder.add(name)
      val folders = top :: List("left", "right").map(testApp.service.folder.add(_, parentId = top.id))
      val assetIds = folders
        .flatMap(
          folder => List.fill(assetsInEach)(testContext.insertAsset(testContext.makeAsset(folder = Some(folder))).persistedId))
        .toSet
      library.deleteFolderById(top.persistedId)
      inTheTrash(assetIds) shouldBe assetIds
      (folders, assetIds)
    }

    def statementsOfRestoring(assetIds: Set[String]): Int =
      testApp.txManager.withTransaction {
        StatementCall
          .during(library.restoreRecycledAssets(assetIds) shouldBe RestoreResult(restored = assetIds, duplicates = Set.empty))
          .count(_.isRun)
      }

    val (fewFolders, few) = deletedTree("few", assetsInEach = 1)
    val (manyFolders, many) = deletedTree("many", assetsInEach = 4)

    statementsOfRestoring(many) shouldBe statementsOfRestoring(few)

    inTheTrash(few ++ many) shouldBe Set.empty
    val restoredFolders = (fewFolders ++ manyFolders).map(folder => testApp.service.folder.getById(folder.persistedId))
    restoredFolders.filter(_.isRecycled) shouldBe Nil
    restoredFolders.map(folder => testApp.service.asset.getIdsInFolders(Set(folder.persistedId)).size) shouldBe
      List(1, 1, 1, 4, 4, 4)
    val stats = testApp.service.stats.getStats
    (stats.getStatValue(Stats.RECYCLED_ASSETS), stats.getStatValue(Stats.SORTED_ASSETS)) shouldBe (0, 15)
  }

  test("A restore brings a triage-origin asset back to triage and a sorted one back sorted, each counted where it came from") {

    /**
     * Setup:
     *
     * One asset in triage (no folder) and one in a folder, both recycled, then restored one at a time: the triaged one first.
     *
     * Assertions:
     *
     * The triaged asset keeps its triage flag while recycled, and comes back to triage, still with no folder. Recycling both
     * takes them out of the triage and sorted counts and into the recycled count. Restoring the triaged one puts it back in the
     * triage count alone, and restoring the sorted one then puts it back in the sorted count alone.
     *
     * Edge cases:
     *
     * The sorted count stays at zero through the triaged asset's restore, and the triage count does not move with the sorted
     * one's.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")
    val triaged: Asset = testContext.persistAsset(isTriaged = true)
    val sorted: Asset = testContext.persistAsset(folder = Some(folder1))
    (testApp.service.asset.getById(triaged.persistedId): Asset).isTriaged shouldBe true

    def counts: (Long, Long, Long) = {
      val stats = testApp.service.stats.getStats
      (
        stats.getStatValue(Stats.RECYCLED_ASSETS),
        stats.getStatValue(Stats.TRIAGE_ASSETS),
        stats.getStatValue(Stats.SORTED_ASSETS)
      )
    }

    testApp.service.library.recycleAssets(Set(triaged.persistedId, sorted.persistedId))

    val recycled: Asset = testApp.service.asset.getById(triaged.persistedId)
    recycled.isRecycled shouldBe true
    recycled.isTriaged shouldBe true
    counts shouldBe (2, 0, 0)

    testApp.service.library.restoreRecycledAssets(Set(triaged.persistedId))

    val restored: Asset = testApp.service.asset.getById(triaged.persistedId)
    restored.isRecycled shouldBe false
    restored.isTriaged shouldBe true
    restored.folderId shouldBe empty
    counts shouldBe (1, 1, 0)

    testApp.service.library.restoreRecycledAssets(Set(sorted.persistedId))

    counts shouldBe (0, 1, 1)
  }
}
