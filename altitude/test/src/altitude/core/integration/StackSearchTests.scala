package altitude.core.integration

import altitude.test.TestContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.OptionValues.*
import org.scalatest.matchers.should.Matchers.*

import scala.annotation.tailrec

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.search.SearchQueries
import altitude.core.models.Asset
import altitude.core.models.BatchCounts
import altitude.core.models.CountedAssets
import altitude.core.models.CustomFieldType
import altitude.core.models.Folder
import altitude.core.models.Person
import altitude.core.util.DateRange
import altitude.core.util.GroupBy
import altitude.core.util.SearchCursor
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SortDirection
import altitude.core.util.TriageSubset

/** What a search shows of a Stack, what its counts say, and which indexes tell */
@DoNotDiscover class StackSearchTests(override val testApp: Altitude) extends Stacks with SearchPlans with WholeSearches {

  /** An asset taken on the day of June 2024, imported on the same day of July */
  private def insertTaken(
      day: Int,
      name: String = "lake.jpg",
      folder: Option[Folder] = None,
      isTriaged: Boolean = false): Asset = {
    val asset = testContext.insertAsset(testContext.makeAsset(filename = name, folder = folder, isTriaged = isTriaged))
    testContext.setAssetDates(
      asset.persistedId,
      Some(LocalDateTime.of(2024, 6, day, 12, 0)),
      OffsetDateTime.parse(f"2024-07-$day%02dT12:00:00Z"))
    asset
  }

  private def sortBy(field: String) = List(SearchSort(field, SortDirection.DESC))

  /** Every result of the query, read three at a time, and the total that its first page gives */
  private def paged(query: SearchQuery): (List[String], Int) = {
    @tailrec def pages(cursor: Option[SearchCursor], read: List[String], total: Int): (List[String], Int) = {
      val page = query.paged(3, cursor)
      val (assets, counted, next) =
        if (query.isGrouped) {
          val found = testApp.service.librarySearch.searchGrouped(page); (found.assets, found.total, found.nextCursor)
        } else { val found = testApp.service.librarySearch.search(page); (found.records, found.total, found.nextCursor) }
      val (all, first) = (read ++ assets.map(_.persistedId), counted.getOrElse(total))
      if (next.isEmpty) (all, first) else pages(next, all, first)
    }
    pages(None, Nil, 0)
  }

  private def found(query: SearchQuery): Set[String] = paged(query.copy(searchSort = sortBy(FieldConst.CREATED_AT)))._1.toSet

  test("A Stack is one result on every page, in every group and in every count") {

    /**
     * Setup:
     *
     * Nine assets of a folder and one of its subfolder, taken on two days a few apart. Five in the folder are a Stack, whose
     * hidden assets are spread over both days, so that every page of three results would hold one.
     *
     * Assertions:
     *
     * Paged by any sort and grouping, the results are the primary and the assets in no Stack, each once, in order, and the total
     * is their number. A day's count leaves out what the Stack hides. So do the folder counts, and the parent's is still the sum
     * of what searches of the two folders find.
     *
     * Edge cases:
     *
     * With the Stack ended, every asset is a result again.
     */
    val folder = testApp.service.folder.add("Trips")
    val below = testApp.service.folder.add("Lisbon", parentId = folder.id)
    val assets = (1 to 9).toList.map(n => insertTaken(if (n % 2 == 0) 8 else 7, name = f"img$n%02d.jpg", Some(folder)))
    val inSubfolder = insertTaken(7, folder = Some(below))
    val (primary, hidden) = (assets(4), List(assets(0), assets(1), assets(6), assets(7)))
    stacked(primary :: hidden*)
    val shown = ids(inSubfolder :: assets*) -- ids(hidden*)

    val flat = new SearchQuery(params = BROWSE, folderIds = Set(folder.persistedId))
    val fields =
      List(FieldConst.CREATED_AT, FieldConst.Asset.ORIGINAL_CREATED_AT, FieldConst.Asset.FILENAME, FieldConst.Asset.SIZE_BYTES)
    for (field <- fields; grouping <- None :: List(GroupBy.DateTaken, GroupBy.Location).map(by => Some(SearchGrouping(by))))
      withClue(s"$field, $grouping: ") {
        val (results, total) = paged(flat.copy(rpp = 3, searchSort = sortBy(field), grouping = grouping))
        results.toSet shouldBe shown
        results should have size shown.size
        total shouldBe shown.size
      }

    val byDay = testApp.service.librarySearch.searchGrouped(
      flat.copy(rpp = 50, searchSort = sortBy(FieldConst.CREATED_AT), grouping = Some(SearchGrouping(GroupBy.DateTaken))))
    byDay.groups.map(_.total) shouldBe List(2, 4)

    val counts = testApp.service.search.countByFolder(CountedAssets.Sorted)
    (counts(folder.persistedId), counts(below.persistedId)) shouldBe ((5, 1))
    testApp.service.librarySearch.cappedCount(flat) shouldBe 6

    testApp.service.stack.unstack(ids(primary))
    found(flat) shouldBe ids(inSubfolder :: assets*)
  }

