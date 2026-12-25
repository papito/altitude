package altitude.core.routes

import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.models.Feature
import altitude.core.util.BoundingBox
import altitude.core.util.DateRange
import altitude.core.util.PeopleMatch
import altitude.core.util.SearchQuery
import altitude.core.util.SearchText
import altitude.core.util.TriageSubset

/**
 * Reads a search scope the same way for the grid, the map's cells and bounds and an operation on everything a search matches
 * (`BatchOpForm.wholeSearch`); each caller owns its presentation and paging.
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

  /** The most people, and the most Locations, one search names. `Const.search.maxIds` of static/js/constants.js is a copy */
  val MAX_IDS = 10

  /**
   * A search's parameters as the request spells them, each field under the name the request gives it and in the order of the
   * bookmarkable URL. [[paramsNamedBy]] builds one from a request.
   */
  case class Params(
      view: String = Const.Search.View.DEFAULT,
      folderId: Option[String] = None,
      personId: Option[String] = None,
      albumId: Option[String] = None,
      locationId: Option[String] = None,
      peopleMatch: Option[String] = None,
      takenFrom: Option[String] = None,
      takenTo: Option[String] = None,
      importedFrom: Option[String] = None,
      importedTo: Option[String] = None,
      subset: Option[String] = None,
      bbox: Option[String] = None,
      triaged: Option[Boolean] = None,
      q: Option[String] = None,
      describe: Option[String] = None):

    /** The view and the parameters given, by name: what a URL or a dialog's hidden fields hand on, to name the same search */
    def asSpelled: Seq[(String, String)] =
      productElementNames
        .zip(productIterator)
        .collect {
          case (name, Some(value)) => name -> value.toString
          case (name, value: String) => name -> value
        }
        .toSeq

  /**
   * What a request's parameters parse to. `query` holds the filters, with no page, sort or grouping. The people and the Locations
   * are in request order, each once, where the query has them as sets. `description` stands beside the filters it ranks within:
   * it is no part of the query.
   */
  case class Scope(
      request: Params,
      query: SearchQuery,
      description: Option[String],
      personIds: List[String],
      locationIds: List[String])

  /**
   * Every search parameter, under the name a request spells it with, and the field of [[Params]] it sets: the one list of what a
   * search's results, the map, the panel's form and an operation on a whole search read. A request's other parameters (sort,
   * grouping, layout, paging) narrow nothing and are not among them. The names are spelled out because `RouteTableTests` reads
   * the routes' ID fields off them, and an alias with the same name as another object's could resolve to that one.
   */
  private val searchParameters: Seq[(String, (Params, String) => Either[String, Params])] = Seq(
    Api.Field.Search.VIEW -> ((search, value) => Right(search.copy(view = value))),
    Api.Field.Search.FOLDER_ID -> ((search, value) => Right(search.copy(folderId = Some(value)))),
    Api.Field.Search.PERSON_ID -> ((search, value) => Right(search.copy(personId = Some(value)))),
    Api.Field.Search.ALBUM_ID -> ((search, value) => Right(search.copy(albumId = Some(value)))),
    Api.Field.Search.LOCATION_ID -> ((search, value) => Right(search.copy(locationId = Some(value)))),
    Api.Field.Search.PEOPLE_MATCH -> ((search, value) => Right(search.copy(peopleMatch = Some(value)))),
    Api.Field.Search.TAKEN_FROM -> ((search, value) => Right(search.copy(takenFrom = Some(value)))),
    Api.Field.Search.TAKEN_TO -> ((search, value) => Right(search.copy(takenTo = Some(value)))),
    Api.Field.Search.IMPORTED_FROM -> ((search, value) => Right(search.copy(importedFrom = Some(value)))),
    Api.Field.Search.IMPORTED_TO -> ((search, value) => Right(search.copy(importedTo = Some(value)))),
    Api.Field.Search.SUBSET -> ((search, value) => Right(search.copy(subset = Some(value)))),
    Api.Field.Search.BBOX -> ((search, value) => Right(search.copy(bbox = Some(value)))),
    Api.Field.Search.TRIAGED -> (
      (search, value) =>
        value.toBooleanOption
          .map(triaged => search.copy(triaged = Some(triaged)))
          .toRight(s"${Api.Field.Search.TRIAGED} must be true or false")),
    Api.Field.Search.QUERY_TEXT -> ((search, value) => Right(search.copy(q = Some(value)))),
    Api.Field.Search.DESCRIBE -> ((search, value) => Right(search.copy(describe = Some(value))))
  )

  val parameterNames: Seq[String] = searchParameters.map((name, _) => name)

  /**
   * The search a request names, `valueOf` answering the text the request gives under a parameter's name. A parameter it does not
   * give keeps its default. The one refusal is of a `triaged` that is neither true nor false.
   */
  def paramsNamedBy(valueOf: String => Option[String]): Either[String, Params] =
    searchParameters.foldLeft[Either[String, Params]](Right(Params())) {
      case (read, (name, set)) => read.flatMap(search => valueOf(name).fold(Right(search))(set(search, _)))
    }

  /** The Features that a search names something of. One that the Library has off is refused by each route, never widened */
  def featuresOf(request: Params): Set[Feature] =
    val named = List(
      request.folderId -> Feature.Folders,
      request.personId -> Feature.People,
      request.albumId -> Feature.Albums,
      request.locationId -> Feature.Locations
    ).collect { case (Some(_), feature) => feature }
    val ofTriage = Option.when(request.view == Const.Search.View.TRIAGE || request.subset.isDefined)(Feature.Triage)
    named.toSet ++ ofTriage ++ request.subset.flatMap(TriageSubset.fromApiValue).flatMap(_.feature)

  /** `layout` is the layout the search is shown in, handed in by a route that has one: a description refuses the map layout */
  def parse(request: Params, layout: Option[String] = None): Either[String, Scope] =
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

    val description = request.describe.map(descriptionOf(request, layout, _)) match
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
      DateRange.parse(Api.Field.Search.TAKEN_FROM, request.takenFrom, Api.Field.Search.TAKEN_TO, request.takenTo) match
        case Left(message) => return Left(message)
        case Right(range) => range
    val importedRange =
      DateRange.parse(
        Api.Field.Search.IMPORTED_FROM,
        request.importedFrom,
        Api.Field.Search.IMPORTED_TO,
        request.importedTo) match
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
        request = request,
        query = new SearchQuery(
          params = params,
          text = text,
          folderIds = request.folderId.toSet,
          personIds = personIds.toSet,
          peopleMatch = matched,
          albumIds = request.albumId.toSet,
          locationIds = locationIds.toSet,
          takenRange = takenRange,
          importedRange = importedRange,
          bbox = box,
          subset = triageSubset
        ),
        description = description,
        personIds = personIds,
        locationIds = locationIds
      ))

  /**
   * The stripped description, or a 400's message; its length is counted in UTF-16 units, as a form counts it. Beside a
   * description a search takes its filters and the grid layout, and any other parameter is refused by name. What is taken is what
   * `notTaken` clears below, so a new `Params` field is refused beside a description until it is cleared there too. The refusal
   * takes the names off `Params`: an ID's `Api.Field` named here would be counted by `RouteTableTests` as a body field of every
   * route that calls [[parse]].
   */
  private def descriptionOf(request: Params, layout: Option[String], written: String): Either[String, String] =
    val description = written.strip
    if description.isEmpty then return Left("A description cannot be blank")
    if description.length > Const.Search.MAX_DESCRIPTION_LENGTH then
      return Left(s"A description has at most ${Const.Search.MAX_DESCRIPTION_LENGTH} characters")

    if request.view == Const.Search.View.TRASHBIN then return Left("A description does not search the trash")

    // Every parameter is a `Params` field named as the request spells it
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
      describe = None
    )
    val refused = notTaken.productElementNames.zip(notTaken.productIterator).collect { case (name, Some(_)) => name }.toList ++
      layout.filter(_ == Const.Search.Layout.MAP).map(layout => s"${Api.Field.Search.LAYOUT}=$layout")
    Either.cond(refused.isEmpty, description, s"A description takes no ${refused.mkString(", ")}")

  /** An empty segment is no ID, as the browser's store reads it (`idsOf` in js/stores/search-params.js) */
  private[routes] def idsOf(value: Option[String]): List[String] =
    value.toList.flatMap(_.split(",")).filter(_.nonEmpty).distinct
