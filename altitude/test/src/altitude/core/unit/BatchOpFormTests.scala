package altitude.core.unit

import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.Assertion
import org.scalatest.DoNotDiscover
import org.scalatest.EitherValues.*
import org.scalatest.OptionValues.*
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.Const
import altitude.core.ValidationException
import altitude.core.models.CaptureDateSource
import altitude.core.models.PurgeBound
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.routes.DateTakenForm
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.SearchRequestParser.Scope
import altitude.core.unit.SearchRequestParserTests.parse
import altitude.core.util.BatchOp
import altitude.core.util.CaptureDate
import altitude.core.util.SearchQuery
import altitude.core.util.Sha256

/**
 * What the form of a Batch op acts on, as `BatchOpForm` reads it: a whole search, or picked assets in its place. Also the Date
 * Taken a form sets, as `DateTakenForm` reads it.
 */
@DoNotDiscover class BatchOpFormTests extends funsuite.AnyFunSuite {

  private val fields = Api.Field.Search

  private def browse(params: (String, String)*): Either[String, Scope] = parse(Const.Search.View.DEFAULT, params*)

  // The view a form names, as every form must
  private val ofBrowse: (String, ujson.Value) = fields.VIEW -> Const.Search.View.DEFAULT
  private val ofTriage: (String, ujson.Value) = fields.VIEW -> Const.Search.View.TRIAGE
  private val ofTrash: (String, ujson.Value) = fields.VIEW -> Const.Search.View.TRASHBIN

  /** The whole search of a form in a Library that has every Feature */
  private def read(form: ujson.Obj, op: BatchOp): WholeSearch = BatchOpForm.wholeSearch(form, op, refuseOff = _ => ())

  /** A form's fields as sent to a Batch op on a whole search, one that acts in the view the form names */
  private def whole(form: (String, ujson.Value)*): WholeSearch =
    read(ujson.Obj.from(form), if (form.contains(ofTrash)) BatchOp.Restore else BatchOp.Move)

  /** That a form is refused, its message or its field's error holding `why` */
  private def refused(form: (String, ujson.Value)*)(why: String): Assertion = {
    val refusal = intercept[ValidationException](whole(form*))
    s"${refusal.message} ${refusal.errors.mkString(" ")}" should include(why)
  }

  private def ids(count: Int): String = (1 to count).map(n => s"id-$n").mkString(",")

  test("A Batch op form reads its search filters in a fixed order, regardless of field order") {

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
      fields.FOLDER_ID -> "trips",
      fields.PERSON_ID -> "carol,alice",
      fields.LOCATION_ID -> "lisbon",
      fields.PEOPLE_MATCH -> "any",
      fields.TAKEN_FROM -> "2024-06-01",
      fields.TAKEN_TO -> "2024-06-30",
      fields.IMPORTED_FROM -> "2025-01-02",
      fields.IMPORTED_TO -> "2025-01-03",
      fields.BBOX -> "1,2,3,4",
      fields.TRIAGED -> "true",
      fields.QUERY_TEXT -> " beach -sunset"
    )
    val search = eitherWay(combined)
    search.fields shouldBe combined
    search.scope shouldBe browse(combined*).value
    search.scope.description shouldBe None
    search.query.text shouldBe Some(" beach -sunset")
    search.query.personIds shouldBe Set("alice", "carol")
    search.query.params shouldBe SearchQuery.repositoryView(withTriaged = true)

    val narrow = List(fields.VIEW -> Const.Search.View.DEFAULT, fields.ALBUM_ID -> "best", fields.SUBSET -> "noLocation")
    eitherWay(narrow).fields shouldBe narrow
    eitherWay(narrow).scope shouldBe browse(narrow*).value

    val description =
      List(fields.VIEW -> Const.Search.View.DEFAULT, fields.FOLDER_ID -> "trips", fields.DESCRIBE -> " a cactus ")
    val described = eitherWay(description)
    described.fields shouldBe description
    described.scope.description shouldBe Some("a cactus")
    described.query.folderIds shouldBe Set("trips")

