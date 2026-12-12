package altitude.core.unit

import java.time.LocalDate
import java.util.UUID
import org.scalatest.Assertion
import org.scalatest.DoNotDiscover
import org.scalatest.EitherValues.*
import org.scalatest.OptionValues.*
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.ValidationException
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.SearchRequestParser.Scope
import altitude.core.routes.SearchRequestParser.WholeSearch
import altitude.core.util.BatchOp
import altitude.core.util.DateRange
import altitude.core.util.PeopleMatch
import altitude.core.util.SearchQuery

/**
 * The parameters of an advanced search as `SearchRequestParser.parse` reads them into a scope, and those of a whole search as
 * `SearchRequestParser.wholeSearch` reads them from a form
 */
@DoNotDiscover class SearchRequestParserTests extends funsuite.AnyFunSuite {

  private val fields = Api.Field.Search

  /** A request of `view` with the given parameters, by their names in the query string */
  private def parse(view: String, params: (String, String)*): Either[String, Scope] = {
    val values = params.toMap
    SearchRequestParser.parse(
      SearchRequestParser.Params(
        view = view,
        q = values.get(fields.QUERY_TEXT),
        folderId = values.get(fields.FOLDER_ID),
        personId = values.get(fields.PERSON_ID),
        albumId = values.get(fields.ALBUM_ID),
        locationId = values.get(fields.LOCATION_ID),
        peopleMatch = values.get(fields.PEOPLE_MATCH),
        takenFrom = values.get(fields.TAKEN_FROM),
        takenTo = values.get(fields.TAKEN_TO),
        importedFrom = values.get(fields.IMPORTED_FROM),
        importedTo = values.get(fields.IMPORTED_TO),
        bbox = values.get(fields.BBOX),
        triaged = values.get(fields.TRIAGED).map(_.toBoolean),
        subset = values.get(fields.SUBSET),
        describe = values.get(fields.DESCRIBE),
        layout = values.get(fields.LAYOUT)
      ))
  }

  private def browse(params: (String, String)*): Either[String, Scope] = parse(Const.Search.View.DEFAULT, params*)

  // The view a form names, as every form must
  private val ofBrowse: (String, ujson.Value) = fields.VIEW -> Const.Search.View.DEFAULT
  private val ofTriage: (String, ujson.Value) = fields.VIEW -> Const.Search.View.TRIAGE

  /** A form's fields as a Batch op on a whole search is sent them: a move, which takes any view the form names */
  private def whole(form: (String, ujson.Value)*): WholeSearch =
    SearchRequestParser.wholeSearch(ujson.Obj.from(form), BatchOp.Move)

  /** That a form is refused, its message or its field's error holding `why` */
  private def refused(form: (String, ujson.Value)*)(why: String): Assertion = {
    val refusal = intercept[ValidationException](whole(form*))
    s"${refusal.message} ${refusal.errors.mkString(" ")}" should include(why)
  }

  private def ids(count: Int): String = (1 to count).map(n => s"id-$n").mkString(",")

  test("A person or Location parameter names one ID or several, separated by commas") {

    /**
     * Setup:
     *
     * Requests naming no person or Location, one of each, and several of each.
     *
     * Assertions:
     *
     * A parameter left out is no filter, and a comma-separated value is its IDs in the order given, which the built query takes
     * as a set. The folder and the album stay one ID each.
     *
     * Edge cases:
     *
     * A repeated ID counts once, at its first place.
     */
    val none = browse().value
    none.personIds shouldBe empty
    none.locationIds shouldBe empty

    val one = browse(fields.PERSON_ID -> "alice", fields.LOCATION_ID -> "lisbon").value
    one.personIds shouldBe List("alice")
    one.locationIds shouldBe List("lisbon")

    val several = browse(fields.PERSON_ID -> "carol,alice,bob", fields.LOCATION_ID -> "sintra,lisbon").value
    several.personIds shouldBe List("carol", "alice", "bob")
    several.locationIds shouldBe List("sintra", "lisbon")
    several.query().personIds shouldBe Set("alice", "bob", "carol")
    several.query().locationIds shouldBe Set("lisbon", "sintra")

    val places = browse(fields.FOLDER_ID -> "trips", fields.ALBUM_ID -> "best").value
    places.folderIds shouldBe Set("trips")
    places.albumIds shouldBe Set("best")

    browse(fields.PERSON_ID -> "bob,alice,bob").value.personIds shouldBe List("bob", "alice")
  }

  test("Empty segments of a person or Location parameter name nothing") {

    /**
     * Setup:
     *
     * Person and Location parameters that are empty, only commas, or IDs with empty segments around them.
     *
     * Assertions:
     *
     * An empty segment is no ID: only empty segments name nothing, and the IDs around them keep their order.
     *
     * Edge cases:
     *
     * Ten IDs followed by a comma are ten, within the bound.
     */
    for (value <- List("", ",", ",,")) withClue(s"'$value': ") {
      val scope = browse(fields.PERSON_ID -> value, fields.LOCATION_ID -> value).value
      scope.personIds shouldBe empty
      scope.locationIds shouldBe empty
    }

    browse(fields.PERSON_ID -> "alice,").value.personIds shouldBe List("alice")
    browse(fields.LOCATION_ID -> ",lisbon,,sintra,").value.locationIds shouldBe List("lisbon", "sintra")
    browse(fields.PERSON_ID -> s"${ids(10)},").value.personIds should have size 10
  }

