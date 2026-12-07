package altitude.core.integration

import altitude.test.TestContext
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.models.*
import altitude.core.util.Query

@DoNotDiscover class LibraryServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  test("Folder filtering") {

    /**
     * Setup:
     *
     * Top-level folder1 and folder2, folder2_1 under folder2, and two assets in each.
     *
     * Assertions:
     *
     * A folder filter matches the assets of the folder and of all of its descendants: two for each leaf folder, four for the
     * parent.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    val folder2: Folder = testApp.service.folder.add("folder2")

    val folder2_1: Folder = testApp.service.folder.add(name = "folder2_1", parentId = folder2.id)

    (1 to 2).foreach {
      n =>
        testContext.persistAsset(folder = Some(folder1))
        testContext.persistAsset(folder = Some(folder2))
        testContext.persistAsset(folder = Some(folder2_1))
    }

    testApp.service.library
      .query(
        new Query(Map(FieldConst.Asset.FOLDER_ID -> folder1.persistedId))
      )
      .records
      .length shouldBe 2

    testApp.service.library
      .query(
        new Query(Map(FieldConst.Asset.FOLDER_ID -> folder2_1.persistedId))
      )
      .records
      .length shouldBe 2

    testApp.service.library
      .query(
        new Query(Map(FieldConst.Asset.FOLDER_ID -> folder2.persistedId))
      )
      .records
      .length shouldBe 4
  }

  test("Move assets between folders") {

    /**
     * Setup:
     *
     * Three folders with three assets in each; all nine assets are moved into the last folder.
     *
     * Assertions:
     *
     * Every one of the nine assets ends up in the last folder.
     *
     * Edge cases:
     *
     * The selection includes the three assets already in the destination folder.
     */
    val folders = (1 to 3).map(n => testApp.service.folder.add(s"folder$n"))

    val assets = folders.flatMap(folder => (1 to 3).map(_ => testContext.persistAsset(folder = Some(folder)))).toList

    testApp.service.library.moveAssetsToFolder(assets.map(_.persistedId).toSet, folders.last.persistedId)

