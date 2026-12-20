package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.StatementCall
import altitude.test.TestContext
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.{ contain, empty, include, should, shouldBe }
import org.scalatest.time.{ Millis, Seconds, Span }

import scala.concurrent.duration.DurationInt

import altitude.core.*
import altitude.core.dao.AssetDao
import altitude.core.models.*
import altitude.core.service.EditRenderService
import altitude.core.util.Query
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

  /** An image saved by `TestContext.editKeepingOriginal` and its Kept original, their IDs in the order `inOrder` asks for */
  private def editedInOrder(folder: Option[Folder] = None)(inOrder: (String, String) => Boolean): (String, String) =
    Iterator
      .continually(testContext.persistAsset(folder = folder).persistedId)
      .map(image => (image, testContext.editKeepingOriginal(image)))
      .take(20)
      .find(inOrder.tupled)
      .getOrElse(fail("No edited image whose ID and its Kept original's are in that order"))

  /** The asset's edit version, its Edit, whether that is edited, and the Kept original it names */
  private def editOf(assetId: String): (Int, EditRecipe, Boolean, Option[String]) = {
    val state = testApp.service.assetEdit.get(assetId)
    (state.editVersion, state.recipe, state.edited, testContext.keptOriginalOf(assetId))
  }

  /** [[editOf]] an asset saved once, after a restore of its Kept original */
  private val reverted: (Int, EditRecipe, Boolean, Option[String]) = (2, EditRecipe.Identity, false, None)

  /** None once the asset's row is deleted */
  private def standingOf(assetId: String): Option[AssetDao.Standing] =
    testApp.txManager.asReadOnly(testApp.DAO.asset.standingOf(Set(assetId))).get(assetId)

  private val purgedOrGone = List(Some(AssetDao.Standing.Purging), None)

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(100, Millis)))(f)

  test("Restoring a Kept original reverts its live asset in place") {

    /**
     * Setup:
     *
     * A still image imported into a folder, put in an album and at a Location, with a Face of a Person, its Edit saved with half
     * its width cropped and rendered, which keeps its original in the Trash. The Kept original is then restored, and the Edit
     * rendered again. Queued renders wait an hour, so none races the test's own.
     *
     * Assertions:
     *
     * The restore counts the Kept original restored. The image is the same asset, live, in its folder, album and Location, with
     * its Face. Its Edit is the identity as edit version 2, not edited, of the original's size and naming no Kept original. Once
     * rendered, it shows its original (revision 0) and its edited images are gone. The purge queue deletes the Kept original,
     * and the stats are as before the save: nothing of the image is left in the Trash.
     */
    val renders = testApp.service.editRender
    renders.debounce = 1.hour
    try {
      val folder = testApp.service.folder.add("Edited")
      val image = testContext.persistAsset(folder = Some(folder))
      val id = image.persistedId
      val (album, _) = testApp.service.album.addAssetsToNewAlbum("Album", Set(id))
      val location = testApp.service.location.addLocation("Place", 1, 2)
      testApp.service.location.addAssets(location.persistedId, Set(id))
      val person = testApp.service.person.addPerson(Person(name = Some("Ada")))
      val face = testContext.addTestFace(person, image, TestContext.unitVector(1))
      val before = storedStats
      val halfCrop = EditRecipe.Identity.copy(crop = Some(EditCrop(0, 0, 0.5, 1)), aspect = "free", cropFitted = false)
      val kept = testContext.editKeepingOriginal(id, halfCrop)
      renders.render(id) shouldBe EditRenderService.Outcome.Rendered(1, 1)
      def editedImages: List[String] = List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)
        .filter(kind => Files.exists(testApp.service.fileStore.editedImagePath(id, kind)))
      editedImages shouldBe List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)

      testApp.service.library.restoreRecycledAssets(Set(kept)) shouldBe
        RestoreResult(restored = Set(kept), duplicates = Set.empty)

      val restored = testApp.service.asset.getById(id)
      (restored.isRecycled, restored.folderId) shouldBe (false, folder.persistedId)
      testApp.service.album.getAlbumsOfAsset(id).map(_.persistedId) shouldBe List(album.persistedId)
      testApp.service.location.getLocationsOfAsset(id).map(_.persistedId) shouldBe List(location.persistedId)
      testApp.service.person.getAssetFacesWithPeople(id).map(_._1.persistedId) shouldBe List(face.persistedId)
      editOf(id) shouldBe reverted
      val state = testApp.service.assetEdit.get(id)
      (state.width, state.height) shouldBe (Some(image.width), Some(image.height))

      renders.render(id) shouldBe EditRenderService.Outcome.Original(2)
      testApp.service.asset.getById(id).editRev shouldBe 0
      editedImages shouldBe Nil
      eventually(standingOf(kept) shouldBe None)
      storedStats shouldBe before
    } finally renders.debounce = EditRenderService.DEBOUNCE
  }

  test("A restore of a Kept original whose image is in the Trash, purged, in the Trash as a duplicate, or reverted") {

    /**
     * Setup:
     *
     * For each case, a still image imported into a folder and saved with Exposure +0.4, which keeps its original in the Trash,
     * and then recycled: left in the Trash; purged, through to the purge queue's delete of its row, which links its Kept original
     * to no Edit; left in the Trash while its content is imported again as a live asset; or reverted to its original (Revert to
     * original) before it is recycled. Its Kept original is then restored.
     *
     * Assertions:
     *
     * In the Trash: the Kept original is counted restored and is purged, and the image comes out of the Trash with it, named
     * apart, live in its folder, its Edit the identity as edit version 2, not edited and naming no Kept original, and queued to
     * render. Purged: the Kept original is counted restored, a plain live asset in the folder. Imported again: nothing is
     * restored, the Kept original is named among the duplicates, and both stay in the Trash, the image still edited and naming
     * it. Reverted: as in the Trash, but the Edit stays at edit version 2 and no render is queued, as it changes no pixel.
     */
    val library = testApp.service.library
    val folder = testApp.service.folder.add("Edited")

    def isLiveInFolder(assetId: String): Unit = {
      val asset = testApp.service.asset.getById(assetId)
      (asset.isRecycled, asset.folderId) shouldBe (false, folder.persistedId)
    }

    def recycle(image: Asset): Unit = library.recycleAssets(Set(image.persistedId)): Unit

    def outOfTheTrash(image: String, kept: String, answer: (RestoreResult, Boolean), rendered: Boolean): Unit = {
      answer shouldBe (RestoreResult(restored = Set(kept), duplicates = Set.empty, editedTaken = Set(image)), rendered)
      purgedOrGone should contain(standingOf(kept))
      isLiveInFolder(image)
      editOf(image) shouldBe reverted
    }

    // Each case's last step is the recycle, or follows it; the answer is the restore's, with whether it queued the image's render
    val cases: List[(String, (Asset, AssetWithData) => Unit, (String, String, (RestoreResult, Boolean)) => Unit)] = List(
      ("in the Trash", (image, _) => recycle(image), outOfTheTrash(_, _, _, rendered = true)),
      (
        "purged",
        (image, _) => {
          recycle(image)
          library.purgeSelectedAssets(Set(image.persistedId)) shouldBe 1
          eventually(standingOf(image.persistedId) shouldBe None)
        },
        (_, kept, answer) => {
          answer shouldBe (RestoreResult(restored = Set(kept), duplicates = Set.empty), false)
          standingOf(kept) shouldBe Some(AssetDao.Standing.Live)
          isLiveInFolder(kept)
        }),
      (
        "imported again",
        (image, again) => {
          recycle(image)
          library.addAsset(again): Unit
        },
        (image, kept, answer) => {
          answer shouldBe (RestoreResult(restored = Set.empty, duplicates = Set(kept)), false)
          inTheTrash(Set(image, kept)) shouldBe Set(image, kept)
          (testApp.service.assetEdit.get(image).edited, testContext.keptOriginalOf(image)) shouldBe (true, Some(kept))
        }),
      (
        "reverted",
        (image, _) => {
          testApp.service.assetEdit.save(image.persistedId, 1, EditRecipe.Identity, testContext.user): Unit
          recycle(image)
        },
        outOfTheTrash(_, _, _, rendered = false))
    )

    for ((name, prepared, check) <- cases) withClue(s"$name: ") {
      val data = testContext.makeAssetWithData(asset = Some(testContext.makeAsset(folder = Some(folder))))
      // The pipeline consumes a staged file, so an import of the content again needs its own copy
      val again = data.copy(path = testApp.service.staging.stageCopy(data.path))
      val image = library.addAsset(data)
      val kept = testContext.editKeepingOriginal(image.persistedId)
      prepared(image, again)
      val queued = s"Render of the Edit of asset [${image.persistedId}] queued"
      val answer = LoggedLine.capturing {
        lines => (library.restoreRecycledAssets(Set(kept)), lines().exists(_.message.startsWith(queued)))
      }
      check(image.persistedId, kept, answer)
    }
  }

  test("A restore of many Kept originals runs as many statements as a restore of few") {

    /**
     * Setup:
     *
     * One still image, and then three, imported and each saved with Exposure +0.4, which keeps its original in the Trash. The
     * Kept original of the one is restored, then those of the three, and the statements of each restore are counted
     * (`StatementCall`).
     *
     * Assertions:
     *
     * Both restores run the same number of statements, and each counts its Kept originals restored. Each image's Edit is the
     * identity as edit version 2, not edited and naming no Kept original, and each Kept original is purged.
     *
     * Edge cases:
     *
     * Of each restore's statements, one reads assets locked in ID order: the Kept originals with their images, in one pass. The
     * Restore dialog's count over the search of the Trash (`countKeptOriginals`) is 4 before the restores, and 0 after them.
     */
    def editedImages(count: Int): Map[String, String] =
      List.fill(count)(testContext.persistAsset().persistedId).map(image => image -> testContext.editKeepingOriginal(image)).toMap

    val lockingAssets = """(?s).*\bFROM asset\s+WHERE.*\bORDER BY id\b.*""".r

    /** How many statements the restore runs, and how many of them lock assets */
    def statementsOfRestoring(kept: Set[String]): (Int, Int) =
      testApp.txManager.withTransaction {
        val restored = RestoreResult(restored = kept, duplicates = Set.empty)
        val run = StatementCall.during(testApp.service.library.restoreRecycledAssets(kept) shouldBe restored).filter(_.isRun)
        (run.size, run.count(call => lockingAssets.matches(call.sql)))
      }

    val few = editedImages(1)
    val many = editedImages(3)
    val trash = new SearchQuery(params = TRASH)
    testApp.service.library.countKeptOriginals(trash) shouldBe 4

    val (statements, locks) = statementsOfRestoring(many.values.toSet)
    statementsOfRestoring(few.values.toSet) shouldBe (statements, locks)
    locks shouldBe 1
    testApp.service.library.countKeptOriginals(trash) shouldBe 0

    for ((image, kept) <- few ++ many) withClue(s"[$image]: ") {
      editOf(image) shouldBe reverted
      purgedOrGone should contain(standingOf(kept))
    }
  }

  test("A restore of a Kept original and a purge of the whole Trash at once both end") {

    /**
     * Setup:
     *
     * On PostgreSQL, a still image of a lower ID than its Kept original, saved with Exposure +0.4 and then recycled, so both are
     * in the Trash. A third transaction holds the Kept original while a restore of it waits there; then a purge of the whole
     * Trash waits for the image; then the Kept original is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Both end: the restore counts the Kept original restored, the image is out of the Trash, named apart, with its Edit
     * reverted, and the Kept original is purged.
     *
     * Edge cases:
     *
     * The restore locks the image with the Kept original, in one pass in ID order as the purge does. Locked in two passes, the
     * Kept original first, the restore would hold it while it waits for the image that the purge holds, and the purge would wait
     * for the Kept original.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val library = testApp.service.library
    val (image, kept) = editedInOrder()((image, kept) => image < kept)
    library.recycleAssets(Set(image))
    val restored = new AtomicReference[Option[RestoreResult]](None)

    whileHolding(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", kept): Unit)(
      () => restored.set(Some(library.restoreRecycledAssets(Set(kept)))),
      () => library.purgeRecycleBin()
    )

    restored.get shouldBe Some(RestoreResult(restored = Set(kept), duplicates = Set.empty, editedTaken = Set(image)))
    testApp.service.asset.getById(image).isRecycled shouldBe false
    editOf(image) shouldBe reverted
    eventually(standingOf(kept) shouldBe None)
  }

  test("A move out of the Trash leaves a Kept original there, named among the duplicates") {

    /**
     * Setup:
     *
     * For each case, a still image imported into a folder and saved with Exposure +0.4, which keeps its original in the Trash
     * under a lower ID than the image's. Then, as picked assets dropped on another folder: the Kept original, its image live; the
     * Kept original alone, its image recycled; and both, the image recycled.
     *
     * Assertions:
     *
     * Each move names the Kept original among the duplicates, and moves and restores the image where it is moved, and nothing
     * else. The Kept original stays in the Trash, in its folder, named by the image's Edit; an image not moved stays as it was.
     *
     * Edge cases:
     *
     * With its image recycled, the Kept original's content is live nowhere, and moved with its image it comes first in the ID
     * order that a move takes assets out of the Trash in.
     */
    val library = testApp.service.library
    val folder = testApp.service.folder.add("Edited")
    val destination = testApp.service.folder.add("Moved into")

    for ((name, isRecycled, withImage) <- List(
        ("its image live", false, false),
        ("its image recycled, moved alone", true, false),
        ("its image recycled, both moved", true, true)
      )) withClue(s"$name: ") {
      val (image, kept) = editedInOrder(Some(folder))((image, kept) => kept < image)
      if isRecycled then library.recycleAssets(Set(image))
      val moved = if withImage then Set(image) else Set.empty[String]

      library.moveAssetsToFolder(moved + kept, destination.persistedId) shouldBe
        MoveResult(destination, moved = moved, fromTrash = RestoreResult(restored = moved, duplicates = Set(kept)))

      val keptRow = testApp.service.asset.getById(kept)
      (keptRow.isRecycled, keptRow.folderId, testContext.keptOriginalOf(image)) shouldBe (true, folder.persistedId, Some(kept))
      val imageRow = testApp.service.asset.getById(image)
      (imageRow.isRecycled, imageRow.folderId) shouldBe
        (isRecycled && !withImage, if withImage then destination.persistedId else folder.persistedId)
    }
  }
}
