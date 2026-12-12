package altitude.core.routes

import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField

import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.ValidationException
import altitude.core.util.BatchOp
import altitude.core.util.BoundingBox
import altitude.core.util.DateRange
import altitude.core.util.PeopleMatch
import altitude.core.util.SearchCursor
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SearchText
import altitude.core.util.TriageSubset

/**
 * Reads a search scope the same way for the grid, the map's cells and bounds and an operation on everything a search matches
 * ([[wholeSearch]]); each caller owns its presentation and paging.
 *
 * `q` is Search text only when it has a usable term: text that parses to nothing (blank, a lone `-`, a dangling `OR`) is no text,
 * for the filter and the default sort alike. The repository view holds the sorted assets and `triaged=true` adds the triaged
 * ones; in the trash `triaged` tells the assets recycled from Triage from the rest. `subset` narrows any view to one of the
 * Triage summary's counts, though only Triage offers it.
 *
 * Search text, a date range and several people or Locations never search the trash. What only the advanced search panel combines
 * (a date range, several people or Locations, or more than one of the text, a folder, a person and a Location) replaces the album
 * and the subset, so it is refused beside either. An ID that names nothing matches nothing.
 *
 * A description (`describe`) ranks by likeness the still images its other filters match, in the repository or the Triage view.
 */
