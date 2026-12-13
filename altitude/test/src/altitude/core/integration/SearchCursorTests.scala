package altitude.core.integration

import altitude.test.TestContext
import java.time.{ Duration, LocalDate, LocalDateTime, OffsetDateTime, ZoneOffset }
import java.util.HexFormat
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, should, shouldBe, shouldEqual }

import scala.util.Random

import altitude.core.{ Altitude, Const, FieldConst, SearchCursorException }
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.{ Asset, Person }
import altitude.core.service.FaceDetectionService
import altitude.core.util.*

/** Cursor continuation of a flat and of a grouped search: every supported ordering, live changes around the anchor, scope checks */
@DoNotDiscover class SearchCursorTests(override val testApp: Altitude) extends IntegrationTestCore with TextSearchPaths {

  /** What a fixture asset was given, so the expected order can be computed independently of SQL */
  private case class Dated(
      id: String,
      taken: Option[LocalDateTime],
      imported: OffsetDateTime,
      updated: OffsetDateTime,
      filename: String)

  // Every field a search may sort by, so a field added there is walked here too
  private val sortFields = Const.Search.SORT_FIELDS.toList.sorted

  private def persistDated(taken: String, filename: String, isTriaged: Boolean = false): Dated = {
    val asset = testContext.persistAsset(isTriaged = isTriaged)
    testApp.service.asset.rename(asset.persistedId, filename)
    val takenAt = LocalDateTime.parse(taken)
    // Imported an hour after capture, as a UTC instant
    val importedAt = OffsetDateTime.of(takenAt.plusHours(1), ZoneOffset.UTC)
    testContext.setAssetDates(asset.persistedId, Some(takenAt), importedAt)
    Dated(asset.persistedId, Some(takenAt), importedAt, updateAfterImport(asset.persistedId, importedAt), filename)
  }

  /**
   * Rewrites when the asset was last updated: the earlier its import, the later, so the order is the import times' reversed, with
   * their ties, and a sort that read the one for the other would show
   */
  private def updateAfterImport(assetId: String, importedAt: OffsetDateTime): OffsetDateTime = {
    val pivot = OffsetDateTime.parse("2026-10-01T00:00:00Z")
    val updatedAt = pivot.plus(Duration.between(importedAt, pivot))
    testContext.setAssetUpdatedAt(assetId, updatedAt)
    updatedAt
  }

  private def nullsFirst(direction: SortDirection): Boolean =
    if (testApp.dataSourceType == Const.DbEngineName.POSTGRES) direction == SortDirection.DESC else direction == SortDirection.ASC

  private def persistUndated(filename: String): Dated = {
    val asset = testContext.persistAsset()
    testApp.service.asset.rename(asset.persistedId, filename)
    val imported = OffsetDateTime.parse("2026-09-06T12:00:00Z")
    testContext.setAssetDates(asset.persistedId, None, imported)
    Dated(asset.persistedId, None, imported, updateAfterImport(asset.persistedId, imported), filename)
  }

  /** Four days, three images each, with ties on every sort key so the ID tiebreaker is exercised */
  private def fixture(includeUndated: Boolean = true): List[Dated] = List(
    persistDated("2026-09-06T10:00:00", "img01.jpg"),
    persistDated("2026-09-06T10:00:00", "img01.jpg"),
    persistDated("2026-09-06T11:00:00", "img02.jpg"),
    persistDated("2026-09-05T09:00:00", "img03.jpg"),
    persistDated("2026-09-05T09:00:00", "img02.jpg"),
    persistDated("2026-09-05T08:00:00", "img02.jpg"),
    persistDated("2026-09-04T12:00:00", "img01.jpg"),
    persistDated("2026-09-04T13:00:00", "img05.jpg"),
    persistDated("2026-09-04T14:00:00", "img05.jpg"),
    persistDated("2026-09-03T07:00:00", "img09.jpg"),
    persistDated("2026-09-03T07:30:00", "img00.jpg"),
    persistDated("2026-09-03T07:30:00", "img00.jpg")
  ) ++ (if (includeUndated)
          List(
            persistUndated("img01.jpg"),
            persistUndated("img01.jpg"),
            persistUndated("img00.jpg"),
            persistUndated("img09.jpg")
          )
        else Nil)

  private def nativeOrder(direction: SortDirection): Ordering[Option[String]] = new Ordering[Option[String]] {
    override def compare(a: Option[String], b: Option[String]): Int = (a, b) match {
      case (None, None) => 0
      case (None, _) => if (nullsFirst(direction)) -1 else 1
      case (_, None) => if (nullsFirst(direction)) 1 else -1
      case (Some(x), Some(y)) => if (direction == SortDirection.ASC) x.compareTo(y) else y.compareTo(x)
    }
  }

  /** The order within a group: the sort, nulls ranked natively, then the ID. Equal size and area leave those sorts to the ID. */
  private def sortThenId(sort: SearchSort): Ordering[Dated] = {
    def sortKey(a: Dated): Option[String] = sort.field match {
      case FieldConst.Asset.ORIGINAL_CREATED_AT => a.taken.map(_.toString)
      case FieldConst.CREATED_AT => Some(a.imported.withOffsetSameInstant(ZoneOffset.UTC).toString)
      case FieldConst.UPDATED_AT => Some(a.updated.toInstant.toString)
      case FieldConst.Asset.FILENAME => Some(HexFormat.of.formatHex(SortKey.of(a.filename).bytes))
      case _ => Some("")
    }
    Ordering.by[Dated, Option[String]](sortKey)(nativeOrder(sort.direction)).orElse(Ordering.by[Dated, String](_.id))
  }

  private def expectedOrder(assets: List[Dated], grouping: SearchGrouping, sort: SearchSort): List[String] = {
    def day(a: Dated): Option[String] = a.taken.map(_.toLocalDate.toString)
    // Nulls are ranked independently at each ordering level
    val dayOrdering = Ordering.by[Dated, Option[String]](day)(nativeOrder(grouping.direction))
    assets.sorted(dayOrdering.orElse(sortThenId(sort))).map(_.id)
  }

  /** Members of each Location in path order, then the assets in none, each block in sort order then by ID */
  private def expectedLocationOrder(blocks: List[List[Dated]], sort: SearchSort): List[String] =
    blocks.flatMap(_.sorted(sortThenId(sort)).map(_.id))

  private def firstPage(grouping: SearchGrouping, sort: SearchSort, rpp: Int, text: Option[String] = None): GroupedSearchResult =
    searchGrouped(
      new SearchQuery(
        text = text,
        params = Map(FieldConst.Asset.IS_RECYCLED -> false),
        rpp = rpp,
        searchSort = List(sort),
        grouping = Some(grouping)))

  private def continue(
      cursor: SearchCursor,
      grouping: SearchGrouping,
      sort: SearchSort,
      rpp: Int,
      text: Option[String] = None): GroupedSearchResult =
    searchGrouped(
      new SearchQuery(
        text = text,
        params = Map(FieldConst.Asset.IS_RECYCLED -> false),
        rpp = rpp,
        searchSort = List(sort),
        grouping = Some(grouping),
        cursor = Some(cursor)
      ))

