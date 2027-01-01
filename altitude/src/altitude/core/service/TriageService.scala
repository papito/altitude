package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.FeatureOffException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.dao.AssetDao
import altitude.core.models._
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.TriageSubset
import altitude.core.util.Util

class TriageService(
    txManager: TransactionManager,
    settings: SettingsService,
    assetDao: AssetDao,
    searchService: SearchService,
    librarySearch: LibrarySearchService,
    assetService: AssetService,
    sequenceService: SequenceService,
    folderService: FolderService,
    locationService: LocationService,
    statsService: StatsService,
    repositoryService: RepositoryService,
    history: LibraryHistoryService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def triageSummary(): TriageSummary =
    txManager.asReadOnly {
      val summary = searchService.triageSummary(triageView)
      logger.debug(s"Triage summary: $summary")
      summary
    }

  def resultCount(): Int = txManager.asReadOnly(searchService.count(triageView))

  def triageTodos(assetIds: Set[String]): Map[String, Seq[TriageSubset]] =
    txManager.asReadOnly {
      val todos = searchService.triageTodos(triageView, assetIds)
      logger.debug(
        s"Triage to-dos of ${assetIds.size} assets: ${todos.size} in Triage, ${todos.count(_._2.nonEmpty)} with a to-do")
      todos
    }

  private def triageView: SearchQuery = searchService.withResolvedScope(new SearchQuery(params = SearchQuery.TRIAGE_VIEW))

  def sortAssets(assetIds: Set[String]): LibraryChange.Sort =
    txManager.withTransaction {
      folderService.lockTree()
      val sort = sortInTurn(assetIds)
      if sort.numOfAssets > 0 then logger.info(s"Sorted ${sort.numOfAssets} assets out of Triage")
      sort
    }

  def sortMatching(query: SearchQuery, description: Option[String]): LibraryChange.Sort =
    if !query.isTriageView then throw IllegalOperationException(Const.Msg.Err.SORT_OUTSIDE_TRIAGE)

    librarySearch.onMatching("Sort", query, description)(sortInTurn)

  private def sortInTurn(assetIds: Set[String]): LibraryChange.Sort =
    history.recordingChange {
      val assetsToSort = assetService.getAssetsToSort(assetIds)
      logger.debug(s"Sorting assets out of Triage: ${Util.inBrief(assetIds)}, ${assetsToSort.length} to sort")

      val leavingStack = takeOutOfTriage(assetsToSort)
      statsService.transition(before = assetsToSort, after = assetsToSort.map(_.copy(isTriaged = false)))

      val foldersIntoBrowse = folderService.enterBrowse(assetsToSort.map(_.folderId).filter(_.nonEmpty).toSet)
      val sortedIds = assetsToSort.map(_.persistedId).toSet
      val locationsIntoBrowse = locationService.enterBrowse(locationService.getMemberships(sortedIds).keySet)

      LibraryChange.Sort(
        from = assetsToSort.groupMap(_.folderId)(_.persistedId).map((folderId, assetIds) => folderId -> assetIds.toSet),
        sequenceOf = assetsToSort.flatMap(asset => asset.sequenceId.map(asset.persistedId -> _)).toMap,
        primaryOf = StackRule.primariesOf(assetsToSort, leavingStack),
        foldersIntoBrowse,
        locationsIntoBrowse
      )
    }

  private def folderOnceSorted(folderId: String): String =
    if folderId.isEmpty then RequestContext.getRepository.rootFolderId else folderId

  private def takeOutOfTriage(assets: List[Asset]): Set[String] =
    val sorted = Map[String, Any](FieldConst.Asset.IS_TRIAGED -> false, FieldConst.Asset.SEQUENCE_ID -> None)
    def placeOf(asset: Asset): Option[Place] =
      Option.unless(asset.isRecycled)(Place(folderOnceSorted(asset.folderId), isTriaged = false))
    val leavingStack = StackRule.settle(assets, Nil, placeOf).leaving
    assets.groupBy(asset => (asset.folderId.isEmpty, leavingStack.contains(asset.persistedId))).foreach {
      case ((isFolderless, leavesStack), written) =>
        val changes =
          sorted ++ Option.when(isFolderless)(FieldConst.Asset.FOLDER_ID -> RequestContext.getRepository.rootFolderId) ++
            Option.when(leavesStack)(FieldConst.Asset.STACK_PRIMARY_ID -> None)
        assetService.updateByQuery(Query.withIds(written.map(_.persistedId).toSet), changes): Unit
    }
    leavingStack

  def undoSort(sort: LibraryChange.Sort): (Set[String], Boolean) =
    txManager.withTransaction {
      assetDao.lockSequences()
      folderService.lockTree()
      requireTriage()
      endTriageIfOffAfterCommit()

      val folderOf = sort.from.flatMap((folderId, assetIds) => assetIds.map(_ -> folderId))
      val locked = assetService.lockLiveStacks(folderOf.keySet ++ sort.primaryOf.values)

      def isAsSorted(asset: Asset): Boolean =
        !asset.isTriaged && folderOf.get(asset.persistedId).exists(folderId => asset.folderId == folderOnceSorted(folderId))

      val (goingBack, staying) = locked.partition(isAsSorted)
      val inTriage = StackRule
        .restacked(goingBack, sort.primaryOf, locked)
        .map(asset => asset.copy(folderId = folderOf(asset.persistedId), isTriaged = true))
      val stamps = sequenceService.stampsOf(sort.sequenceOf, inTriage)
      val back = inTriage.map(asset => asset.copy(sequenceId = stamps.get(asset.persistedId)))
      assetService.putBack(back, staying)
      statsService.transition(before = goingBack, after = back)

      val folders = folderService.returnToTriage(sort.foldersIntoBrowse)
      val locations = locationService.returnToTriage(sort.locationsIntoBrowse)
      (back.map(_.persistedId).toSet, folders.nonEmpty || locations.nonEmpty)
    }

  private[service] def hasTriage: Boolean = settings.library.has(Feature.Triage)

  private[service] def requireTriage(): Unit = if !hasTriage then throw FeatureOffException(Feature.Triage)

  def triagedCount(): Int = librarySearch.count(new SearchQuery(params = SearchQuery.TRIAGE_VIEW))

  def triagedCountByDefault(): Int =
    repositoryService.getAll.map {
      repository =>
        RequestContext.repository.withValue(Some(repository)) {
          if settings.overrides.contains(Feature.Triage.setting) then 0 else triagedCount()
        }
    }.sum

  def endTriage(): Int =
    txManager.withTransactionRetryingDeadlocks("The sort of all of Triage", IntakeService.COMPLETION_ATTEMPTS) {
      folderService.lockTree()
      if hasTriage then 0
      else
        val (inTrash, live) = assetService.getTriaged().partition(_.isRecycled)
        takeOutOfTriage(live ++ inTrash): Unit
        statsService.transition(before = live, after = live.map(_.copy(isTriaged = false)))
        folderService.allEnterBrowse()
        locationService.allEnterBrowse()
        if live.nonEmpty || inTrash.nonEmpty then
          logger.info(
            s"Triage is off: sorted all ${live.size} assets in it, and took ${inTrash.size} in the Trash out of it. " +
              s"Repo: ${RequestContext.getRepository.name}")
        live.size
    }

  def endTriageIfOffAfterCommit(): Unit = txManager.afterCommit(if !hasTriage then endTriage(): Unit)

  def endTriageWhereOff(): Unit =
    repositoryService.forEachRepositoryOrLog("Sorting what is left in Triage")(_ => if !hasTriage then endTriage(): Unit)
