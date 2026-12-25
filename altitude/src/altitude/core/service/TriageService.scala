package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.models._
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.TriageSubset
import altitude.core.util.Util

/** Triage: what is in it and what is left to do there, the sort that takes assets out of it, and its end where it is off */
class TriageService(
    txManager: TransactionManager,
    settings: SettingsService,
    searchService: SearchService,
    librarySearch: LibrarySearchService,
    assetService: AssetService,
    folderService: FolderService,
    locationService: LocationService,
    statsService: StatsService,
    repositoryService: RepositoryService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * The exact counts of the Triage view and each of its Triage subsets, scoped like `LibrarySearchService.count` and read in one
   * statement, so each is how many results the Triage view has under that subset
   */
  def triageSummary(): TriageSummary =
    txManager.asReadOnly {
      val summary = searchService.triageSummary(triageView)
      logger.debug(s"Triage summary: $summary")
      summary
    }

  /**
   * Use the same Triage scope and filters as `triageSummary` so badges agree with summary counts. IDs outside Triage have no
   * entry.
   */
  def triageTodos(assetIds: Set[String]): Map[String, Seq[TriageSubset]] =
    txManager.asReadOnly {
      val todos = searchService.triageTodos(triageView, assetIds)
      logger.debug(
        s"Triage to-dos of ${assetIds.size} assets: ${todos.size} in Triage, ${todos.count(_._2.nonEmpty)} with a to-do")
      todos
    }

  /**
   * The Triage view's search, its scope resolved as `LibrarySearchService` resolves one, which the Triage summary and the TODO
   * rows read
   */
  private def triageView: SearchQuery = searchService.withResolvedScope(new SearchQuery(params = SearchQuery.TRIAGE_VIEW))

  /**
   * Sorts the live triaged assets among the IDs out of Triage, for good, in one transaction, and answers how many it sorted. A
   * sorted asset never carries a Sequence, so the sort clears it, and is always in a folder, so one in none lands in the root
   * folder. An ID that is in the Trash, already sorted or no asset of the Library is left out, not refused: an asset in the Trash
   * keeps its triage flag and its Sequence until it is restored and sorted. The folders of the sorted assets enter Browse, with
   * every folder above them, and so do the Locations that hold them, with their Categories ([[sortInTurn]]). It takes the tree's
   * turn first, as a move, a restore and a folder delete do, and then locks the rows it writes in ID order (**Lock order**).
   */
  def sortAssets(assetIds: Set[String]): Int =
    txManager.withTransaction {
      // Before the reads and row locks (**Lock order**)
      folderService.lockTree()
      val sorted = sortInTurn(assetIds)
      if sorted > 0 then logger.info(s"Sorted $sorted assets out of Triage")
      sorted
    }

  /**
   * Sorts every asset a search of the Triage view matches as the sort runs (`LibrarySearchService.onMatching`), as [[sortAssets]]
   * sorts a selection, and answers how many it sorted. A search that is not the Triage view's is refused
   * (`IllegalOperationException`), and so is a Describe search, by its `description` or by one the query carries; each sorts
   * nothing.
   */
  def sortMatching(query: SearchQuery, description: Option[String]): Int =
    if !query.isTriageView then throw IllegalOperationException(Const.Msg.Err.SORT_OUTSIDE_TRIAGE)

    librarySearch.onMatching("Sort", query, description)(sortInTurn)

  /**
   * The sort itself, of [[sortAssets]] and [[sortMatching]], which hold the tree's turn in their transaction: locks the live
   * triaged assets among the IDs in ID order, writes them and moves their stats from triage to sorted. Answers how many it
   * sorted.
   *
   * What now holds a sorted asset enters Browse: the folders the assets were in, with every folder above them
   * (`FolderService.enterBrowse`, under the tree's turn), and the Locations they are members of, with their Categories
   * (`LocationService.enterBrowse`). The memberships are read once the assets' rows are locked: an add of one of them to a
   * Location share-locks the asset first, so it has committed by then and is read here, or waits for the sort and then finds the
   * asset sorted (`LocationService.addAssets`).
   */
  private def sortInTurn(assetIds: Set[String]): Int =
    val assetsToSort = assetService.getAssetsToSort(assetIds)
    logger.debug(s"Sorting assets out of Triage: ${Util.inBrief(assetIds)}, ${assetsToSort.length} to sort")

    if assetsToSort.nonEmpty then
      takeOutOfTriage(assetsToSort)
      statsService.transition(before = assetsToSort, after = assetsToSort.map(_.copy(isTriaged = false)))

      // The root folder, which the assets in no folder took, is never triaged
      folderService.enterBrowse(assetsToSort.map(_.folderId).filter(_.nonEmpty).toSet): Unit
      val sortedIds = assetsToSort.map(_.persistedId).toSet
      locationService.enterBrowse(locationService.getMemberships(sortedIds).keySet): Unit

    assetsToSort.length

  /**
   * Writes each of the locked rows once: an asset in no folder takes the root folder in the update that sorts it, and one that
   * leaves its Stack is out of it by that update too
   */
  private def takeOutOfTriage(assets: List[Asset]): Unit =
    val sorted = Map[String, Any](FieldConst.Asset.IS_TRIAGED -> false, FieldConst.Asset.SEQUENCE_ID -> None)
    val rootFolderId = RequestContext.getRepository.rootFolderId
    def placeOf(asset: Asset): Option[Place] =
      Option.unless(asset.isRecycled)(Place(if asset.folderId.isEmpty then rootFolderId else asset.folderId, isTriaged = false))
    // A primary is sorted with the assets it hides, so one that leaves its Stack is sorted alone
    val leavingStack = StackRule.settle(assets, Nil, placeOf).leaving
    assets.groupBy(asset => (asset.folderId.isEmpty, leavingStack.contains(asset.persistedId))).foreach {
      case ((isFolderless, leavesStack), written) =>
        val changes = sorted ++ Option.when(isFolderless)(FieldConst.Asset.FOLDER_ID -> rootFolderId) ++
          Option.when(leavesStack)(FieldConst.Asset.STACK_PRIMARY_ID -> None)
        assetService.updateByQuery(Query.withIds(written.map(_.persistedId).toSet), changes): Unit
    }

  private[service] def hasTriage: Boolean = settings.library.has(Feature.Triage)

  /** How many assets are in Triage, which is how many [[endTriage]] would sort */
  def triagedCount(): Int = librarySearch.count(new SearchQuery(params = SearchQuery.TRIAGE_VIEW))

  /** [[triagedCount]] over the Libraries that follow the Default */
  def triagedCountByDefault(): Int =
    repositoryService.getAll.map {
      repository =>
        RequestContext.repository.withValue(Some(repository)) {
          if settings.overrides.contains(Feature.Triage.setting) then 0 else triagedCount()
        }
    }.sum

  /**
   * Leaves nothing triaged in a Library that has Triage off, in one transaction, and answers how many assets it sorted: all of
   * Triage, as [[sortAssets]] sorts a selection. The assets in the Trash stay there, and are taken out of Triage and their
   * Sequences too, so that they come back as sorted ones, those in no folder in the root folder. Every Triaged folder, Location
   * and Category enters Browse, the empty ones as well.
   *
   * It runs as the switch is saved. The settings the readers see have changed by then, so whatever is written into Triage after
   * its reads finds the switch off, or had read it as on and looks again once it has committed ([[endTriageIfOffAfterCommit]]).
   * What a stopped server or a failure left is sorted by the next save, by the daily tasks and at the next start
   * ([[endTriageWhereOff]]).
   */
  def endTriage(): Int =
    txManager.withTransactionRetryingDeadlocks("The sort of all of Triage", IntakeService.COMPLETION_ATTEMPTS) {
      // Before the reads and row locks (**Lock order**)
      folderService.lockTree()
      if hasTriage then 0
      else
        val (inTrash, live) = assetService.getTriaged().partition(_.isRecycled)
        takeOutOfTriage(live ++ inTrash)
        statsService.transition(before = live, after = live.map(_.copy(isTriaged = false)))
        folderService.allEnterBrowse()
        locationService.allEnterBrowse()
        if live.nonEmpty || inTrash.nonEmpty then
          logger.info(
            s"Triage is off: sorted all ${live.size} assets in it, and took ${inTrash.size} in the Trash out of it. " +
              s"Repo: ${RequestContext.getRepository.name}")
        live.size
    }

  /** For a transaction that has written something triaged: [[endTriage]] once it commits, where Triage is off by then */
  def endTriageIfOffAfterCommit(): Unit = txManager.afterCommit(if !hasTriage then endTriage(): Unit)

  /**
   * [[endTriage]] in every Library with Triage off, for startup, the daily schedule and a save of the Settings; a failure is
   * logged
   */
  def endTriageWhereOff(): Unit =
    repositoryService.forEachRepositoryOrLog("Sorting what is left in Triage")(_ => if !hasTriage then endTriage(): Unit)
