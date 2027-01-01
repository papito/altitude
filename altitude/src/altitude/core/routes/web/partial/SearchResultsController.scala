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

  private val OWN_PARAMETERS = Set(
    Api.Field.Search.RESULTS_PER_PAGE,
    Api.Field.Search.SORT,
    Api.Field.Search.LAYOUT,
    Api.Field.Search.IS_CONTINUOUS_SCROLL,
    Api.Field.Search.GROUP_BY,
    Api.Field.Search.GROUP_DIRECTION,
    Api.Field.Search.AFTER
  )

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

    val folderStatus = filters
      .fold(folderPath.lastOption.filterNot(_ => isContinuousScroll).flatMap(_.externalFolderId))(
        _.names.folder.flatMap(_.externalFolderId))
      .flatMap(App.altitude.service.externalFolder.statusIfAny)

    val isNarrowed = filters.isDefined || person != null || folderPath.nonEmpty || album.isDefined || location.isDefined ||
      scope.query.subset.isDefined || scope.query.text.isDefined || scope.query.bbox.isDefined

    def foundWithTriagedWhenEmpty(total: Int): Boolean =
      val offers = view match
        case Const.Search.View.TRIAGE => isNarrowed
        case Const.Search.View.DEFAULT =>
          !triaged.contains(true) && App.altitude.settings.library.has(Feature.Triage) && maySeeView(view, triaged = Some(true))
        case _ => false
      offers && total == 0 && foundWithTriaged(scope)

    def isLibraryEmpty(total: Int): Boolean =
      total == 0 && view == Const.Search.View.DEFAULT && !isNarrowed &&
        App.altitude.service.stats.getStats.getTotalAssetCount == 0

    val browserUrl = browserViewUrl(
      scope,
      effectiveSort,
      layout,
      if layout == Const.Search.Layout.MAP then None else groupBy,
      if layout == Const.Search.Layout.MAP then None else groupDirection,
      request
    )

    val requestQuery = request.exchange.getQueryString

    if layout == Const.Search.Layout.MAP then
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

      val sequenceIds = results.groups.map(_.key).collect { case SearchGroupKey.Sequence(Some(id), _, _) => id }.toSet
      val curatable =
        if sequenceIds.isEmpty || !RequestContext.holds(Permission.CurateOwn, Permission.CurateAll) then None
        else App.altitude.service.curation.curatableFrameCounts(sequenceIds)

      if isContinuousScroll then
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
          isLibraryEmpty = isLibraryEmpty(results.total.getOrElse(0)),
          requestQuery = requestQuery
        ),
        ("HX-Replace-Url", browserUrl)
      )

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
        isLibraryEmpty = isLibraryEmpty(results.total.getOrElse(0)),
        requestQuery = requestQuery
      ),
      ("HX-Replace-Url", browserUrl)
    )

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

  private def parseSort(sort: String): Option[SearchSort] =
    if sort == Const.Search.SORT_RELEVANCE then return Some(SearchSort.Relevance)
    if sort == Const.Search.SORT_SIMILARITY then return Some(SearchSort.Similarity)

    val field = sort.dropRight(1)
    Try(SortDirection(sort.takeRight(1).toInt)).toOption
      .filter(_ => Const.Search.SORT_FIELDS.contains(field))
      .map(direction => SearchSort(field = field, direction = direction))

  private def cellReadsOf(view: String, assets: List[Asset]) =
    (todosOf(view, assets), folderPathsOf(assets), locationsOf(assets), unreadableOf(assets), stackSizesOf(view, assets))

  private def todosOf(view: String, assets: List[Asset]): Map[String, Seq[TriageSubset]] =
    if view != Const.Search.View.TRIAGE || assets.isEmpty then Map.empty
    else App.altitude.service.triage.triageTodos(assets.map(_.persistedId).toSet)

  private def folderPathsOf(assets: List[Asset]): Map[String, NamedPath] =
    val folders = App.altitude.service.folder
    val folderIds = assets.map(_.folderId).toSet.filterNot(id => id.isEmpty || folders.isRootFolder(id))
    if folderIds.isEmpty || !App.altitude.settings.library.has(Feature.Folders) then Map.empty
    else folders.getPaths(folderIds).map((id, path) => id -> NamedPath(id, path.map(_.name)))

  private def locationsOf(assets: List[Asset]): Map[String, Location] =
    if !App.altitude.settings.library.has(Feature.Locations) then Map.empty
    else App.altitude.service.location.getLocationsOfAssets(assets.map(_.persistedId).toSet)

  private def stackSizesOf(view: String, assets: List[Asset]): Map[String, Int] =
    if view == Const.Search.View.TRASHBIN then Map.empty
    else App.altitude.service.stack.sizesOf(assets.filter(_.stackPrimaryId.isEmpty).map(_.persistedId).toSet)

  private def unreadableOf(assets: List[Asset]): UnreadableOriginals = App.altitude.service.externalFolder.unreadable(assets)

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

  private def isFiltered(scope: SearchRequestParser.Scope): Boolean =
    val folders = App.altitude.service.folder
    val query = scope.query
    val scopes = List(
      query.text.isDefined,
      query.folderIds.exists(!folders.isRootFolder(_)),
      scope.personIds.nonEmpty,
      scope.locationIds.nonEmpty)
    scope.description.isDefined || query.fieldValues.nonEmpty || query.takenRange.isDefined || query.importedRange.isDefined ||
    scope.personIds.size > 1 || scope.locationIds.size > 1 || scopes.count(identity) > 1

  private def filtersOf(scope: SearchRequestParser.Scope): SearchFilters =
    SearchFilters(
      description = scope.description,
      text = scope.query.text,
      names = App.altitude.service.search.filterNames(
        scope.query.folderIds.headOption,
        scope.personIds,
        scope.locationIds,
        scope.query.fieldValues,
        scope.request.albumId),
      subset = scope.query.subset,
      peopleMatch = scope.query.peopleMatch,
      takenRange = scope.query.takenRange,
      importedRange = scope.query.importedRange
    )

  private def personOf(personId: Option[String]): Person =
    personId.map(App.altitude.service.person.getById).orNull

  private def scopeGone(param: String, message: String): Response[String] =
    cask.Response(message, 404, Seq("Content-Type" -> "text/plain", Api.Field.NOT_FOUND_HEADER -> param))

  private def folderPathOf(folderId: Option[String]): List[Folder] =
    val folders = App.altitude.service.folder
    folderId.filterNot(folders.isRootFolder).map(id => folders.getAncestors(id) :+ folders.getById(id)).getOrElse(Nil)

  private def locationOf(locationId: Option[String]): Option[Location] =
    locationId.map {
      id =>
        val locations = App.altitude.service.location
        val location = locations.getById(id)
        location.copy(categoryName = location.categoryId.map(locations.getById(_).name))
    }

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