  test("An album or a Triage subset with the filters an advanced search combines is refused") {

    /**
     * Setup:
     *
     * Requests with an album or a Triage subset beside filters only the advanced search combines: a date range, several people or
     * Locations, or two of the Search text, a folder, a person and a Location.
     *
     * Assertions:
     *
     * Each is refused with a message naming the album and the subset.
     *
     * Edge cases:
     *
     * An album or a subset beside a single one of those filters is taken, and so are the combined filters alone.
     */
    val combined = List(
      List(fields.TAKEN_FROM -> "2024-06-01"),
      List(fields.IMPORTED_TO -> "2024-06-30"),
      List(fields.PERSON_ID -> "alice,bob"),
      List(fields.LOCATION_ID -> "lisbon,sintra"),
      List(fields.QUERY_TEXT -> "beach", fields.FOLDER_ID -> "trips"),
      List(fields.PERSON_ID -> "alice", fields.LOCATION_ID -> "lisbon")
    )
    val scopes = List(fields.ALBUM_ID -> "best", fields.SUBSET -> "noLocation")

    for (filters <- combined; scope <- scopes) withClue(s"$filters with $scope: ") {
      val refusal = browse((filters :+ scope)*).left.value
      refusal should include("album")
      refusal should include("subset")
    }
    for (filters <- combined) withClue(s"$filters: ")(browse(filters*).isRight shouldBe true)

    val single =
      List(fields.QUERY_TEXT -> "beach", fields.FOLDER_ID -> "trips", fields.PERSON_ID -> "alice", fields.LOCATION_ID -> "lisbon")
    for (filter <- single; scope <- scopes) withClue(s"$filter with $scope: ")(browse(filter, scope).isRight shouldBe true)
  }

  test("More than 10 IDs in one parameter are refused") {

    /**
     * Setup:
     *
     * Requests naming 10 and 11 people, and 10 and 11 Locations.
     *
     * Assertions:
     *
     * Ten IDs are taken; eleven are refused with a message giving the bound.
     *
     * Edge cases:
     *
     * The bound is per parameter (ten people with ten Locations are taken) and counts distinct IDs (ten plus a repeat are taken).
     */
    browse(fields.PERSON_ID -> ids(10)).value.personIds should have size 10
    browse(fields.LOCATION_ID -> ids(10)).value.locationIds should have size 10
    browse(fields.PERSON_ID -> ids(10), fields.LOCATION_ID -> ids(10)).isRight shouldBe true
    browse(fields.PERSON_ID -> s"${ids(10)},id-1").value.personIds should have size 10

    browse(fields.PERSON_ID -> ids(11)).left.value should include("10 people")
    browse(fields.LOCATION_ID -> ids(11)).left.value should include("10 Locations")
  }

  test("Several people match all of them unless the request says any") {

    /**
     * Setup:
     *
     * Requests naming two people with no `peopleMatch`, with `all`, with `any`, and with other values.
     *
     * Assertions:
     *
     * The match defaults to all, `all` and `any` are taken, and the built query carries the match.
     *
     * Edge cases:
     *
     * Any other value, including an empty or uppercase one, is refused with a message naming the parameter.
     */
    val people = fields.PERSON_ID -> "alice,bob"
    browse(people).value.peopleMatch shouldBe PeopleMatch.All
    browse(people, fields.PEOPLE_MATCH -> "all").value.peopleMatch shouldBe PeopleMatch.All
    val any = browse(people, fields.PEOPLE_MATCH -> "any").value
    any.peopleMatch shouldBe PeopleMatch.Any
    any.query().peopleMatch shouldBe PeopleMatch.Any

    for (value <- List("some", "", "ANY")) withClue(s"'$value': ") {
      browse(people, fields.PEOPLE_MATCH -> value).left.value should include(fields.PEOPLE_MATCH)
    }
  }

  test("The four dates are ISO days that make the Date Taken and the Date Imported range") {

    /**
     * Setup:
     *
     * Requests with both ends of each range, one end alone, one day as both ends, and no date.
     *
     * Assertions:
     *
     * `takenFrom`/`takenTo` make the Date Taken range and `importedFrom`/`importedTo` the Date Imported range, and the built
     * query carries both.
     *
     * Edge cases:
     *
     * A lone end leaves the range open at the other, one day as both ends is that day, and no date is no range.
     */
    def day(iso: String) = Some(LocalDate.parse(iso))

    val both = browse(
      fields.TAKEN_FROM -> "2024-06-01",
      fields.TAKEN_TO -> "2024-06-30",
      fields.IMPORTED_FROM -> "2025-01-02",
      fields.IMPORTED_TO -> "2025-01-03").value
    both.takenRange shouldBe Some(DateRange(day("2024-06-01"), day("2024-06-30")))
    both.importedRange shouldBe Some(DateRange(day("2025-01-02"), day("2025-01-03")))
    both.query().takenRange shouldBe both.takenRange
    both.query().importedRange shouldBe both.importedRange

    browse(fields.TAKEN_FROM -> "2024-06-01").value.takenRange shouldBe Some(DateRange(day("2024-06-01"), None))
    browse(fields.IMPORTED_TO -> "2025-01-03").value.importedRange shouldBe Some(DateRange(None, day("2025-01-03")))
    browse(fields.TAKEN_FROM -> "2024-06-01", fields.TAKEN_TO -> "2024-06-01").value.takenRange shouldBe
      Some(DateRange(day("2024-06-01"), day("2024-06-01")))

    val none = browse().value
    none.takenRange shouldBe None
    none.importedRange shouldBe None
  }

