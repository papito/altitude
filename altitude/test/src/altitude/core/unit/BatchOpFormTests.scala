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
import altitude.core.models.PurgeBound
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.SearchRequestParser.Scope
import altitude.core.unit.SearchRequestParserTests.parse
import altitude.core.util.BatchOp
import altitude.core.util.SearchQuery
import altitude.core.util.Sha256

/** What the form of a Batch op acts on, as `BatchOpForm` reads it: a whole search, or picked assets in its place */
@DoNotDiscover class BatchOpFormTests extends funsuite.AnyFunSuite {

  private val fields = Api.Field.Search

  private def browse(params: (String, String)*): Either[String, Scope] = parse(Const.Search.View.DEFAULT, params*)

  // The view a form names, as every form must
  private val ofBrowse: (String, ujson.Value) = fields.VIEW -> Const.Search.View.DEFAULT
  private val ofTriage: (String, ujson.Value) = fields.VIEW -> Const.Search.View.TRIAGE
  private val ofTrash: (String, ujson.Value) = fields.VIEW -> Const.Search.View.TRASHBIN

  /** A form's fields as a Batch op on a whole search is sent them: one that acts in the view the form names */
  private def whole(form: (String, ujson.Value)*): WholeSearch =
    BatchOpForm.wholeSearch(ujson.Obj.from(form), if (form.contains(ofTrash)) BatchOp.Restore else BatchOp.Move)

  /** That a form is refused, its message or its field's error holding `why` */
  private def refused(form: (String, ujson.Value)*)(why: String): Assertion = {
    val refusal = intercept[ValidationException](whole(form*))
    s"${refusal.message} ${refusal.errors.mkString(" ")}" should include(why)
  }

  private def ids(count: Int): String = (1 to count).map(n => s"id-$n").mkString(",")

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
      intercept[ValidationException](BatchOpForm.wholeSearch(form, op)).message should startWith(s"${fields.VIEW} must be one of")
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
      BatchOpForm.wholeSearch(form, op).query.folderIds shouldBe Set("trips")

      for (ids <- List[ujson.Value](picked, "", ujson.Arr(picked), ujson.Null); search <- List(form, ujson.Obj()))
        withClue(s"$ids beside $search: ") {
          search(Api.Field.ASSET_IDS) = ids
          intercept[ValidationException](BatchOpForm.wholeSearch(search, op)).message should startWith(
            s"${Api.Field.ASSET_IDS} and a search")
        }
    }
  }

  test("Picked assets stand in place of a whole search by their field alone, and are refused beside anything of one") {

    /**
     * Setup:
     *
     * For each op that takes picked assets in place of a search (a move, a purge, a restore and the two adds), a form with
     * `assetIds`, its field holding an ID, nothing, a list and a null; the same forms with one thing of a search at a time: each
     * parameter but the layout, the Exclusions and the target, with a value and empty; and forms with no `assetIds`.
     *
     * Assertions:
     *
     * The form names picked assets whatever its field holds, so what is wrong with the list is told by whoever reads it. Beside
     * anything of a search it is refused, saying that both were sent.
     *
     * Edge cases:
     *
     * A move's form of picked assets names its folder as its form of a search does, by the target, and an add's has a field with
     * the name of a filter, its album or its Location. A move's and the Location dialog's have the `triaged` they were opened
     * with too, and a move's the `view`, which a folder made with the move is of. Each is taken in its own op's form alone: a
     * `folderId` beside picked assets is a search's, a move's included, and so is the `view` in any form but a move's. What
     * narrows no search (the sort, the layout) is passed over, as the reader of a whole search passes over it. A form with no
     * `assetIds` names none, with a search, with an op's own fields alone or with nothing, and is read as a search. The last two
     * are refused as one, but for a move's own fields where their `view` is one of a search's.
     */
    val picked = UUID.randomUUID.toString
    val ofSearch = Api.Field.EXCEPT_IDS :: Api.Field.TARGET_ID ::
      SearchRequestParser.Params().productElementNames.filterNot(_ == fields.LAYOUT).toList
    (ofSearch should contain).allOf(fields.VIEW, fields.FOLDER_ID, fields.ALBUM_ID, fields.LOCATION_ID, fields.TRIAGED)
    val ownFields = Map(
      BatchOp.Move -> Set(Api.Field.TARGET_ID, fields.VIEW, fields.TRIAGED),
      BatchOp.Purge -> Set.empty[String],
      BatchOp.Restore -> Set.empty[String],
      BatchOp.AddToAlbum -> Set(Api.Field.Album.ALBUM_ID),
      BatchOp.AddToLocation -> Set(Api.Field.Location.LOCATION_ID, fields.TRIAGED)
    )

    for ((op, own) <- ownFields) withClue(s"$op: ") {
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
        intercept[ValidationException](BatchOpForm.wholeSearch(neither, op)).message should startWith(fields.VIEW)
      }
    }

    whole(ofBrowse, Api.Field.TARGET_ID -> picked).filters shouldBe List(fields.VIEW -> Const.Search.View.DEFAULT)
  }

  test("A whole search is refused in a view its op does not act in") {

    /**
     * Setup:
     *
     * A form of each view, read for each Batch op on a whole search.
     *
     * Assertions:
     *
     * A move, a recycle, the adds and the removals are taken in Browse and Triage and refused in the Trash, whose assets are in
     * no album and no Location and leave it by a restore; a restore and a purge are taken in the Trash and refused elsewhere, and
     * a sort in Triage and refused elsewhere. The refusal names the op and the view.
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
      AddToLocation -> Set(DEFAULT, TRIAGE),
      Sort -> Set(TRIAGE)
    )
    taken.keySet shouldBe BatchOp.values.toSet

    for (op <- BatchOp.values; view <- List(DEFAULT, TRIAGE, TRASHBIN)) withClue(s"$op, $view: ") {
      def read = BatchOpForm.wholeSearch(ujson.Obj(fields.VIEW -> view), op)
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

  test("What holds a purge of a whole search to its count is read from its form as the dialog wrote it, and is never optional") {

    /**
     * Setup:
     *
     * The fields a purge's dialog writes of what it counted, for a latest recycle with microseconds, on the full minute, and of a
     * Trash with none; and forms with either field left out, malformed or no text.
     *
     * Assertions:
     *
     * Each is read back as it was written, its time to the microsecond. Every other form is refused naming the field: a purge
     * held to nothing would take what was not confirmed.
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
}
