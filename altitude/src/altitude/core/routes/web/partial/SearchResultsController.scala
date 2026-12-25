package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import scala.util.Try

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.QueryTimeoutException
import altitude.core.RequestContext
import altitude.core.SearchCursorException
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Folder
import altitude.core.models.Location
import altitude.core.models.NamedPath
import altitude.core.models.Permission
import altitude.core.models.Person
import altitude.core.models.SearchFilters
import altitude.core.models.UnreadableOriginals
import altitude.core.routes.BaseController
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.decorators.maySeeView
import altitude.core.routes.decorators.requireLogin
import altitude.core.util.GroupBy
import altitude.core.util.GroupedSearchResult
import altitude.core.util.SearchCursor
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchGroupKey
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SortDirection
import altitude.core.util.TriageSubset
import altitude.core.util.Util

class SearchResultsController extends BaseController:
  private val prefix = "htmx/search"

  /** The names of [[htmxSearchResults]]' own parameters, beside a search's: keep them in step with its signature */
  private val OWN_PARAMETERS = Set(
    Api.Field.Search.RESULTS_PER_PAGE,
    Api.Field.Search.SORT,
    Api.Field.Search.LAYOUT,
    Api.Field.Search.IS_CONTINUOUS_SCROLL,
    Api.Field.Search.GROUP_BY,
    Api.Field.Search.GROUP_DIRECTION,
    Api.Field.Search.AFTER
  )

  /**
   * Renders search results as HTML because Asset detail navigates the returned grid. The map layout reads bounds and a count
   * without loading grid rows.
   */
  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId")
  def htmxSearchResults(
      repoId: String,
      rpp: Int = Const.Search.DEFAULT_RPP,
      sort: Option[String] = None,
      layout: String = Const.Search.Layout.GRID,
      isContinuousScroll: Boolean = false,
      groupBy: Option[String] = None,
      groupDirection: Option[String] = None,
      after: Option[String] = None,
      params: cask.QueryParams)(using request: Request): Response[String] =

    // Ignoring a misspelled filter would widen the search
    val unknown = params.value.keySet -- OWN_PARAMETERS -- SearchRequestParser.parameterNames
    if unknown.nonEmpty then
      val names = unknown.toList.sorted.map(Util.printable(_, 64)).mkString(", ")
      logger.warn(s"Refused search results with unknown parameters [$names]")
      return textError(s"Unknown search parameters: $names", 400)

    val contentType = request.exchange.getRequestHeaders.getFirst("Content-Type")
    val accept = request.exchange.getRequestHeaders.getFirst("Accept")

    val isJsonFormat =
      (contentType != null && contentType.contains("application/json")) ||
        (accept != null && accept.contains("application/json"))

    if isJsonFormat then
      return cask.Response(
        ujson.write(ujson.Obj("error" -> "Search results are available as HTML only")),
        400,
        Seq(("Content-Type", "application/json")))

    val scope = searchNamedIn(params, Some(layout)) match
      case Left(refusal) => return refusal
      case Right(scope) => scope
    import scope.request.{ albumId, bbox, folderId, locationId, triaged, view }

    if layout != Const.Search.Layout.GRID && layout != Const.Search.Layout.MAP then return textError("Unknown layout", 400)

    // Without a sort: likeness with a description, whatever else it holds, Relevance with Search text, else newest import first
    def defaultSort: String =
      if scope.description.isDefined then Const.Search.SORT_SIMILARITY
      else if scope.query.text.isDefined then Const.Search.SORT_RELEVANCE
      else s"${Api.Field.SearchSort.BY_ASSET_CREATED_AT}${SortDirection.DESC.id}"
    val effectiveSort = sort.getOrElse(defaultSort)

    val searchSort = parseSort(effectiveSort) match
      case None => return textError("Unknown sort", 400)
      case Some(searchSort) => searchSort

    if searchSort.isRelevance && scope.query.text.isEmpty then
      return textError(
        s"${Api.Field.Search.SORT}=${Const.Search.SORT_RELEVANCE} needs Search text (${Api.Field.Search.QUERY_TEXT})",
        400)
    if searchSort.isSimilarity && scope.description.isEmpty then
      return textError(
        s"${Api.Field.Search.SORT}=${Const.Search.SORT_SIMILARITY} needs a description (${Api.Field.Search.DESCRIBE})",
        400)

    // What the results title names. A filtered search's chips are read for a first page alone, since a continuation renders no
    // title, and an ID that names nothing in the repository matches nothing and has no chip. What any other search names is read
    // by ID on every page, and an ID that is not the repository's is a 404. The page can drop any but a Person, and search on
    // without it ([[scopeGone]])
    val isFilteredSearch = isFiltered(scope)
    val filters = Option.when(isFilteredSearch && !isContinuousScroll)(filtersOf(scope))
    val (person, folderPath, album, location) =
      if isFilteredSearch then (null, Nil, None, None)
      else
        val folderPath =
          try folderPathOf(folderId)
          catch case _: NotFoundException => return scopeGone(Api.Field.Search.FOLDER_ID, Const.Msg.Err.FOLDER_GONE)
        val album =
          try albumId.map(App.altitude.service.album.getById)
          catch case _: NotFoundException => return scopeGone(Api.Field.Search.ALBUM_ID, Const.Msg.Err.ALBUM_GONE)
        val location =
          try locationOf(scope.locationIds.headOption)
          catch case _: NotFoundException => return scopeGone(Api.Field.Search.LOCATION_ID, Const.Msg.Err.LOCATION_GONE)
        val person =
          try personOf(scope.personIds.headOption)
          catch case ex: NotFoundException => return textError(ex.userMessage, 404)
        (person, folderPath, album, location)

    // Of the External folder that the search's folder is in, if any: what names that folder has its icon. On a first page alone, as
    // what the filters name
    val folderStatus = filters
      .fold(folderPath.lastOption.filterNot(_ => isContinuousScroll).flatMap(_.externalFolderId))(
        _.names.folder.flatMap(_.externalFolderId))
      .flatMap(App.altitude.service.externalFolder.statusIfAny)

    // Narrowed results show less than the whole view: anything the results title names, or a map area
    val isNarrowed = filters.isDefined || person != null || folderPath.nonEmpty || album.isDefined || location.isDefined ||
      scope.query.subset.isDefined || scope.query.text.isDefined || scope.query.bbox.isDefined

    // Results that find nothing on the grid say so (the empty state), and offer the same search with the triaged assets shown
    // when it finds something: narrowed Triage results, Browse in a new tab; Browse that hides them, to show them in place. A
    // Guest never sees them, so is offered nothing
    def foundWithTriagedWhenEmpty(total: Int): Boolean =
      val offers = view match
        case Const.Search.View.TRIAGE => isNarrowed
        case Const.Search.View.DEFAULT =>
          !triaged.contains(true) && App.altitude.settings.library.has(Feature.Triage) && maySeeView(view, triaged = Some(true))
        case _ => false
      offers && total == 0 && foundWithTriaged(scope)

    val browserUrl = browserViewUrl(
      scope,
      effectiveSort,
      layout,
      if layout == Const.Search.Layout.MAP then None else groupBy,
      if layout == Const.Search.Layout.MAP then None else groupDirection,
      request
    )

    // The results say which request they answer, since a newer search can be out, or have failed, while they are on show
    val requestQuery = request.exchange.getQueryString

    if layout == Const.Search.Layout.MAP then
      // In map layout `bbox` scopes only the crowded-pin panel (the URL keeps it): the map itself plots the whole search
      val query = scope.query.copy(bbox = None)
      logger.trace(s"MAP QUERY: $query")
      val librarySearch = App.altitude.service.librarySearch
      val (total, bounds) =
        try (librarySearch.cappedCount(query), librarySearch.mapBounds(query))
        catch case _: QueryTimeoutException => return timedOut()
      val settings = App.altitude.settings.server
      return htmlResponse(
        includes.html.search_results(
          total = total,
          totalCap = query.totalCap,
          sort = searchSort,
          grouping = None,
          grid = htmx.html.map_view(bounds, settings.mapTileUrl, settings.mapTileAttribution),
          person = person,
          folderPath = folderPath,
          folderStatus = folderStatus,
          album = album,
          location = location,
          subset = scope.query.subset,
          filters = filters,
          view = view,
          folderId = folderId,
          albumId = albumId,
          locationId = locationId,
          bbox = bbox,
          layout = layout,
          text = scope.query.text,
          isNarrowed = isNarrowed,
          requestQuery = requestQuery
        ),
        "HX-Replace-Url" -> browserUrl
      )

    // Zero is refused too: to a `SearchQuery` it means no page, so a page asked for with it would throw
    if rpp < 1 || rpp > Const.Search.MAX_RPP then
      return textError(s"${Api.Field.Search.RESULTS_PER_PAGE} must be between 1 and ${Const.Search.MAX_RPP}", 400)

    val cursor = parseCursor(after, isContinuousScroll) match
      case Left(message) => return textError(message, 400)
      case Right(cursor) => cursor

    val grouping = parseGrouping(view, groupBy, groupDirection) match
      case Left(message) => return textError(message, 400)
      case Right(grouping) => grouping

    if grouping.isDefined then
      val searchQuery = scope.query.copy(rpp = rpp, searchSort = List(searchSort), grouping = grouping, cursor = cursor)

      logger.trace(s"GROUPED QUERY: ${searchQuery.toString}")

      val results: GroupedSearchResult =
        try
          scope.description match
            case Some(description) => App.altitude.service.search.describeGrouped(description, searchQuery)
            case None => App.altitude.service.librarySearch.searchGrouped(searchQuery)
        catch
          case ex: SearchCursorException => return textError(ex.getMessage, 400)
          case _: QueryTimeoutException => return timedOut()

      val (todos, folderPaths, locations, unreadable, stackSizes) =
        try cellReadsOf(view, results.assets)
        catch case _: QueryTimeoutException => return timedOut()

      // With Curate own alone, a Sequence's Curate counts only the account's own frames, as Curation would show them
      val sequenceIds = results.groups.map(_.key).collect { case SearchGroupKey.Sequence(Some(id), _) => id }.toSet
      val curatable =
        if sequenceIds.isEmpty || !RequestContext.holds(Permission.CurateOwn, Permission.CurateAll) then None
        else App.altitude.service.curation.curatableFrameCounts(sequenceIds)

      if isContinuousScroll then
        // The continuation ran dry: results are live, and the images past the cursor may be gone by now
        if results.isEmpty then return noContentResponse

        return htmlResponse(
          htmx.html.results_grid_grouped(
            results = results,
            isContinuousScroll = true,
            curatable = curatable,
            todos = todos,
            folderPaths = folderPaths,
            locations = locations,
            unreadable = unreadable,
            stackSizes = stackSizes
          ))

      return htmlResponse(
        includes.html.search_results(
          total = results.total.getOrElse(0),
          totalCap = searchQuery.totalCap,
          sort = results.sort,
          grouping = Some(results.grouping),
          grid = htmx.html.results_grid_grouped(
            results = results,
            curatable = curatable,
            todos = todos,
            folderPaths = folderPaths,
            locations = locations,
            unreadable = unreadable,
            stackSizes = stackSizes),
          person = person,
          folderPath = folderPath,
          folderStatus = folderStatus,
          album = album,
          location = location,
          subset = scope.query.subset,
          filters = filters,
          view = view,
          folderId = folderId,
          albumId = albumId,
          locationId = locationId,
          bbox = bbox,
          text = scope.query.text,
          isNarrowed = isNarrowed,
          foundWithTriaged = foundWithTriagedWhenEmpty(results.total.getOrElse(0)),
          requestQuery = requestQuery
        ),
        ("HX-Replace-Url", browserUrl)
      )

    // The similarity order is the Describe search's own ranking, which the query does not name
    val searchQuery =
      scope.query.copy(rpp = rpp, searchSort = if searchSort.isSimilarity then Nil else List(searchSort), cursor = cursor)
    logger.trace(s"${if scope.description.isDefined then "DESCRIBED " else ""}QUERY: ${searchQuery.toString}")
    val results =
      try
        scope.description match
          case Some(description) => App.altitude.service.search.describe(description, searchQuery)
          case None => App.altitude.service.librarySearch.search(searchQuery)
      catch
        case ex: SearchCursorException => return textError(ex.getMessage, 400)
        case _: QueryTimeoutException => return timedOut()

    val (todos, folderPaths, locations, unreadable, stackSizes) =
      try cellReadsOf(view, results.records)
      catch case _: QueryTimeoutException => return timedOut()

    if isContinuousScroll then
      // The continuation ran dry: results are live, and the images past the cursor may be gone by now
      if results.isEmpty then return noContentResponse

      return htmlResponse(
        htmx.html.results_grid(
          results = results,
          isContinuousScroll = true,
          todos = todos,
          folderPaths = folderPaths,
          locations = locations,
          unreadable = unreadable,
          stackSizes = stackSizes))

    htmlResponse(
      includes.html.search_results(
        total = results.total.getOrElse(0),
        // A Describe search's total is exact: its result limit keeps what it ranked at the cap or under
        totalCap = searchQuery.totalCap,
        sort = searchSort,
        grouping = None,
        grid = htmx.html.results_grid(
          isContinuousScroll = false,
          results = results,
          todos = todos,
          folderPaths = folderPaths,
          locations = locations,
          unreadable = unreadable,
          stackSizes = stackSizes),
        person = person,
        folderPath = folderPath,
        folderStatus = folderStatus,
        album = album,
        location = location,
        subset = scope.query.subset,
        filters = filters,
        view = view,
        folderId = folderId,
        albumId = albumId,
        locationId = locationId,
        bbox = bbox,
        text = scope.query.text,
        isNarrowed = isNarrowed,
        foundWithTriaged = foundWithTriagedWhenEmpty(results.total.getOrElse(0)),
        requestQuery = requestQuery
      ),
      ("HX-Replace-Url", browserUrl)
    )

  /**
   * `groupDirection` applies to date grouping alone. Only a frame in triage carries a Sequence, so `sequence` outside the Triage
   * view is no grouping rather than a 400: the client keeps asking for it across a change of view, so a return to Triage groups
   * by Sequence again. Nor does `location` group in a Library with Locations off.
   */
  private def parseGrouping(
      view: String,
      groupBy: Option[String],
      groupDirection: Option[String]): Either[String, Option[SearchGrouping]] =

    if groupBy.isEmpty && groupDirection.isEmpty then return Right(None)

    val by: GroupBy = groupBy.map(GroupBy.fromApiValue) match
      case None => return Left(s"${Api.Field.Search.GROUP_BY} is required")
      case Some(None) => return Left(s"Unknown ${Api.Field.Search.GROUP_BY} value")
      case Some(Some(by)) => by

    val direction: SortDirection = groupDirection.map(parseDirection) match
      case None => SortDirection.DESC
      case Some(None) => return Left(s"${Api.Field.Search.GROUP_DIRECTION} must be asc or desc")
      case Some(Some(_)) if by.dateField.isEmpty =>
        return Left(s"${Api.Field.Search.GROUP_DIRECTION} does not apply to ${by.apiValue}: the order is fixed")
      case Some(Some(direction)) => direction

    val groupsNothing = (by == GroupBy.Sequence && view != Const.Search.View.TRIAGE) ||
      (by == GroupBy.Location && !App.altitude.settings.library.has(Feature.Locations))
    Right(Option.unless(groupsNothing)(SearchGrouping(by, direction)))

  /** `after` is valid only with `isContinuousScroll`; without it the request is for a first page */
  private def parseCursor(after: Option[String], isContinuousScroll: Boolean): Either[String, Option[SearchCursor]] =
    val cursor: Option[SearchCursor] =
      try after.map(SearchCursor.decode)
      catch case ex: SearchCursorException => return Left(ex.getMessage)

    Either.cond(
      cursor.isEmpty || isContinuousScroll,
      cursor,
      s"${Api.Field.Search.AFTER} continues the results: send it with ${Api.Field.Search.IS_CONTINUOUS_SCROLL}")

  private def parseDirection(value: String): Option[SortDirection] =
    SortDirection.values.find(_.toString.equalsIgnoreCase(value))

  /** A sort field with a one-digit direction, e.g. "filename0", or "relevance" or "similarity", which are best match first */
  private def parseSort(sort: String): Option[SearchSort] =
    if sort == Const.Search.SORT_RELEVANCE then return Some(SearchSort.Relevance)
    if sort == Const.Search.SORT_SIMILARITY then return Some(SearchSort.Similarity)

    val field = sort.dropRight(1)
    Try(SortDirection(sort.takeRight(1).toInt)).toOption
      .filter(_ => Const.Search.SORT_FIELDS.contains(field))
      .map(direction => SearchSort(field = field, direction = direction))

  private def cellReadsOf(view: String, assets: List[Asset]) =
    (todosOf(view, assets), folderPathsOf(assets), locationsOf(assets), unreadableOf(assets), stackSizesOf(view, assets))

  /**
   * The Triage to-dos of a page's assets by asset, for its cells' TODO rows: in one read in Triage, and none elsewhere or for a
   * page with no asset. An asset under several groups is asked for once, and each of its cells gets the same row.
   */
  private def todosOf(view: String, assets: List[Asset]): Map[String, Seq[TriageSubset]] =
    if view != Const.Search.View.TRIAGE || assets.isEmpty then Map.empty
    else App.altitude.service.triage.triageTodos(assets.map(_.persistedId).toSet)

  /**
   * The paths of the folders a page's assets are in by folder, for its cells' folder path rows: in one read whatever their
   * number, and none for a page whose assets are all at the top level or in no folder, or with Folders off. They are read in
   * every view, and whether or not the browser shows the field, which the server does not know.
   */
  private def folderPathsOf(assets: List[Asset]): Map[String, NamedPath] =
    val folders = App.altitude.service.folder
    val folderIds = assets.map(_.folderId).toSet.filterNot(id => id.isEmpty || folders.isRootFolder(id))
    if folderIds.isEmpty || !App.altitude.settings.library.has(Feature.Folders) then Map.empty
    else folders.getPaths(folderIds).map((id, path) => id -> NamedPath(id, path.map(_.name)))

  /** The Locations of a page's assets, read whether or not the browser shows the field, which the server does not know */
  private def locationsOf(assets: List[Asset]): Map[String, List[Location]] =
    if !App.altitude.settings.library.has(Feature.Locations) then Map.empty
    else App.altitude.service.location.getLocationsOfAssets(assets.map(_.persistedId).toSet)

  /**
   * The size of the Stack that each of a page's assets is the primary of, for its cells' badge: in one read, and none for the
   * Trash, where no asset hides another. An asset that is shown although a Stack hides it elsewhere has none.
   */
  private def stackSizesOf(view: String, assets: List[Asset]): Map[String, Int] =
    if view == Const.Search.View.TRASHBIN then Map.empty
    else App.altitude.service.stack.sizesOf(assets.filter(_.stackPrimaryId.isEmpty).map(_.persistedId).toSet)

  /** Which originals of a page's External assets cannot be read, for their cells' badges: in one read, and none for a page without */
  private def unreadableOf(assets: List[Asset]): UnreadableOriginals = App.altitude.service.externalFolder.unreadable(assets)

  /**
   * Whether the search finds anything in Browse with the triaged assets shown, which Triage's "Show all results (in new tab)"
   * opens and Browse's "Show triaged items" shows in place. It is asked of empty results alone: of Triage's, so what it finds is
   * all outside Triage, and of Browse's with the triaged assets hidden, so what it finds is all triaged. A description ranks
   * still images alone, so such a search is run for its first match; any other is counted, up to the cap. A search that times out
   * counts as finding some, since the link it offers costs nothing.
   */
  private def foundWithTriaged(scope: SearchRequestParser.Scope): Boolean =
    val query = scope.query.copy(params = SearchQuery.repositoryView(withTriaged = true))
    val found =
      try
        scope.description match
          case Some(description) => App.altitude.service.search.describe(description, query.copy(rpp = 1).withoutTotal).nonEmpty
          case None => App.altitude.service.librarySearch.cappedCount(query) > 0
      catch case _: QueryTimeoutException => true
    logger.debug(
      s"Empty ${scope.request.view} results: Browse with the triaged assets shown finds ${if found then "some" else "none"}")
    found

  /**
   * A filtered search is titled by its filters rather than one scope. The root folder is the whole repository, so it is no folder
   * here.
   */
  private def isFiltered(scope: SearchRequestParser.Scope): Boolean =
    val folders = App.altitude.service.folder
    val query = scope.query
    val scopes = List(
      query.text.isDefined,
      query.folderIds.exists(!folders.isRootFolder(_)),
      scope.personIds.nonEmpty,
      scope.locationIds.nonEmpty)
    scope.description.isDefined || query.takenRange.isDefined || query.importedRange.isDefined || scope.personIds.size > 1 ||
    scope.locationIds.size > 1 || scopes.count(identity) > 1

  /** The people and the Locations keep the request's order */
  private def filtersOf(scope: SearchRequestParser.Scope): SearchFilters =
    SearchFilters(
      description = scope.description,
      text = scope.query.text,
      names = App.altitude.service.search.filterNames(scope.query.folderIds.headOption, scope.personIds, scope.locationIds),
      peopleMatch = scope.query.peopleMatch,
      takenRange = scope.query.takenRange,
      importedRange = scope.query.importedRange
    )

  private def personOf(personId: Option[String]): Person =
    personId.map(App.altitude.service.person.getById).orNull

  /**
   * The 404 of a search in a folder, an album or a Location that is not in the Library, in words, with its parameter named
   * (`Api.Field.NOT_FOUND_HEADER`): the page then says so and searches again without it, as a link, a stale row of the explorer
   * or the results on show can name one deleted since
   */
  private def scopeGone(param: String, message: String): Response[String] =
    cask.Response(message, 404, Seq("Content-Type" -> "text/plain", Api.Field.NOT_FOUND_HEADER -> param))

  /** The folder scope as a breadcrumb, top-level folder first; the repository root has no path */
  private def folderPathOf(folderId: Option[String]): List[Folder] =
    val folders = App.altitude.service.folder
    folderId.filterNot(folders.isRootFolder).map(id => folders.getAncestors(id) :+ folders.getById(id)).getOrElse(Nil)

  /** With its category's name, which the typed read leaves out */
  private def locationOf(locationId: Option[String]): Option[Location] =
    locationId.map {
      id =>
        val locations = App.altitude.service.location
        val location = locations.getById(id)
        location.copy(categoryName = location.categoryId.map(locations.getById(_).name))
    }

  /**
   * The bookmarkable URL of this search, its parameters in a fixed order so one search always yields one URL. `rpp` and `after`
   * are left out so a shared link opens at the first page.
   */
  private def browserViewUrl(
      scope: SearchRequestParser.Scope,
      sort: String,
      layout: String,
      groupBy: Option[String],
      groupDirection: Option[String],
      request: Request): String =
    val search = scope.request.asSpelled.flatMap {
      case (Api.Field.Search.VIEW, Const.Search.View.DEFAULT) => None
      case (Api.Field.Search.DESCRIBE, description) => Some(Api.Field.Search.DESCRIBE -> description.strip)
      case parameter => Some(parameter)
    }
    val params = search ++
      Option.when(layout != Const.Search.Layout.GRID)(Api.Field.Search.LAYOUT -> layout) ++
      Some(Api.Field.Search.SORT -> sort) ++
      groupBy.map(Api.Field.Search.GROUP_BY -> _) ++
      groupDirection.map(Api.Field.Search.GROUP_DIRECTION -> _)

    App.altitude.service.urlService
      .getBrowserViewUrl(queryParams = params, browserUrl = request.exchange.getRequestHeaders.getFirst("HX-Current-URL"))

  initialize()
