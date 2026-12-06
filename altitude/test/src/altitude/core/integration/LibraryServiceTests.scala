package altitude.core.integration

import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Altitude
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

  test("Sorting takes assets out of Triage into a folder") {

    /**
     * Setup:
     *
     * A folder, two triaged assets in one Sequence and a third triaged asset recycled from Triage; the first and the recycled one
     * are sorted into the folder.
     *
     * Assertions:
     *
     * Both sorted assets are in the folder, out of Triage and in no Sequence, the recycled one out of the Trash too; the stats
     * count them sorted and the other frame still in Triage.
     */
    val folder: Folder = testApp.service.folder.add("folder1")
    val frames = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    testContext.setAssetSequence(frames, UUID.randomUUID().toString)
    val recycled = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    testApp.service.library.sortAssetsIntoFolder(Set(frames.head.persistedId, recycled.persistedId), folder.persistedId)

    for (asset <- List(frames.head, recycled)) {
      val sorted = testApp.service.asset.getById(asset.persistedId)
      (sorted.folderId, sorted.isTriaged, sorted.isRecycled, sorted.sequenceId) shouldBe
        (folder.persistedId, false, false, None)
    }
    val stats = testApp.service.stats.getStats
    (
      stats.getStatValue(Stats.SORTED_ASSETS),
      stats.getStatValue(Stats.TRIAGE_ASSETS),
      stats.getStatValue(Stats.RECYCLED_ASSETS)) shouldBe (2, 1, 0)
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
