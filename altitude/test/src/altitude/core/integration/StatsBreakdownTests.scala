package altitude.core.integration

import altitude.test.IntegrationTestUtil
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.Tally

/** `StatsService.getBreakdown`, apart from `StatsServiceTests` as an External folder needs an Admin beside the test's account */
@DoNotDiscover class StatsBreakdownTests(override val testApp: Altitude) extends ExternalDirectories {

  test("Library breakdowns count the assets of Browse and Triage") {

    /**
     * Setup:
     *
     * Two sorted PNG images, one taken in the last second of 2023 (100 bytes) and one undated (200) that has shown another file
     * since. A triaged Video taken in 2024 (1,000), and an undated image in an External folder. One asset in the Trash, one being
     * purged, one whose import never completed, and one in another Library.
     *
     * Assertions:
     *
     * The assets are counted, with the bytes of all their versions, by media type, by MIME type with the most frequent first, by
     * year with the latest first, and by whether they are External.
     *
     * Edge cases:
     *
     * The undated assets are counted last, under no year. The Trash, the asset being purged, the unfinished import and the other
     * Library's asset count nowhere.
     */
    val library = testContext.repository
    def unfinished(sizeBytes: Long, taken: Option[LocalDateTime] = None, isTriaged: Boolean = false): Asset =
      testContext
        .makeAsset(Some(library), user = Some(admin), isTriaged = isTriaged, originalCreatedAt = taken)
        .copy(sizeBytes = sizeBytes)

    testContext.insertAsset(unfinished(100, taken = Some(LocalDateTime.of(2023, 12, 31, 23, 59, 59))))
    val newer = IntegrationTestUtil.generateRandomImagBytesBgr(40)
    testContext.showFile(testContext.insertAsset(unfinished(200)), "photo.png", newer)
    val video = testContext.insertAsset(unfinished(1000, taken = Some(LocalDateTime.of(2024, 1, 1, 0, 0)), isTriaged = true))
    testContext.setAssetType(video.persistedId, AssetType("video", "mp4", "video/mp4"))

    val dir = directory()
    image(dir, "beach.png")
    val externalBytes = testContext.importExternal(external(dir), "beach.png").head.left.toOption.get.sizeBytes
    val undatedBytes = 200 + newer.length + externalBytes

    val removed = List(3L, 5000L).map(bytes => testContext.insertAsset(unfinished(bytes)))
    testApp.service.library.recycleAssets(removed.map(_.persistedId).toSet)
    testApp.service.asset.updateById(removed.last.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))
    testApp.service.intake.persistAndIndex(unfinished(70000))

    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    testContext.insertAsset(testContext.makeAsset(Some(otherLibrary), user = Some(admin)))
    switchContextRepo(library)

    val breakdown = testApp.service.stats.getBreakdown

    val images = Tally(3, 100 + undatedBytes)
    val videos = Tally(1, 1000)
    breakdown.byMediaType shouldBe List("image" -> images, "video" -> videos)
    breakdown.byMimeType shouldBe List("image/png" -> images, "video/mp4" -> videos)
    breakdown.byYearTaken shouldBe List(Some(2024) -> videos, Some(2023) -> Tally(1, 100), None -> Tally(2, undatedBytes))
    breakdown.byIsExternal shouldBe List(false -> Tally(3, 1300 + newer.length), true -> Tally(1, externalBytes))
  }
}