  test("A search that finds a hidden asset and not its primary shows the asset itself") {

    /**
     * Setup:
     *
     * Two Stacks of two in Browse. In the first, the hidden asset alone has a Person, a name that a text finds, an album, a
     * Location, a Field value and a day. In the second, the primary has all of these too.
     *
     * Assertions:
     *
     * Each such search, and one of several filters together, finds the first Stack's hidden asset and the second one's primary,
     * and counts the same. The primary that does not match is not shown in its place.
     *
     * Edge cases:
     *
     * The album's and the Location's counts are what a search of each finds. A text that excludes the hidden asset's word finds
     * the first primary.
     */
    val person = testApp.service.person.addPerson(Person())
    val album = testApp.service.album.add("Best")
    val location = testApp.service.location.addLocation("Beach", 38.7, -9.1)
    val printed = testApp.service.customField.add("Printed", CustomFieldType.Boolean).persistedId
    def matching(): Asset = {
      val asset = insertTaken(20, name = "beach.jpg")
      testContext.addTestFace(person, asset, TestContext.unitVector(1)): Unit
      testApp.service.customFieldValue.add(ids(asset), printed, Seq("true"))
      asset
    }
    val (plain, alone) = (insertTaken(1), matching())
    val (primary, beside) = (matching(), matching())
    val members = ids(alone, primary, beside)
    testApp.service.album.addAssets(album.persistedId, members)
    testApp.service.location.setLocation(location.persistedId, members)
    stacked(plain, alone)
    stacked(primary, beside)

    val onTheDay = Some(DateRange(Some(LocalDate.of(2024, 6, 20)), None))
    val importedThen = Some(DateRange(Some(LocalDate.of(2024, 7, 15)), None))
    val browse = new SearchQuery(params = BROWSE)
    for (
      query <- List(
        browse.copy(personIds = Set(person.persistedId)),
        browse.copy(text = Some("beach")),
        browse.copy(albumIds = Set(album.persistedId)),
        browse.copy(locationIds = Set(location.persistedId)),
        browse.copy(fieldValues = Map(printed -> Set("true"))),
        browse.copy(takenRange = onTheDay),
        browse.copy(importedRange = importedThen),
        browse.copy(personIds = Set(person.persistedId), text = Some("beach"), takenRange = onTheDay)
      )
    ) withClue(s"$query: ") {
      found(query) shouldBe ids(alone, primary)
      testApp.service.librarySearch.cappedCount(query) shouldBe 2
    }
    found(browse) shouldBe ids(plain, primary)
    found(browse.copy(text = Some("-beach"))) shouldBe ids(plain)

    testApp.service.album.getAll.map(_.numOfAssets) shouldBe List(2)
    testApp.service.location.getAll.map(_.numOfAssets) shouldBe List(2)
  }

  test("An operation on a whole search is told of every asset it takes, those a Stack hides too") {

    /**
     * Setup:
     *
     * A Stack of four in Browse, of which only the primary and one hidden asset have a Person, and an asset with the Person in no
     * Stack. A second Stack of three, whose primary is excluded.
     *
     * Assertions:
     *
     * The search of the Person finds two results and counts five assets, three of them hidden: the operation takes the primary's
     * whole Stack. The excluded primary keeps the assets it hides out of both numbers.
     *
     * Edge cases:
     *
     * In the Trash each asset is a result of its own, and none is counted as hidden. A Person's number of assets is of all that
     * hold them, whatever a Stack hides.
     */
    val person = testApp.service.person.addPerson(Person())
    def withPerson(asset: Asset): Asset = { testContext.addTestFace(person, asset, TestContext.unitVector(1)): Unit; asset }
    val (primary, hidden, others) = (withPerson(insertTaken(1)), withPerson(insertTaken(2)), List(insertTaken(3), insertTaken(4)))
    val single = withPerson(insertTaken(5))
    val excluded = List.fill(3)(withPerson(insertTaken(6)))
    stacked(primary :: hidden :: others*)
    stacked(excluded*)

    val query =
      new SearchQuery(params = BROWSE, personIds = Set(person.persistedId), exceptIds = Set(excluded.head.persistedId))
    testApp.service.search.matchingIds(query) shouldBe ids(primary, single)
    testApp.service.librarySearch.countTaken(query) shouldBe BatchCounts(taken = 5, hidden = 3)
    testApp.service.librarySearch.countManaged(query) shouldBe BatchCounts(taken = 5, hidden = 3)
    testApp.service.librarySearch.count(query.copy(showsHidden = true, exceptIds = Set.empty)) shouldBe 6

    val trash = new SearchQuery(params = TRASH)
    testApp.service.library.recycleAssets(ids(primary :: hidden :: others*))
    found(trash) shouldBe ids(primary :: hidden :: others*)
    testApp.service.librarySearch.countTaken(trash) shouldBe BatchCounts(taken = 4)
  }

