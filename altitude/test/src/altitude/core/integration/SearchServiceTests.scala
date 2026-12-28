package altitude.core.integration

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import altitude.test.StatementCall
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import org.apache.pekko.stream.scaladsl.Source
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.must.Matchers.be
import org.scalatest.matchers.must.Matchers.empty
import org.scalatest.matchers.should.Matchers.{ include, should, shouldBe }
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.duration.Duration
import scala.jdk.CollectionConverters.*
import scala.language.reflectiveCalls
import scala.util.Random

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.search.SearchQueries
import altitude.core.models.*
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.sinks.VoidAssetSink
import altitude.core.service.FaceDetectionService
import altitude.core.service.PersonService
import altitude.core.util.*

@DoNotDiscover class SearchServiceTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with SearchPlans
  with TextSearchPaths
  with CustomFields {

  test("Searching by the root folder ID includes triaged assets") {

    /**
     * Setup:
     *
     * Two assets in a folder and one triaged asset, which has no folder.
     *
     * Assertions:
     *
     * A search scoped to the root folder counts all three, the triaged asset included.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    (1 to 2).foreach(_ => testContext.persistAsset(folder = Some(folder1)))
    testContext.persistAsset(isTriaged = true)

    val rootFolderId = testContext.repository.rootFolderId

    val results = search(new SearchQuery(rpp = PAGE_SIZE, folderIds = Set(rootFolderId)))
    results.total shouldBe Some(3)
  }

  test("Matching all people requires every selected Person, while matching any requires at least one") {

    /**
     * Setup:
     *
     * Five assets: Alice (twice) and Bob, Alice alone, Bob alone, Alice, Bob and Carol, and no Face. Dave is in no asset.
     *
     * Assertions:
     *
     * Matching all of the people finds the assets every one of them is in, matching any finds those any of them is in, and a
     * search that does not say matches all. The page's total and the exact count agree with the page.
     *
     * Edge cases:
     *
     * An asset with two Faces of one person is found once. One person alone is the same search either way. Matching all of a set
     * with Dave finds nothing, while matching any finds the others' assets.
     */
    val alice = addPerson("Alice")
    val bob = addPerson("Bob")
    val carol = addPerson("Carol")
    val dave = addPerson("Dave")
    def assetOf(people: Person*): String = {
      val asset = testContext.persistAsset()
      people.foreach(addFace(_, asset))
      asset.persistedId
    }
    val both = assetOf(alice, bob, alice)
    val aliceOnly = assetOf(alice)
    val bobOnly = assetOf(bob)
    val allThree = assetOf(alice, bob, carol)
    assetOf()

    def matching(peopleMatch: PeopleMatch, people: Person*): List[String] = {
      val query = new SearchQuery(rpp = PAGE_SIZE, personIds = people.map(_.persistedId).toSet, peopleMatch = peopleMatch)
      val result = search(query)
      result.total shouldBe Some(result.records.size)
      count(query) shouldBe result.records.size
      result.records.map(_.persistedId).sorted
    }

    matching(PeopleMatch.All, alice, bob) shouldBe List(both, allThree).sorted
    matching(PeopleMatch.Any, alice, bob) shouldBe List(both, aliceOnly, bobOnly, allThree).sorted
    matching(PeopleMatch.All, alice, bob, carol) shouldBe List(allThree)

    val unsaid = new SearchQuery(rpp = PAGE_SIZE, personIds = Set(alice.persistedId, bob.persistedId))
    search(unsaid).records.map(_.persistedId).sorted shouldBe List(both, allThree).sorted

    matching(PeopleMatch.All, alice) shouldBe List(both, aliceOnly, allThree).sorted
    matching(PeopleMatch.Any, alice) shouldBe List(both, aliceOnly, allThree).sorted

    matching(PeopleMatch.All, alice, dave) shouldBe Nil
    matching(PeopleMatch.Any, alice, dave) shouldBe List(both, aliceOnly, allThree).sorted
  }

  test("A search by Field values matches any of the values picked in a field, and must match in every picked field") {

    /**
     * Setup:
     *
     * The keyword fields Colour, which takes several values, and Country, both with Presets, the keyword field Note without them,
     * and the boolean field Printed. Five assets: one red, from France and printed; one red and blue, from Spain and not printed;
     * one blue and from France; one red with the note "true"; and one with no value. Another Library has a field Colour with a
     * Preset of its own, and an asset that has it.
     *
     * Assertions:
     *
     * Each search finds the assets that have, in every field with picks, any of the values picked there. The page, its total, the
     * exact count and the IDs of the whole search agree.
     *
     * Edge cases:
     *
     * An asset with two of the picked values is found once. An asset with no value in a boolean field is found by neither Yes nor
     * No. A pick finds nothing if its value or its field does not exist, if its Preset belongs to another field or another
     * Library, or if it names Yes in a field that is not boolean, even where an asset has the typed keyword "true". Such a pick
     * takes nothing away from another pick in its field, but alone in its field it leaves no result. Once Presets are turned off,
     * their old IDs find nothing.
     */
    val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = true, "red", "blue", "green")
    val country = testContext.addFieldWithPresets("Country", CustomFieldType.Keyword, isMultiple = false, "France", "Spain")
    val printed = fields.add("Printed", CustomFieldType.Boolean).persistedId
    val note = fields.add("Note", CustomFieldType.Keyword).persistedId
    def presetIds(fieldId: String): List[String] = testContext.getPresets(fieldId).map(_.persistedId)
    val List(red, blue, green) = presetIds(colour)
    val List(france, spain) = presetIds(country)

    def assetOf(held: (String, String)*): String = {
      val asset = insertNamed("one.jpg")
      held.foreach((fieldId, text) => values.add(Set(asset), fieldId, Seq(text)))
      asset
    }
    val redFrench = assetOf(colour -> "red", country -> "France", printed -> "true")
    val bothSpanish = assetOf(colour -> "red", colour -> "blue", country -> "Spain", printed -> "false")
    val blueFrench = assetOf(colour -> "blue", country -> "France")
    val redAlone = assetOf(colour -> "red", note -> "true")
    assetOf()

    val home = RequestContext.getRepository
    switchContextRepo(testContext.persistRepository())
    val foreign = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = true, "red")
    val foreignRed = presetIds(foreign).head
    assetOf(foreign -> "red")
    switchContextRepo(home)

    def found(picks: (String, Set[String])*): Set[String] = {
      val query = new SearchQuery(rpp = PAGE_SIZE, fieldValues = picks.toMap)
      val result = search(query)
      result.total shouldBe Some(result.records.size)
      val ids = result.records.map(_.persistedId)
      matching(query) shouldBe ids.toSet
      ids.distinct shouldBe ids
      ids.toSet
    }

    val unknown = Util.randomStr(36)
    for (
      (picks, expected) <- List(
        List(colour -> Set(red)) -> Set(redFrench, bothSpanish, redAlone),
        List(colour -> Set(red, blue)) -> Set(redFrench, bothSpanish, blueFrench, redAlone),
        List(colour -> Set(green)) -> Set(),
        List(colour -> Set(red), country -> Set(france)) -> Set(redFrench),
        List(colour -> Set(red, blue), country -> Set(france, spain)) -> Set(redFrench, bothSpanish, blueFrench),
        List(printed -> Set("true")) -> Set(redFrench),
        List(printed -> Set("false")) -> Set(bothSpanish),
        List(printed -> Set("true", "false")) -> Set(redFrench, bothSpanish),
        List(colour -> Set(blue), country -> Set(spain), printed -> Set("false")) -> Set(bothSpanish),
        List(colour -> Set(blue), printed -> Set("true")) -> Set(),
        List(colour -> Set(blue, unknown)) -> Set(bothSpanish, blueFrench),
        List(printed -> Set("true", unknown)) -> Set(redFrench),
        List(colour -> Set(red), country -> Set(unknown)) -> Set(),
        List(unknown -> Set(red)) -> Set(),
        List(unknown -> Set("true")) -> Set(),
        List(country -> Set(red)) -> Set(),
        List(colour -> Set("true")) -> Set(),
        List(note -> Set("true")) -> Set(),
        List(foreign -> Set(foreignRed)) -> Set(),
        List(colour -> Set(foreignRed)) -> Set()
      )
    ) withClue(s"$picks: ")(found(picks*) shouldBe expected)

    testContext.saveField(colour)(_.copy(hasPresets = false, confirmedUnused = 1))
    found(colour -> Set(red, blue)) shouldBe Set()
  }

  test("Pages, group totals and totals are the same whether picks or an album narrow a search to the same assets") {

    /**
     * Setup:
     *
     * Seven assets with values in three fields, all in one album, and a new asset with one of the values, in no album. The seven
     * share file names, two of them share a Date Taken, two have none, and three are at a Location.
     *
     * Assertions:
     *
     * In every sort and grouping, the pages of three assets are the same for the album, for a pick in one field and for picks in
     * all three: the assets in their order, the groups with their totals, and the total on the first page.
     */
    val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = false, "red", "blue")
    val country = testContext.addFieldWithPresets("Country", CustomFieldType.Keyword, isMultiple = false, "France")
    val printed = fields.add("Printed", CustomFieldType.Boolean).persistedId
    val List(red, france) = List(colour, country).map(testContext.getPresets(_).head.persistedId): @unchecked

    val days = List(Some(1), Some(2), Some(2), Some(3), Some(4), None, None)
    val narrowed = days.zipWithIndex.map {
      (day, n) =>
        val taken = day.map(LocalDateTime.of(2024, 6, _, 12, 0))
        testContext.insertAsset(testContext.makeAsset(filename = s"beach ${n % 3}.jpg", originalCreatedAt = taken)).persistedId
    }
    for ((fieldId, value) <- List(colour -> "red", country -> "France", printed -> "true"))
      values.add(narrowed.toSet, fieldId, Seq(value))
    values.add(Set(insertNamed("beach 1.jpg")), country, Seq("France"))
    val album = testApp.service.album.add("Best").persistedId
    testApp.service.album.addAssets(album, narrowed.toSet)
    val lisbon = testApp.service.location.addLocation("Lisbon", 38.7, -9.1).persistedId
    testApp.service.location.setLocation(lisbon, narrowed.take(3).toSet)

    def pagesOf(query: SearchQuery): List[(Option[Int], List[(Option[SearchGroupKey], Int, List[String])])] =
      List.unfold(Option(query))(_.map {
        asked =>
          val (total, groups, next) =
            if (asked.isGrouped) {
              val page = searchGrouped(asked)
              val groups = page.groups.map(group => (Option(group.key), group.total, group.assets.map(_.persistedId)))
              (page.total, groups, page.nextCursor)
            } else {
              val page = search(asked)
              (page.total, List((None, 0, page.records.map(_.persistedId))), page.nextCursor)
            }
          ((total, groups), next.map(cursor => asked.copy(cursor = Some(cursor))))
      })

    val sorts = SearchSort.Relevance ::
      (for (field <- Const.Search.SORT_FIELDS.toList; direction <- SortDirection.values) yield SearchSort(field, direction))
    val groupings = None ::
      (for (by <- GroupBy.values.toList; direction <- SortDirection.values) yield Some(SearchGrouping(by, direction)))
    for (sort <- sorts; grouping <- groupings) {
      val beach =
        new SearchQuery(params = browsingView, text = Some("beach"), rpp = 3, searchSort = List(sort), grouping = grouping)
      val ofAlbum = pagesOf(beach.copy(albumIds = Set(album)))
      ofAlbum.head._1 shouldBe Some(7)
      ofAlbum.flatMap(_._2).flatMap(_._3).sorted shouldBe narrowed.sorted

      val oneField = Map(colour -> Set(red))
      for (picks <- List(oneField, oneField ++ Map(country -> Set(france), printed -> Set("true"))))
        withClue(s"$sort, $grouping, ${picks.size} picks: ")(pagesOf(beach.copy(fieldValues = picks)) shouldBe ofAlbum)
    }
  }

  test("No page, count or map finds an asset by a Preset picked in a field other than its own") {

    /**
     * Setup:
     *
     * An asset on the map with Red as its Colour, in a Library that also has the field Country.
     *
     * Assertions:
     *
     * Everything that reads a search finds the asset for Red picked in Colour, and nothing for Red picked in Country, alone or
     * beside Red in Colour.
     */
    val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = false, "red")
    val country = testContext.addFieldWithPresets("Country", CustomFieldType.Keyword, isMultiple = false, "France")
    val red = testContext.getPresets(colour).head.persistedId
    val asset = insertNamed("one.jpg")
    values.add(Set(asset), colour, Seq("red"))
    testContext.setAssetCoordinates(asset, 38.7, -9.1)

    val searches = testApp.service.librarySearch
    val byImported = List(SearchSort(FieldConst.CREATED_AT, SortDirection.DESC))
    def grouped(by: GroupBy)(query: SearchQuery) =
      searchGrouped(query.copy(searchSort = byImported, grouping = Some(SearchGrouping(by)))).total.value
    val reads = List[(String, SearchQuery => Int)](
      "page" -> (search(_).total.value),
      "sorted page" -> (query => search(query.copy(searchSort = byImported)).total.value),
      "day groups" -> grouped(GroupBy.DateTaken),
      "Location groups" -> grouped(GroupBy.Location),
      "Sequence groups" -> grouped(GroupBy.Sequence),
      "capped count" -> searches.cappedCount,
      "IDs and count" -> (matching(_).size),
      "count of an operation" -> (searches.countManaged(_).taken),
      "map" -> (searches.mapCells(_, BoundingBox(38, -10, 39, -9), 10).cells.map(_.count).sum),
      "map bounds" -> (searches.mapBounds(_).fold(0)(_.count)),
      "values to edit" -> (values.tallyMatching(_, None).count)
    )

    for ((name, read) <- reads) withClue(s"$name: ") {
      def found(picks: (String, Set[String])*) = read(new SearchQuery(params = browsingView, rpp = 5, fieldValues = picks.toMap))
      found(colour -> Set(red)) shouldBe 1
      found(country -> Set(red)) shouldBe 0
      found(colour -> Set(red), country -> Set(red)) shouldBe 0
    }
  }

  test("Paging continues after a picked Preset is deleted") {

    /**
     * Setup:
     *
     * Three red assets and one blue, searched by Red and Blue in pages of two. Blue is deleted after the first page.
     *
     * Assertions:
     *
     * The first page's cursor still belongs to the search, whose next pages hold the red assets that the first did not.
     */
    val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = false, "red", "blue")
    val reds = List.fill(3)(insertNamed("red.jpg"))
    values.add(reds.toSet, colour, Seq("red"))
    values.add(Set(insertNamed("blue.jpg")), colour, Seq("blue"))
    val query = new SearchQuery(
      rpp = 2,
      searchSort = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.DESC)),
      fieldValues = Map(colour -> testContext.getPresets(colour).map(_.persistedId).toSet)
    )

    val first = search(query)
    first.total shouldBe Some(4)
    testContext.saveField(colour)(deleting("blue", confirmed = 1))

    val second = search(query.copy(cursor = first.nextCursor))
    (first.records ++ second.records).map(_.persistedId).sorted shouldBe reds.sorted
    second.nextCursor shouldBe None
  }

  test("A Date Taken range includes whole endpoint days, allows open ends and excludes undated assets") {

    /**
     * Setup:
     *
     * Assets captured at the edges of June 2024 (the last second of May, the first midnight of June, half a second before July,
     * the first midnight of July), one mid-June, and one with no capture time.
     *
     * Assertions:
     *
     * A range holds its end days whole, and an open end holds everything before or after. The page's total and the exact count
     * agree with the page.
     *
     * Edge cases:
     *
     * The undated asset is in no range, not even an open one. The days are the camera's: a server far east or far west of UTC
     * finds the same assets.
     */
    def captured(taken: Option[String]): String = {
      val asset = testContext.persistAsset()
      testContext.setAssetDates(asset.persistedId, taken.map(LocalDateTime.parse), OffsetDateTime.parse("2026-09-07T12:00:00Z"))
      asset.persistedId
    }
    val lastOfMay = captured(Some("2024-05-31T23:59:59"))
    val firstOfJune = captured(Some("2024-06-01T00:00:00"))
    val midJune = captured(Some("2024-06-15T12:00:00"))
    val lastOfJune = captured(Some("2024-06-30T23:59:59.5"))
    val firstOfJuly = captured(Some("2024-07-01T00:00:00"))
    captured(None)

    def taken(range: Option[DateRange]): Set[String] = foundWithin(takenRange = range)

    taken(days("2024-06-01", "2024-06-30")) shouldBe Set(firstOfJune, midJune, lastOfJune)
    taken(days("2024-06-01", "2024-06-01")) shouldBe Set(firstOfJune)
    taken(days(to = "2024-06-01")) shouldBe Set(lastOfMay, firstOfJune)
    taken(days(from = "2024-06-30")) shouldBe Set(lastOfJune, firstOfJuly)

    // The camera's days, wherever the server is
    for (zone <- List("Pacific/Kiritimati", "Pacific/Pago_Pago")) withClue(zone) {
      withJvmTimeZone(zone) {
        taken(days("2024-06-01", "2024-06-30")) shouldBe Set(firstOfJune, midJune, lastOfJune)
      }
    }
  }

  test("A Date Imported range includes whole endpoint days in the server time zone and allows open ends") {

    /**
     * Setup:
     *
     * Six undated assets imported just before and at three New York midnights (UTC-4), down to the microsecond.
     *
     * Assertions:
     *
     * On a New York server a range holds whole New York days, though one asset of 1 June there was imported on 2 June by UTC, and
     * an open end holds everything before or after. The page's total and the exact count agree with the page.
     *
     * Edge cases:
     *
     * The same range on a UTC server holds the days of UTC.
     */
    def imported(instant: String): String = {
      val asset = testContext.persistAsset()
      testContext.setAssetDates(asset.persistedId, None, OffsetDateTime.parse(instant))
      asset.persistedId
    }
    val endOfMay = imported("2024-06-01T03:59:59Z")
    val startOfFirst = imported("2024-06-01T04:00:00Z")
    val endOfFirst = imported("2024-06-02T03:59:59.999999Z")
    val startOfSecond = imported("2024-06-02T04:00:00Z")
    val endOfSecond = imported("2024-06-03T03:59:59Z")
    val startOfThird = imported("2024-06-03T04:00:00Z")

    def importedWithin(range: Option[DateRange]): Set[String] = foundWithin(importedRange = range)

    withJvmTimeZone("America/New_York") {
      importedWithin(days("2024-06-01", "2024-06-01")) shouldBe Set(startOfFirst, endOfFirst)
      importedWithin(days("2024-06-01", "2024-06-02")) shouldBe Set(startOfFirst, endOfFirst, startOfSecond, endOfSecond)
      importedWithin(days(to = "2024-06-01")) shouldBe Set(endOfMay, startOfFirst, endOfFirst)
      importedWithin(days(from = "2024-06-02")) shouldBe Set(startOfSecond, endOfSecond, startOfThird)
    }

    // The days of whatever zone the server is in
    withJvmTimeZone("UTC") {
      importedWithin(days("2024-06-01", "2024-06-01")) shouldBe Set(endOfMay, startOfFirst)
    }
  }

  test("The last day of year 9999 acts as an open Date Imported endpoint") {

    /**
     * Setup:
     *
     * Assets imported in June 2024 and June 2025, searched on servers in New York, UTC and Tokyo. In the first two the day after
     * 31 December 9999 begins in year 10000, which the engines do not write as they write other years.
     *
     * Assertions:
     *
     * In every zone, a range from 2025 to 31 December 9999 holds the later asset, and one open at its start holds both.
     */
    def imported(instant: String): String = {
      val asset = testContext.persistAsset()
      testContext.setAssetDates(asset.persistedId, None, OffsetDateTime.parse(instant))
      asset.persistedId
    }
    val earlier = imported("2024-06-15T12:00:00Z")
    val later = imported("2025-06-15T12:00:00Z")

    for (zone <- List("America/New_York", "UTC", "Asia/Tokyo")) withClue(s"$zone: ") {
      withJvmTimeZone(zone) {
        foundWithin(importedRange = days("2025-01-01", "9999-12-31")) shouldBe Set(later)
        foundWithin(importedRange = days(to = "9999-12-31")) shouldBe Set(earlier, later)
      }
    }
  }

  test("People and date range filters narrow grouped searches with text and a folder subtree") {

    /**
     * Setup:
     *
     * A search for "beach" in Trips (with its subfolder Lisbon), all of Alice and Bob, captured in June and imported around 1
     * July. Two assets match every filter; five more each miss exactly one (text, folder, people, Date Taken, Date Imported).
     *
     * Assertions:
     *
     * The flat page, the exact count and the page grouped by capture day hold the two assets alone. Relaxing the people match or
     * dropping either date range adds just the asset that missed it, flat and grouped alike.
     *
     * Edge cases:
     *
     * Expanding the folder to its subtree and resolving the text each copy the query; the filters survive the copies.
     */
    val trips: Folder = testApp.service.folder.add("Trips")
    val lisbon: Folder = testApp.service.folder.add(name = "Lisbon", parentId = trips.id)
    val other: Folder = testApp.service.folder.add("Other")
    val alice = addPerson("Alice")
    val bob = addPerson("Bob")

    def asset(
        fileName: String,
        folder: Folder,
        people: List[Person] = List(alice, bob),
        taken: String = "2024-06-10T10:00:00",
        imported: String = "2024-07-01T12:00:00Z"): String = {
      val added = importAsset(fileName, folder = Some(folder))
      people.foreach(addFace(_, added))
      testContext.setAssetDates(added.persistedId, Some(LocalDateTime.parse(taken)), OffsetDateTime.parse(imported))
      added.persistedId
    }
    val inLisbon = asset("beach-1.jpg", lisbon)
    val inTrips = asset("beach-6.jpg", trips, taken = "2024-06-11T10:00:00")
    asset("lake.jpg", lisbon)
    asset("beach-2.jpg", other)
    val aliceAlone = asset("beach-3.jpg", trips, people = List(alice))
    val inAugust = asset("beach-4.jpg", trips, taken = "2024-08-01T10:00:00")
    val inSeptember = asset("beach-5.jpg", trips, imported = "2024-09-01T12:00:00Z")

    // The import days are a day wider than the import itself, so the server's zone does not decide the test
    def query(
        peopleMatch: PeopleMatch = PeopleMatch.All,
        takenRange: Option[DateRange] = days("2024-06-01", "2024-06-30"),
        importedRange: Option[DateRange] = days("2024-06-30", "2024-07-02"),
        grouping: Option[SearchGrouping] = None): SearchQuery =
      new SearchQuery(
        text = Some("beach"),
        folderIds = Set(trips.persistedId),
        personIds = Set(alice.persistedId, bob.persistedId),
        peopleMatch = peopleMatch,
        takenRange = takenRange,
        importedRange = importedRange,
        rpp = PAGE_SIZE,
        searchSort = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)),
        grouping = grouping
      )
    val byDay = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC))
    def flat(query: SearchQuery): List[String] = search(query).records.map(_.persistedId)
    def grouped(query: SearchQuery): Set[String] = searchGrouped(query).assets.map(_.persistedId).toSet

    flat(query()) shouldBe List(inLisbon, inTrips)
    search(query()).total shouldBe Some(2)
    count(query()) shouldBe 2

    val dayGroups = searchGrouped(query(grouping = byDay))
    dayGroups.groups.map(group => (group.total, group.assets.map(_.persistedId))) shouldBe
      List((1, List(inTrips)), (1, List(inLisbon)))
    dayGroups.total shouldBe Some(2)

    flat(query(peopleMatch = PeopleMatch.Any)) shouldBe List(inLisbon, aliceAlone, inTrips)
    grouped(query(peopleMatch = PeopleMatch.Any, grouping = byDay)) shouldBe Set(inLisbon, aliceAlone, inTrips)

    flat(query(takenRange = None)) shouldBe List(inLisbon, inAugust, inTrips)
    grouped(query(takenRange = None, grouping = byDay)) shouldBe Set(inLisbon, inAugust, inTrips)

    flat(query(importedRange = None)) shouldBe List(inLisbon, inSeptember, inTrips)
    grouped(query(importedRange = None, grouping = byDay)) shouldBe Set(inLisbon, inSeptember, inTrips)
  }

  test("The Unknown people subset matches the assets with a Face of an unnamed, visible, live person, in Triage and Browse") {

    /**
     * Setup:
     *
     * Triaged assets with Faces of: an unnamed person and a named one, the named one alone, an unnamed hidden person, an unnamed
     * bad match, an unnamed person merged into the named one, and nobody. Two sorted assets, with the first unnamed person and
     * with the named one.
     *
     * Assertions:
     *
     * The subset matches the asset with the visible, live unnamed person: the triaged one in the triage view, the sorted one in
     * the repository view, by the flat page, the Location-grouped page, the exact count and the capped count alike.
     *
     * Edge cases:
     *
     * A named person beside the unknown one does not keep the asset out; named, hidden, bad-match or merged-away people alone, or
     * no Face, are no match.
     */
    val unknown = testApp.service.person.addPerson(Person())
    val named = addPerson("Alice")
    val hidden = testApp.service.person.addPerson(Person())
    val discarded = testApp.service.person.addPerson(Person())
    val mergedAway = testApp.service.person.addPerson(Person())

    def triagedWithFacesOf(people: Person*): Asset = {
      val asset = testContext.persistAsset(isTriaged = true)
      people.foreach(addFace(_, asset))
      asset
    }

    val withUnknown = triagedWithFacesOf(unknown, named)
    triagedWithFacesOf(named)
    triagedWithFacesOf(hidden)
    triagedWithFacesOf(discarded)
    triagedWithFacesOf(mergedAway)
    triagedWithFacesOf()
    val sortedWithUnknown = testContext.persistAsset()
    addFace(unknown, sortedWithUnknown)
    addFace(named, testContext.persistAsset())

    testApp.service.person.setVisibility(hidden, isHidden = true)
    testApp.service.person.markAsBadMatch(discarded)
    testApp.service.person.merge(named, mergedAway)

    withClue("triage: ")(subsetMatches(triageView, TriageSubset.UnknownPeople) shouldBe Set(withUnknown.persistedId))
    withClue("browse: ")(subsetMatches(browsingView, TriageSubset.UnknownPeople) shouldBe Set(sortedWithUnknown.persistedId))
  }

  test("The No Location subset finds assets outside all Locations, regardless of their position, in Triage and Browse") {

    /**
     * Setup:
     *
     * A Location holding a triaged and a sorted asset. Outside it: a triaged asset with its own GPS position, a triaged asset
     * without one, and a sorted asset.
     *
     * Assertions:
     *
     * The subset matches the assets outside every Location in each view, by the flat page, the Location-grouped page (one No
     * location group), the exact count and the capped count alike. The map plots the positioned asset alone.
     *
     * Edge cases:
     *
     * A GPS position of its own does not count as a Location.
     */
    val beach = testApp.service.location.addLocation("Beach", 1, 2)
    val triagedInBeach = testContext.persistAsset(isTriaged = true)
    val sortedInBeach = testContext.persistAsset()
    testApp.service.location.setLocation(beach.persistedId, Set(triagedInBeach.persistedId, sortedInBeach.persistedId))
    val positioned = testContext.persistAsset(isTriaged = true)
    testContext.setAssetCoordinates(positioned.persistedId, latitude = 10, longitude = 20)
    val nowhere = testContext.persistAsset(isTriaged = true)
    val sortedNowhere = testContext.persistAsset()

    withClue("triage: ")(
      subsetMatches(triageView, TriageSubset.NoLocation) shouldBe Set(positioned.persistedId, nowhere.persistedId))
    withClue("browse: ")(subsetMatches(browsingView, TriageSubset.NoLocation) shouldBe Set(sortedNowhere.persistedId))

    val byLocation = searchGrouped(
      new SearchQuery(
        params = triageView,
        subset = Some(TriageSubset.NoLocation),
        rpp = PAGE_SIZE,
        searchSort = byImport,
        grouping = Some(SearchGrouping(GroupBy.Location))))
    byLocation.groups.map(_.key) shouldBe List(SearchGroupKey.Location(None, None, None, None))

    val bounds =
      testApp.service.librarySearch.mapBounds(new SearchQuery(params = triageView, subset = Some(TriageSubset.NoLocation)))
    bounds.map(_.count) shouldBe Some(1)
  }

  test("The No folder subset matches the assets in no folder or in the root folder, in Triage and Browse") {

    /**
     * Setup:
     *
     * The folder "Trips" under the root. Triaged assets: one in no folder, one moved onto the root folder, one in Trips, and one
     * in no folder recycled. Sorted assets: one in the root folder and one in Trips.
     *
     * Assertions:
     *
     * The subset matches the triaged assets in no folder and in the root folder in the triage view, and the sorted asset in the
     * root folder in the repository view, by the flat page, the Location-grouped page, the exact count and the capped count
     * alike.
     *
     * Edge cases:
     *
     * The root folder counts as no folder, while a folder below it does; the recycled asset is in neither view's subset.
     */
    val trips = testApp.service.folder.add("Trips")
    val nowhere = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    val atRoot = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testApp.service.library.moveAssetsToFolder(Set(atRoot.persistedId), testContext.repository.rootFolderId)
    testContext.insertAsset(testContext.makeAsset(folder = Some(trips), isTriaged = true))
    testApp.service.library.recycleAssets(Set(testContext.insertAsset(testContext.makeAsset(isTriaged = true)).persistedId))
    val sortedAtRoot = testContext.insertAsset()
    testContext.insertAsset(testContext.makeAsset(folder = Some(trips)))

    withClue("triage: ")(subsetMatches(triageView, TriageSubset.NoFolder) shouldBe Set(nowhere.persistedId, atRoot.persistedId))
    withClue("browse: ")(subsetMatches(browsingView, TriageSubset.NoFolder) shouldBe Set(sortedAtRoot.persistedId))
  }

  test("The No Date Taken subset matches the assets with no Date Taken, in Triage and Browse") {

    /**
     * Setup:
     *
     * Triaged assets: one with no Date Taken, one with a Date Taken, and one with none recycled. Sorted assets: one with no Date
     * Taken and one with a Date Taken.
     *
     * Assertions:
     *
     * The subset matches the triaged asset with no Date Taken in the triage view and the sorted one in the repository view, by
     * the flat page, the Location-grouped page, the exact count and the capped count alike. Grouped by Date Taken, it is the one
     * "No date" group.
     *
     * Edge cases:
     *
     * The recycled asset is in neither view's subset.
     */
    val undated = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testContext.insertAsset(testContext.makeAsset(isTriaged = true, originalCreatedAt = TestContext.DATE_TAKEN))
    testApp.service.library.recycleAssets(Set(testContext.insertAsset(testContext.makeAsset(isTriaged = true)).persistedId))
    val sortedUndated = testContext.insertAsset()
    testContext.insertAsset(testContext.makeAsset(originalCreatedAt = TestContext.DATE_TAKEN))

    withClue("triage: ")(subsetMatches(triageView, TriageSubset.NoDateTaken) shouldBe Set(undated.persistedId))
    withClue("browse: ")(subsetMatches(browsingView, TriageSubset.NoDateTaken) shouldBe Set(sortedUndated.persistedId))

    val byDay = searchGrouped(
      new SearchQuery(
        params = triageView,
        subset = Some(TriageSubset.NoDateTaken),
        rpp = PAGE_SIZE,
        searchSort = byImport,
        grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC))
      ))
    byDay.groups.map(_.key) shouldBe List(SearchGroupKey.Day(None))
  }

  /** The IDs a subset matches by the flat page, once the Location-grouped page and both counts agree with it */
  private def subsetMatches(view: Map[String, Any], subset: TriageSubset): Set[String] = {
    val query = new SearchQuery(params = view, subset = Some(subset), rpp = PAGE_SIZE)
    val ids = search(query).records.map(_.persistedId).toSet
    val grouped = searchGrouped(
      new SearchQuery(
        params = view,
        subset = Some(subset),
        rpp = PAGE_SIZE,
        searchSort = byImport,
        grouping = Some(SearchGrouping(GroupBy.Location))))
    withClue("grouped: ")(grouped.assets.map(_.persistedId).toSet shouldBe ids)
    withClue("count: ")(count(query) shouldBe ids.size)
    withClue("capped count: ")(testApp.service.librarySearch.cappedCount(query) shouldBe ids.size)
    ids
  }

  /** The triage view's flags, as `SearchRequestParser` sets them (`SearchQuery.TRIAGE_VIEW`) */
  private val triageView = Map[String, Any](FieldConst.Asset.IS_TRIAGED -> true, FieldConst.Asset.IS_RECYCLED -> false)

  test("The Triage summary counts the assets in triage and those with each Triage to-do, in one statement") {

    /**
     * Setup:
     *
     * The folder "Trips" and the Location "Beach". Four triaged assets: an unnamed person's Face in no folder with no Date Taken;
     * that Face in Beach, moved onto the root folder, with a Date Taken; a named person's Face in Beach and in Trips, with a Date
     * Taken; and no Face, in no folder, with no Date Taken. A sorted asset in the root folder with no Date Taken, and a recycled
     * triaged one in no folder with no Date Taken, each with the unnamed person's Face.
     *
     * Assertions:
     *
     * The summary is one read statement. It counts the four triaged assets: three in no folder (the root folder counting as
     * none), two in no Location, two with an Unknown person and two with no Date Taken, listed in the to-dos' order. The total
     * and each count are those of the search the summary's text or link opens.
     *
     * Edge cases:
     *
     * The sorted asset and the recycled one are counted nowhere.
     */
    val unknown = testApp.service.person.addPerson(Person())
    val named = addPerson("Alice")
    val trips = testApp.service.folder.add("Trips")

    triaged(faces = List(unknown))
    val unknownInBeach = triaged(originalCreatedAt = TestContext.DATE_TAKEN, faces = List(unknown))
    testApp.service.library.moveAssetsToFolder(Set(unknownInBeach.persistedId), testContext.repository.rootFolderId)
    val namedInBeach = triaged(folder = Some(trips), originalCreatedAt = TestContext.DATE_TAKEN, faces = List(named))
    triaged()
    addFace(unknown, testContext.insertAsset())
    testApp.service.library.recycleAssets(Set(triaged(faces = List(unknown)).persistedId))
    val beach = testApp.service.location.addLocation("Beach", 1, 2)
    testApp.service.location.setLocation(beach.persistedId, Set(unknownInBeach.persistedId, namedInBeach.persistedId))

    val before = RequestContext.readQueryCount.value
    val summary = testApp.service.triage.triageSummary()
    RequestContext.readQueryCount.value - before shouldBe 1

    summary shouldBe TriageSummary(
      total = 4,
      counts = Map(
        TriageSubset.NoFolder -> 3,
        TriageSubset.NoLocation -> 2,
        TriageSubset.UnknownPeople -> 2,
        TriageSubset.NoDateTaken -> 2))
    summary.todos.map(_._1) shouldBe TriageSubset.values.toList
    summary.total shouldBe count(new SearchQuery(params = triageView))
    for (subset <- TriageSubset.values) withClue(s"$subset: ") {
      summary.counts(subset) shouldBe count(new SearchQuery(params = triageView, subset = Some(subset)))
    }
  }

  test("The Triage summary shows zero for every Triage to-do when Triage is empty") {

    /**
     * Setup:
     *
     * A sorted asset with no folder of its own and no Date Taken, and nothing in triage.
     *
     * Assertions:
     *
     * The summary counts no item in triage, and none for each to-do, in the to-dos' order.
     */
    testContext.insertAsset()

    val summary = testApp.service.triage.triageSummary()
    summary shouldBe TriageSummary(total = 0, counts = TriageSubset.values.map(_ -> 0).toMap)
    summary.todos shouldBe TriageSubset.values.toList.map(_ -> 0)
  }

  test("One statement reads the ordered Triage to-dos for each triaged asset") {

    /**
     * Setup:
     *
     * The folder "Trips", the Location "Beach", an unnamed and a named person. Triaged assets: one with all four Triage to-dos
     * (no folder, no Location, a Face of the unnamed person, no Date Taken); one with none (in Trips and in Beach, with a Date
     * Taken and a Face of the named person); one with each to-do alone, otherwise as the one with none; and one with none moved
     * onto the root folder. Outside triage: a sorted asset in the root folder and a recycled triaged asset, each with every
     * to-do, and a triaged asset of another Library in no folder, no Location and with no Date Taken.
     *
     * Assertions:
     *
     * One read statement gives each asset in triage its to-dos, in the to-dos' order: all four, none, or the one it has. The
     * assets with each to-do are those its Triage subset's search finds, so a badge never disagrees with the subset its count
     * opens.
     *
     * Edge cases:
     *
     * The root folder counts as no folder. The sorted asset, the recycled one, the other Library's and an unknown ID yield
     * nothing, and asking for no assets reads nothing.
     */
    val unknown = testApp.service.person.addPerson(Person())
    val named = addPerson("Alice")
    val trips = testApp.service.folder.add("Trips")
    val beach = testApp.service.location.addLocation("Beach", 1, 2)

    // In Trips and in Beach, with a Date Taken and a Face of the named person, but for the to-dos it is given
    def triagedWith(todos: TriageSubset*): Asset = {
      val asset = triaged(
        folder = Option.unless(todos.contains(TriageSubset.NoFolder))(trips),
        originalCreatedAt = if (todos.contains(TriageSubset.NoDateTaken)) None else TestContext.DATE_TAKEN,
        faces = List(if (todos.contains(TriageSubset.UnknownPeople)) unknown else named)
      )
      if (!todos.contains(TriageSubset.NoLocation))
        testApp.service.location.setLocation(beach.persistedId, Set(asset.persistedId))
      asset
    }

    val allFour = triagedWith(TriageSubset.values*)
    val nothingToDo = triagedWith()
    val alone = TriageSubset.values.toList.map(todo => todo -> triagedWith(todo))
    val atRoot = triagedWith()
    testApp.service.library.moveAssetsToFolder(Set(atRoot.persistedId), testContext.repository.rootFolderId)
    val sorted = testContext.insertAsset()
    addFace(unknown, sorted)
    val recycled = triagedWith(TriageSubset.values*)
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val home = RequestContext.getRepository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), isTriaged = true))
    switchContextRepo(home)

    val inTriage = List(allFour, nothingToDo, atRoot) ++ alone.map(_._2)
    val asked = (inTriage ++ List(sorted, recycled, foreign)).map(_.persistedId).toSet + java.util.UUID.randomUUID.toString

    val before = RequestContext.readQueryCount.value
    val todos = testApp.service.triage.triageTodos(asked)
    RequestContext.readQueryCount.value - before shouldBe 1

    todos shouldBe Map(
      allFour.persistedId -> TriageSubset.values.toList,
      nothingToDo.persistedId -> Nil,
      atRoot.persistedId -> List(TriageSubset.NoFolder)) ++ alone.map((todo, asset) => asset.persistedId -> List(todo))
    for (todo <- TriageSubset.values) withClue(s"$todo: ") {
      todos.collect { case (id, its) if its.contains(todo) => id }.toSet shouldBe subsetMatches(triageView, todo)
    }

    val beforeNone = RequestContext.readQueryCount.value
    testApp.service.triage.triageTodos(Set.empty) shouldBe Map.empty
    RequestContext.readQueryCount.value shouldBe beforeNone
  }

  /** A triaged asset in the folder, with the Date Taken and with a Face of each of the people given; none of them by default */
  private def triaged(
      folder: Option[Folder] = None,
      originalCreatedAt: Option[LocalDateTime] = None,
      faces: Seq[Person] = Nil): Asset = {
    val asset =
      testContext.insertAsset(testContext.makeAsset(isTriaged = true, folder = folder, originalCreatedAt = originalCreatedAt))
    faces.foreach(addFace(_, asset))
    asset
  }

  test("Cursor pagination returns each asset once and includes the total on the first page only") {

    /**
     * Setup:
     *
     * Six assets, paged by two through cursors, then read in pages of six and twenty.
     *
     * Assertions:
     *
     * Only a first page carries the total, every page but the last carries the next cursor, and the pages hold every asset once.
     *
     * Edge cases:
     *
     * A page size at or above the match count fits everything on the first page; a query without a page size is refused.
     */
    (1 to 6).foreach(n => testContext.persistAsset())

    val results = search(new SearchQuery(rpp = 2))
    results.total shouldBe Some(6)
    results.records.length shouldBe 2
    results.nonEmpty shouldBe true

    val results2 = search(new SearchQuery(rpp = 2, cursor = results.nextCursor))
    results2.total shouldBe None
    results2.records.length shouldBe 2

    val results3 = search(new SearchQuery(rpp = 2, cursor = results2.nextCursor))
    results3.total shouldBe None
    results3.records.length shouldBe 2
    results3.nextCursor shouldBe None

    List(results, results2, results3).flatMap(_.records.map(_.persistedId)).distinct.length shouldBe 6

    val results5 = search(new SearchQuery(rpp = 6))
    results5.total shouldBe Some(6)
    results5.records.length shouldBe 6
    results5.nextCursor shouldBe None

    val results6 = search(new SearchQuery(rpp = 20))
    results6.total shouldBe Some(6)
    results6.records.length shouldBe 6
    results6.nextCursor shouldBe None

    intercept[IllegalArgumentException](search(new SearchQuery()))
  }

  test("Cursor pagination by area preserves the full area of images larger than 2^31 pixels") {

    /**
     * Setup:
     *
     * Three completed assets written through the DAO: 50,000 × 50,000 pixels (2.5 gigapixels), 46,341 × 46,341 (just over 2^31)
     * and 100 × 100.
     *
     * Assertions:
     *
     * The `area_size` column holds each product whole, and a search sorted by area, largest first, pages through them one at a
     * time in that order.
     *
     * Edge cases:
     *
     * Both large areas are past the 32-bit range, so a product or column of 32 bits would store them negative and sort them last.
     */
    val sizes = List(50_000 -> 50_000, 46_341 -> 46_341, 100 -> 100)
    val ids = testApp.txManager.withTransaction {
      sizes.map {
        (width, height) =>
          val asset = testContext.makeAsset().copy(width = width, height = height)
          testApp.service.asset.markAsCompleted(testApp.DAO.asset.add(asset)).persistedId
      }
    }

    val areas = testApp.txManager.asReadOnly {
      ids.map(id => query("SELECT area_size FROM asset WHERE id = ?", id).head("area_size").asInstanceOf[Number].longValue)
    }
    areas shouldBe sizes.map((width, height) => width.toLong * height)

    val byArea = List(SearchSort(FieldConst.Asset.AREA_SIZE, SortDirection.DESC))
    val pages = Iterator
      .iterate(search(new SearchQuery(rpp = 1, searchSort = byArea)))(
        page => search(new SearchQuery(rpp = 1, searchSort = byArea, cursor = page.nextCursor)))
      .take(ids.length)
      .toList
    pages.flatMap(_.records.map(_.persistedId)) shouldBe ids
    pages.last.nextCursor shouldBe None
  }

  test("A capped total reads one extra match to detect overflow, while an exact count reads all matches") {

    /**
     * Setup:
     *
     * Four assets, counted under a total cap of 2 and of 4.
     *
     * Assertions:
     *
     * Under a cap below the match count, the flat total, the grouped total and the capped count all read one past the cap. Within
     * the cap the total is exact, and a plain count ignores the cap.
     */
    (1 to 4).foreach(_ => testContext.persistAsset())
    val view = Map[String, Any](FieldConst.Asset.IS_RECYCLED -> false)
    val byName = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC))

    search(new SearchQuery(params = view, rpp = 3, totalCap = 2)).total shouldBe Some(3)
    testApp.service.librarySearch
      .searchGrouped(
        new SearchQuery(
          params = view,
          rpp = 3,
          searchSort = byName,
          grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC)),
          totalCap = 2))
      .total shouldBe Some(3)
    testApp.service.librarySearch.cappedCount(new SearchQuery(params = view, totalCap = 2)) shouldBe 3

    testApp.service.librarySearch.cappedCount(new SearchQuery(params = view, totalCap = 4)) shouldBe 4
    count(new SearchQuery(params = view, totalCap = 2)) shouldBe 4
  }

  test("A search applies asset exclusions to its count and result IDs along with other filters") {

    /**
     * Setup:
     *
     * A search for "beach" in Trips (with its subfolder Lisbon) with Alice. Three assets match it. Three more each miss one
     * filter: the text, the folder, the person. The search is counted and its matches' IDs are read, leaving out different
     * assets.
     *
     * Assertions:
     *
     * Leaving one match out, the count is two and the IDs are the other two's. Leaving out all three leaves nothing. With no
     * filter at all, leaving one asset out leaves the other five. The text is matched over the Library and from its own hits, and
     * both agree.
     *
     * Edge cases:
     *
     * An ID that matches nothing changes neither the count nor the IDs: the assets the filters leave out already and an ID no
     * asset has, alone or beside the match left out. Expanding the folder to its subtree and resolving the text each copy the
     * query; the assets to leave out survive the copies.
     */
    val trips: Folder = testApp.service.folder.add("Trips")
    val lisbon: Folder = testApp.service.folder.add(name = "Lisbon", parentId = trips.id)
    val other: Folder = testApp.service.folder.add("Other")
    val alice = addPerson("Alice")

    def asset(fileName: String, folder: Folder, withAlice: Boolean = true): String = {
      val added = importAsset(fileName, folder = Some(folder))
      if (withAlice) addFace(alice, added): Unit
      added.persistedId
    }
    val inTrips = asset("beach-1.jpg", trips)
    val alsoInTrips = asset("beach-2.jpg", trips)
    val inLisbon = asset("beach-3.jpg", lisbon)
    val matches = Set(inTrips, alsoInTrips, inLisbon)
    val missingAFilter =
      Set(asset("lake.jpg", trips), asset("beach-4.jpg", other), asset("beach-5.jpg", trips, withAlice = false))

    def leavingOut(ids: Set[String]): SearchQuery =
      new SearchQuery(
        text = Some("beach"),
        folderIds = Set(trips.persistedId),
        personIds = Set(alice.persistedId),
        exceptIds = ids)

    matching(leavingOut(Set())) shouldBe matches
    matching(leavingOut(Set(inLisbon))) shouldBe Set(inTrips, alsoInTrips)
    matching(leavingOut(matches)) shouldBe Set.empty
    matching(new SearchQuery(exceptIds = Set(inLisbon))) shouldBe matches - inLisbon ++ missingAFilter

    val matchingNothing = missingAFilter + "no-such-asset"
    matching(leavingOut(matchingNothing)) shouldBe matches
    matching(leavingOut(matchingNothing + inLisbon)) shouldBe Set(inTrips, alsoInTrips)
  }

  test("A search leaves out a set of assets of any size", SkipCi) {

    /**
     * Setup:
     *
     * Two assets, and a search that leaves out one of them among 70,000 unknown IDs, more parameters than a PostgreSQL statement
     * takes.
     *
     * Assertions:
     *
     * The search counts one match and reads the ID of the other asset.
     */
    val List(kept, leftOut) = List.fill(2)(testContext.persistAsset().persistedId)

    matching(new SearchQuery(exceptIds = amongManyUnknownIds(Set(leftOut)))) shouldBe Set(kept)
  }

  test("A search can omit the total and return the same pages of results") {

    /**
     * Setup:
     *
     * Three assets, read in a flat and a grouped page of two, with a total and without one.
     *
     * Assertions:
     *
     * Without a total the first pages carry none, but hold the same assets and the same cursor as the pages with one.
     */
    (1 to 3).foreach(_ => testContext.persistAsset())
    val view = Map[String, Any](FieldConst.Asset.IS_RECYCLED -> false)
    val byName = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC))

    val counted = search(new SearchQuery(params = view, rpp = 2, searchSort = byName))
    val uncounted = search(new SearchQuery(params = view, rpp = 2, searchSort = byName).withoutTotal)
    counted.total shouldBe Some(3)
    uncounted.total shouldBe None
    uncounted.records.map(_.persistedId) shouldBe counted.records.map(_.persistedId)
    uncounted.nextCursor shouldBe counted.nextCursor

    val grouped =
      new SearchQuery(
        params = view,
        rpp = 2,
        searchSort = byName,
        grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC)))
    val groupedCounted = testApp.service.librarySearch.searchGrouped(grouped)
    val groupedUncounted = testApp.service.librarySearch.searchGrouped(grouped.withoutTotal)
    groupedCounted.total shouldBe Some(3)
    groupedUncounted.total shouldBe None
    groupedUncounted.assets.map(_.persistedId) shouldBe groupedCounted.assets.map(_.persistedId)
    groupedUncounted.nextCursor shouldBe groupedCounted.nextCursor
  }

  test("Dangling assets are excluded from search") {

    /**
     * Setup:
     *
     * Three assets marked as not processed by the import pipeline, as an interrupted import leaves them.
     *
     * Assertions:
     *
     * A plain asset query still sees them, but a search finds none.
     */
    val assetCount = 3
    for (_ <- 1 to assetCount)
      testContext.persistAsset()

    val assetQuery = new Query(Map(FieldConst.Asset.FOLDER_ID -> testContext.repository.rootFolderId))
    testApp.service.asset.queryAll(assetQuery).total shouldBe assetCount

    val updateData = Map(
      FieldConst.Asset.IS_PIPELINE_PROCESSED -> false
    )
    testApp.service.asset.updateByQuery(assetQuery, updateData)

    val assetSearchQuery = new SearchQuery(rpp = 3)
    search(assetSearchQuery).total shouldBe Some(0)
  }

  test("Import creates a Search document from the words in an asset's file name") {

    /**
     * Setup:
     *
     * An asset imported as "IMG_1234-beach.final.jpg".
     *
     * Assertions:
     *
     * Its Search document body is the file name's words, and a search for one of them finds it.
     */
    val asset = importAsset("IMG_1234-beach.final.jpg")

    documentBody(asset) shouldBe Some("img 1234 beach final jpg")
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some("beach"))).total shouldBe Some(1)
  }

  test("A Search document stores camelCase values as both whole words and split words") {

    /**
     * Setup:
     *
     * An asset imported as "IMG_1234-beachSunset.final.jpg".
     *
     * Assertions:
     *
     * The document body holds the file name split at the hump, followed by its words with the hump joined.
     */
    val asset = importAsset("IMG_1234-beachSunset.final.jpg")

    documentBody(asset) shouldBe Some("img 1234 beach sunset final jpg img 1234 beachsunset final jpg")
  }

  test("Search finds a camelCase word by its whole form, a prefix or its parts") {

    /**
     * Setup:
     *
     * Assets imported as "McDonald_beachSunset.jpg" and, as a decoy, "donut.jpg".
     *
     * Assertions:
     *
     * Only the humped asset is found: by the whole word in any case, a prefix, the part after the hump, and the joined reading.
     */
    val humped = importAsset("McDonald_beachSunset.jpg").persistedId
    importAsset("donut.jpg")

    List("mcdonald", "mcdon", "McDonald", "donald", "sunset", "beachsunset").foreach {
      text => withClue(s"[$text] ")(found(text) shouldBe Set(humped))
    }
  }

  test("A camelCase search term matches a word written in a single case") {

    /**
     * Setup:
     *
     * Assets imported as "Mcdonald.jpg", "MCDONALD.jpg" and "Mc Donald.jpg", and a decoy "donald.jpg".
     *
     * Assertions:
     *
     * "McDonald", bare or as a phrase, finds the three spellings but not the decoy.
     *
     * Edge cases:
     *
     * "Mc Donald" is found through the reading split at the typed hump.
     */
    val capitalized = importAsset("Mcdonald.jpg").persistedId
    val upperCase = importAsset("MCDONALD.jpg").persistedId
    val spaced = importAsset("Mc Donald.jpg").persistedId
    importAsset("donald.jpg")

    found("McDonald") shouldBe Set(capitalized, upperCase, spaced)
    found("\"McDonald\"") shouldBe Set(capitalized, upperCase, spaced)
  }

  test("Renaming an asset rewrites its Search document") {

    /**
     * Setup:
     *
     * An asset imported as "beachSunset.jpg", then renamed to "mountain-lake.jpg".
     *
     * Assertions:
     *
     * The document body becomes the new name's words, and the full-text index follows: the old word no longer finds the asset and
     * the new one does.
     */
    val asset = importAsset("beachSunset.jpg")

    testApp.service.asset.rename(asset.persistedId, "mountain-lake.jpg")

    documentBody(asset) shouldBe Some("mountain lake jpg")
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some("sunset"))).total shouldBe Some(0)
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some("lake"))).total shouldBe Some(1)
  }

  test("Recycling an asset keeps its Search document") {

    /**
     * Setup:
     *
     * An asset "beach.jpg" moved to the trash.
     *
     * Assertions:
     *
     * Its Search document is still there, unchanged.
     */
    val asset = importAsset("beach.jpg")

    testApp.service.library.recycleAssets(Set(asset.persistedId))

    documentBody(asset) shouldBe Some("beach jpg")
  }

  test("Purging an asset removes its Search document") {

    /**
     * Setup:
     *
     * Two assets, one recycled, marked for purging and run through the purge pipeline, and a third imported after the purge.
     *
     * Assertions:
     *
     * The purged asset's document is gone, the other's is untouched, and the purged words find nothing while the others still do.
     *
     * Edge cases:
     *
     * The document written after the purge may take the purged one's place in the table; the full-text index must have forgotten
     * the purged words, or they would lead to it.
     */
    val kept = importAsset("lake.jpg")
    val purged = importAsset("beach.jpg")
    recycle(purged)
    testApp.service.asset.updateById(purged.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))

    val source = Source.single((purged, PipelineContext(testContext.repository, Some(testContext.user))))
    Await.result(testApp.service.purgePipeline.run(source, VoidAssetSink()), Duration.Inf)

    documentBody(purged) shouldBe None
    documentBody(kept) shouldBe Some("lake jpg")

    importAsset("mountain.jpg")
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some("beach"))).total shouldBe Some(0)
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some("mountain"))).total shouldBe Some(1)
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some("lake"))).total shouldBe Some(1)
  }

  test("Rewriting an unchanged Search document updates no row") {

    /**
     * Setup:
     *
     * An imported asset "beach.jpg", reindexed as it is and then renamed to "lake.jpg".
     *
     * Assertions:
     *
     * Reindexing the unchanged asset writes no row of `search_document`, while the new name writes one and updates the body.
     */
    val asset = importAsset("beach.jpg")

    documentRowsWrittenBy(testApp.service.search.indexAsset(asset.persistedId)) shouldBe 0
    documentRowsWrittenBy(testApp.service.asset.rename(asset.persistedId, "lake.jpg")) should be > 0L
    documentBody(asset) shouldBe Some("lake jpg")
  }

  test("An excluded term is an anti-join on PostgreSQL") {

    /**
     * Setup:
     *
     * Two assets, and the capped count statement of the text "-beach", resolved.
     *
     * Assertions:
     *
     * The plan excludes through an Anti Join (`NOT EXISTS`), not a SubPlan probed per asset as `NOT IN` would be.
     */
    assume(isPostgres)
    importAsset("beach.jpg")
    importAsset("lake.jpg")
    val query = new SearchQuery(text = Some("-beach"), params = browsingView)
    val resolved = query.withResolvedText(testApp.service.search.resolveText(query.textExpression.value))

    val plan = planOf(SearchQueries.cappedCount(searchDialect, resolved, RequestContext.getRepository.persistedId))

    withClue(plan)(plan should include("Anti Join"))
  }

  test("An unmatched positive group returns nothing, while exclusions alone apply across the Library") {

    /**
     * Setup:
     *
     * One asset, "beach.jpg".
     *
     * Assertions:
     *
     * A positive group with no hit ("zzz OR qqq") resolves to no candidates, so the text matches nothing. Text that is only an
     * exclusion has no hits to read and is matched over the whole library.
     */
    val beach = importAsset("beach.jpg").persistedId

    testApp.service.search.resolveText(SearchText.parse("zzz OR qqq beach").value).candidates shouldBe Some(Set())
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some("zzz OR qqq beach"))).total shouldBe Some(0)
    found("zzz") shouldBe Set()

    testApp.service.search.resolveText(SearchText.parse("-zzz").value).candidates shouldBe None
    found("-zzz") shouldBe Set(beach)
  }

  /** Three assets whose file names share words in different orders */
  private def fixtureForText: Object { val beach: String; val lake: String; val dog: String } = new {
    val beach: String = importAsset("IMG_1234-beachSunset Golden Gate.jpg").persistedId
    val lake: String = importAsset("IMG_1299-mountainLake Bay Bridge.jpg").persistedId
    val dog: String = importAsset("sunsetBeach Golden Retriever.png").persistedId
  }

  test("Search text: every term must match") {

    /**
     * Setup:
     *
     * The three assets of `fixtureForText`.
     *
     * Assertions:
     *
     * An asset is found only when every term matches its file name, in any order.
     */
    val f = fixtureForText

    found("beach golden") shouldBe Set(f.beach, f.dog)
    found("gate beach") shouldBe Set(f.beach)
    found("beach bridge") shouldBe Set()
  }

  test("Search text: a term matches the start of a word") {

    /**
     * Setup:
     *
     * The three assets of `fixtureForText`.
     *
     * Assertions:
     *
     * A term matches the words it is a prefix of, in any case, and not those it is only inside of.
     */
    val f = fixtureForText

    found("sun") shouldBe Set(f.beach, f.dog)
    found("GOLD") shouldBe Set(f.beach, f.dog)
    found("unset") shouldBe Set()
  }

  test("A multiword search term matches consecutive words with a prefix match on the last word") {

    /**
     * Setup:
     *
     * The three assets of `fixtureForText`.
     *
     * Assertions:
     *
     * A term that splits into several words matches them only consecutively and in order, all whole but the last, which may be a
     * prefix.
     */
    val f = fixtureForText

    found("IMG_12") shouldBe Set(f.beach, f.lake)
    found("img-123") shouldBe Set(f.beach)
    found("beachSun") shouldBe Set(f.beach)
    found("12_IMG") shouldBe Set()
    found("IM_1234") shouldBe Set()
  }

  test("A search phrase matches whole consecutive words") {

    /**
     * Setup:
     *
     * The three assets of `fixtureForText`.
     *
     * Assertions:
     *
     * A phrase matches its words whole, consecutively and in the order typed.
     *
     * Edge cases:
     *
     * An unbalanced quote is closed at the end of the text.
     */
    val f = fixtureForText

    found("\"beach sunset\"") shouldBe Set(f.beach)
    found("\"sunset beach\"") shouldBe Set(f.dog)
    found("\"Golden Gate\"") shouldBe Set(f.beach)
    found("\"beach sun\"") shouldBe Set()
    found("\"gold\"") shouldBe Set()
    found("\"golden retriever") shouldBe Set(f.dog)
  }

  test("OR introduces alternatives and binds more tightly than AND") {

    /**
     * Setup:
     *
     * The three assets of `fixtureForText`.
     *
     * Assertions:
     *
     * Alternatives joined by OR match either term, and the group is AND-ed with the terms around it.
     *
     * Edge cases:
     *
     * A phrase can be an alternative; a lower-case "or" is an ordinary word.
     */
    val f = fixtureForText

    found("gate OR bridge") shouldBe Set(f.beach, f.lake)
    found("retriever OR bridge img") shouldBe Set(f.lake)
    found("img \"bay bridge\" OR 1234") shouldBe Set(f.beach, f.lake)
    found("gate or bridge") shouldBe Set()
  }

  test("A leading minus excludes matching results") {

    /**
     * Setup:
     *
     * The three assets of `fixtureForText`.
     *
     * Assertions:
     *
     * An excluded term, phrase or multi-word term removes the assets it matches, alone or beside positive terms.
     *
     * Edge cases:
     *
     * An excluded term can be an alternative: "-golden OR gate" is not golden, or else a gate.
     */
    val f = fixtureForText

    found("golden -gate") shouldBe Set(f.dog)
    found("-golden") shouldBe Set(f.lake)
    found("-gold -lake") shouldBe Set()
    found("beach -\"beach sunset\"") shouldBe Set(f.dog)
    found("-IMG_12") shouldBe Set(f.dog)
    found("-golden OR gate") shouldBe Set(f.beach, f.lake)
  }

  test("Either final sigma form matches regardless of letter case") {

    /**
     * Setup:
     *
     * Assets named "ΟΔΟΣ.jpg" (capitals), "οδος.jpg" (a final sigma, ς), "οδοσ.jpg" (a medial sigma at the end, σ) and
     * "ΟΔΟΣΗΜΑΝΣΗ.jpg", a word that starts with the first, and a folder "Οδός" holding one more asset.
     *
     * Assertions:
     *
     * The word typed in capitals, with a final sigma or with a medial one finds the same assets on both engines: the three
     * spellings, the longer word by its start, and the folder's asset by the folder's name.
     *
     * Edge cases:
     *
     * Lower-casing a capital sigma at a word's end gives the final form, which a document, a name and the typed text must not
     * tell from the medial one.
     */
    val folder: Folder = testApp.service.folder.add("Οδός")
    val spellings = List("ΟΔΟΣ.jpg", "οδος.jpg", "οδοσ.jpg").map(importAsset(_).persistedId)
    val longer = importAsset("ΟΔΟΣΗΜΑΝΣΗ.jpg").persistedId
    val inFolder = importAsset("one.jpg", Some(folder)).persistedId
    importAsset("two.jpg")

    List("ΟΔΟΣ", "οδος", "οδοσ").foreach {
      typed => withClue(s"$typed: ")(found(typed) shouldBe (spellings :+ longer :+ inFolder).toSet)
    }
  }

  test("Search matches either lowercase form of a letter") {

    /**
     * Setup:
     *
     * Assets named "µm.jpg" (the micro sign) and "μm.jpg" (the Greek small mu), and a folder "ϕως" (the Greek phi symbol) holding
     * an asset named "one.jpg", beside an asset named "two.jpg".
     *
     * Assertions:
     *
     * The word typed with either mu finds both assets on both engines, and the folder's name typed with the plain phi, or in
     * capitals, finds its asset.
     */
    val folder: Folder = testApp.service.folder.add("ϕως")
    val mus = List("µm.jpg", "μm.jpg").map(importAsset(_).persistedId).toSet
    val inFolder = importAsset("one.jpg", Some(folder)).persistedId
    importAsset("two.jpg")

    List("µm", "μm", "ΜM").foreach(typed => withClue(s"$typed: ")(found(typed) shouldBe mus))
    List("φως", "ΦΩΣ", "ϕως").foreach(typed => withClue(s"$typed: ")(found(typed) shouldBe Set(inFolder)))
  }

  test("Search treats query syntax as plain text and ignores input without words") {

    /**
     * Setup:
     *
     * The three assets of `fixtureForText`.
     *
     * Assertions:
     *
     * The engines' full-text operators (`&`, `|`, `!`, `:*`, quotes, parentheses, AND, NOT, NEAR) are matched as plain words or
     * separators, and text with no usable word matches every asset, like no text at all.
     */
    val f = fixtureForText

    found("beach & (sunset:* | 'x') !") shouldBe Set()
    found("beach* AND NOT NEAR(lake)") shouldBe Set()
    found("(beach) & sunset:*") shouldBe Set(f.beach, f.dog)
    found("- !!! OR") shouldBe Set(f.beach, f.lake, f.dog)
  }

  test("A named, visible Person's name finds the assets with their Faces") {

    /**
     * Setup:
     *
     * One asset with a Face of "Alice Liddell", another with Faces of a hidden, a bad-match and an unnamed person.
     *
     * Assertions:
     *
     * A name finds the assets with that person's Face, by a word, a prefix, or two words of it; hidden, bad-match and unnamed
     * people find nothing.
     *
     * Edge cases:
     *
     * An unnamed person's generated "Unknown N" name is not searchable.
     */
    val withAlice = importAsset("one.jpg")
    val withOthers = importAsset("two.jpg")
    addFace(addPerson("Alice Liddell"), withAlice)

    val hidden = addPerson("Harry Hidden")
    val badMatch = addPerson("Bob Badmatch")
    val unnamed = testApp.service.person.addPerson(Person())
    List(hidden, badMatch, unnamed).foreach(addFace(_, withOthers))
    testApp.service.person.setVisibility(hidden, isHidden = true)
    testApp.service.person.markAsBadMatch(badMatch)

    found("alice") shouldBe Set(withAlice.persistedId)
    found("lidd") shouldBe Set(withAlice.persistedId)
    found("liddell alice") shouldBe Set(withAlice.persistedId)
    found("harry") shouldBe Set()
    found("bob") shouldBe Set()
    unnamed.name.value.startsWith(PersonService.UNKNOWN_NAME_PREFIX) shouldBe true
    found(PersonService.UNKNOWN_NAME_PREFIX) shouldBe Set()
  }

  test("The next search reflects changes from renaming, hiding and merging people") {

    /**
     * Setup:
     *
     * Two assets with a Face each, of Alice and of Bob.
     *
     * Assertions:
     *
     * The next search follows each change: a renamed person is found by the new name only, a hidden one not at all until shown
     * again, and a merge leaves both assets under the surviving name.
     *
     * Edge cases:
     *
     * The person merged away is no candidate at all, whatever Faces it may still have.
     */
    val withAlice = importAsset("one.jpg")
    val withBob = importAsset("two.jpg")
    val alice = addPerson("Alice")
    val bob = addPerson("Bob")
    addFace(alice, withAlice)
    addFace(bob, withBob)

    testApp.service.person.updateName(alice, "Alicia")
    found("alice") shouldBe Set()
    found("alicia") shouldBe Set(withAlice.persistedId)

    testApp.service.person.setVisibility(bob, isHidden = true)
    found("bob") shouldBe Set()
    testApp.service.person.setVisibility(bob, isHidden = false)
    found("bob") shouldBe Set(withBob.persistedId)

    testApp.service.person.merge(dest = testApp.service.person.getById(alice.persistedId), source = bob)
    found("alicia") shouldBe Set(withAlice.persistedId, withBob.persistedId)
    found("bob") shouldBe Set()
    hitsOf(SearchSource.Person, "bob") shouldBe Set()
    hitsOf(SearchSource.Person, "alicia") shouldBe Set(alice.persistedId)
  }

  test("A Location name finds its assets, and a Category name finds assets from its Locations") {

    /**
     * Setup:
     *
     * Rome and Milan in the Category "Italy", Paris without a Category, one asset in each, and a fourth asset in none.
     *
     * Assertions:
     *
     * A Location's name finds its assets and a Category's name those of all its Locations, with prefixes, exclusions and OR like
     * any term.
     */
    val italy = testApp.service.location.addCategory("Italy")
    val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId))
    val milan = testApp.service.location.addLocation("Milan", 45.5, 9.2, Some(italy.persistedId))
    val paris = testApp.service.location.addLocation("Paris", 48.9, 2.4)
    val inRome = importAsset("one.jpg")
    val inMilan = importAsset("two.jpg")
    val inParis = importAsset("three.jpg")
    importAsset("four.jpg")
    testApp.service.location.setLocation(rome.persistedId, Set(inRome.persistedId))
    testApp.service.location.setLocation(milan.persistedId, Set(inMilan.persistedId))
    testApp.service.location.setLocation(paris.persistedId, Set(inParis.persistedId))

    found("rome") shouldBe Set(inRome.persistedId)
    found("italy") shouldBe Set(inRome.persistedId, inMilan.persistedId)
    found("par") shouldBe Set(inParis.persistedId)
    found("italy -milan") shouldBe Set(inRome.persistedId)
    found("rome OR paris") shouldBe Set(inRome.persistedId, inParis.persistedId)
  }

  test("The next search reflects renamed, moved, deleted and refilled Locations") {

    /**
     * Setup:
     *
     * Rome in the Category "Italy" holding one asset, an empty Category "France", and a second asset.
     *
     * Assertions:
     *
     * The next search follows each rename, move, membership change and deletion of the Location and its Category.
     *
     * Edge cases:
     *
     * A deleted Category leaves its Locations at the top level, still found by their own names.
     */
    val italy = testApp.service.location.addCategory("Italy")
    val france = testApp.service.location.addCategory("France")
    val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId))
    val asset = importAsset("one.jpg").persistedId
    val other = importAsset("two.jpg").persistedId
    testApp.service.location.setLocation(rome.persistedId, Set(asset))

    testApp.service.location.rename(rome.persistedId, "Roma")
    found("rome") shouldBe Set()
    found("roma") shouldBe Set(asset)

    testApp.service.location.rename(italy.persistedId, "Italia")
    found("italy") shouldBe Set()
    found("italia") shouldBe Set(asset)

    testApp.service.location.moveToCategory(rome.persistedId, Some(france.persistedId))
    found("italia") shouldBe Set()
    found("france") shouldBe Set(asset)

    testApp.service.location.setLocation(rome.persistedId, Set(other))
    found("roma") shouldBe Set(asset, other)
    testApp.service.location.removeAssets(rome.persistedId, Set(asset))
    found("france") shouldBe Set(other)

    testApp.service.location.delete(france.persistedId)
    found("france") shouldBe Set()
    found("roma") shouldBe Set(other)

    testApp.service.location.delete(rome.persistedId)
    found("roma") shouldBe Set()
  }

  test("A folder name finds assets in its subtree, and the root folder contributes no name") {

    /**
     * Setup:
     *
     * Folders Trips > Japan 2019 > Kyoto with an asset at each level, a folder "Work" with an asset, and an asset in the root.
     *
     * Assertions:
     *
     * A folder's name, a digit word of it included, finds the assets in it and below it, and terms may match different folders of
     * one path, exclusions included.
     *
     * Edge cases:
     *
     * The root folder holds everything and its name finds nothing.
     */
    val trips: Folder = testApp.service.folder.add("Trips")
    val japan: Folder = testApp.service.folder.add("Japan 2019", Some(trips.persistedId))
    val kyoto: Folder = testApp.service.folder.add("Kyoto", Some(japan.persistedId))
    val work: Folder = testApp.service.folder.add("Work")
    val inTrips = importAsset("one.jpg", Some(trips)).persistedId
    val inJapan = importAsset("two.jpg", Some(japan)).persistedId
    val inKyoto = importAsset("three.jpg", Some(kyoto)).persistedId
    importAsset("four.jpg", Some(work))
    importAsset("five.jpg")

    found("trips") shouldBe Set(inTrips, inJapan, inKyoto)
    found("japan") shouldBe Set(inJapan, inKyoto)
    found("2019") shouldBe Set(inJapan, inKyoto)
    found("kyoto") shouldBe Set(inKyoto)
    found("trips kyoto") shouldBe Set(inKyoto)
    found("trips -japan") shouldBe Set(inTrips)
    found(FieldConst.Folder.Name.ROOT) shouldBe Set()
  }

  test("The next search reflects renamed, moved and deleted folders as well as moved assets") {

    /**
     * Setup:
     *
     * Folders Trips > Japan with one asset, a folder "Archive", and a second asset in the root folder.
     *
     * Assertions:
     *
     * The next search follows the folder paths through each rename, folder move, asset move, deletion and restore.
     *
     * Edge cases:
     *
     * A deleted folder is recycled with everything below it, and none of them names anything, even for a search that includes the
     * trash; restoring an asset restores its folders and their names.
     */
    val trips: Folder = testApp.service.folder.add("Trips")
    val japan: Folder = testApp.service.folder.add("Japan", Some(trips.persistedId))
    val archive: Folder = testApp.service.folder.add("Archive")
    val asset = importAsset("one.jpg", Some(japan)).persistedId
    val other = importAsset("two.jpg").persistedId

    testApp.service.folder.rename(japan.persistedId, "Nippon")
    found("japan") shouldBe Set()
    found("nippon") shouldBe Set(asset)

    testApp.service.folder.move(japan.persistedId, archive.persistedId)
    found("trips") shouldBe Set()
    found("archive") shouldBe Set(asset)

    testApp.service.library.moveAssetsToFolder(Set(other), japan.persistedId)
    found("nippon") shouldBe Set(asset, other)
    testApp.service.library.moveAssetsToFolder(Set(asset), trips.persistedId)
    found("archive") shouldBe Set(other)
    found("trips") shouldBe Set(asset)

    testApp.service.library.deleteFolderById(archive.persistedId)
    found("archive") shouldBe Set()
    found("nippon") shouldBe Set()
    found("trips") shouldBe Set(asset)

    testApp.service.library.restoreRecycledAssets(Set(other))
    found("archive") shouldBe Set(other)
  }

  test("Album name searches reflect membership changes, renames and deletions") {

    /**
     * Setup:
     *
     * An album "Best of Summer" holding one of two assets.
     *
     * Assertions:
     *
     * The album's name finds its assets by a word or as a phrase, and the next search follows each rename, membership change and
     * deletion.
     */
    val album = testApp.service.album.add("Best of Summer")
    val asset = importAsset("one.jpg").persistedId
    val other = importAsset("two.jpg").persistedId
    testApp.service.album.addAssets(album.persistedId, Set(asset))

    found("summer") shouldBe Set(asset)
    found("\"best of summer\"") shouldBe Set(asset)

    testApp.service.album.rename(album.persistedId, "Winter")
    found("summer") shouldBe Set()
    found("winter") shouldBe Set(asset)

    testApp.service.album.addAssets(album.persistedId, Set(other))
    found("winter") shouldBe Set(asset, other)
    testApp.service.album.removeAssets(album.persistedId, Set(asset))
    found("winter") shouldBe Set(other)

    testApp.service.album.delete(album.persistedId)
    found("winter") shouldBe Set()
  }

  test("Search text finds keyword, text and URL values, and no date, number, boolean or scheme") {

    /**
     * Setup:
     *
     * A Custom field of each type with an asset that has a value in it. A type that can have Presets has two such fields: the
     * value is a Preset in one, and the asset's own in the other.
     *
     * Assertions:
     *
     * A keyword, a text and a URL find their assets by a word, a prefix and a phrase, whatever the letter case and accents. The
     * other values find nothing.
     *
     * Edge cases:
     *
     * A URL is found by its whole address, quoted or not, while its scheme alone finds nothing. A quoted phrase must end in a
     * whole word.
     */
    def assetsWith(fieldType: CustomFieldType, value: String): Set[String] = {
      val own = fields.add(s"Own ${fieldType.dbValue}", fieldType).persistedId
      val ofPresets = Option.when(fieldType.canHavePresets)(
        testContext.addFieldWithPresets(s"Preset ${fieldType.dbValue}", fieldType, fieldType.isMultipleByDefault, value))
      (own :: ofPresets.toList).map {
        fieldId =>
          val asset = insertNamed("one.jpg")
          values.add(Set(asset), fieldId, Seq(value)) shouldBe 1
          asset
      }.toSet
    }
    val keywords = assetsWith(CustomFieldType.Keyword, "Golden Café hour")
    val urls = assetsWith(CustomFieldType.Url, "HTTPS://www.example.com/summer-shoot")
    val texts = assetsWith(CustomFieldType.Text, "Shot before dawn.\nNaïve light!")
    assetsWith(CustomFieldType.Date, "2024-06-15")
    assetsWith(CustomFieldType.Number, "4711")
    assetsWith(CustomFieldType.Boolean, "true")

    for (
      (expected, typed) <- List(
        keywords -> List("cafe", "GOLD", "\"golden cafe\"", "golden-caf"),
        urls -> List(
          "example",
          "summ",
          "\"example com summer\"",
          "www.example.com/summer-shoot",
          "https://www.example.com/summer-shoot",
          "\"HTTP://www.example.com/summer\""),
        texts -> List("dawn", "NAI", "\"dawn naive\"", "dawn-nai"),
        Set.empty[String] -> List("\"golden caf\"", "2024", "06", "4711", "true", "http", "https")
      );
      text <- typed
    ) withClue(s"$text: ")(found(text) shouldBe expected)
  }

  test("A phrase does not run from the file name into a value, or from one value into the next") {

    /**
     * Setup:
     *
     * The asset "beach.jpg" with the keywords "calm sea" and "wild wind" of its own.
     *
     * Assertions:
     *
     * A phrase within the file name or within one keyword finds the asset. One that would start in one of them and end in another
     * finds nothing, in whatever order the document holds them.
     */
    val asset = insertNamed("beach.jpg")
    values.add(Set(asset), fields.add("Keywords", CustomFieldType.Keyword).persistedId, Seq("calm sea", "wild wind"))

    for (text <- List("\"beach jpg\"", "\"calm sea\"", "\"wild wind\"")) withClue(s"$text: ")(found(text) shouldBe Set(asset))
    for (text <- List("\"jpg calm\"", "\"jpg wild\"", "\"sea wild\"", "\"wind calm\"", "jpg-ca", "sea-wi"))
      withClue(s"$text: ")(found(text) shouldBe Set())
  }

  test("A value is found however long its words are, and an asset with very many values is found by its file name") {

    /**
     * Setup:
     *
     * An asset whose text is one word of 10,000 letters, the longest that a text can be. Another asset with 900 keywords of one
     * long Korean word each: together more than the 1 MB that PostgreSQL can index of one Search document.
     *
     * Assertions:
     *
     * The long word finds its asset by its first letters and typed whole. The second asset is found by its file name.
     */
    val notes = fields.add("Notes", CustomFieldType.Text).persistedId
    val keywords = fields.add("Keywords", CustomFieldType.Keyword).persistedId
    val one = insertNamed("one.jpg")
    val two = insertNamed("two.jpg")
    val longWord = "calm" * 2500

    values.add(Set(one), notes, Seq(longWord)) shouldBe 1
    values.add(Set(two), keywords, (0 until 900).map(number => s"${('\uac00' + number).toChar}${"\ud55c" * 249}")) shouldBe 1

    found("calmcalm") shouldBe Set(one)
    found(longWord) shouldBe Set(one)
    found("two") shouldBe Set(two)
  }

  test("The next search follows a value that is added, removed, replaced or cleared, and a deleted Preset or Custom field") {

    /**
     * Setup:
     *
     * Two assets, and two keyword fields: one with the Presets calm, wild and sad, and one without Presets. A third field takes
     * one text.
     *
     * Assertions:
     *
     * Each value finds the assets that have it, and no longer finds one that it was removed or cleared from. A replaced text
     * finds nothing. A deleted Preset finds nothing, and neither does a value in a deleted field.
     *
     * Edge cases:
     *
     * A field is deleted while an asset with a value in it is in the Trash. Once the asset is restored, the value does not find
     * it.
     */
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm", "wild", "sad")
    val free = fields.add("Free", CustomFieldType.Keyword).persistedId
    val notes = fields.add("Notes", CustomFieldType.Text).persistedId
    val one = insertNamed("one.jpg")
    val two = insertNamed("two.jpg")

    for ((fieldId, first, second, third) <- List((mood, "calm", "wild", "sad"), (free, "red", "green", "blue"))) {
      values.add(Set(one, two), fieldId, Seq(first, second, third))
      found(first) shouldBe Set(one, two)
      values.remove(Set(one), fieldId, first)
      found(first) shouldBe Set(two)
      found(second) shouldBe Set(one, two)
      values.clear(Set(one), fieldId)
      found(second) shouldBe Set(two)
    }
    values.add(Set(one), notes, Seq("dawn"))
    values.add(Set(one), notes, Seq("dusk"))
    found("dawn") shouldBe Set()
    found("dusk") shouldBe Set(one)

    testContext.saveField(mood)(deleting("calm", confirmed = 1))
    found("calm") shouldBe Set()
    found("wild") shouldBe Set(two)
    testApp.service.library.recycleAssets(Set(two))
    fields.delete(mood, confirmed = 1)
    fields.delete(free, confirmed = 1)
    testApp.service.library.restoreRecycledAssets(Set(two))
    found("two") shouldBe Set(two)
    found("wild OR sad OR green OR blue") shouldBe Set()
    found("dusk") shouldBe Set(one)
  }

  test("A renamed Preset is found by its new name alone, with no Search document written") {

    /**
     * Setup:
     *
     * An asset with the Preset calm, which is renamed to peaceful.
     *
     * Assertions:
     *
     * The next search finds the asset by peaceful and not by calm. The Search documents are as they were.
     */
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm")
    val asset = insertNamed("one.jpg")
    values.add(Set(asset), mood, Seq("calm"))
    found("calm") shouldBe Set(asset)
    def documents: List[String] = testContext.rowsOf(testContext.repository)("search_document")
    val before = documents

    testContext.saveField(mood)(renaming("calm", "peaceful"))

    found("calm") shouldBe Set()
    found("peaceful") shouldBe Set(asset)
    documents shouldBe before
  }

  test("Values are found as before once Presets are turned on, and once they are turned off again") {

    /**
     * Setup:
     *
     * The assets "one.jpg" and "two.jpg" with the keyword calm of their own, the second of them in the Trash while Presets are
     * turned on and off.
     *
     * Assertions:
     *
     * After each change the keyword finds the asset that is not in the Trash, and after the restore both. While the keyword is a
     * Preset, the Search documents hold the words of the file names alone.
     *
     * Edge cases:
     *
     * A Preset renamed while Presets are on is found by its new name once they are off, and not by the old one.
     */
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId
    val one = insertNamed("one.jpg")
    val two = insertNamed("two.jpg")
    values.add(Set(one, two), mood, Seq("calm"))
    testApp.service.library.recycleAssets(Set(two))
    def live(text: String): Set[String] = found(text) - two
    live("calm") shouldBe Set(one)

    testContext.saveField(mood)(_.copy(hasPresets = true))
    live("calm") shouldBe Set(one)
    List(one, two).flatMap(documentBody) shouldBe List("one jpg", "two jpg")
    testContext.saveField(mood)(_.copy(hasPresets = false))
    live("calm") shouldBe Set(one)

    testContext.saveField(mood)(_.copy(hasPresets = true))
    testContext.saveField(mood)(renaming("calm", "peaceful"))
    testContext.saveField(mood)(_.copy(hasPresets = false))
    testApp.service.library.restoreRecycledAssets(Set(two))
    found("calm") shouldBe Set()
    found("peaceful") shouldBe Set(one, two)
  }

  test("An asset is still found by its values after it is renamed") {

    /**
     * Setup:
     *
     * The asset "beach.jpg" with the Preset calm and a text of its own, renamed to "lake.jpg".
     *
     * Assertions:
     *
     * The new name, the Preset and the text each find the asset. The old name does not.
     */
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm")
    val asset = insertNamed("beach.jpg")
    values.add(Set(asset), mood, Seq("calm"))
    values.add(Set(asset), fields.add("Notes", CustomFieldType.Text).persistedId, Seq("before dawn"))

    testApp.service.asset.rename(asset, "lake.jpg")

    for (text <- List("lake", "calm", "dawn")) withClue(s"$text: ")(found(text) shouldBe Set(asset))
    found("beach") shouldBe Set()
  }

  test("A term in the file name and one in a value find an asset together, and an excluded value leaves it out") {

    /**
     * Setup:
     *
     * The assets "beach.jpg" and "lake.jpg" with the Preset calm and the keyword windy of their own, and "beach2.jpg" with no
     * value.
     *
     * Assertions:
     *
     * With either value, "beach" and the value find the one asset that both terms match. Excluding the value, with "beach" or
     * alone, finds the asset without it.
     */
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm")
    val weather = fields.add("Weather", CustomFieldType.Keyword).persistedId
    val calmBeach = insertNamed("beach.jpg")
    val plainBeach = insertNamed("beach2.jpg")
    val calm = Set(calmBeach, insertNamed("lake.jpg"))
    values.add(calm, mood, Seq("calm"))
    values.add(calm, weather, Seq("windy"))

    for (value <- List("calm", "windy")) {
      found(s"beach $value") shouldBe Set(calmBeach)
      found(s"beach -$value") shouldBe Set(plainBeach)
      found(s"-$value") shouldBe Set(plainBeach)
    }
  }

  test("Another Library's values find nothing") {

    /**
     * Setup:
     *
     * Two Libraries, each with an asset, a field Mood with a Preset that the asset has, and a keyword of the asset's own: calm
     * and windy in the first, wild and rainy in the second.
     *
     * Assertions:
     *
     * In each Library its own values find its asset. The other Library's values find nothing, and the Search text does not
     * resolve to its Preset.
     */
    def assetWith(preset: String, own: String): String = {
      val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, preset)
      val asset = insertNamed("one.jpg")
      values.add(Set(asset), mood, Seq(preset))
      values.add(Set(asset), fields.add("Weather", CustomFieldType.Keyword).persistedId, Seq(own))
      asset
    }
    val home = RequestContext.getRepository
    val here = assetWith("calm", "windy")
    val other = testContext.persistRepository()
    switchContextRepo(other)
    val there = assetWith("wild", "rainy")

    for (
      (library, asset, own, foreign) <- List(
        (home, here, List("calm", "windy"), List("wild", "rainy")),
        (other, there, List("wild", "rainy"), List("calm", "windy")))
    ) {
      switchContextRepo(library)
      own.foreach(found(_) shouldBe Set(asset))
      foreign.foreach(found(_) shouldBe Set())
      foreign.foreach(hitsOf(SearchSource.Preset, _) shouldBe Set())
    }
  }

  test("A change of the values of many assets writes each one's Search document, in few statements", SkipCi) {

    /**
     * Setup:
     *
     * An asset and 3,000 copies of it, more than are written at a time, and a keyword field without Presets. All of it is in one
     * transaction that is rolled back.
     *
     * Assertions:
     *
     * Once a keyword is added to all the assets, every Search document holds it. Once it is cleared or its field is deleted, none
     * does. Turning Presets on takes it out of every document, and turning them off puts it back. None of these changes takes a
     * statement for each asset.
     */
    val template = insertNamed("beach.jpg")
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId

    atScale(seedCopies(template, copies = 3000, folders = 1)) {
      val all =
        query("SELECT id FROM asset WHERE repository_id = ?", testContext.repository.persistedId).map(_("id").toString).toSet
      def written(change: => Any): Int = {
        StatementCall.during(change).count(_.isRun) should be < 100
        query(
          "SELECT asset_id FROM search_document WHERE repository_id = ? AND body LIKE '% calm'",
          testContext.repository.persistedId).size
      }

      written(values.add(all, mood, Seq("calm"))) shouldBe all.size
      written(testContext.saveField(mood)(_.copy(hasPresets = true))) shouldBe 0
      written(testContext.saveField(mood)(_.copy(hasPresets = false))) shouldBe all.size
      written(values.clear(all, mood)) shouldBe 0
      written(values.add(all, mood, Seq("calm"))) shouldBe all.size
      written(fields.delete(mood, confirmed = all.size)) shouldBe 0
    }
  }

  test("Search text finds nothing by the names of a Feature that is off") {

    /**
     * Setup:
     *
     * One asset "one.jpg" with something of each Feature that has a name: in the folder "Trips", in the album "Best", and in the
     * Location "Harbor" of the Category "Portugal", with a Face of Alice.
     *
     * Assertions:
     *
     * With a Feature off its names find nothing, and find the asset again once it is on. The file's name finds it throughout.
     */
    val asset = importAsset("one.jpg", Some(testApp.service.folder.add("Trips"))).persistedId
    testApp.service.album.addAssets(testApp.service.album.add("Best").persistedId, Set(asset))

    val portugal = testApp.service.location.addCategory("Portugal")
    val harbor = testApp.service.location.addLocation("Harbor", 1, 2, Some(portugal.persistedId))
    testApp.service.location.setLocation(harbor.persistedId, Set(asset))
    addFace(addPerson("Alice"), testApp.service.asset.getById(asset))

    val namesOf: Map[Feature, Seq[String]] =
      Map(
        Feature.Folders -> Seq("trips"),
        Feature.Albums -> Seq("best"),
        Feature.Locations -> Seq("harbor", "portugal"),
        Feature.People -> Seq("alice"))
    for ((feature, names) <- namesOf; name <- names) {
      found(name) shouldBe Set(asset)
      withoutFeature(feature) {
        found(name) shouldBe Set()
        found("one") shouldBe Set(asset)
      }
      found(name) shouldBe Set(asset)
    }
  }

  test("Phrases and multiword terms match within a single name") {

    /**
     * Setup:
     *
     * An asset "ann.jpg" with a Face of "Mary", in the album "Mary" and the Location "Ann Arbor", and another asset in the folder
     * "Mary Ann".
     *
     * Assertions:
     *
     * Separate terms may match in different names and in the Search document, but a phrase or a term of several words must match
     * within one name or within the document.
     *
     * Edge cases:
     *
     * A phrase never crosses two names, and its last word must be whole.
     */
    val annArbor = testApp.service.location.addLocation("Ann Arbor", 42.3, -83.7)
    val album = testApp.service.album.add("Mary")
    val folder: Folder = testApp.service.folder.add("Mary Ann")
    val split = importAsset("ann.jpg").persistedId
    val whole = importAsset("one.jpg", Some(folder)).persistedId
    addFace(addPerson("Mary"), testApp.service.asset.getById(split))
    testApp.service.album.addAssets(album.persistedId, Set(split))
    testApp.service.location.setLocation(annArbor.persistedId, Set(split))

    // Both words are on the first asset, but in different names and in the document
    found("mary ann") shouldBe Set(split, whole)
    found("\"mary ann\"") shouldBe Set(whole)
    found("mary-an") shouldBe Set(whole)
    found("\"ann arbor\"") shouldBe Set(split)
    found("\"ann jpg\"") shouldBe Set(split)
    found("\"mary ann arbor\"") shouldBe Set()
    found("\"mary an\"") shouldBe Set()
  }

  test("A camelCase name matches its whole word and its second part") {

    /**
     * Setup:
     *
     * One asset reached by a humped name of each kind (person, folder, album, Location, Category), one with a Face of "Leblanc",
     * and a decoy.
     *
     * Assertions:
     *
     * Every kind of humped name is found by the whole word in one case and by the part after the hump.
     *
     * Edge cases:
     *
     * The other way round: "Leblanc" is found by "LeBlanc".
     */
    val byPerson = importAsset("one.jpg")
    val byFolder = importAsset("two.jpg", Some(testApp.service.folder.add("MacArthur"))).persistedId
    val byAlbum = importAsset("three.jpg").persistedId
    val byLocation = importAsset("four.jpg").persistedId
    val byCategory = importAsset("five.jpg").persistedId
    val byOneCaseName = importAsset("six.jpg")
    importAsset("seven.jpg")

    addFace(addPerson("DeShawn"), byPerson)
    testApp.service.album.addAssets(testApp.service.album.add("LaGuardia").persistedId, Set(byAlbum))
    testApp.service.location
      .setLocation(testApp.service.location.addLocation("McAllen", 26.2, -98.2).persistedId, Set(byLocation))
    val dekalb = testApp.service.location.addCategory("DeKalb")
    val sycamore = testApp.service.location.addLocation("Sycamore", 41.9, -88.7, Some(dekalb.persistedId))
    testApp.service.location.setLocation(sycamore.persistedId, Set(byCategory))
    addFace(addPerson("Leblanc"), byOneCaseName)

    found("deshawn") shouldBe Set(byPerson.persistedId)
    found("shawn") shouldBe Set(byPerson.persistedId)
    found("macarthur") shouldBe Set(byFolder)
    found("arthur") shouldBe Set(byFolder)
    found("laguardia") shouldBe Set(byAlbum)
    found("guardia") shouldBe Set(byAlbum)
    found("mcallen") shouldBe Set(byLocation)
    found("allen") shouldBe Set(byLocation)
    found("dekalb") shouldBe Set(byCategory)
    found("kalb") shouldBe Set(byCategory)
    found("LeBlanc") shouldBe Set(byOneCaseName.persistedId)
  }

  test("A phrase matches within one tokenization of a camelCase name") {

    /**
     * Setup:
     *
     * An asset in the Location "LaGuardia Airport".
     *
     * Assertions:
     *
     * A phrase matches the name typed in one case, split at the hump, or with the hump.
     *
     * Edge cases:
     *
     * The two readings are not one run of words, so a phrase cannot run from the end of one into the other.
     */
    val airport = testApp.service.location.addLocation("LaGuardia Airport", 40.8, -73.9)
    val asset = importAsset("one.jpg").persistedId
    testApp.service.location.setLocation(airport.persistedId, Set(asset))

    found("\"laguardia airport\"") shouldBe Set(asset)
    found("\"la guardia airport\"") shouldBe Set(asset)
    found("\"LaGuardia airport\"") shouldBe Set(asset)
    found("\"airport laguardia\"") shouldBe Set()
  }

  test("Terms can match across sources, and an exclusion applies to every source") {

    /**
     * Setup:
     *
     * Alice's Face in three assets (in the Location Rome, in the folder "Rome trip", in neither), and an asset named "rome.jpg".
     *
     * Assertions:
     *
     * Terms may each match in a different source, and an excluded term removes an asset when it matches in any source.
     */
    val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5)
    val folder: Folder = testApp.service.folder.add("Rome trip")
    val alice = addPerson("Alice")
    val aliceInRome = importAsset("one.jpg")
    val aliceInFolder = importAsset("two.jpg", Some(folder))
    val aliceAlone = importAsset("three.jpg")
    val romeFile = importAsset("rome.jpg").persistedId
    List(aliceInRome, aliceInFolder, aliceAlone).foreach(addFace(alice, _))
    testApp.service.location.setLocation(rome.persistedId, Set(aliceInRome.persistedId))

    found("alice rome") shouldBe Set(aliceInRome.persistedId, aliceInFolder.persistedId)
    found("rome") shouldBe Set(aliceInRome.persistedId, aliceInFolder.persistedId, romeFile)
    found("alice -rome") shouldBe Set(aliceAlone.persistedId)
    found("-alice") shouldBe Set(romeFile)
    found("-alice OR three") shouldBe Set(romeFile, aliceAlone.persistedId)
  }

  test("Search names: an excluded folder name keeps the assets in no folder") {

    /**
     * Setup:
     *
     * A folder "Rome trip" with a sorted asset in it, and a triaged asset, which is in no folder, with coordinates and no "rome"
     * in its document.
     *
     * Assertions:
     *
     * In the Triage view, "-rome", "-rome OR nothing" and "three -rome" find the triaged asset, and the count, the grouped page
     * and the map agree. The first two have no positive group and read the broad path whatever the probe limit; "three" is
     * probed, so that text reads both paths, the selective one testing the exclusion on the asset's own row.
     *
     * Edge cases:
     *
     * In the repository view "-rome" still leaves out the asset in the folder.
     */
    val folder: Folder = testApp.service.folder.add("Rome trip")
    importAsset("one.jpg", Some(folder))
    val elsewhere = importAsset("two.jpg").persistedId
    val triaged = testContext.insertAsset(testContext.makeAsset(filename = "three.jpg", isTriaged = true)).persistedId
    testContext.setAssetCoordinates(triaged, latitude = 41.9, longitude = 12.5)

    List("-rome", "-rome OR nothing", "three -rome").foreach {
      text =>
        withClue(s"$text: ") {
          val query = new SearchQuery(params = triageView, text = Some(text), rpp = PAGE_SIZE)
          search(query).records.map(_.persistedId) shouldBe List(triaged)
          count(query) shouldBe 1
          val grouped = searchGrouped(
            new SearchQuery(
              params = triageView,
              text = Some(text),
              rpp = PAGE_SIZE,
              searchSort = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)),
              grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC))
            ))
          grouped.assets.map(_.persistedId) shouldBe List(triaged)
          onBothPaths(query)(testApp.service.librarySearch.mapBounds)(_.map(_.count)).map(_.count) shouldBe Some(1)
          onBothPaths(query)(testApp.service.librarySearch.mapCells(_, BoundingBox(-90, -180, 90, 180), zoom = 0))(
            _.cells.map(_.count).sum).cells.map(_.count).sum shouldBe 1
        }
    }

    search(new SearchQuery(params = browsingView, text = Some("-rome"), rpp = PAGE_SIZE)).records.map(_.persistedId) shouldBe
      List(elsewhere)
  }

  test("Search resolves names again for each count and grouped page") {

    /**
     * Setup:
     *
     * Two assets in the folder "Trips" and one outside it, searched for "trips" in grouped pages of one asset.
     *
     * Assertions:
     *
     * The count and the first page's total follow the folder name, and the next page finds an asset moved meanwhile into a new
     * subfolder: the cursor keeps the text as typed, and the names are resolved again for every page.
     */
    val folder: Folder = testApp.service.folder.add("Trips")
    val first = importAsset("a.jpg", Some(folder)).persistedId
    val second = importAsset("b.jpg", Some(folder)).persistedId
    importAsset("c.jpg")

    def page(cursor: Option[SearchCursor]): GroupedSearchResult =
      searchGrouped(
        new SearchQuery(
          text = Some("trips"),
          rpp = 1,
          searchSort = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)),
          grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC)),
          cursor = cursor
        ))

    count(new SearchQuery(text = Some("trips"))) shouldBe 2

    val firstPage = page(None)
    firstPage.total shouldBe Some(2)
    firstPage.assets.map(_.persistedId) shouldBe List(first)

    val sub: Folder = testApp.service.folder.add("Sub", Some(folder.persistedId))
    testApp.service.library.moveAssetsToFolder(Set(second), sub.persistedId)
    page(firstPage.nextCursor).assets.map(_.persistedId) shouldBe List(second)
  }

  test("Relevance ranks an asset by the best source in which the term matches") {

    /**
     * Setup:
     *
     * The term "al" reaches one asset through each source, one asset through all of them, and misses one. Capture times order the
     * assets of equal worth.
     *
     * Assertions:
     *
     * Assets rank by their best source: a person, a Location, a Category, then a folder, an album or a Preset alike, then the
     * file name, the newer capture first among equals.
     *
     * Edge cases:
     *
     * The asset matched in every source is worth its best source, not the sum of them.
     */
    val folder: Folder = testApp.service.folder.add("Alfa")
    val alps = testApp.service.location.addCategory("Alps")
    val chamonix = testApp.service.location.addLocation("Chamonix", 45.9, 6.9, Some(alps.persistedId))
    val alba = testApp.service.location.addLocation("Alba", 44.7, 8.0)
    val album = testApp.service.album.add("Alto")
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "Alert")
    val alice = addPerson("Alice")

    val byDocument = importAsset("almond.jpg")
    val byPreset = importAsset("six.jpg")
    val byAlbum = importAsset("one.jpg")
    val byFolder = importAsset("two.jpg", Some(folder))
    val byCategory = importAsset("three.jpg")
    val byLocation = importAsset("four.jpg")
    val byPerson = importAsset("five.jpg")
    val byEverySource = importAsset("alder.jpg", Some(folder))
    importAsset("unrelated.jpg")

    values.add(Set(byPreset.persistedId, byEverySource.persistedId), mood, Seq("Alert"))
    testApp.service.album.addAssets(album.persistedId, Set(byAlbum.persistedId, byEverySource.persistedId))
    testApp.service.location.setLocation(chamonix.persistedId, Set(byCategory.persistedId, byEverySource.persistedId))
    testApp.service.location.setLocation(alba.persistedId, Set(byLocation.persistedId, byEverySource.persistedId))
    List(byPerson, byEverySource).foreach(addFace(alice, _))

    // Ties: the folder, the album and the Preset, and the two assets of the person
    takenAt(byFolder, "2026-09-06T10:00:00")
    takenAt(byAlbum, "2026-09-05T10:00:00")
    takenAt(byPreset, "2026-09-04T10:00:00")
    takenAt(byPerson, "2026-09-06T10:00:00")
    takenAt(byEverySource, "2026-09-05T10:00:00")

    ranked("al") shouldBe
      List(byPerson, byEverySource, byLocation, byCategory, byFolder, byAlbum, byPreset, byDocument).map(_.persistedId)
  }

  test("Relevance adds term scores, uses the best alternative and excludes negative terms from scoring") {

    /**
     * Setup:
     *
     * Four assets captured on consecutive days: Alice in the Location Rome, Alice in "rome.jpg", "alice-rome.jpg", and another
     * asset in Rome.
     *
     * Assertions:
     *
     * Each AND-ed term adds the worth of its best source, an OR group is worth its best matching alternative, and an excluded
     * term filters without scoring.
     *
     * Edge cases:
     *
     * With only exclusions every match ties, and the tiebreakers alone decide the order.
     */
    val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5)
    val alice = addPerson("Alice")
    val aliceInRome = importAsset("one.jpg")
    val aliceAndFile = importAsset("rome.jpg")
    val fileOnly = importAsset("alice-rome.jpg")
    val inRome = importAsset("two.jpg")
    List(aliceInRome, aliceAndFile).foreach(addFace(alice, _))
    testApp.service.location.setLocation(rome.persistedId, Set(aliceInRome.persistedId, inRome.persistedId))
    takenAt(aliceInRome, "2026-09-01T10:00:00")
    takenAt(aliceAndFile, "2026-09-02T10:00:00")
    takenAt(fileOnly, "2026-09-03T10:00:00")
    takenAt(inRome, "2026-09-04T10:00:00")

    // Person 5 + Location 4, 5 + file 1, 1 + 1: the older capture leads because it is the better match
    ranked("alice rome") shouldBe List(aliceInRome, aliceAndFile, fileOnly).map(_.persistedId)
    // Alice is 5 however many alternatives match, so the newer capture leads; then the Location, then the file
    ranked("alice OR rome") shouldBe List(aliceAndFile, aliceInRome, inRome, fileOnly).map(_.persistedId)
    ranked("alice -two") shouldBe List(aliceAndFile, aliceInRome, fileOnly).map(_.persistedId)
    ranked("alice OR -one") shouldBe List(aliceAndFile, aliceInRome, fileOnly, inRome).map(_.persistedId)
    ranked("-two") shouldBe List(fileOnly, aliceAndFile, aliceInRome).map(_.persistedId)
  }

  test("Relevance breaks ties across pages by newest capture, with undated assets last, then by ID") {

    /**
     * Setup:
     *
     * Six assets that "beach" matches equally: three capture times, two of the assets sharing the middle one, and two undated.
     *
     * Assertions:
     *
     * Equal matches read newest capture first, undated last, and by ID within a tie; pages of two and of five walked by cursor
     * keep the same order.
     */
    val assets = (1 to 6).map(n => importAsset(s"beach-$n.jpg").persistedId).toList
    val List(older, newest, twinA, twinB, undatedA, undatedB) = assets: @unchecked
    val imported = OffsetDateTime.parse("2026-09-07T12:00:00Z")
    testContext.setAssetDates(older, Some(LocalDateTime.parse("2026-09-04T10:00:00")), imported)
    testContext.setAssetDates(newest, Some(LocalDateTime.parse("2026-09-06T10:00:00")), imported)
    List(twinA, twinB).foreach(testContext.setAssetDates(_, Some(LocalDateTime.parse("2026-09-05T10:00:00")), imported))
    List(undatedA, undatedB).foreach(testContext.setAssetDates(_, None, imported))

    val expected = newest :: List(twinA, twinB).sorted ::: older :: List(undatedA, undatedB).sorted
    ranked("beach") shouldBe expected
    ranked("beach", rpp = 2) shouldBe expected
    ranked("beach", rpp = 5) shouldBe expected
  }

  /** The IDs a Search text matches, most relevant first, over every page walked by cursor */
  private def ranked(text: String, rpp: Int = PAGE_SIZE): List[String] = {
    def page(cursor: Option[SearchCursor]): SearchResult =
      search(new SearchQuery(text = Some(text), rpp = rpp, searchSort = List(SearchSort.Relevance), cursor = cursor))

    List
      .unfold(Option(page(None)))(_.map(current => (current, current.nextCursor.map(cursor => page(Some(cursor))))))
      .flatMap(_.records.map(_.persistedId))
  }

  /** Gives the asset a capture time, the tiebreaker of equally relevant matches */
  private def takenAt(asset: Asset, taken: String): Unit =
    testContext.setAssetDates(asset.persistedId, Some(LocalDateTime.parse(taken)), OffsetDateTime.parse("2026-09-07T12:00:00Z"))

  /** A range of whole days from ISO dates; an end left out is open */
  private def days(from: String = "", to: String = ""): Option[DateRange] = {
    def day(iso: String): Option[LocalDate] = Option.when(iso.nonEmpty)(LocalDate.parse(iso))
    Some(DateRange(day(from), day(to)))
  }

  /** The IDs inside the date ranges, once the page's total and the exact count agree with the page */
  private def foundWithin(takenRange: Option[DateRange] = None, importedRange: Option[DateRange] = None): Set[String] = {
    val query = new SearchQuery(rpp = PAGE_SIZE, takenRange = takenRange, importedRange = importedRange)
    val result = search(query)
    result.total shouldBe Some(result.records.size)
    count(query) shouldBe result.records.size
    result.records.map(_.persistedId).toSet
  }

  /** The IDs a whole search reads, once the exact count agrees with them */
  private def matching(query: SearchQuery): Set[String] = {
    val ids =
      onBothPaths(query)(query => testApp.service.search.matchingIds(testApp.service.search.withResolvedScope(query)))(identity)
    count(query) shouldBe ids.size
    ids
  }

  private def found(text: String): Set[String] =
    search(new SearchQuery(rpp = PAGE_SIZE, text = Some(text))).records.map(_.persistedId).toSet

  /** The IDs that a one-term Search text resolves to in the source */
  private def hitsOf(source: SearchSource, text: String): Set[String] =
    testApp.service.search
      .resolveText(SearchText.parse(text).value)
      .groups
      .head
      .alternatives
      .head
      .ids
      .getOrElse(source, Set())

  private def importAsset(fileName: String, folder: Option[Folder] = None): Asset =
    testContext.addAsset(testContext.makeAssetWithData(Some(testContext.makeAsset(filename = fileName, folder = folder))))

  /** The ID of a new asset of the context Library with this file name, and nothing else to find it by */
  private def insertNamed(fileName: String): String = {
    val asset = testContext.makeAsset(filename = fileName, repository = Some(RequestContext.getRepository))
    testContext.insertAsset(asset).persistedId
  }

  private def addPerson(name: String): Person = testApp.service.person.addPerson(Person(name = Some(name)))

  private def recycle(assets: Asset*): Unit =
    testApp.service.library.recycleAssets(assets.map(_.persistedId).toSet)

  /** A Face of the person in the asset; the vector is irrelevant to search */
  private def addFace(person: Person, asset: Asset): Face =
    testContext.addTestFace(person, asset, Array.fill(FaceDetectionService.EMBEDDING_DIMENSIONS)(Random.nextFloat()))

  /**
   * The `search_document` rows `write` inserted or updated: PostgreSQL's per-transaction table statistics, or SQLite's change
   * count, which is 0 only if `write` changes no table
   */
  private def documentRowsWrittenBy(write: => Unit): Long =
    testApp.txManager.withTransaction {
      def written: Long =
        if (isPostgres)
          query("SELECT n_tup_ins + n_tup_upd AS n FROM pg_stat_xact_user_tables WHERE relname = 'search_document'")
            .head("n")
            .toString
            .toLong
        else query("SELECT total_changes() AS n").head("n").toString.toLong

      val before = written
      write
      written - before
    }

  /** Every flat search reads a bounded page; one of this size holds every fixture */
  private val PAGE_SIZE = 100

  /** The default view and sort of the grid */
  private val browsingView = Map[String, Any](FieldConst.Asset.IS_RECYCLED -> false, FieldConst.Asset.IS_TRIAGED -> false)
  private val byImport = List(SearchSort(FieldConst.CREATED_AT, SortDirection.DESC))

  test("Advanced search options match typed text by path or name and include covers and counts for people") {

    /**
     * Setup:
     *
     * Nested folders Trips › 2024 › Lisbon and a folder "Lisbon office", a sorted asset in each; Locations Lisbon and Porto in
     * the Category Portugal, and Sintra in none, a sorted asset in each. Named people with Faces on a sorted asset, a triaged
     * asset, both, or neither, and four people a Search text does not name: hidden, bad match, unnamed, and one merged away.
     *
     * Assertions:
     *
     * With nothing typed the folder options are every folder by its path, parents first, as a destination's are; the Location
     * options every Location with its Category before it; and the people options the named, visible, live people the search finds
     * something for, each with their cover and the number of assets counted in the chosen view. Typed text offers the names with
     * a word starting with it.
     *
     * Edge cases:
     *
     * The root folder and a Category are not options, and text naming a Category or an ancestor folder offers nothing below it.
     * The people a Search text does not name are never offered, nor is the person with no Face: when every asset is counted, the
     * people offered are exactly those `SearchDao.searchNames` reads, minus that one. A person with no triaged asset is not
     * offered when only triaged assets are counted.
     */
    val trips = testApp.service.folder.add("Trips")
    val year = testApp.service.folder.add("2024", parentId = trips.id)
    val lisbonFolder = testApp.service.folder.add("Lisbon", parentId = year.id)
    val office = testApp.service.folder.add("Lisbon office")
    val portugal = testApp.service.location.addCategory("Portugal")
    val lisbon = testApp.service.location.addLocation("Lisbon", 38.72, -9.14, Some(portugal.persistedId))
    val porto = testApp.service.location.addLocation("Porto", 41.15, -8.61, Some(portugal.persistedId))
    val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.39)
    List(trips, year, lisbonFolder, office).foreach(testContext.insertAssetIn(_))
    List(lisbon, porto, sintra).foreach(testContext.insertAssetAt(_))
    val sorted = importAsset("one.jpg")
    val triaged = testContext.persistAsset(isTriaged = true)
    val alice = addPerson("Alice Liddell")
    val face = addFace(alice, sorted)
    val alan = addPerson("Alan Lisle")
    addFace(alan, sorted)
    addFace(alan, triaged)
    val alma = addPerson("Alma Triaged")
    addFace(alma, triaged)
    val alto = addPerson("Alto Nowhere")
    testApp.service.person.merge(dest = alma, source = addPerson("Alva Merged"))
    val hidden = addPerson("Lisa Hidden")
    addFace(hidden, sorted)
    testApp.service.person.setVisibility(hidden, isHidden = true)
    val badMatch = addPerson("Lise Badmatch")
    addFace(badMatch, sorted)
    testApp.service.person.markAsBadMatch(badMatch)
    addFace(testApp.service.person.addPerson(Person()), sorted)
    val options = testApp.service.search

    for (
      folderOptions <- List[String => List[NamedPath]](options.folderOptions(_, CountedAssets.Sorted), options.destinationOptions)
    ) {
      folderOptions("") shouldBe List(
        NamedPath(office.persistedId, List("Lisbon office")),
        NamedPath(trips.persistedId, List("Trips")),
        NamedPath(year.persistedId, List("Trips", "2024")),
        NamedPath(lisbonFolder.persistedId, List("Trips", "2024", "Lisbon"))
      )
      folderOptions("lis").map(_.id) shouldBe List(office.persistedId, lisbonFolder.persistedId)
      folderOptions("trips").map(_.id) shouldBe List(trips.persistedId)
      folderOptions("").map(_.label).last shouldBe "Trips › 2024 › Lisbon"
    }

    options.locationOptions("", CountedAssets.Sorted) shouldBe List(
      NamedPath(lisbon.persistedId, List("Portugal", "Lisbon")),
      NamedPath(porto.persistedId, List("Portugal", "Porto")),
      NamedPath(sintra.persistedId, List("Sintra"))
    )
    options.locationOptions("lis", CountedAssets.Sorted).map(_.id) shouldBe List(lisbon.persistedId)
    options.locationOptions("portugal", CountedAssets.Sorted) shouldBe empty

    def people(typed: String, counted: CountedAssets = CountedAssets.Sorted): List[(String, Int)] =
      options.peopleOptions(typed, counted).map(listed => listed.person.persistedId -> listed.visibleCount)

    people("") shouldBe List(alan.persistedId -> 1, alice.persistedId -> 1)
    people("", CountedAssets.All) shouldBe List(alan.persistedId -> 2, alice.persistedId -> 1, alma.persistedId -> 1)
    people("", CountedAssets.Triaged) shouldBe List(alan.persistedId -> 1, alma.persistedId -> 1)
    options.peopleOptions("liddell", CountedAssets.Sorted).map(_.person.coverFaceId) shouldBe List(Some(face.persistedId))
    people("lis").map(_._1) shouldBe List(alan.persistedId)
    people("al").map(_._1) shouldBe List(alan.persistedId, alice.persistedId)
    people("al", CountedAssets.All).map(_._1) shouldBe List(alan.persistedId, alice.persistedId, alma.persistedId)
    people("al", CountedAssets.Triaged).map(_._1) shouldBe List(alan.persistedId, alma.persistedId)
    people("liddell").map(_._1) shouldBe List(alice.persistedId)
    people("liddell", CountedAssets.Triaged) shouldBe empty
    people("alto", CountedAssets.All) shouldBe empty
    people(PersonService.UNKNOWN_NAME_PREFIX, CountedAssets.All) shouldBe empty

    val searchable =
      testApp.txManager.asReadOnly(testApp.DAO.search.searchNames(Set(SearchSource.Person)))(SearchSource.Person).map(_.id).toSet
    people("", CountedAssets.All).map(_._1).toSet shouldBe searchable - alto.persistedId
  }

  test("Advanced search offers folders and Locations that contain selected assets") {

    /**
     * Setup:
     *
     * Work, a folder of Browse, holding Plans, with a sorted asset, Drafts, added in Triage, with a triaged one, and Attic, with
     * none; Mixed, with a sorted and a triaged asset; Notes, a folder of Browse with a triaged asset alone; Trips, added in
     * Triage, with Beach, added in Triage with a triaged asset, below it; Empty, with nothing; Old, with a folder Older below it,
     * whose assets, sorted and triaged, are all in the Trash; and Arriving, whose one asset is still being imported.
     *
     * The Category Italy holding Rome, with a sorted asset, Alba, added in Triage with a triaged one, and Pisa, with none; the
     * Category Japan, added in Triage, holding Kyoto, added in Triage with a triaged asset; Pier, with a sorted and a triaged
     * asset, Quay, whose one asset is in the Trash, and Reef, whose one asset is still being imported, in no Category.
     *
     * Assertions:
     *
     * Counting the sorted assets, the triaged ones or both, the folder options are the folders with such an asset in them or in a
     * folder below them, by their paths, and the Location options the Locations with one. A folder or Location is offered exactly
     * where a search of it in that view finds something.
     *
     * Edge cases:
     *
     * A folder with no asset of its own but one below it is offered, through a Triaged folder too. What is in the Trash or still
     * being imported offers nothing, and a Category is never offered. Text naming a folder or a Location offers it only where it
     * is offered with nothing typed. A Search text still resolves any name, whatever is offered.
     */
    val folders = testApp.service.folder
    val work = folders.add("Work")
    testContext.insertAssetIn(folders.add("Plans", work.id))
    val drafts = folders.add("Drafts", work.id, fromTriage = true)
    testContext.insertAssetIn(drafts, isTriaged = true)
    folders.add("Attic", work.id)
    val mixed = folders.add("Mixed")
    testContext.insertAssetIn(mixed)
    testContext.insertAssetIn(mixed, isTriaged = true)
    testContext.insertAssetIn(folders.add("Notes"), isTriaged = true)
    testContext.insertAssetIn(
      folders.add("Beach", folders.add("Trips", fromTriage = true).id, fromTriage = true),
      isTriaged = true)
    folders.add("Empty")
    val old = folders.add("Old")
    recycle(testContext.insertAssetIn(old), testContext.insertAssetIn(folders.add("Older", old.id), isTriaged = true))
    val arriving = testContext.insertAssetIn(folders.add("Arriving"))

    val locations = testApp.service.location
    val italy = locations.addCategory("Italy")
    testContext.insertAssetAt(locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId)))
    testContext.insertAssetAt(
      locations.addLocation("Alba", 44.7, 8.0, Some(italy.persistedId), fromTriage = true),
      isTriaged = true)
    locations.addLocation("Pisa", 43.7, 10.4, Some(italy.persistedId))
    val japan = locations.addCategory("Japan", fromTriage = true)
    val kyoto = locations.addLocation("Kyoto", 35.0, 135.8, Some(japan.persistedId), fromTriage = true)
    testContext.insertAssetAt(kyoto, isTriaged = true)
    val pier = locations.addLocation("Pier", 90, 180)
    testContext.insertAssetAt(pier)
    testContext.insertAssetAt(pier, isTriaged = true)
    recycle(testContext.insertAssetAt(locations.addLocation("Quay", 1, 2)))
    val landing = testContext.insertAssetAt(locations.addLocation("Reef", -90, -180))
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_pipeline_processed = FALSE WHERE id IN (?, ?)", arriving.persistedId, landing.persistedId)
    }
    val options = testApp.service.search

    val offeredFolders = Map(
      CountedAssets.Sorted -> List("Mixed", "Work", "Work › Plans"),
      CountedAssets.Triaged -> List("Mixed", "Notes", "Trips", "Trips › Beach", "Work", "Work › Drafts"),
      CountedAssets.All -> List("Mixed", "Notes", "Trips", "Trips › Beach", "Work", "Work › Drafts", "Work › Plans")
    )
    val offeredLocations = Map(
      CountedAssets.Sorted -> List("Pier", "Italy › Rome"),
      CountedAssets.Triaged -> List("Italy › Alba", "Japan › Kyoto", "Pier"),
      CountedAssets.All -> List("Italy › Alba", "Japan › Kyoto", "Pier", "Italy › Rome")
    )
    val everyFolder = folders.getAll.filterNot(folder => folders.isRootFolder(folder.persistedId)).map(_.persistedId)
    val everyLocation = locations.getAll.filter(_.kind == LocationKind.Location).map(_.persistedId)

    for (counted <- CountedAssets.values) withClue(s"$counted: ") {
      options.folderOptions("", counted).map(_.label) shouldBe offeredFolders(counted)
      options.locationOptions("", counted).map(_.label) shouldBe offeredLocations(counted)

      def found(folderIds: Set[String] = Set(), locationIds: Set[String] = Set()): Int =
        count(new SearchQuery(params = SearchQuery.viewOf(counted), folderIds = folderIds, locationIds = locationIds))
      options.folderOptions("", counted).map(_.id).toSet shouldBe everyFolder.filter(id => found(folderIds = Set(id)) > 0).toSet
      options.locationOptions("", counted).map(_.id).toSet shouldBe
        everyLocation.filter(id => found(locationIds = Set(id)) > 0).toSet
    }

    options.folderOptions("drafts", CountedAssets.Sorted) shouldBe empty
    options.folderOptions("drafts", CountedAssets.Triaged).map(_.id) shouldBe List(drafts.persistedId)
    options.folderOptions("empty", CountedAssets.All) shouldBe empty
    options.locationOptions("kyoto", CountedAssets.Sorted) shouldBe empty
    options.locationOptions("kyoto", CountedAssets.All).map(_.id) shouldBe List(kyoto.persistedId)
    options.locationOptions("pisa", CountedAssets.All) shouldBe empty

    def resolved(text: String): Map[SearchSource, Set[String]] =
      options.resolveText(SearchText.parse(text).value).groups.head.alternatives.head.ids
    resolved("drafts") shouldBe Map(SearchSource.Folder -> Set(drafts.persistedId))
    resolved("kyoto") shouldBe Map(SearchSource.Location -> Set(kyoto.persistedId))
  }

  test("Destination options include empty folders and exclude Triaged folders and folders in the Trash") {

    /**
     * Setup:
     *
     * Work, a folder of Browse with a triaged asset, holding Plans, with nothing, and Drafts, added in Triage; Trips, added in
     * Triage, with Beach, added in Triage, below it; and Old, a folder with nothing, deleted.
     *
     * Assertions:
     *
     * The options are Work and Plans, by their paths, whatever either holds.
     *
     * Edge cases:
     *
     * Text naming a Triaged folder or the deleted one offers nothing, and the root folder is not an option.
     */
    val folders = testApp.service.folder
    val work = folders.add("Work")
    testContext.insertAssetIn(work, isTriaged = true)
    val plans = folders.add("Plans", work.id)
    folders.add("Drafts", work.id, fromTriage = true)
    folders.add("Beach", folders.add("Trips", fromTriage = true).id, fromTriage = true)
    testApp.service.library.deleteFolderById(folders.add("Old").persistedId)
    val options = testApp.service.search

    options.destinationOptions("") shouldBe
      List(NamedPath(work.persistedId, List("Work")), NamedPath(plans.persistedId, List("Work", "Plans")))
    options.destinationOptions("plans").map(_.id) shouldBe List(plans.persistedId)
    for (typed <- List("drafts", "trips", "old")) withClue(s"[$typed]: ") {
      options.destinationOptions(typed) shouldBe empty
    }
  }

  test("Options are capped, and membership checks run in batches of the same size") {

    /**
     * Setup:
     *
     * As many empty folders and empty Locations as a field offers at most, then a folder and a Location with a sorted asset each,
     * whose names come after all of theirs. The statements of each read are counted (`StatementCall`).
     *
     * Assertions:
     *
     * The folder options are the one folder with an asset and the Location options the one Location, with nothing typed and with
     * text that every name has. A destination's options stop at the limit, so they are the empty folders.
     *
     * Edge cases:
     *
     * Each reads the names in one statement, then checks which hold an asset in batches as large as the limit, one statement
     * each: two here, as the first batch holds none. A destination's options read only the names.
     */
    val limit = Const.Search.MAX_FILTER_OPTIONS
    for (number <- 1 to limit) {
      testApp.service.folder.add(f"Place $number%03d")
      testApp.service.location.addLocation(f"Place $number%03d", 1, 2)
    }
    val folder = testApp.service.folder.add("Place Z")
    testContext.insertAssetIn(folder)
    val location = testApp.service.location.addLocation("Place Z", 1, 2)
    testContext.insertAssetAt(location)
    val options = testApp.service.search

    def statementsOf(read: => Any): Int = testApp.txManager.asReadOnly(StatementCall.during(read).count(_.isRun))

    for (typed <- List("", "place")) withClue(s"[$typed]: ") {
      statementsOf(
        options.folderOptions(typed, CountedAssets.Sorted) shouldBe
          List(NamedPath(folder.persistedId, List("Place Z")))) shouldBe 3
      statementsOf(
        options.locationOptions(typed, CountedAssets.Sorted) shouldBe
          List(NamedPath(location.persistedId, List("Place Z")))) shouldBe 3
      statementsOf {
        options.destinationOptions(typed).map(_.label) shouldBe (1 to limit).map(number => f"Place $number%03d")
      } shouldBe 1
    }
  }

  test("Advanced search options and filter names read only relevant name sources, while Search text reads them all") {

    /**
     * Setup:
     *
     * A folder and a Location in a Category, with an asset each, an album, a Preset, and a named person with a Face on one asset.
     *
     * Assertions:
     *
     * By the DAO's TRACE line per candidate read, the folder options and a destination's read the folders alone, the Location
     * options the Locations and Categories, and the people options and filter names (read by ID) no candidates. Resolving a
     * Search text reads every name source in one read.
     */
    val folder = testApp.service.folder.add("Trips")
    val portugal = testApp.service.location.addCategory("Portugal")
    val lisbon = testApp.service.location.addLocation("Lisbon", 38.72, -9.14, Some(portugal.persistedId))
    testContext.insertAssetIn(folder)
    testContext.insertAssetAt(lisbon)
    testApp.service.album.add("Best")
    testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm")
    val alice = addPerson("Alice")
    addFace(alice, importAsset("one.jpg"))
    val options = testApp.service.search

    def sources(names: SearchSource*): List[Set[String]] = List(names.map(_.toString).toSet)

    candidatesReadDuring {
      options.folderOptions("tri", CountedAssets.Sorted).map(_.id) shouldBe List(folder.persistedId)
    } shouldBe sources(SearchSource.Folder)
    candidatesReadDuring(options.destinationOptions("tri").map(_.id) shouldBe List(folder.persistedId)) shouldBe
      sources(SearchSource.Folder)
    candidatesReadDuring {
      options.locationOptions("lis", CountedAssets.Sorted).map(_.id) shouldBe List(lisbon.persistedId)
    } shouldBe sources(SearchSource.Location, SearchSource.Category)
    candidatesReadDuring(options.peopleOptions("ali", CountedAssets.Sorted).size shouldBe 1) shouldBe Nil
    candidatesReadDuring {
      val names = options.filterNames(Some(folder.persistedId), List(alice.persistedId), List(lisbon.persistedId))
      names.folder.map(_.path) shouldBe Some(List("Trips"))
      names.people.map(_.persistedId) shouldBe List(alice.persistedId)
      names.locations.map(_.path) shouldBe List(List("Portugal", "Lisbon"))
    } shouldBe Nil
    candidatesReadDuring(options.resolveText(SearchText.parse("alice").value)) shouldBe sources(
      SearchSource.Person,
      SearchSource.Location,
      SearchSource.Category,
      SearchSource.Folder,
      SearchSource.Album,
      SearchSource.Preset)
  }

  /** The sources of each name-candidate read during the block, a set per read, from `SearchDao.searchNames`'s TRACE line */
  private def candidatesReadDuring(block: => Unit): List[Set[String]] = {
    val logger = LoggerFactory.getLogger(testApp.DAO.search.getClass).asInstanceOf[Logger]
    val appender = ListAppender[ILoggingEvent]()
    val level = logger.getLevel
    val additive = logger.isAdditive
    appender.start()
    logger.addAppender(appender)
    logger.setLevel(Level.TRACE)
    // The lines go to this appender alone, not on to the console
    logger.setAdditive(false)
    try block
    finally {
      logger.detachAppender(appender)
      logger.setLevel(level)
      logger.setAdditive(additive)
    }
    val prefix = "Search name candidates: "
    appender.list.asScala.toList.map(_.getFormattedMessage).filter(_.startsWith(prefix)).map {
      line => line.stripPrefix(prefix).split(", ").map(_.takeWhile(_ != '=')).toSet
    }
  }

  test("Advanced search resolves filter IDs in order and skips missing names") {

    /**
     * Setup:
     *
     * Two repositories. The first has a nested folder, a Location in a Category and one in none, the people Alice, a hidden one,
     * an unnamed one, one merged into Alice and a bad match, an album, and a field with two Presets; the second a folder, a
     * Location, a person, an album and a field with a Preset of its own.
     *
     * Assertions:
     *
     * The folder is named by its path, the Locations by Category and name, and the people are read whole, each list in the order
     * given. The Field values are named in the order of the Presets, and the album by its name. A hidden or unnamed person is
     * named, since a search can be scoped to them.
     *
     * Edge cases:
     *
     * No entry for an unknown ID, the other repository's IDs, the person merged away, the bad match, a Category given as a
     * Location, or the root folder. `PersonService.getLive` reads the same people, and none for no ID.
     */
    val first = testContext.repository
    val trips = testApp.service.folder.add("Trips")
    val folder = testApp.service.folder.add("Lisbon", parentId = trips.id)
    val portugal = testApp.service.location.addCategory("Portugal")
    val lisbon = testApp.service.location.addLocation("Lisbon", 38.72, -9.14, Some(portugal.persistedId))
    val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.39)
    val alice = addPerson("Alice")
    val zed = testApp.service.person.setVisibility(addPerson("Zed"), isHidden = true)
    val unnamed = testApp.service.person.addPerson(Person())
    val gone = addPerson("Gone")
    testApp.service.person.merge(dest = alice, source = gone)
    val bad = testApp.service.person.markAsBadMatch(addPerson("Bad"))

    val best = testApp.service.album.add("Best")
    def presetsOf(presets: String*): (String, List[String]) = {
      val id = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, presets*)
      id -> testContext.getPresets(id).map(_.persistedId)
    }
    val (mood, List(sunny, calm)) = presetsOf("sunny", "calm"): @unchecked

    val second = testContext.persistRepository()
    switchContextRepo(second)
    val theirFolder = testApp.service.folder.add("Theirs")
    val theirLocation = testApp.service.location.addLocation("Theirs", 1, 2)
    val theirPerson = addPerson("Theirs")
    val theirAlbum = testApp.service.album.add("Theirs")
    val (theirMood, theirPresets) = presetsOf("theirs")
    switchContextRepo(first)
    def unknown = java.util.UUID.randomUUID.toString

    val live = List(zed, unnamed, alice).map(_.persistedId)
    val names = testApp.service.search.filterNames(
      folderId = Some(folder.persistedId),
      personIds = List(unknown, live(0), theirPerson.persistedId, live(1), gone.persistedId, bad.persistedId, live(2)),
      locationIds = List(sintra.persistedId, theirLocation.persistedId, portugal.persistedId, lisbon.persistedId, unknown),
      fieldValues = Map(mood -> (Set(calm, sunny, unknown) ++ theirPresets), theirMood -> theirPresets.toSet),
      albumId = best.id
    )
    names.folder shouldBe Some(NamedPath(folder.persistedId, List("Trips", "Lisbon")))
    names.people.map(_.persistedId) shouldBe live
    names.people.head.isHidden shouldBe true
    names.locations shouldBe List(
      NamedPath(sintra.persistedId, List("Sintra")),
      NamedPath(lisbon.persistedId, List("Portugal", "Lisbon")))
    names.fieldValues.map(picked => picked.id -> picked.label) shouldBe List(
      s"$mood:$sunny" -> "Mood: sunny",
      s"$mood:$calm" -> "Mood: calm")
    names.album.map(_.name) shouldBe Some("Best")

    for (folderId <- List(unknown, theirFolder.persistedId, first.rootFolderId)) withClue(s"folder $folderId: ") {
      testApp.service.search.filterNames(Some(folderId), Nil, Nil) shouldBe SearchFilterNames(None, Nil, Nil)
    }
    for (albumId <- List(None, theirAlbum.id, Some(unknown))) withClue(s"album $albumId: ") {
      testApp.service.search.filterNames(None, Nil, Nil, albumId = albumId) shouldBe SearchFilterNames(None, Nil, Nil)
    }

    testApp.service.person
      .getLive(Set(alice, zed, unnamed, gone, bad, theirPerson).map(_.persistedId) + unknown)
      .map(_.persistedId)
      .toSet shouldBe live.toSet
    testApp.service.person.getLive(Set.empty) shouldBe empty
  }

  test("Indexing an asset opens its own transaction") {

    /**
     * Setup:
     *
     * An asset "zebra.jpg" without its Search document, with the search service's index write called directly, outside any
     * transaction.
     *
     * Assertions:
     *
     * Indexing the asset writes the Search document on its own.
     */
    val asset = insertNamed("zebra.jpg")
    testApp.txManager.withTransaction(update("DELETE FROM search_document WHERE asset_id = ?", asset))

    testApp.service.search.indexAsset(asset)
    documentBody(asset) shouldBe Some("zebra jpg")
  }

  test("Search reads open their own transaction") {

    /**
     * Setup:
     *
     * One asset with coordinates, and the search service's reads called directly, outside any transaction.
     *
     * Assertions:
     *
     * Each read (flat, counts, map cells and bounds, grouped) finds the asset on its own.
     */
    val asset = testContext.persistAsset()
    testContext.setAssetCoordinates(asset.persistedId, latitude = 10, longitude = 20)
    val q = new SearchQuery(rpp = PAGE_SIZE)

    testApp.service.search.search(q, scopeFingerprint = "test").records.map(_.persistedId) shouldBe List(asset.persistedId)
    testApp.service.search.count(q) shouldBe 1
    testApp.service.search.cappedCount(q) shouldBe 1
    testApp.service.search.mapCells(q, BoundingBox(-90, -180, 90, 180), zoom = 0).cells.map(_.count).sum shouldBe 1
    testApp.service.search.mapBounds(q).map(_.count) shouldBe Some(1)

    val grouped = new SearchQuery(
      rpp = PAGE_SIZE,
      searchSort = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC)),
      grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC))
    )
    testApp.service.search.searchGrouped(grouped, scopeFingerprint = "test").assets.map(_.persistedId) shouldBe
      List(asset.persistedId)
  }

  private def documentBody(asset: Asset): Option[String] = documentBody(asset.persistedId)

  private def documentBody(assetId: String): Option[String] =
    testApp.txManager.asReadOnly {
      query("SELECT body FROM search_document WHERE asset_id = ?", assetId).headOption.map(_("body").toString)
    }

}
