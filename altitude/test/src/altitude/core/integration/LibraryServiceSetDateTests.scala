package altitude.core.integration

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.CaptureDateSource
import altitude.core.models.LibraryChange.DateTaken
import altitude.core.util.CaptureDate
import altitude.core.util.DateRange
import altitude.core.util.GroupBy
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchGroupKey
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SortDirection

@DoNotDiscover class LibraryServiceSetDateTests(override val testApp: Altitude) extends Stacks with WholeSearches {
  private def library = testApp.service.library

  private def taken(at: String, source: CaptureDateSource): Asset =
    testContext.insertAsset(
      testContext.makeAsset(originalCreatedAt = Some(LocalDateTime.parse(at)), originalCreatedAtSource = Some(source)))

  private def dateOf(asset: Asset): DateTaken =
    val stored = now(asset)
    DateTaken(stored.originalCreatedAt, stored.originalCreatedAtSource)

  private def manual(at: String, source: CaptureDateSource = CaptureDateSource.Manual): CaptureDate =
    CaptureDate(LocalDateTime.parse(at), source)

  private def asStored(date: CaptureDate): DateTaken = DateTaken(Some(date.at), Some(date.source))

  private def updatedAt(asset: Asset): AnyRef =
    testApp.txManager.asReadOnly(query("SELECT updated_at FROM asset WHERE id = ?", asset.persistedId)).head("updated_at")