  test("The Triage to-dos are counted as their results show them, and a hidden asset keeps its own") {

    /**
     * Setup:
     *
     * Two triaged assets in a Stack, neither at a Location, and a triaged asset in none.
     *
     * Assertions:
     *
     * The Triage summary counts two, in all and with no Location, which is what the results and the Triage subset show.
     *
     * Edge cases:
     *
     * The hidden asset's own to-dos are read when a cell asks for them, as it has one where a search finds it alone.
     */
    val List(primary, hidden, single) = List(1, 2, 3).map(insertTaken(_, isTriaged = true))
    stacked(primary, hidden)

    val summary = testApp.service.triage.triageSummary()
    val triage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
    summary.total shouldBe 2
    summary.counts(TriageSubset.NoLocation) shouldBe 2
    found(triage) shouldBe ids(primary, single)
    found(triage.copy(subset = Some(TriageSubset.NoLocation))) shouldBe ids(primary, single)
    testApp.service.triage.triageTodos(ids(hidden)).keySet shouldBe ids(hidden)
  }

  test("A page, a count and the folder counts leave hidden assets out by the index they read alone", SkipCi) {

    /**
     * Setup:
     *
     * An asset with a Face, seeded into 5,000 copies over 500 folders, each with a Face of the same Person and 500 of them hidden
     * by a Stack, and a triaged asset.
     *
     * Assertions:
     *
     * Browse's pages by either date, its count, its mask and the folder counts, and Triage's count, read their index alone, as
     * without a Stack. A page of a Person looks the primary of a hidden asset up by its key, which nothing in the plan does with
     * the hidden assets shown: it must not search the Person a second time. The hidden assets of a whole search are read from
     * `asset_stack`.
     */
    val template = insertTaken(1)
    testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, template, TestContext.unitVector(1))
    val repositoryId = RequestContext.getRepository.persistedId
    val browse = new SearchQuery(params = BROWSE, rpp = 50, searchSort = sortBy(FieldConst.CREATED_AT))
    val ofThePerson = browse.copy(personIds = Set(face.personId.value), countsTotal = false)
    def seed(): Unit = {
      seedCopies(template.persistedId, copies = 5000, folders = 500)
      update(
        """INSERT INTO face (id, repository_id, asset_id, person_id, x1, y1, width, height, detection_score, features, checksum,
          |                  quality, is_enrolled)
          |SELECT 'f' || substr(a.id, 2), a.repository_id, a.id, t.person_id, t.x1, t.y1, t.width, t.height, t.detection_score,
          |       t.features, t.checksum, t.quality, FALSE
          |  FROM asset a CROSS JOIN face t
          | WHERE t.id = ? AND a.id NOT LIKE '%-%'""".stripMargin,
        face.persistedId
      )
      update(
        "UPDATE asset SET stack_primary_id = (SELECT MIN(id) FROM asset WHERE id LIKE '%0') WHERE id LIKE '%5' AND id NOT LIKE '%-%'")
    }

    val (byImport, byDay, count, mask, triage, ofPerson, unfolded, hidden) = atScale(seed()) {
      (
        indexOnlyPlanOf(SearchQueries.flat(searchDialect, browse, repositoryId), "asset"),
        indexOnlyPlanOf(
          SearchQueries.grouped(searchDialect, browse.copy(grouping = Some(SearchGrouping(GroupBy.DateTaken))), repositoryId),
          "asset"),
        indexOnlyPlanOf(SearchQueries.count(searchDialect, browse, repositoryId), "asset"),
        indexOnlyPlanOf(SearchQueries.mask(searchDialect, browse, repositoryId), "asset"),
        indexOnlyPlanOf(SearchQueries.count(searchDialect, browse.copy(params = SearchQuery.TRIAGE_VIEW), repositoryId), "asset"),
        planOf(SearchQueries.flat(searchDialect, ofThePerson, repositoryId)),
        planOf(SearchQueries.flat(searchDialect, ofThePerson.copy(showsHidden = true), repositoryId)),
        planOf(SearchQueries.countHidden(searchDialect, browse, repositoryId, among = None, externalOnly = false))
      )
    }

    def alone(index: String): String =
      if (isPostgres) s"Index Only Scan( Backward)? using $index " else s"USING COVERING INDEX $index "
    for (
      (plan, index) <- List(
        byImport -> "asset_search_created",
        byDay -> "asset_search_date_taken",
        count -> "asset_search_",
        mask -> "asset_search_",
        triage -> "asset_triage_")
    ) withClue(plan) {
      alone(if (index.endsWith("_")) s"$index\\w+" else index).r.findFirstIn(plan) should not be None
    }
    val primaryByKey =
      if (isPostgres) "on asset asset\\d+ .*\\n\\s*Index Cond: \\(+id = asset\\d+\\.stack_primary_id"
      else "CORRELATED SCALAR SUBQUERY \\d+\\n(.*\\n)*?SEARCH asset\\d+ (EXISTS )?USING (COVERING )?INDEX \\w+ \\(id=\\?"
    withClue(ofPerson)(primaryByKey.r.findFirstIn(ofPerson) should not be None)
    withClue(unfolded)(primaryByKey.r.findFirstIn(unfolded) shouldBe None)
    withClue(hidden)(hidden should include("asset_stack"))
  }
}