  private def ids(result: GroupedSearchResult): List[String] = result.assets.map(_.persistedId)

  /** Walks every page through encoded cursors, as a client would, and returns the IDs in order */
  private def traverse(grouping: SearchGrouping, sort: SearchSort, rpp: Int, text: Option[String] = None): List[String] = {
    var page = firstPage(grouping, sort, rpp, text)
    var walked = ids(page)
    while (page.nextCursor.isDefined) {
      val cursor = SearchCursor.decode(page.nextCursor.get.encode)
      cursor shouldEqual page.nextCursor.get
      page = continue(cursor, grouping, sort, rpp, text)
      page.continuesGroup shouldBe page.groups.headOption.exists(_.key.continues(cursor))
      page.assets.nonEmpty shouldBe true
      walked.size should be < 100
      walked = walked ++ ids(page)
    }
    walked
  }

  test("Cursor traversal matches the complete order for every grouping, sort field and direction") {

    /**
     * Setup:
     *
     * The fixture: 12 assets captured over four days (2026-09-03 to 2026-09-06), three a day and each imported an hour after
     * capture, with repeated capture times and file names, plus 4 undated assets sharing one import time. It is walked page by
     * page through encoded cursors, grouped by Date Taken.
     *
     * Assertions:
     *
     * For both group directions, every sort field (capture time, import time, last update, file name, size, area) and both sort
     * directions, the walk reproduces the complete order computed independently of SQL: the day, the sort with nulls where the
     * engine puts them, then the ID. Every cursor survives encoding, and every continuation is non-empty and flags whether it
     * continues the anchor's group.
     *
     * Edge cases:
     *
     * Ties on every sort key leave the order to the ID, and size and area tie for every asset. Walking one asset a page makes
     * every position an anchor, including both ends and each tie inside the undated group.
     */
    val assets = fixture()

    for {
      groupDirection <- SortDirection.values.toList
      field <- sortFields
      sortDirection <- SortDirection.values.toList
    } {
      val grouping = SearchGrouping(GroupBy.DateTaken, groupDirection)
      val sort = SearchSort(field, sortDirection)
      val expected = expectedOrder(assets, grouping, sort)
      withClue(s"$grouping $sort: ") {
        traverse(grouping, sort, rpp = 5) shouldEqual expected
      }
    }

    for (direction <- SortDirection.values.toList; field <- sortFields; sortDirection <- SortDirection.values.toList) {
      val grouping = SearchGrouping(GroupBy.DateTaken, direction)
      val sort = SearchSort(field, sortDirection)
      traverse(grouping, sort, rpp = 1) shouldEqual expectedOrder(assets, grouping, sort)
    }
  }

  private def flatPage(
      sort: SearchSort,
      rpp: Int,
      cursor: Option[SearchCursor] = None,
      text: Option[String] = None): SearchResult =
    search(
      new SearchQuery(
        text = text,
        params = Map(FieldConst.Asset.IS_RECYCLED -> false),
        rpp = rpp,
        searchSort = List(sort),
        cursor = cursor))

  /** Walks every page of a flat search through encoded cursors, as a client would, and returns the IDs in order */
  private def traverseFlat(sort: SearchSort, rpp: Int, text: Option[String] = None): List[String] = {
    val pages = List.unfold(Option(flatPage(sort, rpp, text = text))) {
      _.map {
        page =>
          page.nextCursor.foreach(cursor => SearchCursor.decode(cursor.encode) shouldEqual cursor)
          (page, page.nextCursor.map(cursor => flatPage(sort, rpp, Some(cursor), text)))
      }
    }
    pages.size should be < 100
    // Only a first page counts the matches, and only a last page may be short
    pages.map(_.total.isDefined) shouldEqual (true :: List.fill(pages.size - 1)(false))
    pages.init.foreach(_.records.size shouldBe rpp)
    pages.flatMap(_.records.map(_.persistedId))
  }

  test("A flat search walked by cursor matches the complete order for every sort field and direction") {

    /**
     * Setup:
     *
     * The fixture, walked ungrouped page by page through encoded cursors, five assets a page and then one.
     *
     * Assertions:
     *
     * For every sort field (capture time, import time, last update, file name, size, area) and both directions the walk
     * reproduces the complete order computed independently of SQL: the sort with nulls where the engine puts them, then the ID.
     * Every cursor survives encoding, only the first page carries the total, and every page but the last is full.
     *
     * Edge cases:
     *
     * Ties on every sort key leave the order to the ID, and size and area tie for every asset. Walking one asset a page makes
     * every position an anchor, including the step from the dated assets into the undated ones and each tie among those.
     */
    val assets = fixture()

    for (field <- sortFields; direction <- SortDirection.values.toList; rpp <- List(5, 1)) {
      val sort = SearchSort(field, direction)
      withClue(s"$sort, $rpp a page: ") {
        traverseFlat(sort, rpp) shouldEqual assets.sorted(sortThenId(sort)).map(_.id)
      }
    }
  }

