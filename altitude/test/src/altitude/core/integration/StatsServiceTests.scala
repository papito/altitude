package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestContext
import org.apache.pekko.stream.scaladsl.Source
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.empty
import org.scalatest.matchers.should.Matchers.shouldBe
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.Duration

import altitude.core.Altitude
import altitude.core.ConstraintException
import altitude.core.FieldConst
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Stats
import altitude.core.models.Tally
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalidWithContext
import altitude.core.pipeline.sinks.AssetSeqOutputSink
import altitude.core.util.Query

@DoNotDiscover class StatsServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private val sixStats = List(
    Stats.SORTED_ASSETS,
    Stats.SORTED_BYTES,
    Stats.TRIAGE_ASSETS,
    Stats.TRIAGE_BYTES,
    Stats.RECYCLED_ASSETS,
    Stats.RECYCLED_BYTES)

  /** Sets every stored stat of the context repository to the value, behind the services' back */
  private def setEveryStat(value: Long): Unit =
    testApp.txManager.withTransaction {
      update("UPDATE stats SET dim_val = ? WHERE repository_id = ?", value, testContext.repository.persistedId)
    }

  /** An asset of the size, persisted and counted as an import does, without its file */
  private def importedAsset(sizeBytes: Long, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(testContext.makeAsset(isTriaged = isTriaged).copy(sizeBytes = sizeBytes))

  test("Asset counts and byte totals follow changes in each Library") {

    /**
     * Setup:
     *
     * An asset in a folder, a triaged asset, and two assets recycled right after import, one from the folder and one from the
     * root. The triaged asset is then moved into the folder and sorted, and last a second, empty repository becomes the current
     * one.
     *
     * Assertions:
     *
     * The sorted, triage, recycled and total counts follow each step, with bytes at the count times the fixture's size. The
     * second repository's stats are all zero, since stats are kept per repository.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    testContext.persistAsset(folder = Some(folder1))

    val triagedAsset: Asset = testContext.persistAsset(isTriaged = true)
    testApp.service.stats.getStats.getStatValue(Stats.TRIAGE_ASSETS) shouldBe 1

    val assetToDelete1: Asset = testContext.persistAsset(folder = Some(folder1))
    testApp.service.library.recycleAssets(Set(assetToDelete1.persistedId))
    val assetToDelete2: Asset = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(assetToDelete2.persistedId))

    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 1
    stats.getStatValue(Stats.SORTED_BYTES) shouldBe
      stats.getStatValue(Stats.SORTED_ASSETS) * TestContext.ASSET_SIZE
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 2
    stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe
      stats.getStatValue(Stats.RECYCLED_ASSETS) * TestContext.ASSET_SIZE
    stats.getStatValue(Stats.TRIAGE_ASSETS) shouldBe 1
    stats.getStatValue(Stats.TOTAL_ASSETS) shouldBe 4
    stats.getStatValue(Stats.TOTAL_BYTES) shouldBe
      stats.getStatValue(Stats.TOTAL_ASSETS) * TestContext.ASSET_SIZE

    sortIntoFolder(Set(triagedAsset.persistedId), folder1.persistedId)

    val stats2 = testApp.service.stats.getStats
    stats2.getStatValue(Stats.SORTED_ASSETS) shouldBe 2
    stats2.getStatValue(Stats.SORTED_BYTES) shouldBe
      stats2.getStatValue(Stats.SORTED_ASSETS) * TestContext.ASSET_SIZE
    stats2.getStatValue(Stats.TRIAGE_ASSETS) shouldBe 0
    stats2.getStatValue(Stats.TRIAGE_BYTES) shouldBe
      stats2.getStatValue(Stats.TRIAGE_ASSETS) * TestContext.ASSET_SIZE
    stats2.getStatValue(Stats.TOTAL_ASSETS) shouldBe 4
    stats2.getStatValue(Stats.TOTAL_BYTES) shouldBe
      stats2.getStatValue(Stats.TOTAL_ASSETS) * TestContext.ASSET_SIZE

    val repo2 = testContext.persistRepository()
    switchContextRepo(repo2)

    val stats3 = testApp.service.stats.getStats

    stats3.getStatValue(Stats.SORTED_ASSETS) shouldBe 0
    stats3.getStatValue(Stats.SORTED_BYTES) shouldBe
      stats3.getStatValue(Stats.SORTED_ASSETS) * TestContext.ASSET_SIZE
    stats3.getStatValue(Stats.TRIAGE_ASSETS) shouldBe 0
    stats3.getStatValue(Stats.TRIAGE_BYTES) shouldBe
      stats3.getStatValue(Stats.TRIAGE_ASSETS) * TestContext.ASSET_SIZE
    stats3.getStatValue(Stats.TOTAL_ASSETS) shouldBe 0
    stats3.getStatValue(Stats.TOTAL_BYTES) shouldBe
      stats3.getStatValue(Stats.TOTAL_ASSETS) * TestContext.ASSET_SIZE
  }

  test("The tally of each Library counts its sorted, triaged and recycled assets") {

    /**
     * Setup:
     *
     * A sorted, a triaged and a recycled asset of 100, 20 and 3 bytes in one Library, and an empty second one.
     *
     * Assertions:
     *
     * The first Library has three assets of 123 bytes, the second none.
     */
    importedAsset(100)
    importedAsset(20, isTriaged = true)
    testApp.service.library.recycleAssets(Set(importedAsset(3).persistedId))
    val empty = testContext.persistRepository()

    val tallies = testApp.service.stats.tallyByLibrary
    tallies(testContext.repositories.head.persistedId) shouldBe Tally(3, 123)
    tallies(empty.persistedId) shouldBe Tally(0, 0)
  }

  test("Recycling a folder updates the stats for its assets") {

    /**
     * Setup:
     *
     * Two folders with two assets each, then the first folder deleted.
     *
     * Assertions:
     *
     * Deleting a folder recycles its assets: they leave the sorted count and are counted as recycled, bytes included, while the
     * other folder's assets stay sorted.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")
    val folder2: Folder = testApp.service.folder.add("folder2")

    (1 to 2).foreach {
      _ =>
        testContext.persistAsset(folder = Some(folder1))
        testContext.persistAsset(folder = Some(folder2))
    }

    var stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 4

    testApp.service.library.deleteFolderById(folder1.persistedId)

    stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 2
    stats.getStatValue(Stats.SORTED_BYTES) shouldBe
      stats.getStatValue(Stats.SORTED_ASSETS) * TestContext.ASSET_SIZE
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 2
    stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe
      stats.getStatValue(Stats.RECYCLED_ASSETS) * TestContext.ASSET_SIZE
  }

  test("Purging the Trash resets its asset and byte totals to zero") {

    /**
     * Setup:
     *
     * Five assets imported through the import pipeline in one stream, all recycled, then the Trash purged.
     *
     * Assertions:
     *
     * All five imports succeed, and the purge takes the recycled count and bytes back to zero.
     */
    val batchSize = 5
    val dataAssets = (1 to batchSize).map(_ => testContext.makeAssetWithData())

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source = Source.fromIterator(() => dataAssets.iterator).map((_, pipelineContext))
    val pipelineResFuture: Future[Seq[TAssetOrInvalidWithContext]] =
      testApp.service.importPipeline.run(source, AssetSeqOutputSink())
    val pipelineRes = Await.result(pipelineResFuture, Duration.Inf)
    pipelineRes.count(_._1.isLeft) shouldBe batchSize

    val allAssets: List[Asset] = testApp.service.asset.query(new Query()).records

    val allAssetIds = allAssets.map(_.persistedId).toSet
    testApp.service.library.recycleAssets(allAssetIds)

    // The purge moves the stats synchronously; only the row deletion is queued
    testApp.service.purge.purgeRecycleBin()

    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 0
    stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe 0
  }

  test("Stat writes open their own transaction") {

    /**
     * Setup:
     *
     * Stat writes outside any transaction: the triage count incremented by three and decremented by one, then an unpersisted
     * triaged, recycled asset counted and its restore applied.
     *
     * Assertions:
     *
     * Each write takes effect and is visible to the next read; the restore moves the asset from recycled back to triage.
     */
    testApp.service.stats.incrementStat(Stats.TRIAGE_ASSETS, 3)
    testApp.service.stats.decrementStat(Stats.TRIAGE_ASSETS)
    testApp.service.stats.getStats.getStatValue(Stats.TRIAGE_ASSETS) shouldBe 2

    val recycled = testContext.makeAsset(isTriaged = true, isRecycled = true)
    testApp.service.stats.addAsset(recycled)
    storedStats(Stats.RECYCLED_ASSETS) shouldBe 1

    testApp.service.stats.transition(before = List(recycled), after = List(recycled.copy(isRecycled = false)))
    storedStats(Stats.TRIAGE_ASSETS) shouldBe 3
    storedStats(Stats.RECYCLED_ASSETS) shouldBe 0
  }

  test("A stats write fails if the row does not exist") {

    /**
     * Setup:
     *
     * A write to a dimension the repository has no stat row for.
     *
     * Assertions:
     *
     * The write fails rather than changing nothing.
     */
    intercept[ConstraintException] {
      testApp.service.stats.incrementStat("no_such_dimension")
    }
  }

  test("An update that would make a stat negative leaves all stats unchanged") {

    /**
     * Setup:
     *
     * A triage count of one; then one write that adds a sorted asset and takes two triaged assets out.
     *
     * Assertions:
     *
     * The write fails as a whole: the triage count stays at one and the sorted count, written before it in dimension order, at
     * zero.
     */
    testApp.service.stats.incrementStat(Stats.TRIAGE_ASSETS)

    intercept[ConstraintException] {
      testApp.service.stats.adjust(Map(Stats.SORTED_ASSETS -> 1L, Stats.TRIAGE_ASSETS -> -2L))
    }

    storedStats(Stats.TRIAGE_ASSETS) shouldBe 1
    storedStats(Stats.SORTED_ASSETS) shouldBe 0
  }

  test("Purging the same recycled asset twice takes it out of the recycled stats once") {

    /**
     * Setup:
     *
     * One recycled asset purged twice in one transaction, so the purge queue cannot delete its row in between and the second
     * purge finds it marked for purging.
     *
     * Assertions:
     *
     * The recycled count and bytes are back to zero, not below it.
     */
    val asset = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(asset.persistedId))

    testApp.txManager.withTransaction {
      testApp.service.purge.purgeSelectedAssets(Set(asset.persistedId))
      testApp.service.purge.purgeSelectedAssets(Set(asset.persistedId))
    }

    storedStats(Stats.RECYCLED_ASSETS) shouldBe 0
    storedStats(Stats.RECYCLED_BYTES) shouldBe 0
  }

  test("Emptying the Trash after purging part of it leaves the recycled stats at zero") {

    /**
     * Setup:
     *
     * Two recycled assets; in one transaction the first is purged, then the Trash is emptied while the first is still marked for
     * purging.
     *
     * Assertions:
     *
     * Emptying the Trash succeeds and counts only the second asset out: the recycled count and bytes are zero.
     */
    val assets = (1 to 2).map(_ => testContext.persistAsset())
    testApp.service.library.recycleAssets(assets.map(_.persistedId).toSet)

    testApp.txManager.withTransaction {
      testApp.service.purge.purgeSelectedAssets(Set(assets.head.persistedId))
      testApp.service.purge.purgeRecycleBin()
    }

    storedStats(Stats.RECYCLED_ASSETS) shouldBe 0
    storedStats(Stats.RECYCLED_BYTES) shouldBe 0
  }

  test("Two requests restoring the same asset at once restore it once") {

    /**
     * Setup:
     *
     * A recycled asset from a folder. Two threads restore it, the first holding its transaction open until the second waits.
     *
     * Assertions:
     *
     * The asset is live and the stats moved once: one sorted asset and its bytes, nothing recycled.
     */
    val folder: Folder = testApp.service.folder.add("folder1")
    val asset = testContext.persistAsset(folder = Some(folder))
    testApp.service.library.recycleAssets(Set(asset.persistedId))

    contend(
      testApp.service.library.restoreRecycledAssets(Set(asset.persistedId)),
      testApp.service.library.restoreRecycledAssets(Set(asset.persistedId)))

    (testApp.service.asset.getById(asset.persistedId): Asset).isRecycled shouldBe false
    storedStats shouldBe Map(
      Stats.SORTED_ASSETS -> 1L,
      Stats.SORTED_BYTES -> asset.sizeBytes,
      Stats.TRIAGE_ASSETS -> 0L,
      Stats.TRIAGE_BYTES -> 0L,
      Stats.RECYCLED_ASSETS -> 0L,
      Stats.RECYCLED_BYTES -> 0L
    )
  }

  test("Two requests purging the same asset at once purge it once") {

    /**
     * Setup:
     *
     * Two recycled assets. Two threads purge the first, one holding its transaction open until the other waits.
     *
     * Assertions:
     *
     * The recycled stats moved once and hold the second asset only, and the purge queue deletes the first asset's row.
     */
    val assets = (1 to 2).map(_ => testContext.persistAsset())
    testApp.service.library.recycleAssets(assets.map(_.persistedId).toSet)
    val purged = assets.head

    contend(
      testApp.service.purge.purgeSelectedAssets(Set(purged.persistedId)),
      testApp.service.purge.purgeSelectedAssets(Set(purged.persistedId)))

    storedStats(Stats.RECYCLED_ASSETS) shouldBe 1
    storedStats(Stats.RECYCLED_BYTES) shouldBe assets.last.sizeBytes
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(100, Millis))) {
      testContext.storedAsset(purged.persistedId) shouldBe None
    }
  }

  test("Reconciliation reports incorrect stats and recomputes them from assets") {

    /**
     * Setup:
     *
     * Assets of distinct sizes in every state: two sorted (100 and 200 bytes), one triaged (20), two recycled, one from a folder
     * (3) and one from triage (4), one recycled and marked for purging (5,000), and one whose import never completed (70,000).
     * Every stored stat is then set to 999 directly.
     *
     * Assertions:
     *
     * Reconciling reports all six stats with their old value and sets them from the assets: the purge-pending and unfinished
     * assets count nowhere, and an asset recycled from triage counts as recycled.
     */
    importedAsset(sizeBytes = 100)
    importedAsset(sizeBytes = 200)
    importedAsset(sizeBytes = 20, isTriaged = true)
    val recycled = List(importedAsset(sizeBytes = 3), importedAsset(sizeBytes = 4, isTriaged = true))
    val purgePending = importedAsset(sizeBytes = 5000)
    testApp.service.library.recycleAssets((purgePending :: recycled).map(_.persistedId).toSet)
    testApp.service.asset.updateById(purgePending.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))
    testApp.service.intake.persistAndIndex(testContext.makeAsset().copy(sizeBytes = 70000))
    setEveryStat(999)

    testApp.service.stats.reconcile() shouldBe sixStats.map(_ -> 999L).toMap

    storedStats shouldBe Map(
      Stats.SORTED_ASSETS -> 2L,
      Stats.SORTED_BYTES -> 300L,
      Stats.TRIAGE_ASSETS -> 1L,
      Stats.TRIAGE_BYTES -> 20L,
      Stats.RECYCLED_ASSETS -> 2L,
      Stats.RECYCLED_BYTES -> 7L)
  }

  test("Repaired stats count all versions") {

    /**
     * Setup:
     *
     * A sorted, a triaged and a recycled asset, each of 100, 20 and 3 bytes at its import. Each has shown another file since.
     * Every stored stat is then set to 999 directly.
     *
     * Assertions:
     *
     * Reconciling counts each asset once in its state, with the bytes of both its files.
     */
    val versions = List(100L -> false, 20L -> true, 3L -> false).map {
      (sizeBytes, isTriaged) =>
        val content = IntegrationTestUtil.generateRandomImagBytesBgr(40)
        (testContext.showFile(importedAsset(sizeBytes, isTriaged), "photo.png", content), sizeBytes + content.length)
    }
    testApp.service.library.recycleAssets(Set(versions.last._1.persistedId))
    setEveryStat(999)

    testApp.service.stats.reconcile().keySet shouldBe sixStats.toSet

    val List(sorted, triaged, recycled) = versions.map(_._2): @unchecked
    storedStats shouldBe Map(
      Stats.SORTED_ASSETS -> 1L,
      Stats.SORTED_BYTES -> sorted,
      Stats.TRIAGE_ASSETS -> 1L,
      Stats.TRIAGE_BYTES -> triaged,
      Stats.RECYCLED_ASSETS -> 1L,
      Stats.RECYCLED_BYTES -> recycled
    )
  }

  test("The files of all versions count wherever their asset goes") {

    /**
     * Setup:
     *
     * An asset in Triage, imported with 20 bytes, that has shown another file since. It is sorted, the sort is undone, and it is
     * sorted again; then it is recycled, restored, recycled again and purged.
     *
     * Assertions:
     *
     * After each step the asset is counted once in its state alone, with the bytes of both its files, and nowhere once purged.
     */
    val content = IntegrationTestUtil.generateRandomImagBytesBgr(40)
    val asset = testContext.showFile(importedAsset(20, isTriaged = true), "photo.png", content)
    val ids = Set(asset.persistedId)
    val library = testApp.service.library
    val triage = testApp.service.triage
    def countedIn(assets: String, bytes: String) =
      sixStats.map(_ -> 0L).toMap ++ Map(assets -> 1L, bytes -> (20L + content.length))
    val inTriage = countedIn(Stats.TRIAGE_ASSETS, Stats.TRIAGE_BYTES)
    val sorted = countedIn(Stats.SORTED_ASSETS, Stats.SORTED_BYTES)
    val inTrash = countedIn(Stats.RECYCLED_ASSETS, Stats.RECYCLED_BYTES)
    storedStats shouldBe inTriage

    val sort = triage.sortAssets(ids)
    storedStats shouldBe sorted
    triage.undoSort(sort)
    storedStats shouldBe inTriage
    triage.sortAssets(ids)
    library.recycleAssets(ids)
    storedStats shouldBe inTrash
    library.restoreRecycledAssets(ids)
    storedStats shouldBe sorted
    library.recycleAssets(ids)
    testApp.service.purge.purgeSelectedAssets(ids)
    storedStats shouldBe sixStats.map(_ -> 0L).toMap
  }

  test("Reconciliation leaves correct stats untouched and reports nothing") {

    /**
     * Setup:
     *
     * A sorted, a triaged and a recycled asset, counted by the library operations themselves.
     *
     * Assertions:
     *
     * Reconciling reports nothing and leaves the stats as they were.
     */
    importedAsset(sizeBytes = 100)
    importedAsset(sizeBytes = 20, isTriaged = true)
    testApp.service.library.recycleAssets(Set(importedAsset(sizeBytes = 3).persistedId))
    val before = storedStats

    testApp.service.stats.reconcile() shouldBe empty

    storedStats shouldBe before
  }

  test("Reconciling an empty Library sets every stat to zero") {

    /**
     * Setup:
     *
     * A repository with no assets, its every stored stat set to 7 directly.
     *
     * Assertions:
     *
     * Reconciling reports all six stats and sets each to zero.
     */
    setEveryStat(7)

    testApp.service.stats.reconcile().keySet shouldBe sixStats.toSet

    storedStats.values.toSet shouldBe Set(0L)
  }
}
