package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.models._
import altitude.core.transactions.TransactionManager
import altitude.core.util.BoundingBox
import altitude.core.util.GroupedSearchResult
import altitude.core.util.SearchCursor
import altitude.core.util.SearchQuery
import altitude.core.util.SearchResult

/**
 * A search of the context Library as a request asks for it: its scope resolved (`SearchService.withResolvedScope`), its cursor
 * checked, and a page or a count read from one snapshot. Also the one way to run an operation on everything a search matches
 * ([[onMatching]]).
 */
class LibrarySearchService(
    txManager: TransactionManager,
    dataSourceType: String,
    searchService: SearchService,
    folderService: FolderService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** A flat page, continued by cursor ([[continued]]) */
  def search(query: SearchQuery): SearchResult =
    continued(query)(searchService.search)

  /** The exact number of assets that an operation on everything a search matches takes now, scoped like `search` */
  def count(query: SearchQuery): Int = countTaken(query).taken

  /**
   * What [[count]] counts, and how many of it the matches hide in their Stacks, both read from one snapshot. With `among` only
   * the hidden assets that it finds are taken, as a removal takes those of its album or Location.
   */
  def countTaken(query: SearchQuery, among: Option[SearchQuery] = None): BatchCounts =
    txManager.asReadOnly {
      val scoped = searchService.withResolvedScope(query)
      val hidden = searchService.countHidden(scoped, among)
      BatchCounts(taken = searchService.count(scoped) + hidden, hidden = hidden)
    }

  /**
   * What an operation that leaves External assets where they are, a move or a recycle, would take now of everything a search
   * matches, and how many External ones it would leave, both exact and read from one snapshot, scoped like `count`
   */
  def countManaged(query: SearchQuery): BatchCounts =
    txManager.asReadOnly {
      val scoped = searchService.withResolvedScope(query)
      val external = searchService.countExternal(scoped)
      val hiddenExternal = searchService.countHidden(scoped, externalOnly = true)
      val hidden = searchService.countHidden(scoped) - hiddenExternal
      BatchCounts(taken = searchService.count(scoped) - external + hidden, external = external + hiddenExternal, hidden = hidden)
    }

  /** How many assets a search matches up to the query's cap, scoped like `search`; one past the cap means more */
  def cappedCount(query: SearchQuery): Int =
    txManager.asReadOnly {
      searchService.cappedCount(searchService.withResolvedScope(query))
    }

  /** The map's cells and Locations for a viewport at a zoom, scoped like `search`; both aggregates read one snapshot */
  def mapCells(query: SearchQuery, bbox: BoundingBox, zoom: Int): MapCells =
    txManager.asReadOnly {
      searchService.mapCells(searchService.withResolvedScope(query), bbox, zoom)
    }

  /** The box around every point a search plots, scoped like `search`; nothing when nothing is plotted */
  def mapBounds(query: SearchQuery): Option[MapBounds] =
    txManager.asReadOnly {
      searchService.mapBounds(searchService.withResolvedScope(query))
    }

  /** A grouped page, continued by cursor ([[continued]]) */
  def searchGrouped(query: SearchQuery): GroupedSearchResult =
    continued(query)(searchService.searchGrouped)

  /**
   * Runs a page of a search that a cursor may continue, accepting a cursor only for the search it was issued for. The fingerprint
   * is of the request as given (the folder, the Search text as typed), since descendants and matched names resolve afresh per
   * page.
   */
  private def continued[T](query: SearchQuery)(page: (SearchQuery, String) => T): T =
    txManager.asReadOnly {
      val scope = SearchCursor.scopeFingerprint(query, RequestContext.getRepository.persistedId, dataSourceType)
      query.cursor.foreach(_.requireScope(scope))
      page(searchService.withResolvedScope(query), scope)
    }

  /**
   * Runs an operation on every asset a search matches, in any view, and answers what the operation answers. An operation that
   * takes a set of IDs takes a whole search through this one method, in a twin of its own named `…Matching`
   * (`LibraryService.moveMatching`, `AlbumService.addMatching`), and so keeps every rule it has for a selection. The search is
   * resolved and its matches are read here, under the tree's turn, in the transaction the operation runs in: the set is the one
   * the search matches as the operation runs, in a page of the results or not and past the cap of a search's total, so an asset
   * imported since the results were counted is in it too; a purge alone is held to what was counted
   * (`PurgeService.purgeMatching`). The assets to leave as they are, the Exclusions, are the query's own
   * (`SearchQuery.exceptIds`), so a count of the same query leaves them out too. An operation that fails rolls all of it back.
   *
   * The tree's turn comes before any row lock (**Lock order**), so a caller with a transaction of its own calls this before it
   * locks a row. An operation that takes the turn itself (a move, a restore) already has it; one that takes none for a selection
   * (a recycle, a purge, an album or Location membership) has it here. What must wait for the commit (handing assets to the purge
   * queue) is done with the answer, not in the operation. No Permission is checked here: that is the route's, and the operation's
   * for each asset it is handed, as for a selection's.
   *
   * A Describe search is refused (`IllegalOperationException`) and the operation is not run: its results are a likeness ranking
   * that ends at a threshold and a limit, so only the assets picked among them are acted on. A request's description stands
   * beside the query built from it (`SearchRequestParser.Scope`), so the caller hands it in as `description`; a query that
   * carries a description itself (`SearchQuery.described`) is refused the same way.
   *
   * `name` is the operation's in the one INFO line logged here, with the number of matches and of Exclusions, so what a
   * selection's operation logs at INFO of its own number of assets (a sort, a purge) is logged outside the operation handed in.
   */
  private[service] def onMatching[T](name: String, query: SearchQuery, description: Option[String])(
      operation: Set[String] => T): T =
    requireUndescribed(query, description)

    txManager.withTransaction {
      // Before the search is resolved and read (**Lock order**): a restore, a move or a folder delete under way is seen done, so
      // the matches are those of the Library the operation then writes
      folderService.lockTree()
      val matching = matchingIds(query)
      logger.info(s"$name over a whole search: ${matching.size} assets match, ${query.exceptIds.size} excluded")
      operation(matching)
    }

  /** The ID of every asset a search matches, scoped like `search`, for a caller that has a transaction */
  private[service] def matchingIds(query: SearchQuery): Set[String] =
    searchService.matchingIds(searchService.withResolvedScope(query))

  /** Refuses a Describe search where a whole search is asked for, as [[onMatching]] says */
  private[service] def requireUndescribed(query: SearchQuery, description: Option[String]): Unit =
    if description.isDefined || query.described.isDefined then
      throw IllegalOperationException(Const.Msg.Err.WHOLE_SEARCH_DESCRIBED)