  test("A file name sort walks names in natural order on both engines, through a cursor") {

    /**
     * Setup:
     *
     * One asset under each of `TestContext.NATURAL_NAMES`, imported in a shuffled order: a symbol, a leading number, a space
     * before a parenthesis, digit runs of one and two digits, an accent and case.
     *
     * Assertions:
     *
     * Sorted by file name and walked two to a page by cursor, they come in that order on both engines, which is the order
     * `SortKey.of` sorts the names in memory; descending walks the reverse.
     *
     * Edge cases:
     *
     * "IMG_9.jpg" comes before "img_10.jpg" and "a (2).jpg" before "A (10).jpg", which an order of the text alone would reverse.
     */
    val named = Random
      .shuffle(TestContext.NATURAL_NAMES)
      .map {
        name =>
          val asset = testContext.persistAsset()
          testApp.service.asset.rename(asset.persistedId, name)
          name -> asset.persistedId
      }
      .toMap
    TestContext.NATURAL_NAMES.reverse.sortBy(SortKey.of) shouldEqual TestContext.NATURAL_NAMES
    val expected = TestContext.NATURAL_NAMES.map(named)

    traverseFlat(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC), rpp = 2) shouldEqual expected
    traverseFlat(SearchSort(FieldConst.Asset.FILENAME, SortDirection.DESC), rpp = 2) shouldEqual expected.reverse
  }

  test("Frames captured within one second keep their order by the fraction, flat and grouped, through a cursor") {

    /**
     * Setup:
     *
     * Four assets captured within one second of one day: the whole second, a quarter and three quarters past it, and a
     * millisecond past it, persisted out of that order so the ID does not happen to agree with the capture time. Walked one asset
     * a page, flat and grouped by Date Taken, sorted by capture time in both directions.
     *
     * Assertions:
     *
     * The walk is the order of the fractions, in each direction, so a cursor anchored on a fractional capture time continues
     * exactly after it on both engines (text as stored on SQLite, a timestamp on PostgreSQL), and the grouped walk reads them as
     * one day.
     *
     * Edge cases:
     *
     * The whole second and the millisecond past it are the nearest pair, and the anchor's fraction has fewer digits than the next
     * asset's.
     */
    val second = LocalDateTime.of(2026, 9, 6, 10, 0, 0)
    val assets =
      List(750_000_000, 1_000_000, 250_000_000, 0).map(nanos => persistDated(second.withNano(nanos).toString, "burst.jpg"))
    val byFraction = assets.sortBy(_.taken.get.getNano).map(_.id)

    traverseFlat(SearchSort(FieldConst.Asset.ORIGINAL_CREATED_AT, SortDirection.ASC), rpp = 1) shouldEqual byFraction
    traverseFlat(SearchSort(FieldConst.Asset.ORIGINAL_CREATED_AT, SortDirection.DESC), rpp = 1) shouldEqual byFraction.reverse

    val grouping = SearchGrouping(GroupBy.DateTaken)
    val sort = SearchSort(FieldConst.Asset.ORIGINAL_CREATED_AT, SortDirection.ASC)
    traverse(grouping, sort, rpp = 1) shouldEqual byFraction
    val page = firstPage(grouping, sort, rpp = 1)
    page.groups.map(_.key) shouldEqual List(SearchGroupKey.Day(Some(second.toLocalDate)))
    page.groups.head.total shouldBe 4
  }

  test("A flat search under the Relevance sort continues by cursor in the order of the unpaged search") {

    /**
     * Setup:
     *
     * Assets named with "beach" on two days and one undated, two assets whose names do not match but whose album "Beach days"
     * does, and an unrelated asset, searched ungrouped for "beach" under the Relevance sort.
     *
     * Assertions:
     *
     * The unpaged search puts the album matches first and then the file-name matches, each newest capture first with the undated
     * one last. Walked two and one a page by cursor, the search returns the same assets in the same order.
     */
    val album = testApp.service.album.add("Beach days")
    val a1 = persistDated("2026-09-06T10:00:00", "beach-1.jpg").id
    val a2 = persistDated("2026-09-06T09:00:00", "two.jpg").id
    val a3 = persistDated("2026-09-06T11:00:00", "beach-3.jpg").id
    val b1 = persistDated("2026-09-05T08:00:00", "beach-4.jpg").id
    val b2 = persistDated("2026-09-05T07:00:00", "five.jpg").id
    val undated = persistUndated("beach-6.jpg").id
    persistDated("2026-09-06T12:00:00", "unrelated.jpg")
    testApp.service.album.addAssets(album.persistedId, Set(a2, b2))
    val beach = Some("beach")

    val unpaged = flatPage(SearchSort.Relevance, rpp = 50, text = beach)
    unpaged.records.map(_.persistedId) shouldEqual List(a2, b2, a3, a1, b1, undated)
    unpaged.nextCursor shouldBe None

    for (rpp <- List(2, 1)) withClue(s"$rpp a page: ") {
      traverseFlat(SearchSort.Relevance, rpp, beach) shouldEqual unpaged.records.map(_.persistedId)
    }
  }

  test("A flat cursor continues only the flat search it was issued for") {

    /**
     * Setup:
     *
     * The 16-asset fixture. A flat search sorted by file name gives a cursor from its first page of five; the same search grouped
     * by Date Taken gives another.
     *
     * Assertions:
     *
     * The flat cursor names the last asset of its page and continues the same search, at another page size too. It is refused
     * under another sort or direction, with Search text, and by the grouped search; the grouped search's cursor is refused by the
     * flat one.
     */
    val assets = fixture()
    val sort = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
    val expected = assets.sorted(sortThenId(sort)).map(_.id)
    val grouping = SearchGrouping(GroupBy.DateTaken)

    val cursor = flatPage(sort, rpp = 5).nextCursor.get
    cursor.id shouldBe expected(4)
    flatPage(sort, rpp = 6, Some(cursor)).records.map(_.persistedId) shouldEqual expected.slice(5, 11)

    intercept[SearchCursorException](flatPage(SearchSort(FieldConst.Asset.FILENAME, SortDirection.DESC), 5, Some(cursor)))
    intercept[SearchCursorException](flatPage(SearchSort(FieldConst.CREATED_AT, SortDirection.ASC), 5, Some(cursor)))
    intercept[SearchCursorException](flatPage(sort, 5, Some(cursor), text = Some("beach")))
    intercept[SearchCursorException](continue(cursor, grouping, sort, rpp = 5))
    intercept[SearchCursorException](flatPage(sort, 5, firstPage(grouping, sort, rpp = 5).nextCursor))
  }

  test("The cursor points at the last returned image and ends with the results") {

    /**
     * Setup:
     *
     * The 16-asset fixture (12 assets over four capture days, 4 undated). It is grouped by Date Taken, sorted by file name and
     * read 5 a page, then 16 a page.
     *
     * Assertions:
     *
     * Each page picks up where the previous one stopped, the cursor names the last asset returned, only the first page carries
     * the total, and the last page has no cursor.
     *
     * Edge cases:
     *
     * A first page that holds exactly every result has no cursor either.
     */
    val assets = fixture()
    val grouping = SearchGrouping(GroupBy.DateTaken)
    val sort = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
    val expected = expectedOrder(assets, grouping, sort)

    val page1 = firstPage(grouping, sort, rpp = 5)
    ids(page1) shouldEqual expected.take(5)
    page1.nextCursor.get.id shouldBe expected(4)
    page1.total shouldBe Some(16)

    // A continuation skips the overall count; the first page set it
    val page2 = continue(page1.nextCursor.get, grouping, sort, 5)
    page2.total shouldBe None
    val page3 = continue(page2.nextCursor.get, grouping, sort, 5)
    ids(page3) shouldEqual expected.slice(10, 15)
    val page4 = continue(page3.nextCursor.get, grouping, sort, 5)
    ids(page4) shouldEqual expected.drop(15)
    page4.nextCursor shouldBe None

    val exact = firstPage(grouping, sort, rpp = 16)
    ids(exact) shouldEqual expected
    exact.nextCursor shouldBe None
  }

  test("Deleting the anchor or inserting before it does not skip or repeat images") {

    /**
     * Setup:
     *
     * The 16-asset fixture (12 assets over four capture days, 4 undated). Its first page of 5, grouped by Date Taken and sorted
     * by file name, gives the cursor; then the anchor is recycled, and later an asset that sorts before the anchor is added.
     *
     * Assertions:
     *
     * After each change the continuation from the same cursor returns the same next five assets, while a fresh first page's total
     * follows the change.
     *
     * Edge cases:
     *
     * The anchor itself is no longer in the results when the search continues from it.
     */
    val assets = fixture()
    val grouping = SearchGrouping(GroupBy.DateTaken)
    val sort = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
    val expected = expectedOrder(assets, grouping, sort)

    val page1 = firstPage(grouping, sort, rpp = 5)
    val cursor = page1.nextCursor.get

    testApp.service.library.recycleAssets(Set(cursor.id))
    val afterDelete = continue(cursor, grouping, sort, 5)
    ids(afterDelete) shouldEqual expected.slice(5, 10)
    firstPage(grouping, sort, rpp = 5).total shouldBe Some(15)

    persistDated("2026-09-06T09:00:00", "img00.jpg")
    val afterInsert = continue(cursor, grouping, sort, 5)
    ids(afterInsert) shouldEqual expected.slice(5, 10)
    firstPage(grouping, sort, rpp = 5).total shouldBe Some(16)
    afterInsert.nextCursor.isDefined shouldBe true
  }

  test("A cursor is rejected for a different scope or ordering, and when malformed") {

    /**
     * Setup:
     *
     * The 16-asset fixture (12 assets over four capture days, 4 undated). The cursor comes from its first page of 5, grouped by
     * Date Taken and sorted by file name; a folder, a Location in Rome and a box around Rome serve as other scopes.
     *
     * Assertions:
     *
     * The cursor is refused when the text, the sort field or direction, the group direction or the grouping, the folder, the
     * Location, the bounding box, the subset, the people match or either date range differ, and decoding refuses an older
     * version, garbage, an empty object and an empty string. The same search still continues.
     *
     * Edge cases:
     *
     * A cursor with no day and a null sort value survives encoding, and a continuation may ask for another page size: it is not
     * part of the position.
     */
    fixture()
    val grouping = SearchGrouping(GroupBy.DateTaken)
    val sort = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
    val cursor = firstPage(grouping, sort, rpp = 5).nextCursor.get

    intercept[SearchCursorException](continue(cursor, grouping, sort, rpp = 5, text = Some("beach")))
    intercept[SearchCursorException](
      continue(cursor, grouping, SearchSort(FieldConst.Asset.FILENAME, SortDirection.DESC), rpp = 5))
    intercept[SearchCursorException](continue(cursor, grouping, SearchSort(FieldConst.CREATED_AT, SortDirection.ASC), rpp = 5))
    intercept[SearchCursorException](continue(cursor, SearchGrouping(GroupBy.DateTaken, SortDirection.ASC), sort, rpp = 5))

    ids(continue(cursor, grouping, sort, rpp = 6)).length shouldBe 6

    val folder = testApp.service.folder.add("scoped")
    val location = testApp.service.location.addLocation("Rome", 41.9, 12.5, None)
    def scoped(
        folderIds: Set[String] = Set(),
        locationIds: Set[String] = Set(),
        bbox: Option[BoundingBox] = None,
        subset: Option[TriageSubset] = None,
        peopleMatch: PeopleMatch = PeopleMatch.All,
        takenRange: Option[DateRange] = None,
        importedRange: Option[DateRange] = None) =
      searchGrouped(
        new SearchQuery(
          params = Map(FieldConst.Asset.IS_RECYCLED -> false),
          folderIds = folderIds,
          locationIds = locationIds,
          bbox = bbox,
          subset = subset,
          peopleMatch = peopleMatch,
          takenRange = takenRange,
          importedRange = importedRange,
          rpp = 5,
          searchSort = List(sort),
          grouping = Some(grouping),
          cursor = Some(cursor)
        ))
    intercept[SearchCursorException](scoped(folderIds = Set(folder.persistedId)))
    intercept[SearchCursorException](scoped(locationIds = Set(location.persistedId)))
    intercept[SearchCursorException](scoped(bbox = Some(BoundingBox(41.0, 12.0, 42.0, 13.0))))
    intercept[SearchCursorException](scoped(subset = Some(TriageSubset.NoLocation)))
    intercept[SearchCursorException](scoped(peopleMatch = PeopleMatch.Any))
    // A range that holds every asset of the fixture is still another search
    val everyDay = Some(DateRange(Some(LocalDate.parse("2026-01-01")), None))
    intercept[SearchCursorException](scoped(takenRange = everyDay))
    intercept[SearchCursorException](scoped(importedRange = everyDay))
    // A cursor from a day grouping does not continue a Location grouping of the same search
    intercept[SearchCursorException](continue(cursor, SearchGrouping(GroupBy.Location), sort, rpp = 5))

    val nullCursor = cursor.copy(key = None, sortValue = SortValue.Null)
    SearchCursor.decode(nullCursor.encode) shouldBe nullCursor
    val oldJson =
      ujson.read(new String(java.util.Base64.getUrlDecoder.decode(cursor.encode), java.nio.charset.StandardCharsets.UTF_8))
    oldJson("v") = 5
    val oldToken = java.util.Base64.getUrlEncoder.withoutPadding
      .encodeToString(ujson.write(oldJson).getBytes(java.nio.charset.StandardCharsets.UTF_8))
    intercept[SearchCursorException](SearchCursor.decode(oldToken)).getMessage shouldBe "Unsupported cursor version"

    intercept[SearchCursorException](SearchCursor.decode("not a cursor"))
    intercept[SearchCursorException](SearchCursor.decode("e30")) // {}
    intercept[SearchCursorException](SearchCursor.decode(""))

    ids(continue(cursor, grouping, sort, rpp = 5)).length shouldBe 5
  }

  test("A cursor whose values were edited is refused for the search it names") {

    /**
     * Setup:
     *
     * The 16-asset fixture, named "img…", and a cursor from the first page of five of each ordering: grouped by Date Taken, by
     * Location and by Sequence and sorted by file name, flat by capture time, and flat under the Relevance sort for "img". Each
     * is edited and keeps its fingerprint, as a client could edit the token.
     *
     * Assertions:
     *
     * A group key that is not what the grouping writes (a day, a first capture, a Location's path key with its ID), a sort value
     * of another kind than the sort's, and a capture time of another kind under the Relevance sort are each refused as a
     * malformed cursor, a 400 at the route, on both engines, before a statement compares them.
     *
     * Edge cases:
     *
     * The unedited cursors still continue their searches.
     */
    fixture()
    val sort = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
    val byDay = SearchGrouping(GroupBy.DateTaken)
    val byLocation = SearchGrouping(GroupBy.Location)
    val bySequence = SearchGrouping(GroupBy.Sequence)
    val byCapture = SearchSort(FieldConst.Asset.ORIGINAL_CREATED_AT, SortDirection.DESC)
    val img = Some("img")

    def refused(page: => Any): Unit =
      intercept[SearchCursorException](page).getMessage shouldBe "Malformed cursor"

    val dayCursor = firstPage(byDay, sort, rpp = 5).nextCursor.get
    refused(continue(dayCursor.copy(key = Some("not a day")), byDay, sort, rpp = 5))
    refused(continue(dayCursor.copy(sortValue = SortValue.Num(5)), byDay, sort, rpp = 5))
    refused(continue(dayCursor.copy(sortValue = SortValue.Real(0.5)), byDay, sort, rpp = 5))
    ids(continue(dayCursor, byDay, sort, rpp = 5)).length shouldBe 5

    // The fixture is in no Location and no Sequence, so the first page's cursor is in the trailing group
    val locationCursor = firstPage(byLocation, sort, rpp = 5).nextCursor.get
    refused(continue(locationCursor.copy(key = Some("rome")), byLocation, sort, rpp = 5))
    ids(continue(locationCursor, byLocation, sort, rpp = 5)).length shouldBe 5

    val sequenceCursor = firstPage(bySequence, sort, rpp = 5).nextCursor.get
    refused(continue(sequenceCursor.copy(key = Some("2026-09-06"), groupId = Some(sequenceCursor.id)), bySequence, sort, rpp = 5))
    ids(continue(sequenceCursor, bySequence, sort, rpp = 5)).length shouldBe 5

    val flatCursor = flatPage(byCapture, rpp = 5).nextCursor.get
    refused(flatPage(byCapture, 5, Some(flatCursor.copy(key = Some("2026-02-30")))))
    refused(flatPage(byCapture, 5, Some(flatCursor.copy(sortValue = SortValue.Num(5)))))
    flatPage(byCapture, 5, Some(flatCursor)).records.length shouldBe 5

    val relevanceCursor = flatPage(SearchSort.Relevance, rpp = 5, text = img).nextCursor.get
    refused(flatPage(SearchSort.Relevance, 5, Some(relevanceCursor.copy(sortValue = SortValue.Text("1"))), img))
    refused(flatPage(SearchSort.Relevance, 5, Some(relevanceCursor.copy(secondSortValue = Some(SortValue.Num(1)))), img))
    flatPage(SearchSort.Relevance, 5, Some(relevanceCursor), img).records.length shouldBe 5
  }

  test("Cursor traversal by Location matches the complete order for every sort field and direction") {

    /**
     * Setup:
     *
     * The 16-asset fixture (12 assets over four capture days, 4 undated). It is spread over Rome and Alba in the Italy category
     * and an uncategorized Berlin, with overlapping memberships: Rome holds 6, Berlin 8 (three shared with Rome), Alba 2, and 3
     * assets are in no Location.
     *
     * Assertions:
     *
     * For every sort field and direction, walking 5, 1 and 6 assets a page reproduces the Locations in path order (Berlin, then
     * Italy's Alba and Rome) and then the assets in none, each block in sort order then by ID. The first page counts each asset
     * once although some repeat across Locations, and its cursor names the Location by its path key and ID, the path key of a
     * categorized one carrying its category.
     *
     * Edge cases:
     *
     * Walking one asset a page makes each group boundary an anchor, and at six a page Rome fills exactly one page. Deleting the
     * anchor's Location mid-walk moves on to the trailing group, which its members in no other Location have joined.
     */
    val assets = fixture()
    val italy = testApp.service.location.addCategory("Italy")
    val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId))
    val alba = testApp.service.location.addLocation("Alba", 44.7, 8.0, Some(italy.persistedId))
    val berlin = testApp.service.location.addLocation("Berlin", 52.5, 13.4, None)
    // Overlapping memberships, a Location the size of a page, and a trailing group with every kind of tie
    val inRome = assets.slice(0, 6)
    val inBerlin = assets.slice(3, 9) ++ assets.slice(12, 14)
    val inAlba = assets.slice(9, 11)
    val inNone = assets.slice(11, 12) ++ assets.slice(14, 16)
    testApp.service.location.addAssets(rome.persistedId, inRome.map(_.id).toSet)
    testApp.service.location.addAssets(berlin.persistedId, inBerlin.map(_.id).toSet)
    testApp.service.location.addAssets(alba.persistedId, inAlba.map(_.id).toSet)
    val blocks = List(inBerlin, inAlba, inRome, inNone)
    val grouping = SearchGrouping(GroupBy.Location)

    for (field <- sortFields; sortDirection <- SortDirection.values.toList) {
      val sort = SearchSort(field, sortDirection)
      val expected = expectedLocationOrder(blocks, sort)
      withClue(s"$sort: ") {
        traverse(grouping, sort, rpp = 5) shouldEqual expected
        traverse(grouping, sort, rpp = 1) shouldEqual expected
        traverse(grouping, sort, rpp = 6) shouldEqual expected
      }
    }

    // Within a group the rows are one asset each; across groups an asset repeats, and the first page counts assets once
    val sort = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
    val page1 = firstPage(grouping, sort, rpp = 5)
    page1.total shouldBe Some(16)
    page1.groups.map(_.total) shouldEqual List(8)
    page1.nextCursor.map(cursor => (cursor.key, cursor.groupId)) shouldBe Some(
      (Some(pathKeyOf("Berlin")), Some(berlin.persistedId)))
    val cursorInRome = {
      var page = page1
      while (!page.groups.last.key.cursorGroupId.contains(rome.persistedId))
        page = continue(page.nextCursor.get, grouping, sort, 5)
      page.nextCursor.get
    }
    cursorInRome.key shouldBe Some(pathKeyOf("Italy", "Rome"))

    testApp.service.location.deleteById(rome.persistedId)
    val afterRome = expectedLocationOrder(List(inNone ++ assets.slice(0, 3)), sort)
    var cursor = Option(cursorInRome)
    var remaining = List.empty[String]
    while (cursor.isDefined) {
      val page = continue(cursor.get, grouping, sort, 5)
      remaining = remaining ++ ids(page)
      cursor = page.nextCursor
    }
    remaining shouldEqual afterRome
  }

  private val img = Some("img")

  /**
   * Makes the text "img" match the fixture in three sources: every file name, an album for a third of the assets and a person for
   * a quarter of them. Returns the Relevance of each asset: the score of the best source it is matched in.
   */
  private def rankByImg(assets: List[Dated]): Map[String, Int] = {
    val album = testApp.service.album.add("Img picks")
    val person = testApp.service.person.addPerson(Person(name = Some("Img Model")))
    val inAlbum = assets.zipWithIndex.collect { case (asset, index) if index % 3 == 0 => asset.id }.toSet
    val withPerson = assets.zipWithIndex.collect { case (asset, index) if index % 4 == 0 => asset.id }.toSet
    testApp.service.album.addAssets(album.persistedId, inAlbum)
    withPerson.foreach {
      id =>
        val asset: Asset = testApp.service.asset.getById(id)
        testContext.addTestFace(person, asset, Array.fill(FaceDetectionService.EMBEDDING_DIMENSIONS)(Random.nextFloat()))
    }
    assets
      .map(
        asset =>
          asset.id -> (if (withPerson(asset.id)) SearchSource.Person
                       else if (inAlbum(asset.id)) SearchSource.Album
                       else SearchSource.Document).relevance)
      .toMap
  }

  /** The order within a group under the Relevance sort: best match, then newest capture with the undated last, then the ID */
  private def relevanceThenId(relevance: Map[String, Int]): Ordering[Dated] =
    Ordering.by[Dated, (Int, Boolean, Long, String)](
      asset =>
        (-relevance(asset.id), asset.taken.isEmpty, -asset.taken.map(_.toEpochSecond(ZoneOffset.UTC)).getOrElse(0L), asset.id))

  test("Cursor traversal under the Relevance sort matches the complete order by day, in both directions") {

    /**
     * Setup:
     *
     * The 16-asset fixture (12 assets over four capture days, 4 undated). The text "img" matches every file name, an album holds
     * every third asset and a person is on every fourth, so an asset's Relevance is its best source: 5 for the person, 2 for the
     * album, 1 for the file name alone.
     *
     * Assertions:
     *
     * In both day directions, walking 1, 2 and 5 assets a page under the Relevance sort reproduces the order computed in Scala:
     * the day, the best Relevance, the newest capture with the undated last, then the ID.
     *
     * Edge cases:
     *
     * The fixture ties on Relevance and on capture time, and ranks an older capture above a newer one.
     */
    val assets = fixture()
    val relevance = rankByImg(assets)
    // The fixture has to tie on Relevance and on capture time, and to rank an older capture above a newer one
    relevance.values.toSet shouldBe Set(5, 2, 1)

    for (direction <- SortDirection.values.toList; rpp <- List(1, 2, 5)) {
      val grouping = SearchGrouping(GroupBy.DateTaken, direction)
      val dayOrdering = Ordering.by[Dated, Option[String]](_.taken.map(_.toLocalDate.toString))(nativeOrder(direction))
      withClue(s"$grouping, $rpp a page: ") {
        traverse(grouping, SearchSort.Relevance, rpp, img) shouldEqual
          assets.sorted(dayOrdering.orElse(relevanceThenId(relevance))).map(_.id)
      }
    }
  }

  test("Cursor traversal under the Relevance sort matches the complete order by Location") {

    /**
     * Setup:
     *
     * The 16-asset fixture, with "img" matching in three sources (`rankByImg`): Relevance 5 for the person, 2 for the album, 1
     * for the file name alone. The assets are spread over Rome and Berlin with overlapping memberships, both Locations and the
     * trailing group mixing dated and undated assets of every Relevance.
     *
     * Assertions:
     *
     * Walking 1, 2 and 5 assets a page reproduces Berlin, Rome and then the assets in none, each block by Relevance, the newest
     * capture with the undated last, then the ID.
     */
    val assets = fixture()
    val relevance = rankByImg(assets)
    val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5, None)
    val berlin = testApp.service.location.addLocation("Berlin", 52.5, 13.4, None)
    val inRome = assets.slice(0, 6) ++ assets.slice(12, 13)
    val inBerlin = assets.slice(3, 9) ++ assets.slice(13, 15)
    val inNone = assets.slice(9, 12) ++ assets.slice(15, 16)
    testApp.service.location.addAssets(rome.persistedId, inRome.map(_.id).toSet)
    testApp.service.location.addAssets(berlin.persistedId, inBerlin.map(_.id).toSet)
    val expected = List(inBerlin, inRome, inNone).flatMap(_.sorted(relevanceThenId(relevance)).map(_.id))

    for (rpp <- List(1, 2, 5)) withClue(s"$rpp a page: ") {
      traverse(SearchGrouping(GroupBy.Location), SearchSort.Relevance, rpp, img) shouldEqual expected
    }
  }

  test("A Relevance cursor carries the capture time beside the Relevance, and a column sort's cursor does not") {

    /**
     * Setup:
     *
     * The 16-asset fixture, with "img" matching in three sources (`rankByImg`). Grouped by Location with no Location defined,
     * first pages of 1 and 15 are read under the Relevance sort and of 1 under a file name sort.
     *
     * Assertions:
     *
     * A Relevance cursor names its asset with its Relevance and its capture time, survives encoding and continues the walk, while
     * a column sort's cursor carries no capture time.
     *
     * Edge cases:
     *
     * The cursor of an undated asset says so with an explicit null rather than omitting the capture time, and continues to the
     * last asset. A Relevance cursor without its capture time, or used under another sort, is refused.
     */
    val assets = fixture()
    val relevance = rankByImg(assets)
    val grouping = SearchGrouping(GroupBy.Location)
    val expected = assets.sorted(relevanceThenId(relevance))

    val cursor = firstPage(grouping, SearchSort.Relevance, 1, img).nextCursor.get
    cursor.id shouldBe expected.head.id
    cursor.sortValue shouldBe SortValue.Num(5)
    cursor.secondSortValue.isDefined shouldBe true
    SearchCursor.decode(cursor.encode) shouldBe cursor

    val last = firstPage(grouping, SearchSort.Relevance, 15, img).nextCursor.get
    last.id shouldBe expected(14).id
    last.secondSortValue shouldBe Some(SortValue.Null)
    SearchCursor.decode(last.encode) shouldBe last
    ids(continue(last, grouping, SearchSort.Relevance, 5, img)) shouldEqual List(expected(15).id)

    intercept[SearchCursorException](continue(cursor.copy(secondSortValue = None), grouping, SearchSort.Relevance, 1, img))
    val byFilename = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
    intercept[SearchCursorException](continue(cursor, grouping, byFilename, 1, img))

    val columnCursor = firstPage(grouping, byFilename, 1, img).nextCursor.get
    columnCursor.secondSortValue shouldBe None
    SearchCursor.decode(columnCursor.encode) shouldBe columnCursor
  }

  /** The frames written into one Sequence directly: the fixture is not in triage, where only the DAO's own write would take them */
  private def inSequence(frames: List[Dated]): String = {
    val sequenceId = BaseDao.genId
    testApp.txManager.withTransaction(
      frames.foreach(frame => update("UPDATE asset SET sequence_id = ? WHERE id = ?", sequenceId, frame.id)))
    sequenceId
  }

  /** Sequences by the first capture of their frames, those with none last, then the ID; each block ordered as given; then the rest */
  private def expectedSequenceOrder(
      groups: List[(String, List[Dated])],
      loose: List[Dated],
      within: Ordering[Dated]): List[String] = {
    def firstCapture(frames: List[Dated]): Option[Long] = frames.flatMap(_.taken).map(_.toEpochSecond(ZoneOffset.UTC)).minOption
    val ordered = groups.sortBy((id, frames) => (firstCapture(frames).isEmpty, firstCapture(frames).getOrElse(0L), id))
    (ordered.map(_._2) :+ loose).flatMap(_.sorted(within).map(_.id))
  }

  /**
   * The 16-asset fixture (12 assets over four capture days, 4 undated) in five Sequences: three frames on the 6th, three on the
   * 5th, a Sequence on the 4th with one undated frame, one with only undated frames and one of a single frame on the 3rd; five
   * are in none
   */
  private def sequenceFixture(assets: List[Dated]): (List[(String, List[Dated])], List[Dated]) = {
    val frames = List(
      assets.slice(0, 3),
      assets.slice(3, 6),
      List(assets(6), assets(12)),
      List(assets(13), assets(14)),
      List(assets(9))
    )
    val grouped = frames.flatten.map(_.id).toSet
    (frames.map(group => (inSequence(group), group)), assets.filterNot(asset => grouped(asset.id)))
  }

  test("Cursor traversal grouped by Sequence crosses every group into No sequence, for every sort field and direction") {

    /**
     * Setup:
     *
     * The 16-asset fixture in five Sequences, some partly or wholly undated, with five assets in none.
     *
     * Assertions:
     *
     * Walking by cursor returns the complete order for every sort field and direction and several page sizes: the Sequences by
     * first capture, those without one after those with one on both engines, then the ID; the sort within each group; No sequence
     * last.
     *
     * Edge cases:
     *
     * One asset a page makes every position an anchor, including every group boundary and every tie.
     */
    val assets = fixture()
    val (groups, loose) = sequenceFixture(assets)
    val grouping = SearchGrouping(GroupBy.Sequence)

    for (field <- sortFields; sortDirection <- SortDirection.values.toList) {
      val sort = SearchSort(field, sortDirection)
      val expected = expectedSequenceOrder(groups, loose, sortThenId(sort))
      withClue(s"$sort: ") {
        traverse(grouping, sort, rpp = 5) shouldEqual expected
        traverse(grouping, sort, rpp = 1) shouldEqual expected
        traverse(grouping, sort, rpp = 6) shouldEqual expected
      }
    }
  }

  test("Cursor traversal grouped by Sequence under the Relevance sort matches the complete order") {

    /**
     * Setup:
     *
     * The 16-asset fixture in five Sequences, the text "img" matching in three sources, so that the frames of a group differ in
     * Relevance.
     *
     * Assertions:
     *
     * Walking by cursor keeps the groups' order, with best match first, then the newest capture, within each group and within No
     * sequence.
     */
    val assets = fixture()
    val relevance = rankByImg(assets)
    val (groups, loose) = sequenceFixture(assets)
    val expected = expectedSequenceOrder(groups, loose, relevanceThenId(relevance))

    for (rpp <- List(1, 2, 5)) withClue(s"$rpp a page: ") {
      traverse(SearchGrouping(GroupBy.Sequence), SearchSort.Relevance, rpp, img) shouldEqual expected
    }
  }

  test("A Sequence cursor names the first capture and the Sequence, and its groups keep one count across pages") {

    /**
     * Setup:
     *
     * The 16-asset fixture in five Sequences. In order: one frame on the 3rd, two from the 4th, three from the 5th, three from
     * the 6th, two undated, and five in no Sequence, read at page sizes that end inside a group and on a boundary.
     *
     * Assertions:
     *
     * A cursor's key is the group's first capture and its group ID the Sequence; a Sequence with no first capture has the ID
     * alone, and No sequence has neither. A page that continues a group says so and repeats its count, the first page alone has
     * the total.
     *
     * Edge cases:
     *
     * A cursor belongs to its grouping: another's is refused.
     */
    val assets = fixture()
    val (groups, _) = sequenceFixture(assets)
    val List(onThe6th, onThe5th, onThe4th, undated, onThe3rd) = groups.map(_._1): @unchecked
    val grouping = SearchGrouping(GroupBy.Sequence)
    val sort = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)

    def counts(page: GroupedSearchResult): List[(Option[String], Int)] =
      page.groups.map(group => (group.key.cursorGroupId, group.total))

    // Ends inside the group of the 4th
    val first = firstPage(grouping, sort, rpp = 2)
    first.total shouldBe Some(16)
    counts(first) shouldEqual List((Some(onThe3rd), 1), (Some(onThe4th), 2))
    first.nextCursor.map(cursor => (cursor.key, cursor.groupId)) shouldBe
      Some((Some(LocalDateTime.parse("2026-09-04T12:00:00").toString), Some(onThe4th)))
    val second = continue(first.nextCursor.get, grouping, sort, rpp = 2)
    second.total shouldBe None
    second.continuesGroup shouldBe true
    counts(second) shouldEqual List((Some(onThe4th), 2), (Some(onThe5th), 3))

    // Ends inside the undated Sequence, and continues it into No sequence
    val inUndated = firstPage(grouping, sort, rpp = 10)
    inUndated.nextCursor.map(cursor => (cursor.key, cursor.groupId)) shouldBe Some((None, Some(undated)))
    counts(inUndated) shouldEqual
      List((Some(onThe3rd), 1), (Some(onThe4th), 2), (Some(onThe5th), 3), (Some(onThe6th), 3), (Some(undated), 2))
    val crossing = continue(inUndated.nextCursor.get, grouping, sort, rpp = 10)
    crossing.continuesGroup shouldBe true
    counts(crossing) shouldEqual List((Some(undated), 2), (None, 5))
    crossing.nextCursor shouldBe None

    // The last Sequence ends exactly at the page: the next page is No sequence alone, with no group to continue
    val boundary = firstPage(grouping, sort, rpp = 11)
    boundary.nextCursor.map(_.groupId) shouldBe Some(Some(undated))
    val trailing = continue(boundary.nextCursor.get, grouping, sort, rpp = 2)
    trailing.continuesGroup shouldBe false
    counts(trailing) shouldEqual List((None, 5))
    // Ends inside No sequence, and continues it
    trailing.nextCursor.map(cursor => (cursor.key, cursor.groupId)) shouldBe Some((None, None))
    val rest = continue(trailing.nextCursor.get, grouping, sort, rpp = 3)
    rest.continuesGroup shouldBe true
    counts(rest) shouldEqual List((None, 5))
    rest.assets.size shouldBe 3
    rest.nextCursor shouldBe None

    intercept[SearchCursorException](continue(first.nextCursor.get, SearchGrouping(GroupBy.Location), sort, rpp = 2))
  }

  test("Recycling the frame that set a Sequence's first capture moves no group, so nothing of it repeats") {

    /**
     * Setup:
     *
     * A Sequence of three frames, 10:00 to 12:00, another of two at 10:30 and 10:31, one more Sequence of three the next day and
     * one of a single frame the day after, read two a page by capture time. The first frame of the anchor's group is recycled
     * before the page is continued.
     *
     * Assertions:
     *
     * A group is ordered by the first capture of every frame carrying its Sequence, the trash's included, so the recycle moves
     * nothing: the group goes on with its last frame, the 10:30 Sequence follows, and no frame already shown comes back. A page
     * opening on a group continued says so, with its count down by one.
     *
     * Edge cases:
     *
     * A Sequence the anchor's frames left altogether moves on to the groups after it, with its frames in No sequence.
     */
    val sort = SearchSort(FieldConst.Asset.ORIGINAL_CREATED_AT, SortDirection.ASC)
    val grouping = SearchGrouping(GroupBy.Sequence)
    val moved = List(
      persistDated("2026-09-06T10:00:00", "a.jpg"),
      persistDated("2026-09-06T11:00:00", "b.jpg"),
      persistDated("2026-09-06T12:00:00", "c.jpg"))
    val following = List(persistDated("2026-09-06T10:30:00", "d.jpg"), persistDated("2026-09-06T10:31:00", "d2.jpg"))
    val staying = List(
      persistDated("2026-09-07T10:00:00", "e.jpg"),
      persistDated("2026-09-07T11:00:00", "f.jpg"),
      persistDated("2026-09-07T12:00:00", "g.jpg"))
    val last = persistDated("2026-09-08T10:00:00", "h.jpg")
    val movedId = inSequence(moved)
    val followingId = inSequence(following)
    inSequence(staying)
    val lastId = inSequence(List(last))

    val first = firstPage(grouping, sort, rpp = 2)
    ids(first) shouldEqual moved.take(2).map(_.id)
    testApp.service.library.recycleAssets(Set(moved.head.id))

    val second = continue(first.nextCursor.get, grouping, sort, rpp = 2)
    second.groups.map(group => (group.key.cursorGroupId, group.total)) shouldEqual
      List((Some(movedId), 2), (Some(followingId), 2))
    second.continuesGroup shouldBe true
    ids(second) shouldEqual List(moved(2).id, following.head.id)

    val third = continue(second.nextCursor.get, grouping, sort, rpp = 3)
    ids(third) shouldEqual following(1).id :: staying.take(2).map(_.id)
    testApp.service.library.recycleAssets(Set(staying.head.id))
    val fourth = continue(third.nextCursor.get, grouping, sort, rpp = 1)
    ids(fourth) shouldEqual List(staying(2).id)
    fourth.continuesGroup shouldBe true
    fourth.groups.map(_.total) shouldEqual List(2)

    // The anchor's frames left their Sequence: the page moves on, and they read under No sequence
    testApp.txManager.withTransaction(testApp.DAO.asset.clearSequence(staying.tail.map(_.id).toSet))
    val fifth = continue(fourth.nextCursor.get, grouping, sort, rpp = 5)
    fifth.continuesGroup shouldBe false
    fifth.groups.map(_.key.cursorGroupId) shouldEqual List(Some(lastId), None)
    ids(fifth) shouldEqual List(last.id, staying(1).id, staying(2).id)
  }

  test("Restoring a Sequence's earliest frame moves no group, so none is skipped") {

    /**
     * Setup:
     *
     * A Sequence of frames at 10:00 and 11:00, and another whose frame at 09:00 is in the trash and whose frame at 13:00 is not,
     * read two a page by capture time. The frame at 09:00 is restored before the page is continued.
     *
     * Assertions:
     *
     * The second Sequence is ordered by its frame in the trash, so it comes first and the restore moves it nowhere: every frame
     * out of the trash when the walk began is shown exactly once.
     *
     * Edge cases:
     *
     * Ordered by its frames out of the trash, the second Sequence would have come after the first, and the restore would have put
     * it behind the cursor, skipping it whole.
     */
    val sort = SearchSort(FieldConst.Asset.ORIGINAL_CREATED_AT, SortDirection.ASC)
    val grouping = SearchGrouping(GroupBy.Sequence)
    val shown = List(persistDated("2026-09-06T10:00:00", "a.jpg"), persistDated("2026-09-06T11:00:00", "b.jpg"))
    val restored = persistDated("2026-09-06T09:00:00", "c.jpg")
    val later = persistDated("2026-09-06T13:00:00", "d.jpg")
    inSequence(shown)
    inSequence(List(restored, later))
    testApp.service.library.recycleAssets(Set(restored.id))

    val first = firstPage(grouping, sort, rpp = 2)
    testApp.service.library.restoreRecycledAssets(Set(restored.id))
    val second = continue(first.nextCursor.get, grouping, sort, rpp = 2)

    (ids(first) ++ ids(second)) shouldEqual List(later.id, shown.head.id, shown(1).id)
    second.nextCursor shouldBe None
  }

  test("Moving a Sequence's earliest frame out of it moves its group, so the next page repeats what was shown of it") {

    /**
     * Setup:
     *
     * A Sequence of triaged frames at 10:00:00 and 10:00:40, and another of frames at 10:00:10 and 10:00:20, read three a page by
     * capture time, so the first page ends inside the second Sequence. The first Sequence's 10:00:00 frame is then sorted, which
     * takes it out of triage and so out of the Sequence.
     *
     * Assertions:
     *
     * No frame carries the Sequence at 10:00:00 any more, so its first capture moves to 10:00:40, after the cursor's: the next
     * page goes on with the second Sequence and then brings the first again, under a header of its own, with its 10:00:40 frame
     * shown on the first page. The server keeps no record of what a client was shown; the grid drops a cell it already shows as a
     * page lands (`dropRepeatedCells` in `infinite-scroll.js`), so the frame keeps one cell.
     */
    val sort = SearchSort(FieldConst.Asset.ORIGINAL_CREATED_AT, SortDirection.ASC)
    val grouping = SearchGrouping(GroupBy.Sequence)
    val moved = List(
      persistDated("2026-09-06T10:00:00", "a.jpg", isTriaged = true),
      persistDated("2026-09-06T10:00:40", "b.jpg", isTriaged = true))
    val overtaken = List(persistDated("2026-09-06T10:00:10", "c.jpg"), persistDated("2026-09-06T10:00:20", "d.jpg"))
    val movedId = inSequence(moved)
    val overtakenId = inSequence(overtaken)

    val first = firstPage(grouping, sort, rpp = 3)
    ids(first) shouldEqual List(moved.head.id, moved(1).id, overtaken.head.id)
    testApp.service.library.sortAssets(Set(moved.head.id)) shouldBe 1

    val second = continue(first.nextCursor.get, grouping, sort, rpp = 3)
    second.groups.map(_.key.cursorGroupId) shouldEqual List(Some(overtakenId), Some(movedId), None)
    ids(second) shouldEqual List(overtaken(1).id, moved(1).id, moved.head.id)
  }

  test("Text of exclusions alone is traversed under the Relevance sort by the tiebreakers") {

    /**
     * Setup:
     *
     * The 16-asset fixture (12 assets over four capture days, 4 undated). It is searched with `-nothing`, an exclusion that
     * matches no asset, three assets a page.
     *
     * Assertions:
     *
     * Every asset scores no Relevance, so grouped by Location and by Date Taken the walk follows the tiebreakers alone: the
     * newest capture with the undated last, then the ID.
     */
    val assets = fixture()
    val nothing = assets.map(_.id -> 0).toMap
    val excluded = Some("-nothing")

    traverse(SearchGrouping(GroupBy.Location), SearchSort.Relevance, rpp = 3, excluded) shouldEqual
      assets.sorted(relevanceThenId(nothing)).map(_.id)
    val byDay = SearchGrouping(GroupBy.DateTaken)
    val dayOrdering = Ordering.by[Dated, Option[String]](_.taken.map(_.toLocalDate.toString))(nativeOrder(byDay.direction))
    traverse(byDay, SearchSort.Relevance, rpp = 3, excluded) shouldEqual
      assets.sorted(dayOrdering.orElse(relevanceThenId(nothing))).map(_.id)
  }
}
