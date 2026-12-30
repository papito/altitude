package altitude.core.service

import java.time.LocalDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.dao.AssetDao
import altitude.core.dao.ExternalFileDao
import altitude.core.models._
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.service.backup.BackupService
import altitude.core.service.filestore.FileStores
import altitude.core.service.filestore.FileStoreService
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.Sha256
import altitude.core.util.Util

class PurgeService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    externalFileDao: ExternalFileDao,
    librarySearch: LibrarySearchService,
    assetService: AssetService,
    statsService: StatsService,
    personService: PersonService,
    editRenderService: EditRenderService,
    purgePipeline: PurgePipelineService,
    fileStores: FileStores,
    backupService: BackupService,
    repositoryService: RepositoryService,
    history: LibraryHistoryService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def purgeRecycleBin(): Unit =
    logger.debug("Purging the recycle bin")
    purge(HistoryAction.TrashEmptied, None): Unit

  def purgeSelectedAssets(assetIds: Set[String]): Int =
    logger.debug(s"Purging selected assets: ${Util.inBrief(assetIds)}")
    purge(HistoryAction.AssetsPurged, Some(assetIds))

  private def purge(action: HistoryAction, assetIds: Option[Set[String]]): Int =
    purgeMarked(markForPurging(action)(assetService.getAssetsToPurge(assetIds)))

  private def purgeMarked(assets: List[Asset]): Int =
    txManager.afterCommit {
      if assets.nonEmpty then logger.info(s"Marked ${assets.size} assets for purging")
      queueForPurging(assets): Unit
    }
    assets.size

  def countPurge(query: SearchQuery): PurgeCount =
    txManager.asReadOnly {
      val assetIds = assetService.getIdsInTrash(librarySearch.matchingIds(query))
      val latestRecycle = assetService.getLatestRecycle.getOrElse(LocalDateTime.of(1970, 1, 1, 0, 0))
      PurgeCount(assetIds.size, PurgeBound(Sha256.ofSet(assetIds), latestRecycle))
    }

  def purgeMatching(query: SearchQuery, description: Option[String], confirmed: PurgeBound): Int =
    purgeMarked(librarySearch.onMatching("Purge", query, description) {
      assetIds =>
        markForPurging(HistoryAction.AssetsPurged) {
          val assets = assetService.getAssetsToPurge(Some(assetIds), Some(confirmed.recycledUpTo))
          if Sha256.ofSet(assets.map(_.persistedId)) != confirmed.digest then
            logger.info(s"Purge refused: the ${assets.size} assets it would take are not those counted for it")
            throw IllegalOperationException(Const.Msg.Err.PURGE_CHANGED)
          assets
        }
    })

  private def markForPurging(action: HistoryAction)(toPurge: => List[Asset]): List[Asset] =
    history.recording[List[Asset]](
      marked => Option.when(marked.nonEmpty)(history.entryFor(action, marked.map(_.persistedId).toSet))) {
      val assets = toPurge
      if assets.nonEmpty then
        val marked = Map(FieldConst.Asset.IS_PURGED -> true, FieldConst.Asset.STACK_PRIMARY_ID -> None)
        assetService.updateByQuery(Query.withIds(assets.map(_.persistedId).toSet), marked)

        statsService.transition(before = assets, after = Nil)
      assets
    }

  def purgeRecoverable(assets: List[Asset]): Int =
    txManager.withTransaction {
      val assetIds = assets.map(_.persistedId).toSet
      assetDao.endRecovery(assetIds): Unit
      externalFileDao.dropPlaces(assetIds): Unit
      txManager.afterCommit(queueForPurging(assets): Unit)
      assets.size
    }

  def deletePurgedAsset(assetId: String): Unit =
    txManager.withTransaction {
      if !assetService.lockPurged(assetId) then
        throw NotFoundException(s"Asset [$assetId] is no asset to purge: gone, not marked for purging, or a Recoverable asset")
      val people = personService.lockAssetPeople(Set(assetId))
      assetDao.leaveStackOf(assetId): Unit
      assetService.deleteById(assetId): Unit
      val deleted = personService.deleteUnnamedPeopleWithoutFaces(people)
      logger.debug(s"Deleted purged asset [$assetId] and ${deleted.size} unnamed people it left with no face")
    }
    editRenderService.forget(assetId)

  private def queueForPurging(assets: List[Asset], account: Option[User] = RequestContext.account.value): Int =
    val pipelineContext = PipelineContext(repository = RequestContext.getRepository, account = account)
    purgePipeline.enqueue(assets.map((_, pipelineContext)))

  def requeuePurgePending(): Unit =
    repositoryService.forEachRepositoryOrLog("Queueing the assets marked for purging again") {
      repository => if fileStores.isReachable(repository) then queuePurgePending(repository)
    }

  def requeuePurgePending(repositoryId: String): Unit = repositoryService.inRepository(repositoryId)(queuePurgePending)

  private def queuePurgePending(repository: Repository): Unit =
    val queued = queueForPurging(assetService.getPurgePending(), account = None)
    if queued > 0 then logger.info(s"Queueing again $queued assets that are marked for purging. Repo: ${repository.name}")

  def discardImport(asset: Asset, mayStillArrive: Boolean = false, keepsFiles: Boolean = false): Unit =
    asset.id.foreach {
      assetId =>
        txManager.withTransaction {
          if assetService.lockUnfinished(assetId) then
            personService.moveCoversOff(Set(assetId))
            personService.recycleFacesForAssets(Set(assetId))
            val marked = Map(FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> true)
            assetService.updateById(assetId, marked): Unit
            if keepsFiles then deletePurgedAsset(assetId)
            else txManager.afterCommit(purgeDiscarded(assetId, mayStillArrive))
        }
    }

  private def purgeDiscarded(assetId: String, mayStillArrive: Boolean): Unit =
    val deletes = List(
      () => personService.purgeFaceFiles(personService.getAllAssetFaces(assetId)),
      () => fileStores.of(RequestContext.getRepository).purgeAssetById(assetId))
    try
      FileStoreService.deleteEach(deletes)(_())
      if mayStillArrive then
        logger.debug(s"Asset [$assetId] of a discarded import stays marked for purging, as an upload may still arrive")
      else
        deletePurgedAsset(assetId)
        logger.debug(s"Discarded the import of asset [$assetId]")
    catch
      case failure: StorageException =>
        logger.warn(
          s"Asset [$assetId] of a discarded import stays marked for purging, because some of its files could not be deleted. " +
            failure.msg)
      case _: NotFoundException => logger.debug(s"The purge queue has deleted the discarded import of asset [$assetId]")

  def pruneDanglingAssets(): Unit =
    val isRestored = backupService.saved.isRestored
    repositoryService.forEachRepository {
      repository =>
        logger.debug(s"Pruning dangling assets. Repo: ${repository.name}")
        val danglingAssets = assetService.getDanglingAssets

        if danglingAssets.nonEmpty then logger.warn(s"Found ${danglingAssets.size} dangling assets")
        val keepsFiles = isRestored && danglingAssets.nonEmpty && !fileStores.isReachableOnceChecked(repository)
        danglingAssets.foreach {
          asset =>
            val files =
              if keepsFiles then ". Its files stay on the Object store, as the original server may have finished importing it"
              else ""
            logger.warn(s"Will prune: ${asset.persistedId} - ${asset.fileName}$files")
            discardImport(asset, keepsFiles = keepsFiles)
        }
    }
