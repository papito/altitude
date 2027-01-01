package altitude.core.integration

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.models.*
import altitude.core.util.SearchQuery

@DoNotDiscover class LibraryServiceDateShiftTests(override val testApp: Altitude) extends IntegrationTestCore with WholeSearches {

  private def library = testApp.service.library

  private def takenAt(
      at: String,
      folder: Option[Folder] = None,
      isTriaged: Boolean = false,
      source: Option[CaptureDateSource] = Some(CaptureDateSource.ExifOriginal)): Asset =
    testContext.insertAsset(
      testContext.makeAsset(
        folder = folder,
        isTriaged = isTriaged,
        originalCreatedAt = Some(LocalDateTime.parse(at)),
        originalCreatedAtSource = source))

  private def stored(asset: Asset): Asset = testApp.service.asset.getById(asset.persistedId)

  private def datesOf(assets: List[Asset]): List[String] = assets.map(stored(_).originalCreatedAt.get.toString)

  private def idsOf(assets: Asset*): Set[String] = assets.map(_.persistedId).toSet

  test("Shifting capture dates moves each selected asset by the same amount and keeps its seconds") {

    /**
     * Setup:
     *
     * Five dated assets: one at the end of a leap February, one at the end of a year, one whose fraction of a second rounds up to
     * the next minute, one in Triage in a Sequence, and one left out of the selection. The selection also names an asset with no
     * date, one in the Trash, one of another Library and an unknown ID. All were last updated in 2020.
     *
     * Assertions:
     *
     * A shift by a day and four hours answers four. Each of the four dates is exactly that much later, to the fraction of a
     * second, and its source says that it was shifted. The Date Updated of each advances. A shift back restores the dates.
     *
     * Edge cases:
     *
     * The triaged asset stays in its Sequence. Every other asset is as it was, its Date Updated too, and a shift of nothing
     * answers zero.
     */
    val dates = List("2024-02-28T23:30:15.250", "2023-12-31T22:00", "2024-07-04T08:09:59.999600", "2024-07-04T08:09:10")
    val dated = dates.zipWithIndex.map((at, n) => takenAt(at, isTriaged = n == 3))
    val sequenceId = UUID.randomUUID.toString
    testContext.setAssetSequence(List(dated.last), sequenceId)
    val recycled = takenAt("2024-01-01T00:00")
    library.recycleAssets(idsOf(recycled))
    val others = List(takenAt("2024-01-01T00:00"), testContext.insertAsset(), recycled)

    val current = testContext.repository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = testContext.insertAsset(
      testContext.makeAsset(repository = Some(otherLibrary), originalCreatedAt = Some(LocalDateTime.parse("2024-01-01T00:00"))))
    val foreignRows = testContext.rowsOf(otherLibrary)
    switchContextRepo(current)

    val past = OffsetDateTime.parse("2020-01-01T00:00:00Z")
    (dated ++ others).foreach(asset => testContext.setAssetUpdatedAt(asset.persistedId, past))
    def updated(asset: Asset): AnyRef =
      testApp.txManager.asReadOnly(query("SELECT updated_at FROM asset WHERE id = ?", asset.persistedId)).head("updated_at")
    val before = updated(others.head)
    val othersBefore = others.map(stored)

    val selection = idsOf(dated ++ others.tail :+ foreign*) + UUID.randomUUID.toString
    library.shiftDates(selection, minutes = 28 * 60).numOfAssets shouldBe 4

    datesOf(dated) shouldBe List(
      "2024-03-01T03:30:15.250",
      "2024-01-02T02:00",
      "2024-07-05T12:09:59.999600",
      "2024-07-05T12:09:10")
    dated.map(stored(_).originalCreatedAtSource).distinct shouldBe List(Some(CaptureDateSource.Shifted))
    dated.map(updated).contains(before) shouldBe false
    stored(dated.last).sequenceId shouldBe Some(sequenceId)
    others.map(stored) shouldBe othersBefore
    others.map(updated).distinct shouldBe List(before)
    testContext.rowsOf(otherLibrary) shouldBe foreignRows

    library.shiftDates(selection, minutes = -28 * 60).numOfAssets shouldBe 4
    datesOf(dated) shouldBe dates
    library.shiftDates(Set.empty, minutes = 1).numOfAssets shouldBe 0
  }

  test("Shifting the capture dates of a whole search moves only the assets matching at execution time") {

    /**
     * Setup:
     *
     * A search narrowed by a folder, a Person and Search text, with an Exclusion, whose matches all have a date
     * (`NarrowedSearch`). One more asset comes to match it before the shift.
     *
     * Assertions:
     *
     * The shift answers how many match as it runs, and each of them is an hour later. Nothing the search leaves out changes, and
     * a description is refused.
     */
    val search = NarrowedSearch()
    def dates = search.matches.map(id => testApp.service.asset.getById(id).originalCreatedAt)
    val List(date) = dates.toList: @unchecked

    search.run(library.shiftDatesMatching(_, _, minutes = 60)).numOfAssets shouldBe search.matches.size

    dates shouldBe Set(date.map(_.plusHours(1)))
  }

