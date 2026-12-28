package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.collection.mutable

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.SearchCursorException
import altitude.core.dao.SearchDao
import altitude.core.models.Asset
import altitude.core.models.CountedAssets
import altitude.core.models.Feature
import altitude.core.models.ListedPerson
import altitude.core.models.MapBounds
import altitude.core.models.MapCells
import altitude.core.models.NamedPath
import altitude.core.models.SceneModel
import altitude.core.models.SearchFilterNames
import altitude.core.models.SettingType
import altitude.core.models.TriageSummary
import altitude.core.transactions.TransactionManager
import altitude.core.util.BoundingBox
import altitude.core.util.Described
import altitude.core.util.DescribedPart
import altitude.core.util.DescribeRanking
import altitude.core.util.GroupedSearchResult
import altitude.core.util.GroupedSearchRow
import altitude.core.util.ResolvedSearchGroup
import altitude.core.util.ResolvedSearchTerm
import altitude.core.util.ResolvedSearchText
import altitude.core.util.SearchCursor
import altitude.core.util.SearchExpression
import altitude.core.util.SearchName
import altitude.core.util.SearchPage
import altitude.core.util.SearchQuery
import altitude.core.util.SearchResult
import altitude.core.util.SearchRow
import altitude.core.util.SearchSort
import altitude.core.util.SearchSource
import altitude.core.util.SearchTerm
import altitude.core.util.SearchText
import altitude.core.util.SearchWords
import altitude.core.util.SortKey
import altitude.core.util.SortValue
import altitude.core.util.TriageSubset
import altitude.core.util.Util
import altitude.core.util.WeakerMatches

object SearchService:

  val MIN_ZOOM = 0
  val MAX_ZOOM = 20

  def cellDegrees(zoom: Int): Double = 360.0 / math.pow(2, zoom.max(MIN_ZOOM).min(MAX_ZOOM)) / 4

