package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.models._
import altitude.core.transactions.TransactionManager
import altitude.core.util.BatchOp
import altitude.core.util.BoundingBox
import altitude.core.util.DescribedPart
import altitude.core.util.GroupedSearchResult
import altitude.core.util.Query
import altitude.core.util.SearchCursor
import altitude.core.util.SearchQuery
import altitude.core.util.SearchResult

class LibrarySearchService(
    txManager: TransactionManager,
    dataSourceType: String,
    searchService: SearchService,
    folderService: FolderService,
    assetService: AssetService,
    stackService: StackService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def search(query: SearchQuery): SearchResult =
    continued(query)(searchService.search)

  def count(query: SearchQuery): Int = countTaken(query).taken

  def countTaken(query: SearchQuery, among: Option[SearchQuery] = None): BatchCounts =
    txManager.asReadOnly {
      val scoped = searchService.withResolvedScope(query)
      val hidden = searchService.countHidden(scoped, among)
      BatchCounts(taken = searchService.count(scoped) + hidden, hidden = hidden)
    }

  def countManaged(query: SearchQuery): BatchCounts =
    txManager.asReadOnly {
      val scoped = searchService.withResolvedScope(query)
      val external = searchService.countExternal(scoped)
      val hiddenExternal = searchService.countHidden(scoped, externalOnly = true)
      val hidden = searchService.countHidden(scoped) - hiddenExternal
      BatchCounts(taken = searchService.count(scoped) - external + hidden, external = external + hiddenExternal, hidden = hidden)
    }

  def countFor(op: BatchOp, query: SearchQuery): BatchCounts =
    if op.leavesExternal then countManaged(query)
    else
      countTaken(
        query,
        among = op match
          case BatchOp.RemoveFromAlbum => Some(new SearchQuery(albumIds = query.albumIds))
          case BatchOp.RemoveFromLocation => Some(new SearchQuery(locationIds = query.locationIds))
          case _ => None
      )

  def countPicked(op: BatchOp, assetIds: Set[String], targetId: Option[String]): BatchCounts =
    txManager.asReadOnly {
      val withStacks = assetService.withStacks(assetIds)
      if withStacks.isEmpty then BatchCounts(taken = 0)
      else
        def picked(view: Map[String, Any]) =
          new SearchQuery(params = view + (FieldConst.ID -> Query.IN(withStacks.toSet)))
        val live = picked(SearchQuery.repositoryView(withTriaged = true))
        val query = op match
          case BatchOp.Restore | BatchOp.Purge => picked(SearchQuery.TRASH_VIEW)
          case BatchOp.Sort => picked(SearchQuery.TRIAGE_VIEW)
          case BatchOp.RemoveFromAlbum => live.copy(albumIds = Set(targetId.get))
          case BatchOp.RemoveFromLocation => live.copy(locationIds = Set(targetId.get))
          case _ => live
        countFor(op, query)
    }

  def describedMatches(query: SearchQuery, description: String, strongOnly: Boolean): Map[String, Int] =
    searchService.rankingBy(description).fold(Map.empty) {
      ranking =>
        txManager.asReadOnly {
          val part = Option.when(strongOnly)(DescribedPart.Nearer)
          val matches = searchService.describedIds(searchService.withResolvedScope(query), ranking, part)
          val stackSizes = stackService.sizesOf(matches)
          matches.map(id => id -> stackSizes.get(id).fold(0)(_ - 1)).toMap
        }
    }

  def cappedCount(query: SearchQuery): Int =
    txManager.asReadOnly {
      searchService.cappedCount(searchService.withResolvedScope(query))
    }

  def mapCells(query: SearchQuery, bbox: BoundingBox, zoom: Int): MapCells =
    txManager.asReadOnly {
      searchService.mapCells(searchService.withResolvedScope(query), bbox, zoom)
    }

  def mapBounds(query: SearchQuery): Option[MapBounds] =
    txManager.asReadOnly {
      searchService.mapBounds(searchService.withResolvedScope(query))
    }

  def searchGrouped(query: SearchQuery): GroupedSearchResult =
    continued(query)(searchService.searchGrouped)

  private def continued[T](query: SearchQuery)(page: (SearchQuery, String) => T): T =
    txManager.asReadOnly {
      val scope = SearchCursor.scopeFingerprint(query, RequestContext.getRepository.persistedId, dataSourceType)
      query.cursor.foreach(_.requireScope(scope))
      page(searchService.withResolvedScope(query), scope)
    }

  private[service] def onMatching[T](name: String, query: SearchQuery, description: Option[String])(
      operation: Set[String] => T): T =
    requireUndescribed(query, description)

    txManager.withTransaction {
      folderService.lockTree()
      val matching = matchingIds(query)
      logger.info(s"$name over a whole search: ${matching.size} assets match, ${query.exceptIds.size} excluded")
      operation(matching)
    }

  private[service] def matchingIds(query: SearchQuery): Set[String] =
    searchService.matchingIds(searchService.withResolvedScope(query))

  private[service] def requireUndescribed(query: SearchQuery, description: Option[String]): Unit =
    if description.isDefined || query.described.isDefined then
      throw IllegalOperationException(Const.Msg.Err.WHOLE_SEARCH_DESCRIBED)