  test("A shift that would take a capture date out of the years 1 to 9999 is refused and changes nothing") {

    /**
     * Setup:
     *
     * An asset dated in the first minute of the year 2 and one in the last minute of the year 9998.
     *
     * Assertions:
     *
     * A shift by two years either way takes one of the two out of the years a date can have. It is refused and changes neither.
     *
     * Edge cases:
     *
     * A shift that takes one of them to exactly the first or the last year allowed succeeds.
     */
    val (first, last) = (takenAt("0002-01-01T00:00"), takenAt("9998-12-31T23:59"))
    val both = idsOf(first, last)
    val year = 365 * 24 * 60
    val rows = testContext.rowsOf(testContext.repository)

    for (minutes <- List(-2 * year, 2 * year)) withClue(s"$minutes: ") {
      intercept[IllegalOperationException](
        library.shiftDates(both, minutes)).getMessage shouldBe Const.Msg.Err.SHIFTED_OUT_OF_YEARS
      testContext.rowsOf(testContext.repository) shouldBe rows
    }

    library.shiftDates(both, -year).numOfAssets shouldBe 2
    datesOf(List(first, last)) shouldBe List("0001-01-01T00:00", "9997-12-31T23:59")
    library.shiftDates(both, 2 * year).numOfAssets shouldBe 2
    datesOf(List(first, last)) shouldBe List("0003-01-01T00:00", "9999-12-31T23:59")
  }

  test("Counting the dates for a shift covers only the live assets of a selection or a search, and finds the earliest") {

    /**
     * Setup:
     *
     * A folder with two dated assets, two with no date and an older one in the Trash, and an older one outside the folder.
     *
     * Assertions:
     *
     * Two have a date, two have none, and the earliest date is that of the two, whether the assets are named by their IDs or by a
     * search of the folder.
     *
     * Edge cases:
     *
     * An Exclusion of the search is not counted. Of assets with no date there is no earliest one.
     */
    val trips = testApp.service.folder.add("Trips")
    val (early, late) = (takenAt("2024-07-04T08:09:10", Some(trips)), takenAt("2024-07-05T00:00", Some(trips)))
    val undated = List.fill(2)(testContext.insertAsset(testContext.makeAsset(folder = Some(trips))))
    val recycled = takenAt("2020-01-01T00:00", Some(trips))
    library.recycleAssets(idsOf(recycled))
    takenAt("2020-01-01T00:00")
    def ofTrips(exceptIds: Set[String]) =
      library.countDatesMatching(new SearchQuery(params = BROWSE, folderIds = Set(trips.persistedId), exceptIds = exceptIds))

    val counted = DatesToShift(timed = 2, dateOnly = 0, undated = 2, earliest = stored(early).originalCreatedAt)
    library.countDates(idsOf(early, late, recycled) ++ idsOf(undated*)) shouldBe counted
    ofTrips(exceptIds = Set.empty) shouldBe counted

    ofTrips(exceptIds = idsOf(early)) shouldBe DatesToShift(
      timed = 1,
      dateOnly = 0,
      undated = 2,
      earliest = stored(late).originalCreatedAt)
    library.countDates(idsOf(undated*)) shouldBe DatesToShift(timed = 0, dateOnly = 0, undated = 2, earliest = None)
    library.countDates(Set.empty) shouldBe DatesToShift(timed = 0, dateOnly = 0, undated = 0, earliest = None)
  }

  test("A shift counts and skips the assets whose capture time is unknown") {

    /**
     * Setup:
     *
     * A folder with three assets whose time is known: one dated by its file, one set by hand to midnight and one whose date has
     * no recorded source. Beside them are two older assets with a date and no time, from XMP and set by hand, and one with no
     * date.
     *
     * Assertions:
     *
     * Three are counted with a time, two with a date alone and one with no date, whether the assets are named by their IDs or by
     * a search of the folder. The earliest date is that of the three. A shift moves the three and leaves the others as they were.
     *
     * Edge cases:
     *
     * Of assets with no known time there is no earliest one, and a shift of them moves none.
     */
    val trips = testApp.service.folder.add("Trips")
    val timed = List(
      "2024-07-05T08:09:10" -> Some(CaptureDateSource.ExifOriginal),
      "2024-07-04T00:00" -> Some(CaptureDateSource.Manual),
      "2024-07-06T10:00" -> None).map((at, source) => takenAt(at, Some(trips), source = source))
    val dateOnly = List(CaptureDateSource.XmpDateOnly, CaptureDateSource.ManualDateOnly)
      .map(source => takenAt("2020-01-01T00:00", Some(trips), source = Some(source)))
    val skipped = dateOnly :+ testContext.insertAsset(testContext.makeAsset(folder = Some(trips)))
    val skippedBefore = skipped.map(stored)
    val inTrips = new SearchQuery(params = BROWSE, folderIds = Set(trips.persistedId))

    val counted = DatesToShift(timed = 3, dateOnly = 2, undated = 1, earliest = stored(timed(1)).originalCreatedAt)
    library.countDates(idsOf(timed ++ skipped*)) shouldBe counted
    library.countDatesMatching(inTrips) shouldBe counted
    library.countDates(idsOf(skipped*)) shouldBe DatesToShift(timed = 0, dateOnly = 2, undated = 1, earliest = None)

    library.shiftDates(idsOf(timed ++ skipped*), minutes = 60).numOfAssets shouldBe 3
    library.shiftDatesMatching(inTrips, None, minutes = 60).numOfAssets shouldBe 3
    library.shiftDates(idsOf(skipped*), minutes = 60).numOfAssets shouldBe 0

    datesOf(timed) shouldBe List("2024-07-05T10:09:10", "2024-07-04T02:00", "2024-07-06T12:00")
    skipped.map(stored) shouldBe skippedBefore
  }
}