  test("A malformed date and a range whose start is after its end are refused") {

    /**
     * Setup:
     *
     * Each of the four dates malformed, and each range's start a day after its end.
     *
     * Assertions:
     *
     * A date that is not an ISO day is refused naming its parameter, and a reversed range naming both of its parameters.
     *
     * Edge cases:
     *
     * Empty, unpadded, nonexistent and timed dates are malformed, and so is a signed year of other than four digits.
     */
    for (
      name <- List(fields.TAKEN_FROM, fields.TAKEN_TO, fields.IMPORTED_FROM, fields.IMPORTED_TO);
      value <- List("", "june", "2024-6-1", "2024-02-30", "2024-06-01T10:00:00", "+10000-01-01", "-0001-06-01")
    ) withClue(s"$name=$value: ") {
      browse(name -> value).left.value should include(name)
    }

    val taken = browse(fields.TAKEN_FROM -> "2024-06-02", fields.TAKEN_TO -> "2024-06-01").left.value
    taken should include(fields.TAKEN_FROM)
    taken should include(fields.TAKEN_TO)
    val imported = browse(fields.IMPORTED_FROM -> "2024-06-02", fields.IMPORTED_TO -> "2024-06-01").left.value
    imported should include(fields.IMPORTED_FROM)
    imported should include(fields.IMPORTED_TO)
  }

  test("A date range or several IDs with the trash view are refused, as Search text is") {

    /**
     * Setup:
     *
     * Requests of the trash, repository and triage views with a date range, two people or two Locations.
     *
     * Assertions:
     *
     * The trash refuses each with a message naming the trash; the other views take them.
     *
     * Edge cases:
     *
     * The trash still takes one person, Location or folder, alone or beside an album, and refuses an open range as a closed one.
     */
    val advanced = List(
      List(fields.TAKEN_FROM -> "2024-06-01", fields.TAKEN_TO -> "2024-06-30"),
      List(fields.TAKEN_TO -> "2024-06-30"),
      List(fields.IMPORTED_FROM -> "2024-06-01"),
      List(fields.PERSON_ID -> "alice,bob"),
      List(fields.LOCATION_ID -> "lisbon,sintra")
    )

    for (params <- advanced) withClue(s"$params: ") {
      parse(Const.Search.View.TRASHBIN, params*).left.value should include("trash")
      parse(Const.Search.View.DEFAULT, params*).isRight shouldBe true
      parse(Const.Search.View.TRIAGE, params*).isRight shouldBe true
    }

    for (
      single <- List(fields.PERSON_ID -> "alice", fields.LOCATION_ID -> "lisbon", fields.FOLDER_ID -> "trips");
      album <- List(Nil, List(fields.ALBUM_ID -> "best"))
    ) withClue(s"$single $album: ")(parse(Const.Search.View.TRASHBIN, (single +: album)*).isRight shouldBe true)
  }

  test("triaged=true adds the triaged assets to an advanced search") {

    /**
     * Setup:
     *
     * A request with several people, Locations and date ranges, with and without `triaged=true`.
     *
     * Assertions:
     *
     * Without the flag the scope leaves triaged assets out; with it the scope drops the triage rule and keeps every filter.
     */
    val filters = List(
      fields.PERSON_ID -> "alice,bob",
      fields.LOCATION_ID -> "lisbon,sintra",
      fields.TAKEN_FROM -> "2024-06-01",
      fields.IMPORTED_TO -> "2025-01-03")

    browse(filters*).value.params shouldBe Map(FieldConst.Asset.IS_RECYCLED -> false, FieldConst.Asset.IS_TRIAGED -> false)

    val withTriaged = browse((filters :+ (fields.TRIAGED -> "true"))*).value
    withTriaged.params shouldBe Map(FieldConst.Asset.IS_RECYCLED -> false)
    withTriaged.personIds should have size 2
    withTriaged.locationIds should have size 2
    withTriaged.takenRange shouldBe defined
    withTriaged.importedRange shouldBe defined
  }