  /** An asset of another Library, whose rows `f` must leave as they are */
  private def besideForeignAsset(f: Asset => Unit): Unit = {
    val current = testContext.repository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary)))
    switchContextRepo(current)
    val rows = testContext.rowsOf(otherLibrary)
    f(foreign)
    testContext.rowsOf(otherLibrary) shouldBe rows
  }

  test("Setting the date of picked assets gives them all one value, whatever date they had") {

    /**
     * Setup:
     *
     * A photo with a date and time to the fraction of a second, one with a date alone, one with no date, a video with no date,
     * and a Stack of two that is picked by its primary. The selection also names an asset in the Trash, one of another Library
     * and an unknown ID. All were last updated in 2020.
     *
     * Assertions:
     *
     * Each of the six, the asset that the Stack hides included, has exactly the value given and its source, and its Date Updated
     * advances. The change has the former date and source of each. The asset in the Trash and the other Library stay as they
     * were.
     *
     * Edge cases:
     *
     * The first photo loses its seconds, although it was taken in the minute given. The same value set again changes nothing.
     */
    val timed = taken("2024-07-04T08:09:10.250", CaptureDateSource.ExifOriginal)
    val dateOnly = taken("2024-07-04T00:00", CaptureDateSource.XmpDateOnly)
    val undated = testContext.insertAsset()
    val video = testContext.insertAsset(
      testContext
        .makeAsset(filename = "clip.mp4")
        .copy(assetType = AssetType("video", "mp4", "video/mp4"), durationMs = Some(1000)))
    val List(primary, hidden) = List.fill(2)(testContext.insertAsset()): @unchecked
    stacked(primary, hidden)
    val recycled = taken("2024-01-01T00:00", CaptureDateSource.ExifOriginal)
    library.recycleAssets(ids(recycled))
    val changed = List(timed, dateOnly, undated, video, primary, hidden)
    val past = OffsetDateTime.parse("2020-01-01T00:00:00Z")
    (recycled :: changed).foreach(asset => testContext.setAssetUpdatedAt(asset.persistedId, past))
    val longAgo = updatedAt(recycled)
    val former = changed.map(asset => asset.persistedId -> dateOf(asset)).toMap
    val recycledBefore = now(recycled)

    besideForeignAsset {
      foreign =>
        val selection = ids(timed, dateOnly, undated, video, primary, recycled, foreign) + UUID.randomUUID.toString
        val date = manual("2024-07-04T08:09")

        val change = library.setDate(selection, date)

        change.taken shouldBe date
        change.from shouldBe former
        changed.map(dateOf).distinct shouldBe List(asStored(date))
        changed.map(updatedAt) should not contain longAgo
        now(recycled) shouldBe recycledBefore
        updatedAt(recycled) shouldBe longAgo
        library.setDate(selection, date).isNothing shouldBe true
    }
  }

  test("Setting the date of a whole search changes the assets matching at execution time") {

    /**
     * Setup:
     *
     * A search narrowed by a folder, a Person and Search text, with an Exclusion (`NarrowedSearch`). One more asset comes to
     * match it before the date is set.
     *
     * Assertions:
     *
     * The change counts as many as match when it runs, and each of them has the date given, without a time. Nothing that the
     * search leaves out changes, the Exclusion included, and a description is refused.
     */
    val search = NarrowedSearch()
    val date = manual("2020-02-29T00:00", CaptureDateSource.ManualDateOnly)

    search.run(library.setDateMatching(_, _, date)).numOfAssets shouldBe search.matches.size

    search.matches.map(id => dateOf(testApp.service.asset.getById(id))) shouldBe Set(asStored(date))
  }

  test("Setting the date of one asset leaves its Stack alone, and keeps its seconds if the hour and minute stay") {

    /**
     * Setup:
     *
     * The primary of a Stack of two, taken at a known time to the fraction of a second, an asset in the Trash, one of another
     * Library and an unknown ID.
     *
     * Assertions:
     *
     * A new day with the same hour and minute keeps the seconds and the fraction, and the change says so. The asset that the
     * Stack hides stays as it was.
     *
     * Edge cases:
     *
     * Another minute drops the seconds, and so does a date with no time, at whose midnight the asset was taken. An asset in the
     * Trash is refused. An asset of another Library is not found, as an unknown one is not, and no row of either Library changes.
     */
    val primary = taken("2024-07-04T08:09:10.250", CaptureDateSource.ExifOriginal)
    val hidden = taken("2024-07-04T08:09:11", CaptureDateSource.ExifOriginal)
    stacked(primary, hidden)
    val hiddenBefore = now(hidden)

    val change = library.setDateAlone(primary.persistedId, manual("2023-01-02T08:09"))

    val kept = manual("2023-01-02T08:09:10.250")
    change.taken shouldBe kept
    change.from.keySet shouldBe ids(primary)
    dateOf(primary) shouldBe asStored(kept)
    now(hidden) shouldBe hiddenBefore

    val dateOnly = manual("2024-07-04T00:00", CaptureDateSource.ManualDateOnly)
    val sinceMidnight = taken("2024-07-04T00:00:30", CaptureDateSource.ExifOriginal)
    for ((asset, date) <- List(primary -> manual("2023-01-02T08:10"), sinceMidnight -> dateOnly)) {
      library.setDateAlone(asset.persistedId, date)
      dateOf(asset) shouldBe asStored(date)
    }

    val recycled = taken("2024-01-01T00:00", CaptureDateSource.ExifOriginal)
    library.recycleAssets(ids(recycled))
    besideForeignAsset {
      foreign =>
        val rows = testContext.rowsOf(RequestContext.getRepository)
        intercept[IllegalOperationException](library.setDateAlone(recycled.persistedId, dateOnly)).getMessage shouldBe
          Const.Msg.Err.DATE_OF_RECYCLED_ASSET
        for (id <- List(foreign.persistedId, UUID.randomUUID.toString))
          a[NotFoundException] should be thrownBy library.setDateAlone(id, dateOnly)
        testContext.rowsOf(RequestContext.getRepository) shouldBe rows
    }
  }

  test("A date set by hand keeps its day and time in every time zone, and its day finds it with or without a time") {

    /**
     * Setup:
     *
     * Two assets taken in the last second before 8 March 2026 and at the first midnight after it, and four with no date. With the
     * JVM and PostgreSQL's session in each of several time zones, the four are given that day: ten minutes after its first
     * midnight and before its last, at midnight, and without a time. After each zone that is undone.
     *
     * Assertions:
     *
     * In every zone each of the four has the date, time and source it was given. A search for that day finds the four alone, and
     * they are one group of Date Taken. The Undo leaves them with no date.
     *
     * Edge cases:
     *
     * UTC+14 and UTC-12, where a conversion would move a time near midnight to another day, and Havana, whose clocks skip the
     * first hour of that day.
     */
    val day = LocalDate.parse("2026-03-08")
    List("2026-03-07T23:59:59", "2026-03-09T00:00").foreach(taken(_, CaptureDateSource.ExifOriginal))
    val dates = List(
      manual("2026-03-08T00:10"),
      manual("2026-03-08T23:50"),
      manual("2026-03-08T00:00"),
      manual("2026-03-08T00:00", CaptureDateSource.ManualDateOnly))
    val assets = dates.map(_ => testContext.insertAsset())
    val browse = new SearchQuery(params = BROWSE, rpp = 10)
    val onDay = browse.copy(takenRange = Some(DateRange(Some(day), Some(day))))
    val byDay = browse.copy(
      searchSort = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)),
      grouping = Some(SearchGrouping(GroupBy.DateTaken)))

    for (zone <- List("Pacific/Kiritimati", "Etc/GMT+12", "America/Havana")) withClue(s"$zone: ") {
      withJvmTimeZone(zone) {
        testApp.txManager.withTransaction {
          if (testApp.dataSourceType == Const.DbEngineName.POSTGRES) update(s"SET LOCAL TIME ZONE '$zone'")
          val changes = assets.zip(dates).map((asset, date) => library.setDateAlone(asset.persistedId, date))

          assets.map(dateOf) shouldBe dates.map(asStored)
          testApp.service.search.matchingIds(onDay) shouldBe ids(assets*)
          val groups = testApp.service.librarySearch.searchGrouped(byDay).groups
          groups.find(_.key == SearchGroupKey.Day(Some(day))).map(_.assets.map(_.persistedId).toSet) shouldBe Some(ids(assets*))

          changes.foreach(library.undoSetDate)
          assets.map(dateOf).distinct shouldBe List(DateTaken(None, None))
        }
      }
    }
  }
}