    whole(ofBrowse) shouldBe WholeSearch(exceptIds = Set.empty, scope = browse().value)
    whole(ofBrowse).fields shouldBe List(fields.VIEW -> Const.Search.View.DEFAULT)
  }

  test("Every Batch op form for a whole search requires a view") {

    /**
     * Setup:
     *
     * Forms naming the repository, the Triage and the trash view. Then, for each Batch op on a whole search, forms with no view
     * or with an unknown one.
     *
     * Assertions:
     *
     * The view is the search's, and the first of its filters, so a dialog hands it on to its submit.
     *
     * Edge cases:
     *
     * For every op, a form with no view, an empty one included, and one whose view is empty, misspelt or in another case are
     * refused, though the results would show Browse: with the view lost on the way, the op would take the whole of Browse. A
     * sort, which acts in Triage alone, is no exception: read as Triage's, an empty form would sort the whole of it.
     */
    for (view <- List(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN))
      withClue(s"$view: ") {
        val form = List(fields.FOLDER_ID -> ujson.Str("trips"), fields.VIEW -> ujson.Str(view))
        whole(form*).fields shouldBe List(fields.VIEW -> view, fields.FOLDER_ID -> "trips")
        whole(form*).scope shouldBe parse(view, fields.FOLDER_ID -> "trips").value
      }

    val inTrips = ujson.Obj(fields.FOLDER_ID -> "trips")
    val unknown = List("", " ", "Triage", "trash", "repository ")
      .map(view => ujson.Obj(fields.VIEW -> view, fields.FOLDER_ID -> "trips"))
    for (op <- BatchOp.values; form <- ujson.Obj() :: inTrips :: unknown) withClue(s"$op, $form: ") {
      intercept[ValidationException](read(form, op)).message should startWith(s"${fields.VIEW} must be one of")
    }
  }

  test("A Batch op form rejects picked assets combined with a whole search") {

    /**
     * Setup:
     *
     * For each Batch op on a whole search, a form of a folder in a view the op acts in, which is read, and the same form with a
     * field of picked assets: an ID, none, a list of one, and a null.
     *
     * Assertions:
     *
     * Each form with the field is refused naming it, though unknown fields are ignored: the op would otherwise take everything
     * the search matches instead of the assets it was given.
     *
     * Edge cases:
     *
     * The refusal comes before anything else wrong with the form, so one that lost its view as well says that both were sent.
     */
    val picked = UUID.randomUUID.toString
    for (op <- BatchOp.values) withClue(s"$op: ") {
      val view = List(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN).find(op.actsIn).value
      def form = ujson.Obj(fields.VIEW -> view, fields.FOLDER_ID -> "trips")
      read(form, op).query.folderIds shouldBe Set("trips")

      for (ids <- List[ujson.Value](picked, "", ujson.Arr(picked), ujson.Null); search <- List(form, ujson.Obj()))
        withClue(s"$ids beside $search: ") {
          search(Api.Field.ASSET_IDS) = ids
          intercept[ValidationException](read(search, op)).message should startWith(s"${Api.Field.ASSET_IDS} and a search")
        }
    }
  }

  test("Batch ops that support picked assets require their IDs without any whole-search fields") {

    /**
     * Setup:
     *
     * For each op, a form with `assetIds`, the field holding an ID, nothing, a list and a null; the same forms with one thing of
     * a search at a time: each parameter but the layout, the Exclusions and the target, with a value and empty; and forms with no
     * `assetIds`.
     *
     * Assertions:
     *
     * The form names picked assets whatever its field holds, so a malformed list is reported by the code that reads it. Beside
     * anything of a search it is refused, saying that both were sent.
     *
     * Edge cases:
     *
     * A form of picked assets may hold its op's own fields, though they share a filter's name: a move's target, which names its
     * folder as in its form of a search; the target of an add, its album or Location, and of a removal from a Location; the
     * `triaged` that a move's and the Location dialog were opened with; and the `view` of the two, to which a folder or Location
     * made with the op belongs. Each is accepted only in its own op's form: a `folderId` beside picked assets belongs to a
     * search, even in a move's form, and so does the `view` in any other form. The sort and the layout, which narrow no search,
     * are ignored, as in a whole search. A form with no `assetIds` names no picked assets, whether it has a search, only an op's
     * own fields or nothing, and is read as a search. The last two are then refused, except for own fields with a valid `view`.
     */
    val picked = UUID.randomUUID.toString
    val ofSearch = Api.Field.EXCEPT_IDS :: Api.Field.TARGET_ID ::
      SearchRequestParser.parameterNames.toList
    (ofSearch should contain).allOf(fields.VIEW, fields.FOLDER_ID, fields.ALBUM_ID, fields.LOCATION_ID, fields.TRIAGED)
    def ownFields(op: BatchOp): Set[String] = op match {
      case BatchOp.Move | BatchOp.SetLocation => Set(Api.Field.TARGET_ID, fields.VIEW, fields.TRIAGED)
      case BatchOp.AddToAlbum | BatchOp.RemoveFromLocation => Set(Api.Field.TARGET_ID)
      case _ => Set.empty
    }

    for (op <- BatchOp.values) withClue(s"$op: ") {
      val own = ownFields(op)
      for (ids <- List[ujson.Value](picked, "", ujson.Arr(picked), ujson.Null)) withClue(s"$ids: ") {
        def form = ujson.Obj(Api.Field.OP -> op.apiValue, Api.Field.ASSET_IDS -> ids)
        BatchOpForm.namesPickedAssets(form, op) shouldBe true

        val laidOut = form
        laidOut(fields.SORT) = "filename0"
        laidOut(fields.LAYOUT) = Const.Search.Layout.GRID
        BatchOpForm.namesPickedAssets(laidOut, op) shouldBe true

        for (name <- ofSearch; value <- List(picked, "")) withClue(s"beside $name [$value]: ") {
          val both = form
          both(name) = value
          if (own.contains(name)) BatchOpForm.namesPickedAssets(both, op) shouldBe true
          else
            intercept[ValidationException](BatchOpForm.namesPickedAssets(both, op)).message should startWith(
              s"${Api.Field.ASSET_IDS} and a search")
        }
      }

      val search = ujson.Obj(fields.VIEW -> Const.Search.View.TRASHBIN, Api.Field.EXCEPT_IDS -> picked)
      BatchOpForm.namesPickedAssets(search, op) shouldBe false
      for (neither <- List(ujson.Obj(), ujson.Obj.from(own.map(_ -> ujson.Str(picked))))) withClue(s"$neither: ") {
        BatchOpForm.namesPickedAssets(neither, op) shouldBe false
        intercept[ValidationException](read(neither, op)).message should startWith(fields.VIEW)
      }
    }

    whole(ofBrowse, Api.Field.TARGET_ID -> picked).fields shouldBe List(fields.VIEW -> Const.Search.View.DEFAULT)
  }

  test("A Batch op form rejects a view the operation does not support") {

    /**
     * Setup:
     *
     * A form of each view, read for each Batch op on a whole search.
     *
     * Assertions:
     *
     * A move, a recycle, the adds, the removals, a date shift, a set date, a change of fields and an export are taken in Browse
     * and Triage and refused in the Trash, whose assets are in no album and no Location and leave it by a restore; a restore and
     * a purge are taken in the Trash and refused elsewhere, and a sort in Triage and refused elsewhere. The refusal names the op
     * and the view.
     */
    import BatchOp.*
    import Const.Search.View.{ DEFAULT, TRASHBIN, TRIAGE }
    val taken = Map[BatchOp, Set[String]](
      Move -> Set(DEFAULT, TRIAGE),
      Recycle -> Set(DEFAULT, TRIAGE),
      Restore -> Set(TRASHBIN),
      Purge -> Set(TRASHBIN),
      RemoveFromAlbum -> Set(DEFAULT, TRIAGE),
      RemoveFromLocation -> Set(DEFAULT, TRIAGE),
      AddToAlbum -> Set(DEFAULT, TRIAGE),
      SetLocation -> Set(DEFAULT, TRIAGE),
      ShiftDate -> Set(DEFAULT, TRIAGE),
      SetDate -> Set(DEFAULT, TRIAGE),
      EditFields -> Set(DEFAULT, TRIAGE),
      Export -> Set(DEFAULT, TRIAGE),
      Sort -> Set(TRIAGE)
    )
    taken.keySet shouldBe BatchOp.values.toSet

    for (op <- BatchOp.values; view <- List(DEFAULT, TRIAGE, TRASHBIN)) withClue(s"$op, $view: ") {
      def search = read(ujson.Obj(fields.VIEW -> view), op)
      if (taken(op).contains(view)) search.scope shouldBe parse(view).value
      else {
        val why = intercept[ValidationException](search).message
        why should include(op.apiValue)
        why should include(view)
      }
    }
  }

  test("The triage filter narrows whole searches in Browse and Trash and is ignored in Triage") {

    /**
     * Setup:
     *
     * Forms of Browse, the Trash and Triage with `triaged` true and false, and of each with a value that is neither.
     *
     * Assertions:
     *
     * In Browse and the Trash it is a filter of the search, which reads as its results do. In Triage it is dropped, so the scope
     * is the whole view, even for `triaged=false`, which the results refuse there.
     *
     * Edge cases:
     *
     * A value the results' route cannot read as true or false, an empty one included, is refused in Browse and the Trash, and one
     * it reads in upper case (`TRUE`) is handed on in lower case. In Triage it is dropped whatever it is.
     */
    for (view <- List(Const.Search.View.DEFAULT, Const.Search.View.TRASHBIN); triaged <- List("true", "false"))
      withClue(s"$view, $triaged: ") {
        val search = whole(fields.VIEW -> view, fields.TRIAGED -> triaged)
        search.fields shouldBe List(fields.VIEW -> view, fields.TRIAGED -> triaged)
        search.scope shouldBe parse(view, fields.TRIAGED -> triaged).value
      }
    whole(ofBrowse, fields.TRIAGED -> "TRUE").fields should contain(fields.TRIAGED -> "true")
    whole(ofBrowse, fields.TRIAGED -> "TRUE").scope shouldBe browse(fields.TRIAGED -> "true").value

    for (value <- List("maybe", "1", "")) withClue(s"'$value': ") {
      refused(ofBrowse, fields.TRIAGED -> value)(fields.TRIAGED)
      refused(fields.VIEW -> Const.Search.View.TRASHBIN, fields.TRIAGED -> value)(fields.TRIAGED)
    }

    for (value <- List[ujson.Value]("true", "false", "maybe", ujson.Num(1))) withClue(s"$value: ") {
      val search = whole(ofTriage, fields.TRIAGED -> value)
      search.fields shouldBe List(fields.VIEW -> Const.Search.View.TRIAGE)
      search.scope shouldBe parse(Const.Search.View.TRIAGE).value
    }
  }

  test("A whole-search form passes Exclusion IDs to the query while leaving its filters and scope intact") {

    /**
     * Setup:
     *
     * Forms of a folder in Browse with no Exclusion, with several, and with ones that are no ID.
     *
     * Assertions:
     *
     * The Exclusions are the IDs given, separated by commas, each once. The search's query excludes them as well as applying its
     * filters. They are not filters, and the scope, from which a paged search is built, holds none.
     *
     * Edge cases:
     *
     * An absent field, an empty one and one of commas alone exclude nothing, and white space around an ID is ignored. An
     * upper-case ID is lowercased, as IDs are stored: kept as sent, it would exclude nothing. One Exclusion that is not a UUID
     * has the form refused, naming the field: if it were dropped, the op would take that asset.
     */
    val (one, another) = (UUID.randomUUID.toString, UUID.randomUUID.toString)
    val inTrips = fields.FOLDER_ID -> ujson.Str("trips")

    val search = whole(ofBrowse, inTrips, Api.Field.EXCEPT_IDS -> s"$one, $another,,$one")
    search.exceptIds shouldBe Set(one, another)
    search.query.exceptIds shouldBe Set(one, another)
    search.query.folderIds shouldBe Set("trips")
    search.fields shouldBe List(fields.VIEW -> Const.Search.View.DEFAULT, fields.FOLDER_ID -> "trips")
    search.scope shouldBe browse(fields.FOLDER_ID -> "trips").value
    search.scope.query.exceptIds shouldBe empty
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

  test("A whole-search form rejects People, Locations, and Field values parameters without IDs") {

    /**
     * Setup:
     *
     * Forms of a folder in Browse with a people, a Locations or a Field values parameter that is empty or of commas alone, and
     * the same parameters as the results read them.
     *
     * Assertions:
     *
     * Each is refused, naming the parameter, though the results ignore it: with a person lost on the way, the op would take every
     * asset of the folder.
     *
     * Edge cases:
     *
     * An empty segment beside an ID is ignored, as in the results.
     */
    val inTrips = fields.FOLDER_ID -> ujson.Str("trips")
    for (
      name <- List(fields.PERSON_ID, fields.LOCATION_ID, fields.FIELD_VALUES);
      none <- List("", ",", ",,")
    ) withClue(s"$name='$none': ") {
      refused(ofBrowse, inTrips, name -> none)(name)
      browse(fields.FOLDER_ID -> "trips", name -> none).value.query shouldBe browse(fields.FOLDER_ID -> "trips").value.query
    }

    whole(ofBrowse, fields.PERSON_ID -> ",alice,").query.personIds shouldBe Set("alice")
    whole(ofBrowse, fields.LOCATION_ID -> "lisbon,").query.locationIds shouldBe Set("lisbon")
  }

  test("A whole-search form rejects non-text values and invalid searches") {

    /**
     * Setup:
     *
     * Forms with a number, a list, an object, a boolean or nothing in place of the text of a filter, of the view, of the triage
     * filter or of the Exclusions, and forms whose search the results refuse.
     *
     * Assertions:
     *
     * A non-text value is refused naming its field, the Exclusions included: if they were read as none, the op would take those
     * assets. A form whose search is refused is refused with the same message.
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

  test("A whole-search purge requires both confirmation fields and preserves the recycle time to the microsecond") {

    /**
     * Setup:
     *
     * The fields in which a purge's dialog records what it counted: for a latest recycle time with microseconds, for one on the
     * full minute, and for a Trash with none. Then forms with either field left out, malformed or not text.
     *
     * Assertions:
     *
     * Each is read back as it was written, its time to the microsecond. Every other form is refused naming the field: a purge
     * with no bound would take what was not confirmed.
     *
     * Edge cases:
     *
     * A digest in upper case or a character short is malformed, and so is a time with an offset or in a year past 9999, which a
     * database may not take.
     */
    def form(bound: PurgeBound): Map[String, ujson.Value] =
      BatchOpForm.fieldsOf(bound).map((name, value) => name -> ujson.Str(value)).toMap

    val digest = Sha256.hex("an ID".getBytes)
    val bounds = List(
      LocalDateTime.of(2026, 12, 11, 10, 9, 8, 123456000),
      LocalDateTime.of(2026, 12, 11, 10, 9),
      LocalDateTime.of(1970, 1, 1, 0, 0)
    ).map(PurgeBound(digest, _))
    for (bound <- bounds) withClue(s"$bound: ")(BatchOpForm.purgeBound(ujson.Obj.from(form(bound))) shouldBe bound)

    val written = form(bounds.head)
    def refusedFor(name: String, form: Map[String, ujson.Value]): Assertion =
      intercept[ValidationException](BatchOpForm.purgeBound(ujson.Obj.from(form))).message should include(name)
    written.keySet shouldBe Set(Api.Field.CONFIRMED_DIGEST, Api.Field.RECYCLED_UP_TO)
    val malformed = List[ujson.Value](
      "",
      "soon",
      digest.toUpperCase,
      digest.dropRight(1),
      "2026-12-11T10:09:08Z",
      "+10000-01-01T00:00",
      "-0001-01-01T00:00",
      5,
      ujson.Null)
    for (name <- written.keys) {
      refusedFor(name, written - name)
      for (value <- malformed) withClue(s"$name=$value: ")(refusedFor(name, written + (name -> value)))
    }
  }

  test("A Date Taken form requires a real day and keeps an unknown time apart from midnight") {

    /**
     * Setup:
     *
     * Forms of a date with a time, with none and with a blank one. Then forms whose date or time is missing, malformed, out of
     * range or not text.
     *
     * Assertions:
     *
     * The date and time are read as entered. A missing or blank time gives midnight, marked as a date alone. Every other form is
     * refused with an error under each field that is wrong, and under no other.
     *
     * Edge cases:
     *
     * An entered 00:00 is a known time. The years 1 and 9999 and a leap day are accepted. The year 0, a year of five digits, a
     * day the month lacks, a time with seconds and 24:00 are refused.
     */
    import Api.Field.{ TAKEN_DATE, TAKEN_TIME }
    import CaptureDateSource.{ Manual, ManualDateOnly }
    def form(date: Option[ujson.Value], time: Option[ujson.Value]): ujson.Obj =
      ujson.Obj.from(date.map(TAKEN_DATE -> _) ++ time.map(TAKEN_TIME -> _))

    val accepted = List[(String, Option[ujson.Value], CaptureDate)](
      ("2024-02-29", Some("23:59"), CaptureDate(LocalDateTime.of(2024, 2, 29, 23, 59), Manual)),
      ("2024-06-01", Some("00:00"), CaptureDate(LocalDateTime.of(2024, 6, 1, 0, 0), Manual)),
      ("2024-06-01", Some(""), CaptureDate(LocalDateTime.of(2024, 6, 1, 0, 0), ManualDateOnly)),
      ("2024-06-01", Some(" "), CaptureDate(LocalDateTime.of(2024, 6, 1, 0, 0), ManualDateOnly)),
      ("0001-01-01", None, CaptureDate(LocalDateTime.of(1, 1, 1, 0, 0), ManualDateOnly)),
      ("9999-12-31", Some("23:59"), CaptureDate(LocalDateTime.of(9999, 12, 31, 23, 59), Manual))
    )
    for ((date, time, expected) <- accepted) withClue(s"$date, $time: ") {
      DateTakenForm.takenIn(form(Some(date), time)) shouldBe expected
    }

    def fieldsRefused(date: Option[ujson.Value], time: Option[ujson.Value]): Set[String] =
      intercept[ValidationException](DateTakenForm.takenIn(form(date, time))).errors.keySet.toSet

    val badDates = None :: List[ujson.Value](
      "",
      " ",
      "soon",
      "2023-02-30",
      "2023-02-29",
      "2024-13-01",
      "0000-01-01",
      "-0001-01-01",
      "10000-01-01",
      "+10000-01-01",
      "24-06-01",
      "2024-6-1",
      "2024-06-01T10:00",
      20240601,
      ujson.Null
    ).map(Some(_))
    val badTimes = List[ujson.Value]("noon", "24:00", "23:60", "9:05", "10:09:08", "10:09Z", 10, ujson.Null).map(Some(_))
    for (date <- badDates) withClue(s"$date: ")(fieldsRefused(date, Some("10:09")) shouldBe Set(TAKEN_DATE))
    for (time <- badTimes) withClue(s"$time: ")(fieldsRefused(Some("2024-06-01"), time) shouldBe Set(TAKEN_TIME))
    fieldsRefused(None, Some("noon")) shouldBe Set(TAKEN_DATE, TAKEN_TIME)
  }
}