  test("A description is read into the scope beside the Search filters, each read as it is without one") {

    /**
     * Setup:
     *
     * Requests with a description: alone, padded with white space, with the grid layout, beside each Search filter in turn, and
     * beside all of them.
     *
     * Assertions:
     *
     * Alone, the scope holds the trimmed description and no filter, and leaves triaged assets out. Beside filters, the scope is
     * the one without the description plus the description, and its query carries the filters.
     *
     * Edge cases:
     *
     * A description of 300 characters is taken, and so is one that would parse to no Search term, since it is not Search text.
     * Unusable Search text beside a description is no text. A request without a description has none.
     */
    val scope = browse(fields.DESCRIBE -> "woman in a park").value
    scope shouldBe browse().value.copy(description = Some("woman in a park"))
    scope.text shouldBe None
    scope.folderIds shouldBe empty
    scope.personIds shouldBe empty
    scope.locationIds shouldBe empty
    scope.takenRange shouldBe None
    scope.importedRange shouldBe None
    scope.params shouldBe Map(FieldConst.Asset.IS_RECYCLED -> false, FieldConst.Asset.IS_TRIAGED -> false)

    browse(fields.DESCRIBE -> "  woman in\na park \n").value.description shouldBe Some("woman in\na park")
    browse(fields.DESCRIBE -> "a cactus", fields.LAYOUT -> Const.Search.Layout.GRID).value.description shouldBe Some("a cactus")

    val filters = List(
      List(fields.QUERY_TEXT -> "beach -sunset"),
      List(fields.FOLDER_ID -> "trips"),
      List(fields.PERSON_ID -> "alice"),
      List(fields.PERSON_ID -> "bob,alice", fields.PEOPLE_MATCH -> "any"),
      List(fields.LOCATION_ID -> "sintra,lisbon"),
      List(fields.TAKEN_FROM -> "2024-06-01"),
      List(fields.TAKEN_TO -> "2024-06-30"),
      List(fields.IMPORTED_FROM -> "2025-01-08"),
      List(fields.IMPORTED_TO -> "2025-01-09"),
      List(fields.TRIAGED -> "true"),
      List(fields.TRIAGED -> "false")
    )
    for (beside <- filters :+ filters.init.flatten) withClue(s"$beside: ") {
      val described = browse((fields.DESCRIBE -> "a cactus") +: beside*).value
      described shouldBe browse(beside*).value.copy(description = Some("a cactus"))
    }

    val all = browse((fields.DESCRIBE -> "a cactus") +: filters.init.flatten*).value
    all.text shouldBe Some("beach -sunset")
    all.query().text shouldBe Some("beach -sunset")
    all.query().folderIds shouldBe Set("trips")
    all.query().personIds shouldBe Set("alice", "bob")
    all.query().peopleMatch shouldBe PeopleMatch.Any
    all.query().locationIds shouldBe Set("lisbon", "sintra")
    all.query().takenRange shouldBe Some(DateRange(Some(LocalDate.parse("2024-06-01")), Some(LocalDate.parse("2024-06-30"))))
    all.query().importedRange shouldBe Some(DateRange(Some(LocalDate.parse("2025-01-08")), Some(LocalDate.parse("2025-01-09"))))
    all.params shouldBe Map(FieldConst.Asset.IS_RECYCLED -> false)

    (browse(fields.DESCRIBE -> "a" * 300).value.description.value should have).length(300)
    browse(fields.DESCRIBE -> "-").value.description shouldBe Some("-")
    browse(fields.DESCRIBE -> "a cactus", fields.QUERY_TEXT -> "-").value.text shouldBe None
    browse(fields.QUERY_TEXT -> "beach").value.description shouldBe None
  }

  test("A blank description and one longer than 300 characters are refused") {

    /**
     * Setup:
     *
     * Empty, white-space-only, 301-character and space-padded 300-character descriptions; a blank one beside a folder.
     *
     * Assertions:
     *
     * Empty and blank descriptions are refused as blank, even beside a filter, and 301 characters as too long.
     *
     * Edge cases:
     *
     * The bound counts the trimmed description.
     */
    browse(fields.DESCRIBE -> "").left.value shouldBe "A description cannot be blank"
    browse(fields.DESCRIBE -> " \n\t ").left.value shouldBe "A description cannot be blank"
    browse(fields.DESCRIBE -> " ", fields.FOLDER_ID -> "trips").left.value shouldBe "A description cannot be blank"
    browse(fields.DESCRIBE -> "a" * 301).left.value shouldBe "A description has at most 300 characters"
    (browse(fields.DESCRIBE -> (" " + "a" * 300 + " ")).value.description.value should have).length(300)
  }

  test("A description takes no album, subset, map area or map layout, and does not search the trash") {

    /**
     * Setup:
     *
     * A description beside an album, a Triage subset, a map area or the map layout; beside two of them and a folder; and in the
     * trash.
     *
     * Assertions:
     *
     * Each is refused naming the parameters a description does not take, in declaration order, never the folder. In the trash the
     * message names the trash.
     *
     * Edge cases:
     *
     * An unknown subset is refused too. When another filter is also invalid, the parameter a description does not take is the one
     * reported.
     */
    val refused = List(
      fields.ALBUM_ID -> "best",
      fields.SUBSET -> "noLocation",
      fields.SUBSET -> "nothing",
      fields.BBOX -> "1,2,3,4"
    )
    for (param <- refused) withClue(s"$param: ") {
      browse(fields.DESCRIBE -> "a cactus", param).left.value shouldBe s"A description takes no ${param._1}"
      browse(fields.DESCRIBE -> "a cactus", fields.QUERY_TEXT -> "beach", param).left.value shouldBe
        s"A description takes no ${param._1}"
    }

    browse(fields.DESCRIBE -> "a cactus", fields.LAYOUT -> Const.Search.Layout.MAP).left.value shouldBe
      "A description takes no layout=map"
    browse(
      fields.DESCRIBE -> "a cactus",
      fields.SUBSET -> "noLocation",
      fields.FOLDER_ID -> "trips",
      fields.ALBUM_ID -> "best").left.value shouldBe "A description takes no albumId, subset"
    browse(fields.DESCRIBE -> "a cactus", fields.BBOX -> "1,2,3,4", fields.TAKEN_FROM -> "not a date").left.value shouldBe
      "A description takes no bbox"

    parse(Const.Search.View.TRASHBIN, fields.DESCRIBE -> "a cactus").left.value shouldBe "A description does not search the trash"
    parse(Const.Search.View.TRASHBIN, fields.DESCRIBE -> "a cactus", fields.QUERY_TEXT -> "beach").left.value shouldBe
      "A description does not search the trash"
  }