class SearchService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val searchDao: SearchDao = app.DAO.search
  protected val txManager: TransactionManager = app.txManager

  def indexAsset(assetId: String): Unit = indexAssets(Set(assetId))

  def indexAssets(assetIds: Set[String]): Unit =
    txManager.withTransaction {
      searchDao.indexAssets(assetIds)
    }

  def resolveText(expression: SearchExpression, probeLimit: Int = Const.Search.TEXT_PROBE_LIMIT): ResolvedSearchText =
    txManager.asReadOnly {
      val started = System.currentTimeMillis
      val library = app.settings.library
      val sources = SearchSource.names.filter(_.feature.forall(library.has))
      val names = searchDao.searchNames(sources).withDefaultValue(Nil)
      val variants = names.view.mapValues(_.map(name => name.id -> SearchWords.variants(name.name))).toMap
      val locationsByCategory = names(SearchSource.Location).groupMap(_.parentId)(_.id)
      val foldersByParent = names(SearchSource.Folder).groupMap(_.parentId)(_.id)

      @tailrec def withDescendants(found: Set[String], level: Set[String]): Set[String] =
        val children = level.flatMap(id => foldersByParent.getOrElse(Some(id), Nil)) -- found
        if children.isEmpty then found else withDescendants(found ++ children, children)

      def resolve(term: SearchTerm): ResolvedSearchTerm =
        val hits = variants.view
          .mapValues(_.collect { case (id, nameVariants) if term.isIn(nameVariants) => id }.toSet)
          .toMap
          .withDefaultValue(Set.empty)
        val ids = hits
          .updated(SearchSource.Category, hits(SearchSource.Category).flatMap(id => locationsByCategory.getOrElse(Some(id), Nil)))
          .updated(SearchSource.Folder, withDescendants(hits(SearchSource.Folder), hits(SearchSource.Folder)))
        ResolvedSearchTerm(term, ids.filter((_, matching) => matching.nonEmpty))

      val resolved =
        probed(
          ResolvedSearchText(expression.groups.map(group => ResolvedSearchGroup(group.alternatives.map(resolve)))),
          probeLimit)

      logger.trace(
        s"Resolved the Search text against ${names.values.map(_.size).sum} names in ${System.currentTimeMillis - started}ms: " +
          resolved.groups
            .flatMap(_.alternatives)
            .map(
              term =>
                s"[${term.term.variants.map(_.mkString(" ")).mkString(" | ")}] " +
                  term.ids.map((source, ids) => s"$source=${ids.size}").mkString(" "))
            .mkString(", ") +
          resolved.candidates.fold(". Broad: matched over the library")(
            candidates => s". Selective: ${candidates.size} candidates"))

      resolved
    }

  def withResolvedScope(query: SearchQuery): SearchQuery =
    txManager.asReadOnly {
      withResolvedPicks(withResolvedText(withResolvedFolderScope(query)))
        .copy(plotsLocations = app.settings.library.has(Feature.Locations))
    }

  private def withResolvedPicks(query: SearchQuery): SearchQuery =
    val picked = app.service.customFieldValue.getPicked(query.fieldValues).groupMap(_.field.persistedId)(_.valueId)
    query.copy(fieldValues = query.fieldValues.map((fieldId, _) => fieldId -> picked.getOrElse(fieldId, Nil).toSet))

  private def withResolvedText(query: SearchQuery): SearchQuery =
    query.textExpression.fold(query)(expression => query.withResolvedText(resolveText(expression, query.textProbeLimit)))

  private def withResolvedFolderScope(query: SearchQuery): SearchQuery =
    if query.folderIds.isEmpty then return query
    if query.folderIds.size > 1 then throw IllegalOperationException("Currently cannot search in multiple folders at once")

    val folderId = query.folderIds.head

    if app.service.folder.isRootFolder(folderId) then query.withFolderIds(Set.empty)
    else
      val allFolders = app.service.folder.getChildrenRecursive(rootId = folderId)
      val allFolderIds = (folderId :: allFolders.map(_.persistedId)).toSet
      query.withFolderIds(allFolderIds)

  def folderOptions(typed: String, counted: CountedAssets): List[NamedPath] =
    foldersOffered(typed)(folders => if counted == CountedAssets.Sorted then folders.filterNot(_.isTriaged) else folders)(
      holding(_, _, counted))

  private def holding(folders: Seq[SearchName], some: Seq[SearchName], counted: CountedAssets): Seq[SearchName] =
    val reached = reachedBy(folders)
    val holders = searchDao.foldersHolding(some.map(folder => folder.id -> reached(folder.id)), counted)
    some.filter(folder => holders.contains(folder.id))

  def destinationOptions(typed: String): List[NamedPath] =
    foldersOffered(typed)(_.filterNot(folder => folder.isTriaged || folder.isExternal))((_, some) => some)

  private def foldersOffered(typed: String)(among: Seq[SearchName] => Seq[SearchName])(
      holding: (Seq[SearchName], Seq[SearchName]) => Seq[SearchName]): List[NamedPath] =
    txManager.asReadOnly {
      val folders = searchDao.searchNames(Set(SearchSource.Folder))(SearchSource.Folder)
      val path = folderPaths(folders)
      offered(among(folders), typed)(folder => path(folder.id))(holding(folders, _))
        .map(folder => NamedPath(folder.id, path(folder.id)))
    }

  private def reachedBy(folders: Seq[SearchName]): String => Set[String] =
    val children = folders.groupMap(_.parentId)(_.id)
    def reached(id: String): Set[String] = children.getOrElse(Some(id), Nil).foldLeft(Set(id))(_ ++ reached(_))
    reached

  def locationOptions(typed: String, counted: CountedAssets): List[NamedPath] =
    txManager.asReadOnly {
      val names = searchDao.searchNames(Set(SearchSource.Location, SearchSource.Category))
      val categories = names(SearchSource.Category).map(category => category.id -> category.name).toMap
      def holding(some: Seq[SearchName]) =
        val holders = searchDao.locationsHolding(some.map(_.id), counted)
        some.filter(location => holders.contains(location.id))
      offered(names(SearchSource.Location), typed)(location => List(location.name))(holding).map(
        location => NamedPath(location.id, location.parentId.flatMap(categories.get).toList :+ location.name))
    }

  def peopleOptions(typed: String, counted: CountedAssets): List[ListedPerson] =
    txManager.asReadOnly {
      val listed =
        app.service.person.getListedSearchable(counted).map(listed => listed.person.persistedId -> listed).toMap
      val names = listed.values.toSeq.map(listed => SearchName(listed.person.persistedId, listed.person.name.get))
      offered(names, typed)(person => List(person.name))().map(person => listed(person.id))
    }

  def filterNames(
      folderId: Option[String],
      personIds: List[String],
      locationIds: List[String],
      fieldValues: Map[String, Set[String]] = Map.empty,
      albumId: Option[String] = None): SearchFilterNames =
    txManager.asReadOnly {
      val folders = app.service.folder
      val folderPath = folderId.filterNot(folders.isRootFolder).map(folders.getPath).filter(_.lastOption.exists(!_.isRecycled))
      val people = app.service.person.getLive(personIds.toSet).map(person => person.persistedId -> person).toMap
      val locations =
        app.service.location.getLocationsByIds(locationIds.toSet).map(location => location.persistedId -> location).toMap

      val found = SearchFilterNames(
        folder = folderPath.map(path => NamedPath(path.last.persistedId, path.map(_.name), path.last.externalFolderId)),
        people = personIds.flatMap(people.get),
        locations = locationIds.flatMap(locations.get).map(_.namedPath),
        fieldValues = app.service.customFieldValue.getPicked(fieldValues),
        album = app.service.album.getAlbumsByIds(albumId.toSet).headOption
      )
      logger.debug(
        s"Search filters named: ${found.folder.size} of ${folderId.size} folders, ${found.people.size} of " +
          s"${personIds.size} people, ${found.locations.size} of ${locationIds.size} Locations, ${found.fieldValues.size} of " +
          s"${fieldValues.values.map(_.size).sum} Field values and ${found.album.size} of ${albumId.size} albums")
      found
    }

  private def offered(names: Seq[SearchName], typed: String)(sortKey: SearchName => List[String])(
      holding: Seq[SearchName] => Seq[SearchName] = identity): List[SearchName] =
    val started = System.currentTimeMillis
    val matching = SearchText.parse(typed).fold(names)(expression => names.filter(name => expression.isIn(name.name)))
    val segmentKeys = mutable.Map.empty[String, SortKey]
    val keyed =
      matching.map(name => sortKey(name).map(segment => segmentKeys.getOrElseUpdate(segment, SortKey.of(segment))) -> name)
    val byKey = Ordering.by[(List[SortKey], SearchName), List[SortKey]](_._1)(using Ordering.Implicits.seqOrdering)
    val shown = Const.Search.MAX_FILTER_OPTIONS
    val first = firstOf(keyed, shown)(using byKey).map(_._2)
    val kept = holding(first)
    val options =
      if kept.size == first.size || keyed.size <= shown then kept.toList
      else
        val firstOnes = first.toSet
        val more = keyed.sorted(using byKey).iterator.map(_._2).filterNot(firstOnes.contains).grouped(shown)
        val found = mutable.ListBuffer.from(kept)
        while found.size < shown && more.hasNext do found ++= holding(more.next())
        found.take(shown).toList
    logger.trace(
      s"Advanced search options: ${options.size} offered of ${matching.size} matching among ${names.size} names, " +
        s"in ${System.currentTimeMillis - started}ms")
    options

  private def firstOf[A](items: Seq[A], count: Int)(using order: Ordering[A]): List[A] =
    val byOrderThenPlace = Ordering.Tuple2(using order, Ordering.Int)
    val first = mutable.PriorityQueue.empty[(A, Int)](using byOrderThenPlace)
    items.iterator.zipWithIndex.foreach {
      placed =>
        if first.size < count then first.enqueue(placed)
        else if byOrderThenPlace.lt(placed, first.head) then
          first.dequeue(): Unit
          first.enqueue(placed)
    }
    first.dequeueAll.reverseIterator.map(_._1).toList

  private def folderPaths(folders: Seq[SearchName]): String => List[String] =
    val byId = folders.map(folder => folder.id -> folder).toMap

    def path(id: String): List[String] =
      byId.get(id).fold(Nil)(folder => folder.parentId.fold(Nil)(path) :+ folder.name)

    path

  private def probed(text: ResolvedSearchText, limit: Int): ResolvedSearchText =
    val positive = text.groups.indices.filter(text.groups(_).isPositive)
    if positive.isEmpty then return text

    val hits = searchDao.probeText(text, limit)
    val complete = positive.filter(index => hits.getOrElse(index, Nil).size <= limit).toSet
    ResolvedSearchText(
      groups = text.groups.zipWithIndex.map((group, index) => group.copy(isComplete = complete.contains(index))),
      candidates = Option.when(complete.nonEmpty)(complete.map(index => hits.getOrElse(index, Nil).toSet).reduce(_ intersect _))
    )

  def search(query: SearchQuery, scopeFingerprint: String): SearchResult =
    val started = System.currentTimeMillis
    val page = txManager.asReadOnly {
      searchDao.search(query)
    }

    val nextCursor = Option.when(page.hasMore) {
      val last = page.rows.last
      cursorAt(query, scopeFingerprint, last.day.map(_.toString), None, last.asset, last.sortValue, last.secondSortValue)
    }
    val result = SearchResult(page.rows.map(_.asset), page.total, nextCursor, query.rpp, query.searchSort)

    logger.trace(
      s"Search page: ${result.records.length} assets" +
        result.total.map(total => s" of $total matching").getOrElse(", total not counted") +
        s", in ${System.currentTimeMillis - started}ms")
    result

  def describe(description: String, query: SearchQuery): SearchResult =
    require(query.rpp >= 1, "A page of a Describe search holds at least one asset")
    require(!query.isGrouped, "A grouped Describe search is read as one")
    require(!query.searchSort.exists(_.isSimilarity), "Likeness is the order of a Describe search that names no sort")
    val started = System.currentTimeMillis

    val result =
      if query.isSorted then
        val page = describedInParts[SearchRow](description, query)(
          flatPart,
          (part, scope, last) =>
            cursorAt(part, scope, last.day.map(_.toString), None, last.asset, last.sortValue, last.secondSortValue)
        )
        SearchResult(
          page.rows.map(_.asset),
          page.total,
          page.nextCursor,
          query.rpp,
          query.searchSort,
          page.weaker.map((index, count) => WeakerMatches(index, count)),
          page.weakerTotal
        )
      else
        val scope =
          SearchCursor.describeFingerprint(description, query, RequestContext.getRepository.persistedId, app.dataSourceType)
        query.cursor.foreach(_.requireScope(scope))

        val page = rankingBy(description).fold(SearchPage(Nil, Option.when(query.isTotalCounted)(0), hasMore = false)) {
          ranking => txManager.withVectorSearch(ranking.limit)(searchDao.describe(withResolvedScope(query), ranking))
        }
        val nextCursor = Option.when(page.hasMore) {
          val last = page.rows.last
          SearchCursor(key = None, groupId = None, sortValue = last.sortValue, id = last.asset.persistedId, scope = scope)
        }
        SearchResult(
          page.rows.map(_.asset),
          page.total,
          nextCursor,
          query.rpp,
          List(SearchSort.Similarity),
          page.weaker,
          page.weakerTotal)

    logDescribed(description, query, result.records.length, result.total, result.weaker, started)
    result

  def describeGrouped(description: String, query: SearchQuery): GroupedSearchResult =
    require(query.isGrouped, "A flat Describe search is read as one")
    val started = System.currentTimeMillis

    val page = describedInParts[GroupedSearchRow](description, query)(
      groupedPart,
      (part, scope, last) =>
        cursorAt(part, scope, last.group.cursorKey, last.group.cursorGroupId, last.asset, last.sortValue, last.secondSortValue)
    )

    val (nearer, weaker) = page.rows.splitAt(page.weaker.fold(page.rows.length)(_._1))
    val nearerGroups = GroupedSearchResult.groupsOf(nearer)
    val groups = nearerGroups ++ GroupedSearchResult.groupsOf(weaker)
    val result = GroupedSearchResult(
      groups = groups,
      total = page.total,
      grouping = query.grouping.get,
      sort = query.searchSort.head,
      nextCursor = page.nextCursor,
      continuesGroup = page.continuesCursor && query.cursor.exists(cursor => groups.headOption.exists(_.key.continues(cursor))),
      weaker = page.weaker.map((_, count) => WeakerMatches(nearerGroups.length, count)),
      weakerTotal = page.weakerTotal
    )

    logDescribed(description, query, result.assets.length, result.total, result.weaker, started)
    result

  private case class PartPage[Row](rows: List[Row], total: Option[Int], hasMore: Boolean)

  private def flatPart(part: SearchQuery): PartPage[SearchRow] =
    val page = searchDao.search(part)
    PartPage(page.rows, page.total, page.hasMore)

  private def groupedPart(part: SearchQuery): PartPage[GroupedSearchRow] =
    val page = searchDao.searchGrouped(part)
    PartPage(page.rows, page.total, page.hasMore)

  private case class DescribedPage[Row](
      rows: List[Row],
      total: Option[Int],
      nextCursor: Option[SearchCursor],
      weaker: Option[(Int, Int)],
      weakerTotal: Option[Int],
      continuesCursor: Boolean)

  private def describedInParts[Row](description: String, query: SearchQuery)(
      read: SearchQuery => PartPage[Row],
      cursorAfter: (SearchQuery, String, Row) => SearchCursor): DescribedPage[Row] =
    def scopeOf(part: DescribedPart): String =
      SearchCursor.describeFingerprint(
        description,
        query,
        RequestContext.getRepository.persistedId,
        app.dataSourceType,
        Some(part))
    val continued = query.cursor.map {
      cursor =>
        DescribedPart.values
          .find(part => cursor.scope == scopeOf(part))
          .getOrElse(throw SearchCursorException("The cursor does not belong to this search"))
    }

    rankingBy(description).fold(DescribedPage[Row](Nil, Option.when(query.isTotalCounted)(0), None, None, None, false)) {
      embedded =>
        txManager.withVectorSearch(embedded.limit) {
          val resolved = withResolvedScope(query)
          val ranking = searchDao.rankingFor(resolved, embedded)
          def among(part: DescribedPart): SearchQuery = resolved.describedBy(Described(ranking, Some(part)))
          def continuing(part: DescribedPart, page: PartPage[Row]): Option[SearchCursor] =
            Option.when(page.hasMore)(cursorAfter(among(part), scopeOf(part), page.rows.last))

          if continued.contains(DescribedPart.Weaker) then
            val weaker = read(among(DescribedPart.Weaker))
            DescribedPage(
              weaker.rows,
              None,
              continuing(DescribedPart.Weaker, weaker),
              None,
              None,
              continuesCursor = weaker.rows.nonEmpty)
          else
            val nearer = read(among(DescribedPart.Nearer))
            if nearer.hasMore then
              val weakerTotal = Option.when(query.isTotalCounted)(searchDao.count(among(DescribedPart.Weaker)))
              DescribedPage(
                nearer.rows,
                nearer.total.map(_ + weakerTotal.getOrElse(0)),
                continuing(DescribedPart.Nearer, nearer),
                None,
                weakerTotal,
                continuesCursor = true)
            else
              val room = query.rpp - nearer.rows.length
              val weaker = read(among(DescribedPart.Weaker).paged(room.max(1), None))
              val shown = if room > 0 then weaker.rows else Nil
              DescribedPage(
                rows = nearer.rows ++ shown,
                total = nearer.total.map(_ + weaker.total.getOrElse(0)),
                nextCursor =
                  if room > 0 then continuing(DescribedPart.Weaker, weaker)
                  else
                    Option.when(weaker.rows.nonEmpty)(
                      cursorAfter(among(DescribedPart.Nearer), scopeOf(DescribedPart.Nearer), nearer.rows.last))
                ,
                weaker = Option.when(shown.nonEmpty)((nearer.rows.length, weaker.total.getOrElse(0))),
                weakerTotal = weaker.total,
                continuesCursor = nearer.rows.nonEmpty
              )
        }
    }

  def describedIds(query: SearchQuery, ranking: DescribeRanking, part: Option[DescribedPart]): Set[String] =
    txManager.withVectorSearch(ranking.limit) {
      searchDao.matchingIds(query.describedBy(Described(searchDao.rankingFor(query, ranking), part)))
    }

  private[service] def rankingBy(description: String): Option[DescribeRanking] =
    val settings = app.settings.library
    app.describeEmbedder
      .embed(description)
      .map(
        DescribeRanking(
          _,
          SceneModel.siglip2Cosine(settings.searchDescribeMinProbability),
          settings.searchDescribeMaxResults,
          settings.searchDescribeWeakerMatchRatio))

  private def logDescribed(
      description: String,
      query: SearchQuery,
      assets: Int,
      total: Option[Int],
      weaker: Option[WeakerMatches],
      started: Long): Unit =
    val settings = app.settings.library
    logger.debug(
      s"Describe search [${Util.printable(description, Const.Search.MAX_DESCRIPTION_LENGTH)}]" +
        query.grouping.fold("")(grouping => s" grouped by ${grouping.by}") +
        query.searchSort.headOption.fold("")(sort => s" sorted $sort") +
        s": $assets assets" +
        total.map(total => s" of $total").getOrElse(", total not counted") +
        weaker.map(weaker => s", the ${weaker.count} weaker matches from place ${weaker.index} of the page").getOrElse("") +
        s" at a probability of ${SettingType.plain(settings.searchDescribeMinProbability)} or more, " +
        s"limit ${settings.searchDescribeMaxResults}, in ${System.currentTimeMillis - started}ms")

  private def cursorAt(
      query: SearchQuery,
      scopeFingerprint: String,
      key: Option[String],
      groupId: Option[String],
      asset: Asset,
      sortValue: SortValue,
      secondSortValue: SortValue): SearchCursor =
    SearchCursor(
      key = key,
      groupId = groupId,
      sortValue =
        if query.searchSort.headOption.exists(_.field == FieldConst.Asset.FILENAME) then SortValue.Text(asset.fileName)
        else sortValue,
      id = asset.persistedId,
      scope = scopeFingerprint,
      secondSortValue = Option.when(query.searchSort.exists(_.isScored))(secondSortValue)
    )

  def count(query: SearchQuery): Int =
    val started = System.currentTimeMillis
    val count = txManager.asReadOnly {
      searchDao.count(query)
    }
    logger.trace(s"Counted $count matching assets in ${System.currentTimeMillis - started}ms")
    count

  def countExternal(query: SearchQuery): Int =
    txManager.asReadOnly {
      searchDao.countExternal(query)
    }

  def countHidden(query: SearchQuery, among: Option[SearchQuery] = None, externalOnly: Boolean = false): Int =
    txManager.asReadOnly {
      searchDao.countHidden(query, among, externalOnly)
    }

  private def inForce(subset: TriageSubset): Boolean = subset.feature.forall(app.settings.library.has)

  def triageSummary(query: SearchQuery): TriageSummary =
    val started = System.currentTimeMillis
    val summary = txManager.asReadOnly {
      searchDao.triageSummary(query)
    }
    logger.trace(s"Counted the Triage subsets of ${summary.total} matching assets in ${System.currentTimeMillis - started}ms")
    summary.copy(counts = summary.counts.filter((subset, _) => inForce(subset)))

  def triageTodos(query: SearchQuery, assetIds: Set[String]): Map[String, List[TriageSubset]] =
    val started = System.currentTimeMillis
    val todos = txManager.asReadOnly {
      searchDao.triageTodos(query, assetIds)
    }
    logger.trace(
      s"Read the Triage to-dos of ${todos.size} of ${assetIds.size} matching assets in ${System.currentTimeMillis - started}ms")
    todos.view.mapValues(_.filter(inForce)).toMap

  def countByFolder(counted: CountedAssets): Map[String, Int] =
    txManager.asReadOnly {
      searchDao.countByFolder(counted)
    }

  def cappedCount(query: SearchQuery): Int =
    val started = System.currentTimeMillis
    val count = txManager.asReadOnly {
      searchDao.cappedCount(query)
    }
    logger.trace(s"Counted $count matching assets, capped at ${query.totalCap}, in ${System.currentTimeMillis - started}ms")
    count

  def matchingIds(query: SearchQuery): Set[String] =
    val started = System.currentTimeMillis
    val ids = txManager.asReadOnly {
      searchDao.matchingIds(query)
    }
    logger.trace(s"Read the IDs of ${ids.size} matching assets in ${System.currentTimeMillis - started}ms")
    ids

  def foreachInMask(query: SearchQuery)(f: (String, Option[String]) => Unit): Unit =
    val started = System.currentTimeMillis
    txManager.asReadOnly {
      searchDao.foreachInMask(query)(f)
    }
    logger.trace(s"Read the mask of a search in ${System.currentTimeMillis - started}ms")

  def mapCells(query: SearchQuery, bbox: BoundingBox, zoom: Int): MapCells =
    val started = System.currentTimeMillis
    val result = txManager.asReadOnly {
      MapCells(
        cells = searchDao.mapCells(query, bbox, SearchService.cellDegrees(zoom)),
        locations = if query.plotsLocations then searchDao.mapLocations(query, bbox) else Nil)
    }
    logger.trace(
      s"Map at zoom $zoom in $bbox: ${result.cells.length} cells, ${result.locations.length} Locations, " +
        s"in ${System.currentTimeMillis - started}ms")
    result

  def mapBounds(query: SearchQuery): Option[MapBounds] =
    val started = System.currentTimeMillis
    val bounds = txManager.asReadOnly {
      searchDao.mapBounds(query)
    }
    logger.trace(s"Map bounds ${bounds.getOrElse("of nothing plotted")}, in ${System.currentTimeMillis - started}ms")
    bounds

  def searchGrouped(query: SearchQuery, scopeFingerprint: String): GroupedSearchResult =
    val started = System.currentTimeMillis
    val page = txManager.asReadOnly {
      searchDao.searchGrouped(query)
    }

    val nextCursor = Option.when(page.hasMore) {
      val last = page.rows.last
      cursorAt(
        query,
        scopeFingerprint,
        last.group.cursorKey,
        last.group.cursorGroupId,
        last.asset,
        last.sortValue,
        last.secondSortValue)
    }

    val groups = GroupedSearchResult.groupsOf(page.rows)
    val result = GroupedSearchResult(
      groups = groups,
      total = page.total,
      grouping = query.grouping.get,
      sort = query.searchSort.head,
      nextCursor = nextCursor,
      continuesGroup = query.cursor.exists(cursor => groups.headOption.exists(_.key.continues(cursor)))
    )

    logger.trace(
      s"Grouped search by ${result.grouping.by} ${result.grouping.direction}, sorted ${result.sort}: " +
        s"${result.assets.length} images in ${result.groups.length} groups" +
        result.total.map(total => s" of $total matching").getOrElse(", total not counted") +
        s", in ${System.currentTimeMillis - started}ms")

    result
