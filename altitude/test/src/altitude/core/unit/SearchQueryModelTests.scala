package altitude.core.unit

import java.time.LocalDate
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.FieldConst
import altitude.core.models.SceneEmbedding
import altitude.core.util.BatchOp
import altitude.core.util.BoundingBox
import altitude.core.util.DateRange
import altitude.core.util.Described
import altitude.core.util.DescribedPart
import altitude.core.util.DescribeRanking
import altitude.core.util.GroupBy
import altitude.core.util.PeopleMatch
import altitude.core.util.ResolvedSearchText
import altitude.core.util.SearchCursor
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SortDirection
import altitude.core.util.SortValue
import altitude.core.util.TriageSubset

@DoNotDiscover class SearchQueryModelTests extends funsuite.AnyFunSuite {

  private val june = Some(DateRange(Some(LocalDate.parse("2024-06-01")), Some(LocalDate.parse("2024-06-30"))))
  private val byName = SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)
  private val ranking = DescribeRanking(SceneEmbedding(IArray(1f)), minCosine = 0, limit = 1, weakerRatio = 0)

  /** A sorted search with a page size, and beside each field's name a copy of it that differs in that field alone */
  private val search = new SearchQuery(rpp = 10, searchSort = List(byName))
  private val copies = Map(
    "text" -> search.copy(text = Some("beach")),
    "params" -> search.copy(params = SearchQuery.TRIAGE_VIEW),
    "folderIds" -> search.copy(folderIds = Set("folder-1")),
    "personIds" -> search.copy(personIds = Set("person-1")),
    "peopleMatch" -> search.copy(peopleMatch = PeopleMatch.Any),
    "albumIds" -> search.copy(albumIds = Set("album-1")),
    "locationIds" -> search.copy(locationIds = Set("location-1")),
    "fieldValues" -> search.copy(fieldValues = Map("field-1" -> Set("preset-1"))),
    "takenRange" -> search.copy(takenRange = june),
    "importedRange" -> search.copy(importedRange = june),
    "bbox" -> search.copy(bbox = Some(BoundingBox(48.8, 2.2, 48.9, 2.4))),
    "subset" -> search.copy(subset = Some(TriageSubset.NoFolder)),
    "exceptIds" -> search.copy(exceptIds = Set("asset-1")),
    "showsHidden" -> search.copy(showsHidden = true),
    "rpp" -> search.copy(rpp = 20),
    "searchSort" -> search.copy(searchSort = List(byName.copy(direction = SortDirection.DESC))),
    "grouping" -> search.copy(grouping = Some(SearchGrouping(GroupBy.Location))),
    "cursor" -> search.copy(cursor = Some(SearchCursor(None, None, SortValue.Null, "asset-1", scope = "fingerprint"))),
    "resolvedText" -> search.copy(resolvedText = Some(ResolvedSearchText(Seq()))),
    "plotsLocations" -> search.copy(plotsLocations = false),
    "totalCap" -> search.copy(totalCap = 7),
    "countsTotal" -> search.copy(countsTotal = false),
    "textProbeLimit" -> search.copy(textProbeLimit = 7),
    "describeExactLimit" -> search.copy(describeExactLimit = 7),
    "described" -> search.copy(described = Some(Described(ranking, Some(DescribedPart.Nearer))))
  )

  test("Search queries reject an invalid results-per-page value") {

    /**
     * Setup:
     *
     * A search query asked for -1 results per page.
     *
     * Assertions:
     *
     * The query is refused when it is constructed.
     */
    intercept[IllegalArgumentException] {
      new SearchQuery(rpp = -1)
    }
  }

  test("The Relevance sort needs Search text with a usable term") {

    /**
     * Setup:
     *
     * Queries sorted by Relevance: one with the text "beach", one without text, and one whose text "- OR" has no usable term.
     *
     * Assertions:
     *
     * Only the query with a usable term is accepted, as a text search.
     *
     * Edge cases:
     *
     * Text that parses to nothing counts as no text.
     */
    new SearchQuery(text = Some("beach"), searchSort = List(SearchSort.Relevance)).isText shouldBe true
    intercept[IllegalArgumentException](new SearchQuery(searchSort = List(SearchSort.Relevance)))
    intercept[IllegalArgumentException](new SearchQuery(text = Some("- OR"), searchSort = List(SearchSort.Relevance)))
  }

  test("A date range requires at least one bound and rejects an end before its start") {

    /**
     * Setup:
     *
     * Date ranges with both ends, with one end, with one day as both ends, with no end, and with the first day after the last.
     *
     * Assertions:
     *
     * A range with both ends or either one is accepted; one with no end or with its first day after its last is refused.
     *
     * Edge cases:
     *
     * One day as both ends is a range of that single day.
     */
    val first = LocalDate.parse("2024-06-01")
    val last = LocalDate.parse("2024-06-30")

    DateRange(Some(first), Some(last)).to shouldBe Some(last)
    DateRange(Some(first), None).to shouldBe None
    DateRange(None, Some(last)).from shouldBe None
    DateRange(Some(first), Some(first)).from shouldBe Some(first)

    intercept[IllegalArgumentException](DateRange(None, None))
    intercept[IllegalArgumentException](DateRange(Some(last), Some(first)))
  }

  test("Date ranges display their bounds with three-letter month abbreviations") {

    /**
     * Setup:
     *
     * Ranges within one year and across two, a single day, ranges open at either end, and the 8th of every month of 2024.
     *
     * Assertions:
     *
     * A range within a year names the year once, at the end; across two years each end has its year; a single day reads once; an
     * open range reads `from` or `until` its day. Every month is its English three letters, a fixed table like `MONTHS` in the
     * date field's `date-range.js`.
     *
     * Edge cases:
     *
     * September is `Sep`, where British English abbreviates it `Sept`.
     */
    def day(iso: String) = Some(LocalDate.parse(iso))

    DateRange(day("2024-06-01"), day("2024-06-30")).label shouldBe "1 Jun – 30 Jun 2024"
    DateRange(day("2023-12-28"), day("2024-01-03")).label shouldBe "28 Dec 2023 – 3 Jan 2024"
    DateRange(day("2024-06-08"), day("2024-06-08")).label shouldBe "8 Jun 2024"
    DateRange(day("2024-06-08"), None).label shouldBe "from 8 Jun 2024"
    DateRange(None, day("2024-06-21")).label shouldBe "until 21 Jun 2024"
    DateRange(day("2024-09-08"), day("2024-09-21")).label shouldBe "8 Sep – 21 Sep 2024"

    val months = List("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    for ((month, index) <- months.zipWithIndex) {
      val eighth = Some(LocalDate.of(2024, index + 1, 8))
      DateRange(eighth, eighth).label shouldBe s"8 $month 2024"
    }
  }

  test("A query's log text includes only the count of its Exclusions") {

    /**
     * Setup:
     *
     * A query that leaves two assets out.
     *
     * Assertions:
     *
     * Its text, which log lines hold, says how many assets it leaves out and names neither.
     */
    val text = new SearchQuery(exceptIds = Set("asset-1", "asset-2")).toString

    text.contains("exceptIds=2,") shouldBe true
    text.contains("asset-") shouldBe false
  }

  test("Every filter but the view and the folder can part an asset from its Stack's primary") {

    /**
     * Setup:
     *
     * For each field of a search query, a search that differs from an unfiltered one in that field alone, and one of a flag that
     * is no view's.
     *
     * Assertions:
     *
     * The filters that can find a hidden asset and not its primary are told from the fields that cannot: the view, the folder,
     * the map area and the Triage subset, which a primary is looked for without, and all that filters nothing. A new field counts
     * as one that can until it is named among those that cannot, so that no search loses a hidden asset.
     */
    copies.collect { case (field, copy) if copy.canSplitStacks => field }.toSet shouldBe
      Set("text", "personIds", "peopleMatch", "albumIds", "locationIds", "fieldValues", "takenRange", "importedRange")
    search.copy(params = Map(FieldConst.Asset.IS_RECYCLED -> false, "media_type" -> "video")).canSplitStacks shouldBe true
  }

  test("Changing a query field changes the cursor fingerprint unless the field is no part of what the search asks") {

    /**
     * Setup:
     *
     * A sorted search with a page size and, for each field of a search query, a copy that differs in that field alone. The Date
     * Taken and the Date Imported copies have the same days.
     *
     * Assertions:
     *
     * There is one copy for each field of the query and no other, so a new field fails here until it has a copy. Each copy has a
     * fingerprint that neither the search nor another copy has, so a cursor of one cannot continue another, except the copies
     * that differ in the page size, the cursor, the Exclusions, the resolved text, whether the map has pins, a Describe search's
     * part or one of the four tuning values: those keep the search's fingerprint. Those fields are the ones `SearchQuery.BESIDE`
     * names.
     *
     * Edge cases:
     *
     * The same days as a Date Taken range and as a Date Imported range are two searches. The same people named in another order,
     * and the same view's flags given in another order, are one search. A search built twice has one fingerprint.
     */
    val notAsked = Set(
      "rpp",
      "cursor",
      "exceptIds",
      "resolvedText",
      "plotsLocations",
      "described",
      "totalCap",
      "countsTotal",
      "textProbeLimit",
      "describeExactLimit")
    def fingerprint(query: SearchQuery): String =
      SearchCursor.scopeFingerprint(query, repositoryId = "repo-1", dbEngine = "sqlite")

    val fields = search.productElementNames.toList
    copies.keySet shouldBe fields.toSet
    SearchQuery.BESIDE shouldBe notAsked

    for ((field, copy) <- copies) withClue(field) {
      val differing = fields.zip(search.productIterator.zip(copy.productIterator)).collect {
        case (name, (before, after)) if before != after => name
      }
      differing shouldBe List(field)
      (fingerprint(copy) == fingerprint(search)) shouldBe notAsked(field)
    }

    val fingerprints = (copies -- notAsked).values.map(fingerprint).toList
    fingerprints.distinct.size shouldBe fingerprints.size

    fingerprint(new SearchQuery(rpp = 10, searchSort = List(byName))) shouldBe fingerprint(search)
    fingerprint(search.copy(personIds = Set("person-1", "person-2"))) shouldBe
      fingerprint(search.copy(personIds = Set("person-2", "person-1")))
    val (notRecycled, notTriaged) = (FieldConst.Asset.IS_RECYCLED -> false, FieldConst.Asset.IS_TRIAGED -> false)
    fingerprint(search.copy(params = Map(notRecycled, notTriaged))) shouldBe
      fingerprint(search.copy(params = Map(notTriaged, notRecycled)))
  }

  test("Describe cursor fingerprints distinguish the exact description, filters, and query variants") {

    /**
     * Setup:
     *
     * Fingerprints of a Describe search of the repository view, varied by description, repository, engine and each filter in
     * turn; of the same filters with no description; and of the search sorted by file name, in each of its two parts and in the
     * other direction.
     *
     * Assertions:
     *
     * Every fingerprint differs, so a cursor of one cannot continue another, and a Describe search's fingerprint is stable.
     *
     * Edge cases:
     *
     * A description is fingerprinted as written, so another case or an extra space is another search, and so is Search text of
     * the same words. Each part of a sorted Describe search has its own fingerprint.
     */
    val june = DateRange(Some(LocalDate.parse("2024-06-01")), Some(LocalDate.parse("2024-06-30")))
    def view(triaged: Boolean): Map[String, Any] =
      Map[String, Any](FieldConst.Asset.IS_RECYCLED -> false) ++ Option.unless(triaged)(FieldConst.Asset.IS_TRIAGED -> false)
    val unfiltered = new SearchQuery(params = view(triaged = false))
    val filtered = List(
      new SearchQuery(params = view(triaged = true)),
      new SearchQuery(params = view(triaged = false), text = Some("beach")),
      new SearchQuery(params = view(triaged = false), folderIds = Set("trips")),
      new SearchQuery(params = view(triaged = false), personIds = Set("alice")),
      new SearchQuery(params = view(triaged = false), personIds = Set("alice", "bob")),
      new SearchQuery(params = view(triaged = false), personIds = Set("alice", "bob"), peopleMatch = PeopleMatch.Any),
      new SearchQuery(params = view(triaged = false), locationIds = Set("lisbon")),
      new SearchQuery(params = view(triaged = false), takenRange = Some(june)),
      new SearchQuery(params = view(triaged = false), importedRange = Some(june))
    )

    def fingerprint(
        description: String = "a cactus",
        query: SearchQuery = unfiltered,
        repositoryId: String = "repo-1",
        dbEngine: String = "sqlite",
        part: Option[DescribedPart] = None): String =
      SearchCursor.describeFingerprint(description, query, repositoryId, dbEngine, part)
    def byName(direction: SortDirection): SearchQuery =
      new SearchQuery(params = view(triaged = false), searchSort = List(SearchSort(FieldConst.Asset.FILENAME, direction)))
    def withoutDescription(query: SearchQuery): String =
      SearchCursor.scopeFingerprint(query, repositoryId = "repo-1", dbEngine = "sqlite")

    val fingerprints = List(
      fingerprint(),
      fingerprint(description = "a man in a suit"),
      fingerprint(repositoryId = "repo-2"),
      fingerprint(dbEngine = "postgres"),
      fingerprint(description = "A cactus"),
      fingerprint(description = "a  cactus"),
      withoutDescription(new SearchQuery(params = view(triaged = false), text = Some("a cactus"))),
      fingerprint(query = byName(SortDirection.ASC), part = Some(DescribedPart.Nearer)),
      fingerprint(query = byName(SortDirection.ASC), part = Some(DescribedPart.Weaker)),
      fingerprint(query = byName(SortDirection.DESC), part = Some(DescribedPart.Nearer))
    ) ++ filtered.map(query => fingerprint(query = query)) ++ (unfiltered :: filtered).map(withoutDescription)

    fingerprints.distinct.size shouldBe fingerprints.size
    fingerprint() shouldBe fingerprints.head
    fingerprint(query = new SearchQuery(params = view(triaged = false), takenRange = Some(june))) shouldBe
      fingerprint(query = filtered(7))
  }

  test("A cursor token preserves the Describe search's distance") {

    /**
     * Setup:
     *
     * Cursors whose positions are cosine distances no short decimal spells: a third, the smallest positive double, a distance
     * past 1, and a widened float.
     *
     * Assertions:
     *
     * Each decodes from its token bit for bit, so a page continues exactly after the row the cursor names.
     */
    List(1.0 / 3, java.lang.Double.MIN_VALUE, 1.0000001192092896, 0.9400720596313477f.toDouble).foreach {
      distance =>
        val cursor = SearchCursor(None, None, SortValue.Real(distance), "asset-1", scope = "fingerprint")
        SearchCursor.decode(cursor.encode) shouldBe cursor
    }
  }

  test("A bounding box validates south, west, north, and east bounds and handles the antimeridian") {

    /**
     * Setup:
     *
     * A Paris box with spaces around its values, a box across the date line, and malformed or out-of-range strings.
     *
     * Assertions:
     *
     * A valid box parses into its edges, round-trips through its string form and knows whether it crosses the antimeridian; every
     * malformed or out-of-range string is refused.
     *
     * Edge cases:
     *
     * A west edge greater than the east edge crosses the date line; a south edge north of the north edge is refused.
     */
    val box = BoundingBox.parse(" 48.8, 2.2, 48.9 ,2.4")
    box shouldBe BoundingBox(48.8, 2.2, 48.9, 2.4)
    box.crossesAntimeridian shouldBe false
    BoundingBox.parse(box.toString) shouldBe box

    BoundingBox.parse("-1,179,1,-179").crossesAntimeridian shouldBe true

    List("", "1,2,3", "1,2,3,4,5", "a,2,3,4", "91,0,92,1", "0,181,1,182", "0,0,-1,1", "NaN,0,1,1").foreach {
      text =>
        withClue(text) {
          intercept[IllegalArgumentException](BoundingBox.parse(text))
        }
    }
  }

  test("Whole-search Batch ops round-trip through their API values and reject unknown values") {

    /**
     * Setup:
     *
     * Every Batch op on a whole search, and values no op has.
     *
     * Assertions:
     *
     * Each op's API value reads back as that op, so no two share one. A value no op has names none.
     *
     * Edge cases:
     *
     * An empty value, an op's value in another case, and Curate Selected, which takes picked assets alone, name none.
     */
    for (op <- BatchOp.values) withClue(op)(BatchOp.fromApiValue(op.apiValue) shouldBe Some(op))

    for (value <- List("", "moves", "Move", "curate")) withClue(s"[$value]")(BatchOp.fromApiValue(value) shouldBe None)
  }

  test("A Batch op submission URL fills its route with the given Library ID") {

    /**
     * Setup:
     *
     * The Batch ops on a whole search, and a Library's ID.
     *
     * Assertions:
     *
     * An op's submit URL is its route's path with the ID in the place of the Library, for an op of the shared dialog and for one
     * with a dialog of its own, and no op's URL has a path parameter left.
     */
    BatchOp.RemoveFromAlbum.submitUrl("library-1") shouldBe "/htmx/batch/r/library-1/remove-from-album"
    BatchOp.AddToLocation.submitUrl("library-1") shouldBe "/htmx/location/r/library-1/assets"
    for (op <- BatchOp.values) withClue(op)(op.submitUrl("library-1").contains(":") shouldBe false)
  }
}