  test("A description searches the Triage view, among the triaged assets and beside the filters that view takes") {

    /**
     * Setup:
     *
     * Triage-view requests with a description: alone, with `triaged=true`, and beside the Search text, people, Locations and date
     * ranges.
     *
     * Assertions:
     *
     * Each scope is the one without the description plus the description: only triaged assets outside the trash, with the filters
     * in its query.
     *
     * Edge cases:
     *
     * A Triage subset and the map layout are refused here as in any view, and `triaged=false` is refused in this view either way.
     */
    val triage = Const.Search.View.TRIAGE
    val described = parse(triage, fields.DESCRIBE -> "a cactus").value
    described shouldBe parse(triage).value.copy(description = Some("a cactus"))
    described.params shouldBe SearchQuery.TRIAGE_VIEW
    parse(triage, fields.DESCRIBE -> "a cactus", fields.TRIAGED -> "true").value shouldBe described

    val filters = List(
      fields.QUERY_TEXT -> "beach",
      fields.PERSON_ID -> "bob,alice",
      fields.PEOPLE_MATCH -> "any",
      fields.LOCATION_ID -> "sintra,lisbon",
      fields.TAKEN_FROM -> "2024-06-01",
      fields.IMPORTED_TO -> "2025-01-09"
    )
    val narrowed = parse(triage, (fields.DESCRIBE -> "a cactus") +: filters*).value
    narrowed shouldBe parse(triage, filters*).value.copy(description = Some("a cactus"))
    narrowed.params shouldBe SearchQuery.TRIAGE_VIEW
    narrowed.query().text shouldBe Some("beach")
    narrowed.query().personIds shouldBe Set("alice", "bob")
    narrowed.query().locationIds shouldBe Set("lisbon", "sintra")

    parse(triage, fields.DESCRIBE -> "a cactus", fields.SUBSET -> "unknownPeople").left.value shouldBe
      "A description takes no subset"
    parse(triage, fields.DESCRIBE -> "a cactus", fields.LAYOUT -> Const.Search.Layout.MAP).left.value shouldBe
      "A description takes no layout=map"
    parse(triage, fields.DESCRIBE -> "a cactus", fields.TRIAGED -> "false").left.value shouldBe
      "The triage view holds only triaged assets"
  }

  test("A filter beside a description is refused as it is without one") {

    /**
     * Setup:
     *
     * A description beside each filter that is refused on its own: too many people or Locations, an unknown people match, a
     * malformed date and a reversed range.
     *
     * Assertions:
     *
     * Each is refused with the same message as without the description.
     */
    val malformed = List(
      List(fields.PERSON_ID -> ids(11)) -> "A search names at most 10 people",
      List(fields.LOCATION_ID -> ids(11)) -> "A search names at most 10 Locations",
      List(fields.PERSON_ID -> "alice,bob", fields.PEOPLE_MATCH -> "some") -> "Unknown peopleMatch value",
      List(fields.TAKEN_FROM -> "June 2024") -> "takenFrom must be a date, as 2024-06-01",
      List(fields.IMPORTED_TO -> "2024-02-30") -> "importedTo must be a date, as 2024-06-01"
    )
    for ((params, message) <- malformed) withClue(s"$params: ") {
      browse(params*).left.value shouldBe message
      browse((fields.DESCRIBE -> "a cactus") +: params*).left.value shouldBe message
    }

    val reversed = List(fields.TAKEN_FROM -> "2024-06-30", fields.TAKEN_TO -> "2024-06-01")
    browse((fields.DESCRIBE -> "a cactus") +: reversed*).left.value shouldBe browse(reversed*).left.value
  }

  test("A whole search is read from a form's fields, its filters in one order whatever the form's") {

    /**
     * Setup:
     *
     * Three forms of Browse: one with the filters a search may combine (Search text, a folder, two people matched by any, a
     * Location, the four dates, a map area and the triage filter), one with an album and a Triage subset, and one with a folder
     * and a description. Each is sent with its fields in one order and in the reverse of it, beside fields that are no filter (a
     * sort, a grouping, a layout, a page size and one nothing reads).
     *
     * Assertions:
     *
     * Either order answers the same filters in the same order, each under the name and with the text it was sent with, and no
     * other field. The scope is the one the search's results parse from the same parameters, and the query carries its filters.
     *
     * Edge cases:
     *
     * A form of the view alone is the whole of Browse. A description is answered beside the query, for the op to refuse.
     */
    val others = List[(String, ujson.Value)](
      fields.SORT -> "filename0",
      fields.GROUP_BY -> "dateTaken",
      fields.LAYOUT -> Const.Search.Layout.MAP,
      fields.RESULTS_PER_PAGE -> "50",
      "unknown" -> "x")
    def eitherWay(form: List[(String, String)]): WholeSearch = {
      val sent = form.map((name, value) => name -> ujson.Str(value)) ++ others
      val search = whole(sent*)
      whole(sent.reverse*) shouldBe search
      search
    }

    val combined = List(
      fields.VIEW -> Const.Search.View.DEFAULT,
      fields.QUERY_TEXT -> " beach -sunset",
      fields.FOLDER_ID -> "trips",
      fields.PERSON_ID -> "carol,alice",
      fields.LOCATION_ID -> "lisbon",
      fields.PEOPLE_MATCH -> "any",
      fields.TAKEN_FROM -> "2024-06-01",
      fields.TAKEN_TO -> "2024-06-30",
      fields.IMPORTED_FROM -> "2025-01-02",
      fields.IMPORTED_TO -> "2025-01-03",
      fields.BBOX -> "1,2,3,4",
      fields.TRIAGED -> "true"
    )
    val search = eitherWay(combined)
    search.filters shouldBe combined
    search.scope shouldBe browse(combined*).value
    search.scope.description shouldBe None
    search.query.text shouldBe Some(" beach -sunset")
    search.query.personIds shouldBe Set("alice", "carol")
    search.query.params shouldBe SearchQuery.repositoryView(withTriaged = true)

    val narrow = List(fields.VIEW -> Const.Search.View.DEFAULT, fields.ALBUM_ID -> "best", fields.SUBSET -> "noLocation")
    eitherWay(narrow).filters shouldBe narrow
    eitherWay(narrow).scope shouldBe browse(narrow*).value

    val description =
      List(fields.VIEW -> Const.Search.View.DEFAULT, fields.FOLDER_ID -> "trips", fields.DESCRIBE -> " a cactus ")
    val described = eitherWay(description)
    described.filters shouldBe description
    described.scope.description shouldBe Some("a cactus")
    described.query.folderIds shouldBe Set("trips")

    whole(ofBrowse) shouldBe
      WholeSearch(filters = List(fields.VIEW -> Const.Search.View.DEFAULT), exceptIds = Set.empty, scope = browse().value)
  }