    for (asset <- assets) {
      testApp.service.asset.getById(asset.persistedId).folderId shouldBe folders.last.persistedId
    }
  }

  test("A move into a folder keeps a triaged asset in Triage and in its Sequence") {

    /**
     * Setup:
     *
     * A folder and two triaged assets in one Sequence; the first is moved into the folder.
     *
     * Assertions:
     *
     * The moved asset is in the folder and still triaged, in its Sequence, and the stats still count both assets in Triage.
     */
    val folder: Folder = testApp.service.folder.add("folder1")
    val frames = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    val sequenceId = UUID.randomUUID().toString
    testContext.setAssetSequence(frames, sequenceId)

    testApp.service.library.moveAssetsToFolder(Set(frames.head.persistedId), folder.persistedId)

    val moved = testApp.service.asset.getById(frames.head.persistedId)
    (moved.folderId, moved.isTriaged, moved.sequenceId) shouldBe (folder.persistedId, true, Some(sequenceId))
    val stats = testApp.service.stats.getStats
    (stats.getStatValue(Stats.TRIAGE_ASSETS), stats.getStatValue(Stats.SORTED_ASSETS)) shouldBe (2, 0)
  }

  test("Sorting takes the selected assets out of Triage and their Sequence, and counts them sorted") {

    /**
     * Setup:
     *
     * Three triaged assets in one Sequence; the first two are sorted.
     *
     * Assertions:
     *
     * The sort answers two. Both assets are out of Triage and in no Sequence, and the stats count them and their bytes sorted,
     * with one asset's left in Triage.
     *
     * Edge cases:
     *
     * The third asset, which the selection leaves out, stays triaged and in the Sequence.
     */
    val frames = List.fill(3)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    val sequenceId = UUID.randomUUID().toString
    testContext.setAssetSequence(frames, sequenceId)

    testApp.service.library.sortAssets(frames.take(2).map(_.persistedId).toSet) shouldBe 2

    for (asset <- frames.take(2)) {
      val sorted = testApp.service.asset.getById(asset.persistedId)
      (sorted.isTriaged, sorted.sequenceId) shouldBe (false, None)
    }
    val left = testApp.service.asset.getById(frames.last.persistedId)
    (left.isTriaged, left.sequenceId) shouldBe (true, Some(sequenceId))
    val stats = testApp.service.stats.getStats
    (stats.getStatValue(Stats.SORTED_ASSETS), stats.getStatValue(Stats.TRIAGE_ASSETS)) shouldBe (2, 1)
    (stats.getStatValue(Stats.SORTED_BYTES), stats.getStatValue(Stats.TRIAGE_BYTES)) shouldBe
      (2 * TestContext.ASSET_SIZE, TestContext.ASSET_SIZE)
  }

  test("A sorted asset in no folder lands in the root folder") {

    /**
     * Setup:
     *
     * Two triaged assets, one in no folder and one moved into a folder; both are sorted.
     *
     * Assertions:
     *
     * The asset that was in no folder is in the root folder, so every sorted asset has one.
     *
     * Edge cases:
     *
     * The asset moved into a folder before the sort stays in that folder.
     */
    val folder: Folder = testApp.service.folder.add("folder1")
    val List(folderless, inFolder) = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    testApp.service.library.moveAssetsToFolder(Set(inFolder.persistedId), folder.persistedId)

    testApp.service.library.sortAssets(Set(folderless.persistedId, inFolder.persistedId)) shouldBe 2

    testApp.service.asset.getById(folderless.persistedId).folderId shouldBe testContext.repository.rootFolderId
    testApp.service.asset.getById(inFolder.persistedId).folderId shouldBe folder.persistedId
  }

  test("A sort skips an asset in the Trash, a sorted asset and an ID that is no asset of the Library") {

    /**
     * Setup:
     *
     * A triaged asset, a triaged asset recycled from Triage and a sorted asset in a folder, with a triaged asset in a second
     * Library. All four are sorted in one selection, with an ID no asset has.
     *
     * Assertions:
     *
     * The sort answers one and refuses nothing: only the live triaged asset is sorted. The recycled asset stays in the Trash,
     * triaged and in no folder, the sorted asset stays in its folder, the stats count two sorted and one recycled, and no row of
     * the second Library changes.
     *
     * Edge cases:
     *
     * The same selection sorted again, which now holds nothing to sort, and an empty selection each answer zero and leave the
     * stats as they were.
     */
    val library = testContext.repository
    val folder: Folder = testApp.service.folder.add("folder1")
    val triaged = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    val recycled = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val sorted = testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))

    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), isTriaged = true))
    val otherRows = testContext.rowsOf(otherLibrary)
    switchContextRepo(library)

    val selection = Set(triaged, recycled, sorted, foreign).map(_.persistedId) + UUID.randomUUID().toString
    testApp.service.library.sortAssets(selection) shouldBe 1

    def sortedAndRecycled = {
      val stats = testApp.service.stats.getStats
      (
        stats.getStatValue(Stats.SORTED_ASSETS),
        stats.getStatValue(Stats.TRIAGE_ASSETS),
        stats.getStatValue(Stats.RECYCLED_ASSETS))
    }
    testApp.service.asset.getById(triaged.persistedId).isTriaged shouldBe false
    val inTrash = testApp.service.asset.getById(recycled.persistedId)
    (inTrash.isRecycled, inTrash.isTriaged, inTrash.folderId) shouldBe (true, true, "")
    testApp.service.asset.getById(sorted.persistedId).folderId shouldBe folder.persistedId
    sortedAndRecycled shouldBe (2, 0, 1)
    testContext.rowsOf(otherLibrary) shouldBe otherRows

    testApp.service.library.sortAssets(selection) shouldBe 0
    testApp.service.library.sortAssets(Set.empty) shouldBe 0
    sortedAndRecycled shouldBe (2, 0, 1)
  }

  test("A sort during a folder delete waits for the tree's turn") {

    /**
     * Setup:
     *
     * On PostgreSQL, an empty folder and a triaged asset in no folder. A delete of the folder is held open in a transaction of
     * its own, and then a sort of the asset starts (`whileHolding`).
     *
     * Assertions:
     *
     * The sort waits, though the delete holds no row the sort reads or writes: it takes the tree's turn before its rows, as the
     * delete did. Once the delete commits, the asset is sorted into the root folder.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val folder: Folder = testApp.service.folder.add("folder1")
    val asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))

    whileHolding(testApp.service.library.deleteFolderById(folder.persistedId))(
      () => (testApp.service.library.sortAssets(Set(asset.persistedId)) shouldBe 1): Unit)

    val sorted = testApp.service.asset.getById(asset.persistedId)
    (sorted.isTriaged, sorted.folderId) shouldBe (false, testContext.repository.rootFolderId)
  }

  test("Move asset to a different folder") {

    /**
     * Setup:
     *
     * Two folders with one asset in the first, which is moved into the second; then a second, empty repository is switched to.
     *
     * Assertions:
     *
     * The asset leaves the first folder's results and shows in the second's, and the second repository sees none of the first
     * repository's assets, even filtered by the first repository's folder.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    val folder2: Folder = testApp.service.folder.add("folder2")

    val asset: Asset = testContext.persistAsset(folder = Some(folder1))

    testApp.service.library
      .query(
        new Query(Map(FieldConst.Asset.FOLDER_ID -> folder1.persistedId))
      )
      .records
      .length shouldBe 1

    testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), folder2.persistedId)

    testApp.service.library
      .query(
        new Query(Map(FieldConst.Asset.FOLDER_ID -> folder1.persistedId))
      )
      .records
      .length shouldBe 0

    testApp.service.library
      .query(
        new Query(Map(FieldConst.Asset.FOLDER_ID -> folder2.persistedId))
      )
      .records
      .length shouldBe 1

    val repo2 = testContext.persistRepository()
    switchContextRepo(repo2)

    testApp.service.library.query(new Query()).isEmpty shouldBe true

    testApp.service.library
      .query(
        new Query(Map(FieldConst.Asset.FOLDER_ID -> folder1.persistedId))
      )
      .isEmpty shouldBe true
  }

}