object SearchRequestParser:

  /** The most people, and the most Locations, one search names */
  val MAX_IDS = 10

  /**
   * A search's parameters as the request spells them. A route builds one by name and hands it on whole, so no two parameters can
   * change places on the way.
   */
  case class Params(
      view: String = Const.Search.View.DEFAULT,
      q: Option[String] = None,
      folderId: Option[String] = None,
      personId: Option[String] = None,
      albumId: Option[String] = None,
      locationId: Option[String] = None,
      peopleMatch: Option[String] = None,
      takenFrom: Option[String] = None,
      takenTo: Option[String] = None,
      importedFrom: Option[String] = None,
      importedTo: Option[String] = None,
      bbox: Option[String] = None,
      triaged: Option[Boolean] = None,
      subset: Option[String] = None,
      describe: Option[String] = None,
      // Handed on by a route that takes a description, which refuses the map layout
      layout: Option[String] = None)

  /**
   * The people and the Locations are in request order, each once. `description` stands beside the filters it ranks within: it is
   * no part of the query the scope builds.
   */
  case class Scope(
      params: Map[String, Any],
      text: Option[String],
      folderIds: Set[String],
      personIds: List[String],
      albumIds: Set[String],
      locationIds: List[String],
      bbox: Option[BoundingBox],
      subset: Option[TriageSubset],
      peopleMatch: PeopleMatch = PeopleMatch.All,
      takenRange: Option[DateRange] = None,
      importedRange: Option[DateRange] = None,
      description: Option[String] = None):
    def query(
        rpp: Int = 0,
        searchSort: List[SearchSort] = Nil,
        grouping: Option[SearchGrouping] = None,
        cursor: Option[SearchCursor] = None): SearchQuery =
      new SearchQuery(
        params = params,
        text = text,
        folderIds = folderIds,
        personIds = personIds.toSet,
        peopleMatch = peopleMatch,
        albumIds = albumIds,
        locationIds = locationIds.toSet,
        takenRange = takenRange,
        importedRange = importedRange,
        bbox = bbox,
        subset = subset,
        rpp = rpp,
        searchSort = searchSort,
        grouping = grouping,
        cursor = cursor
      )

  /**
   * A whole search, as a request of an operation on everything it matches names it.
   *
   * `filters` are those of [[wholeSearchFilters]] the request gave, in that list's order and as it spelled them: a dialog writes
   * them back as its hidden fields, so its submit names the same search. `exceptIds` are the Exclusions given, whether the search
   * matches them or not. The `scope` is what the filters parse to; its description stands beside the query, for the operation to
   * refuse, or before it a route that counts the search ([[refuseDescription]]).
   */
  case class WholeSearch(filters: Seq[(String, String)], exceptIds: Set[String], scope: Scope):

    /**
     * What the operation acts on and its dialog counts: everything the filters match but the Exclusions. They enter a query here
     * alone, so no paged search, which is built from a scope, leaves one out of its results.
     */
    def query: SearchQuery = scope.query().withExceptIds(exceptIds)

    /**
     * Refuses a description in the words the operation does (`LibraryService.onMatching`). A count knows nothing of one, so a
     * route that states how many assets the search matches calls this first.
     */
    def refuseDescription(): Unit =
      if scope.description.isDefined then throw IllegalOperationException(Const.Msg.Err.WHOLE_SEARCH_DESCRIBED)

    /** Whether the search can match a triaged asset: one of Triage does, and one of Browse with the triaged items shown */
    def reachesTriaged: Boolean = !scope.params.get(FieldConst.Asset.IS_TRIAGED).contains(false)

  /** A whole search and how many assets it matches without its Exclusions, which the dialog of an operation on it states */
  case class CountedSearch(search: WholeSearch, count: Int)

  /** The views a whole search may name: every view the results have */
  private val VIEWS = Set(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN)

  /**
   * The filters of a whole search, each under the name a request spells it with, and the field of the search it sets. What a
   * dialog reads, what it writes back as hidden fields and what its submit reads are this one list. A search's other parameters
   * (sort, grouping, layout, paging) narrow nothing and are none of them, so every [[Params]] field but the layout is here
   * (`SearchRequestParserTests` fails without one). The names are spelled out because `RouteTableTests` reads the routes' ID
   * fields off them, and an alias named as another object's is could resolve to that one.
   */
  private val wholeSearchFilters: Seq[(String, (Params, String) => Params)] = Seq(
    Api.Field.Search.VIEW -> ((search, value) => search.copy(view = value)),
    Api.Field.Search.QUERY_TEXT -> ((search, value) => search.copy(q = Some(value))),
    Api.Field.Search.FOLDER_ID -> ((search, value) => search.copy(folderId = Some(value))),
    Api.Field.Search.PERSON_ID -> ((search, value) => search.copy(personId = Some(value))),
    Api.Field.Search.ALBUM_ID -> ((search, value) => search.copy(albumId = Some(value))),
    Api.Field.Search.LOCATION_ID -> ((search, value) => search.copy(locationId = Some(value))),
    Api.Field.Search.PEOPLE_MATCH -> ((search, value) => search.copy(peopleMatch = Some(value))),
    Api.Field.Search.TAKEN_FROM -> ((search, value) => search.copy(takenFrom = Some(value))),
    Api.Field.Search.TAKEN_TO -> ((search, value) => search.copy(takenTo = Some(value))),
    Api.Field.Search.IMPORTED_FROM -> ((search, value) => search.copy(importedFrom = Some(value))),
    Api.Field.Search.IMPORTED_TO -> ((search, value) => search.copy(importedTo = Some(value))),
    Api.Field.Search.BBOX -> ((search, value) => search.copy(bbox = Some(value))),
    Api.Field.Search.TRIAGED -> ((search, value) => search.copy(triaged = Some(triagedOf(value)))),
    Api.Field.Search.SUBSET -> ((search, value) => search.copy(subset = Some(value))),
    Api.Field.Search.DESCRIBE -> ((search, value) => search.copy(describe = Some(value)))
  )

  /**
   * The whole search a form's fields name for `op`, with its Exclusions; any field that is neither is ignored, so a client sends
   * its search parameters as they are, but for picked assets (`Api.Field.ASSET_IDS`), which are refused. The form must name one
   * of the [[VIEWS]], whatever the op. `triaged` is none of the filters in Triage, where every asset is triaged and [[parse]]
   * refuses `triaged=false`.
   *
   * Picked assets, whatever the field holds, a value that is no text, an Exclusion that is no UUID and a search the results
   * refuse are a `ValidationException`. So are three things the results take: no view or an unknown one, which they read as the
   * repository's, a view that holds no asset the op takes (`BatchOp.actsIn`), and a `personId` or `locationId` of no ID, which
   * they read as none. Nothing malformed is passed over, since a search read without its view, its filter or its Exclusion is one
   * of more assets, and so is one read in place of the assets picked.
   */
  def wholeSearch(form: ujson.Obj, op: BatchOp): WholeSearch =
    if form.value.contains(Api.Field.ASSET_IDS) then throw pickedBesideASearch

    // A form sends every field as text; anything else is no dialog's
    def textOf(name: String): Option[String] =
      form.value.get(name).map(_.strOpt.getOrElse(throw ValidationException(s"$name must be text")))

    val view = textOf(Api.Field.Search.VIEW)
      .filter(VIEWS.contains)
      .getOrElse(throw ValidationException(s"${Api.Field.Search.VIEW} must be one of ${VIEWS.mkString(", ")}"))

    if !op.actsIn(view) then throw ValidationException(s"${op.apiValue} takes no asset of the $view view")

    val named = wholeSearchFilters
      .filterNot((name, _) => name == Api.Field.Search.TRIAGED && view == Const.Search.View.TRIAGE)
      .flatMap((name, set) => textOf(name).map(value => (name, value, set)))
    val params = named.foldLeft(Params(view = view)) { case (search, (_, value, set)) => set(search, value) }
    List(Api.Field.Search.PERSON_ID -> params.personId, Api.Field.Search.LOCATION_ID -> params.locationId).foreach {
      (name, ids) => if ids.isDefined && idsOf(ids).isEmpty then throw ValidationException(s"$name must name an ID")
    }

    WholeSearch(
      filters = named.map((name, value, _) => name -> value),
      exceptIds = textOf(Api.Field.EXCEPT_IDS).map(BaseController.uuidsIn(_, Api.Field.EXCEPT_IDS)).getOrElse(Set.empty),
      scope = parse(params).fold(message => throw ValidationException(message), identity)
    )

  /**
   * Whether a form names picked assets (`Api.Field.ASSET_IDS`) in place of a whole search. The one op whose dialog and submit
   * take either, a purge, asks this before it reads anything else, and then reads the IDs or the [[wholeSearch]].
   *
   * The field tells by being there, whatever it holds, so an empty or a malformed list is refused as a list and never read as a
   * search, which would take assets nobody picked. Beside it anything of a search, a filter or the Exclusions, whatever that
   * holds, is a `ValidationException`: no form sends both, and neither can be passed over.
   */
  def namesPickedAssets(form: ujson.Obj): Boolean =
    val picked = form.value.contains(Api.Field.ASSET_IDS)
    val ofSearch = Api.Field.EXCEPT_IDS +: wholeSearchFilters.map((name, _) => name)
    if picked && ofSearch.exists(form.value.contains) then throw pickedBesideASearch
    picked

  private def pickedBesideASearch: ValidationException =
    ValidationException(s"${Api.Field.ASSET_IDS} and a search cannot be sent together")

  /** As the results' route reads it (cask's `Boolean` parameter), which refuses anything else too */
  private def triagedOf(value: String): Boolean =
    value.toBooleanOption.getOrElse(throw ValidationException(s"${Api.Field.Search.TRIAGED} must be true or false"))

  def parse(request: Params): Either[String, Scope] =
    val view = request.view
    val triaged = request.triaged
    if view == Const.Search.View.TRIAGE && triaged.contains(false) then
      return Left(s"The ${Const.Search.View.TRIAGE} view holds only triaged assets")

    val params: Map[String, Any] = view match
      case Const.Search.View.TRIAGE => SearchQuery.TRIAGE_VIEW
      case Const.Search.View.TRASHBIN =>
        Map(FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> false) ++
          triaged.map(FieldConst.Asset.IS_TRIAGED -> _)
      case _ => SearchQuery.repositoryView(withTriaged = triaged.contains(true))

    val description = request.describe.map(descriptionOf(request, _)) match
      case Some(Left(message)) => return Left(message)
      case Some(Right(description)) => Some(description)
      case None => None

    val text = request.q.filter(SearchText.parse(_).isDefined)
    val isTrash = view == Const.Search.View.TRASHBIN
    if text.isDefined && isTrash then return Left("Search text does not search the trash")

    val personIds = idsOf(request.personId)
    val locationIds = idsOf(request.locationId)
    if personIds.size > MAX_IDS then return Left(s"A search names at most $MAX_IDS people")
    if locationIds.size > MAX_IDS then return Left(s"A search names at most $MAX_IDS Locations")
    val names = personIds.size > 1 || locationIds.size > 1
    if isTrash && names then return Left("Several people or Locations do not search the trash")

    val matched = request.peopleMatch.map(PeopleMatch.fromApiValue) match
      case None => PeopleMatch.All
      case Some(None) => return Left(s"Unknown ${Api.Field.Search.PEOPLE_MATCH} value")
      case Some(Some(found)) => found

    val takenRange =
      rangeOf(Api.Field.Search.TAKEN_FROM, request.takenFrom, Api.Field.Search.TAKEN_TO, request.takenTo) match
        case Left(message) => return Left(message)
        case Right(range) => range
    val importedRange =
      rangeOf(Api.Field.Search.IMPORTED_FROM, request.importedFrom, Api.Field.Search.IMPORTED_TO, request.importedTo) match
        case Left(message) => return Left(message)
        case Right(range) => range
    val dates = takenRange.isDefined || importedRange.isDefined
    if isTrash && dates then return Left("A date range does not search the trash")

    val box =
      try request.bbox.map(BoundingBox.parse)
      catch case ex: IllegalArgumentException => return Left(s"Invalid bbox: ${ex.getMessage}")

    val triageSubset = request.subset.map(TriageSubset.fromApiValue) match
      case None => None
      case Some(None) => return Left(s"Unknown ${Api.Field.Search.SUBSET} value")
      case Some(found) => found

    // A folder counts whichever it is: the root is told apart where a repository is at hand
    // (`SearchResultsController.isFiltered`)
    val places = Seq(text.isDefined, request.folderId.isDefined, personIds.nonEmpty, locationIds.nonEmpty).count(identity)
    if (dates || names || places > 1) && (request.albumId.isDefined || triageSubset.isDefined) then
      return Left("A search by several filters takes no album and no subset")

    Right(
      Scope(
        params = params,
        text = text,
        folderIds = request.folderId.toSet,
        personIds = personIds,
        albumIds = request.albumId.toSet,
        locationIds = locationIds,
        bbox = box,
        subset = triageSubset,
        peopleMatch = matched,
        takenRange = takenRange,
        importedRange = importedRange,
        description = description
      ))

  /**
   * The stripped description, or a 400's message; its length is counted in UTF-16 units, as a form counts it. Beside a
   * description a search takes its filters and the grid layout, and any other parameter is refused by name. What is taken is what
   * `notTaken` clears below, so a new `Params` field is refused beside a description until it is cleared there too.
   */
  private def descriptionOf(request: Params, written: String): Either[String, String] =
    val description = written.strip
    if description.isEmpty then return Left("A description cannot be blank")
    if description.length > Const.Search.MAX_DESCRIPTION_LENGTH then
      return Left(s"A description has at most ${Const.Search.MAX_DESCRIPTION_LENGTH} characters")

    if request.view == Const.Search.View.TRASHBIN then return Left("A description does not search the trash")

    // Every parameter is a `Params` field named as the request spells it. The layout is always handed in; only the map is refused
    val notTaken = request.copy(
      q = None,
      folderId = None,
      personId = None,
      locationId = None,
      peopleMatch = None,
      takenFrom = None,
      takenTo = None,
      importedFrom = None,
      importedTo = None,
      triaged = None,
      describe = None,
      layout = None
    )
    val refused = notTaken.productElementNames.zip(notTaken.productIterator).collect { case (name, Some(_)) => name }.toList ++
      request.layout.filter(_ == Const.Search.Layout.MAP).map(layout => s"${Api.Field.Search.LAYOUT}=$layout")
    Either.cond(refused.isEmpty, description, s"A description takes no ${refused.mkString(", ")}")

  /** An empty segment is no ID, as the browser's store reads it (`idsOf` in js/stores/search-params.js) */
  private def idsOf(value: Option[String]): List[String] =
    value.toList.flatMap(_.split(",")).filter(_.nonEmpty).distinct

  /**
   * Exactly `2024-06-01`, a day the calendar has. `LocalDate.parse` would also read a longer, signed year (`+10000-01-01`), whose
   * instants SQLite's text does not order with the others.
   */
  private val ISO_DAY = new DateTimeFormatterBuilder()
    .appendValue(ChronoField.YEAR, 4)
    .appendLiteral('-')
    .appendValue(ChronoField.MONTH_OF_YEAR, 2)
    .appendLiteral('-')
    .appendValue(ChronoField.DAY_OF_MONTH, 2)
    .toFormatter
    .withChronology(IsoChronology.INSTANCE)
    .withResolverStyle(ResolverStyle.STRICT)

  /** None when both ends are left out; a bad day or a reversed range is a 400's message naming the parameters */
  private def rangeOf(
      fromName: String,
      from: Option[String],
      toName: String,
      to: Option[String]): Either[String, Option[DateRange]] =
    def day(name: String, value: Option[String]): Either[String, Option[LocalDate]] =
      try Right(value.map(LocalDate.parse(_, ISO_DAY)))
      catch case _: DateTimeParseException => Left(s"$name must be a date, as 2024-06-01")

    for
      first <- day(fromName, from)
      last <- day(toName, to)
      range <-
        try Right(Option.when(first.isDefined || last.isDefined)(DateRange(first, last)))
        catch case ex: IllegalArgumentException => Left(s"Invalid $fromName and $toName: ${ex.getMessage}")
    yield range