  test("A whole search reads every parameter of a search but the layout") {

    /**
     * Setup:
     *
     * A form of Browse for each field of `SearchRequestParser.Params` but the layout, which narrows nothing, with a number under
     * the name of that field.
     *
     * Assertions:
     *
     * Each is refused naming the field, so the reader reads it. A filter added to the parameters of a search and not to those of
     * a whole search would be passed over instead, and the op would take more than the results show.
     */
    for (name <- SearchRequestParser.Params().productElementNames.filter(_ != fields.LAYOUT)) withClue(s"$name: ") {
      refused(ofBrowse, name -> ujson.Num(5))(s"$name must be text")
    }
  }

  test("A whole search's view is the form's, which must name one whatever the op") {

    /**
     * Setup:
     *
     * Forms naming the repository, the Triage and the trash view. Then, for each Batch op on a whole search, forms with no view
     * or with one there is none of.
     *
     * Assertions:
     *
     * The view is the search's, and the first of its filters, so a dialog hands it on to its submit.
     *
     * Edge cases:
     *
     * For every op, a form with no view, an empty one included, and one whose view is empty, misspelt or in another case are
     * refused, where the results would show Browse: the op would take the whole of Browse for a view lost on the way. A sort,
     * which acts in Triage alone, is no exception: read as Triage's, an empty form would sort the whole of it.
     */
    for (view <- List(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN))
      withClue(s"$view: ") {
        val form = List(fields.FOLDER_ID -> ujson.Str("trips"), fields.VIEW -> ujson.Str(view))
        whole(form*).filters shouldBe List(fields.VIEW -> view, fields.FOLDER_ID -> "trips")
        whole(form*).scope shouldBe parse(view, fields.FOLDER_ID -> "trips").value
      }

    val inTrips = ujson.Obj(fields.FOLDER_ID -> "trips")
    val unknown = List("", " ", "Triage", "trash", "repository ")
      .map(view => ujson.Obj(fields.VIEW -> view, fields.FOLDER_ID -> "trips"))
    for (op <- BatchOp.values; form <- ujson.Obj() :: inTrips :: unknown) withClue(s"$op, $form: ") {
      intercept[ValidationException](SearchRequestParser.wholeSearch(form, op)).message should startWith(
        s"${fields.VIEW} must be one of")
    }
  }

  test("A whole search is refused beside picked assets, whatever the op and whatever they are") {

    /**
     * Setup:
     *
     * For each Batch op on a whole search, a form of a folder in a view the op acts in, which is read, and the same form with a
     * field of picked assets: an ID, none, a list of one, and a null.
     *
     * Assertions:
     *
     * Each form with the field is refused naming it, where a field the reader does not know is ignored: the op would take
     * everything the search matches, when it was given the assets to take.
     *
     * Edge cases:
     *
     * The refusal comes before anything else wrong with the form, so one that lost its view as well says that both were sent.
     */
    val picked = UUID.randomUUID.toString
    for (op <- BatchOp.values) withClue(s"$op: ") {
      val view = List(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN).find(op.actsIn).value
      def form = ujson.Obj(fields.VIEW -> view, fields.FOLDER_ID -> "trips")
      SearchRequestParser.wholeSearch(form, op).query.folderIds shouldBe Set("trips")

      for (ids <- List[ujson.Value](picked, "", ujson.Arr(picked), ujson.Null); search <- List(form, ujson.Obj()))
        withClue(s"$ids beside $search: ") {
          search(Api.Field.ASSET_IDS) = ids
          intercept[ValidationException](SearchRequestParser.wholeSearch(search, op)).message should startWith(
            s"${Api.Field.ASSET_IDS} and a search")
        }
    }
  }

  test("Picked assets stand in place of a whole search by their field alone, and are refused beside anything of one") {

    /**
     * Setup:
     *
     * A form with `assetIds` and the name of an op, its field holding an ID, nothing, a list and a null; the same forms with one
     * thing of a search at a time: each parameter but the layout, and the Exclusions, with a value and empty; and forms with no
     * `assetIds`.
     *
     * Assertions:
     *
     * The form names picked assets whatever its field holds, so what is wrong with the list is told by whoever reads it. Beside
     * anything of a search it is refused, saying that both were sent.
     *
     * Edge cases:
     *
     * A form with no such field names none, with a search or without one. What narrows no search (the sort, the layout) is passed
     * over, as the reader of a whole search passes over it.
     */
    val picked = UUID.randomUUID.toString
    val ofSearch = Api.Field.EXCEPT_IDS :: SearchRequestParser.Params().productElementNames.filterNot(_ == fields.LAYOUT).toList
    ofSearch should contain(fields.VIEW)

    for (ids <- List[ujson.Value](picked, "", ujson.Arr(picked), ujson.Null)) withClue(s"$ids: ") {
      def form = ujson.Obj(Api.Field.OP -> BatchOp.Purge.apiValue, Api.Field.ASSET_IDS -> ids)
      SearchRequestParser.namesPickedAssets(form) shouldBe true

      val laidOut = form
      laidOut(fields.SORT) = "filename0"
      laidOut(fields.LAYOUT) = Const.Search.Layout.GRID
      SearchRequestParser.namesPickedAssets(laidOut) shouldBe true

      for (name <- ofSearch; value <- List(picked, "")) withClue(s"beside $name [$value]: ") {
        val both = form
        both(name) = value
        intercept[ValidationException](SearchRequestParser.namesPickedAssets(both)).message should startWith(
          s"${Api.Field.ASSET_IDS} and a search")
      }
    }

    for (form <- List(ujson.Obj(), ujson.Obj(fields.VIEW -> Const.Search.View.TRASHBIN, Api.Field.EXCEPT_IDS -> picked)))
      SearchRequestParser.namesPickedAssets(form) shouldBe false
  }

  test("A whole search is refused in a view that holds no asset its op takes") {

    /**
     * Setup:
     *
     * A form of each view, read for each Batch op on a whole search.
     *
     * Assertions:
     *
     * A move is taken in every view. A recycle, the adds and the removals are taken in Browse and Triage and refused in the
     * Trash, whose assets are in no album and no Location; a restore and a purge are taken in the Trash and refused elsewhere,
     * and a sort in Triage and refused elsewhere. The refusal names the op and the view.
     */
    import BatchOp.*
    import Const.Search.View.{ DEFAULT, TRASHBIN, TRIAGE }
    val taken = Map[BatchOp, Set[String]](
      Move -> Set(DEFAULT, TRIAGE, TRASHBIN),
      Recycle -> Set(DEFAULT, TRIAGE),
      Restore -> Set(TRASHBIN),
      Purge -> Set(TRASHBIN),
      RemoveFromAlbum -> Set(DEFAULT, TRIAGE),
      RemoveFromLocation -> Set(DEFAULT, TRIAGE),
      AddToAlbum -> Set(DEFAULT, TRIAGE),
      AddToLocation -> Set(DEFAULT, TRIAGE),
      Sort -> Set(TRIAGE)
    )
    taken.keySet shouldBe BatchOp.values.toSet

    for (op <- BatchOp.values; view <- List(DEFAULT, TRIAGE, TRASHBIN)) withClue(s"$op, $view: ") {
      def read = SearchRequestParser.wholeSearch(ujson.Obj(fields.VIEW -> view), op)
      if (taken(op).contains(view)) read.scope shouldBe parse(view).value
      else {
        val why = intercept[ValidationException](read).message
        why should include(op.apiValue)
        why should include(view)
      }
    }
  }

  test("The triage filter narrows a whole search of Browse and of the Trash, and is dropped in Triage") {

    /**
     * Setup:
     *
     * Forms of Browse, the Trash and Triage with `triaged` true and false, and of each with a value that is neither.
     *
     * Assertions:
     *
     * In Browse and the Trash it is a filter of the search, which reads as its results do. In Triage it is dropped: no filter of
     * the search, whose scope is the whole view's, `triaged=false` included, which the results refuse there.
     *
     * Edge cases:
     *
     * A value the results' route cannot read as true or false, an empty one included, is refused in Browse and the Trash, and one
     * it reads in another case is taken as it was sent. In Triage it is dropped whatever it is.
     */
    for (view <- List(Const.Search.View.DEFAULT, Const.Search.View.TRASHBIN); triaged <- List("true", "false"))
      withClue(s"$view, $triaged: ") {
        val search = whole(fields.VIEW -> view, fields.TRIAGED -> triaged)
        search.filters shouldBe List(fields.VIEW -> view, fields.TRIAGED -> triaged)
        search.scope shouldBe parse(view, fields.TRIAGED -> triaged).value
      }
    whole(ofBrowse, fields.TRIAGED -> "TRUE").filters should contain(fields.TRIAGED -> "TRUE")
    whole(ofBrowse, fields.TRIAGED -> "TRUE").scope shouldBe browse(fields.TRIAGED -> "true").value

    for (value <- List("maybe", "1", "")) withClue(s"'$value': ") {
      refused(ofBrowse, fields.TRIAGED -> value)(fields.TRIAGED)
      refused(fields.VIEW -> Const.Search.View.TRASHBIN, fields.TRIAGED -> value)(fields.TRIAGED)
    }

    for (value <- List[ujson.Value]("true", "false", "maybe", ujson.Num(1))) withClue(s"$value: ") {
      val search = whole(ofTriage, fields.TRIAGED -> value)
      search.filters shouldBe List(fields.VIEW -> Const.Search.View.TRIAGE)
      search.scope shouldBe parse(Const.Search.View.TRIAGE).value
    }
  }

  test("A whole search's Exclusions are the IDs of one field, which its query alone leaves out") {

    /**
     * Setup:
     *
     * Forms of a folder in Browse with no Exclusion, with several, and with ones that are no ID.
     *
     * Assertions:
     *
     * The Exclusions are the IDs given, separated by commas, each once. The search's query leaves them out, beside its filters.
     * They are no filter, and the scope, from which a paged search is built, holds none.
     *
     * Edge cases:
     *
     * An absent field, an empty one and one of commas alone exclude nothing, and white space around an ID is none of it. An ID in
     * upper case is the one in lower case, as IDs are stored: kept as sent, it would exclude nothing. One Exclusion that is no
     * UUID refuses them all, naming the field: left out, it would be an asset the op takes.
     */
    val (one, another) = (UUID.randomUUID.toString, UUID.randomUUID.toString)
    val inTrips = fields.FOLDER_ID -> ujson.Str("trips")

    val search = whole(ofBrowse, inTrips, Api.Field.EXCEPT_IDS -> s"$one, $another,,$one")
    search.exceptIds shouldBe Set(one, another)
    search.query.exceptIds shouldBe Set(one, another)
    search.query.folderIds shouldBe Set("trips")
    search.filters shouldBe List(fields.VIEW -> Const.Search.View.DEFAULT, fields.FOLDER_ID -> "trips")
    search.scope shouldBe browse(fields.FOLDER_ID -> "trips").value
    search.scope.query().exceptIds shouldBe empty
    whole(ofTriage, Api.Field.EXCEPT_IDS -> one).query.exceptIds shouldBe Set(one)
    whole(ofBrowse, Api.Field.EXCEPT_IDS -> s"${one.toUpperCase},$one").query.exceptIds shouldBe Set(one)

    whole(ofBrowse, inTrips).query.exceptIds shouldBe empty
    for (none <- List("", ",", " , ")) withClue(s"'$none': ") {
      whole(ofBrowse, inTrips, Api.Field.EXCEPT_IDS -> none) shouldBe whole(ofBrowse, inTrips)
    }

    for (malformed <- List("asset-1", s"$one,asset-1", s"$one;$another", one.dropRight(1))) withClue(s"'$malformed': ") {
      refused(ofBrowse, inTrips, Api.Field.EXCEPT_IDS -> malformed)(Api.Field.EXCEPT_IDS)
    }
  }

  test("A whole search is refused for a people or a Locations parameter that names no ID") {

    /**
     * Setup:
     *
     * Forms of a folder in Browse with a people or a Locations parameter that is empty or of commas alone, and the same
     * parameters as the results read them.
     *
     * Assertions:
     *
     * Each is refused, naming the parameter, where the results read a search without it: the op would take every asset of the
     * folder for a person lost on the way.
     *
     * Edge cases:
     *
     * An empty segment beside an ID is no ID, as in the results.
     */
    val inTrips = fields.FOLDER_ID -> ujson.Str("trips")
    for (name <- List(fields.PERSON_ID, fields.LOCATION_ID); none <- List("", ",", ",,")) withClue(s"$name='$none': ") {
      refused(ofBrowse, inTrips, name -> none)(name)
      browse(fields.FOLDER_ID -> "trips", name -> none).value shouldBe browse(fields.FOLDER_ID -> "trips").value
    }

    whole(ofBrowse, fields.PERSON_ID -> ",alice,").query.personIds shouldBe Set("alice")
    whole(ofBrowse, fields.LOCATION_ID -> "lisbon,").query.locationIds shouldBe Set("lisbon")
  }

  test("A whole search is refused for a field that is no text and for what its results refuse") {

    /**
     * Setup:
     *
     * Forms with a number, a list, an object, a boolean or nothing in place of the text of a filter, of the view, of the triage
     * filter or of the Exclusions, and forms the search's results are refused for.
     *
     * Assertions:
     *
     * A value that is no text is refused naming its field, the Exclusions included: read as none, they would be assets the op
     * takes. A form whose search is refused is refused with the same message.
     *
     * Edge cases:
     *
     * A field the search does not read may hold anything.
     */
    for (
      name <- List(fields.FOLDER_ID, fields.DESCRIBE, fields.VIEW, fields.TRIAGED, Api.Field.EXCEPT_IDS);
      value <- List(ujson.Num(5), ujson.Arr(UUID.randomUUID.toString), ujson.Obj(), ujson.True, ujson.Null)
    ) withClue(s"$name=$value: ")(refused(ofBrowse, name -> value)(s"$name must be text"))

    val refusedBySearch = List(
      List(fields.SUBSET -> "everything"),
      List(fields.DESCRIBE -> " "),
      List(fields.PERSON_ID -> ids(11)),
      List(fields.ALBUM_ID -> "best", fields.TAKEN_FROM -> "2024-06-01")
    )
    for (params <- refusedBySearch) withClue(s"$params: ") {
      refused(ofBrowse +: params.map((name, value) => name -> ujson.Str(value))*)(browse(params*).left.value)
    }
    refused(fields.VIEW -> Const.Search.View.TRASHBIN, fields.QUERY_TEXT -> "beach")("Search text does not search the trash")

    whole(ofBrowse, "unknown" -> ujson.Arr(1)) shouldBe whole(ofBrowse)
  }
}
