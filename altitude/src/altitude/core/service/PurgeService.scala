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

/**
 * Deletes assets for good: those in the Trash, Recoverable assets that nothing brings back any more, and what an import that
 * never completed has written. Each is marked for purging and handed to the purge queue (`PurgePipelineService`), or its files go
 * here, and [[deletePurgedAsset]] deletes its row last.
 */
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
    repositoryService: RepositoryService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def purgeRecycleBin(): Unit =
    logger.debug("Purging the recycle bin")
    purge(None): Unit

  /**
   * Purges the assets in the Trash among the IDs and answers how many it marked for purging. An ID that is not in the Trash, or
   * is no asset of the Library, is left out, not refused; [[idsInTrash]] says beforehand which it would take.
   */
  def purgeSelectedAssets(assetIds: Set[String]): Int =
    logger.debug(s"Purging selected assets: ${Util.inBrief(assetIds)}")
    purge(Some(assetIds))

  /**
   * The assets among the IDs that are in the Trash now, without those marked for purging: what a purge of them would take
   * ([[purgeSelectedAssets]]) and a restore would read (`LibraryService.restoreRecycledAssets`), which the confirmation of either
   * is of
   */
  def idsInTrash(assetIds: Set[String]): Set[String] = assetService.getIdsInTrash(assetIds)

  /**
   * Marks the assets in the Trash, or those of them among the IDs, and hands them to the purge queue once that has committed.
   * Answers how many it marked.
   */
  private def purge(assetIds: Option[Set[String]]): Int =
    purgeMarked(txManager.withTransaction(markForPurging(assetService.getAssetsToPurge(assetIds))))

  /**
   * Hands assets to the purge queue once the transaction that marked them has committed, or the caller's that it joined
   * (`TransactionManager.afterCommit`); answers how many there are. Not before: the queue's last step deletes only a row that it
   * finds marked ([[deletePurgedAsset]]), and on PostgreSQL a marking not yet committed is not found, so the asset would wait for
   * the daily job.
   */
  private def purgeMarked(assets: List[Asset]): Int =
    txManager.afterCommit {
      if assets.nonEmpty then logger.info(s"Marked ${assets.size} assets for purging")
      queueForPurging(assets): Unit
    }
    assets.size

  /**
   * How many assets a purge of everything a search matches would take now, with what holds the purge to them once it is confirmed
   * ([[purgeMatching]]). All of it is read from one snapshot, so no asset counted was recycled later than the time handed on.
   */
  def countPurge(query: SearchQuery): PurgeCount =
    txManager.asReadOnly {
      val assetIds = idsInTrash(librarySearch.matchingIds(query))
      // A Trash with no stamped asset is held to a time before any recycle
      val latestRecycle = assetService.getLatestRecycle.getOrElse(LocalDateTime.of(1970, 1, 1, 0, 0))
      PurgeCount(assetIds.size, PurgeBound(Sha256.ofSet(assetIds), latestRecycle))
    }

  /**
   * Purges the assets of the Trash a search matches (`LibrarySearchService.onMatching`), as [[purgeSelectedAssets]] does a
   * selection: marked in the transaction, and handed to the purge queue once it has committed. Answers how many it marked.
   *
   * Nothing brings a purged asset back, so unlike the other operations this one takes the assets counted for its confirmation
   * ([[countPurge]]) or none. An asset recycled later than the latest recycle in the Trash was then is left there and stops
   * nothing. Where the rest are not the very assets counted, the purge is refused (`IllegalOperationException`): one counted has
   * left the Trash or was recycled again, or one not counted has come to match. That one was in the Trash all along (its folder
   * moved, its Person was merged), or its stamp does not tell that it came later: its recycle had not committed when the Trash
   * was counted, or the clock was set back.
   */
  def purgeMatching(query: SearchQuery, description: Option[String], confirmed: PurgeBound): Int =
    purgeMarked(librarySearch.onMatching("Purge", query, description) {
      assetIds =>
        val assets = assetService.getAssetsToPurge(Some(assetIds), Some(confirmed.recycledUpTo))
        if Sha256.ofSet(assets.map(_.persistedId)) != confirmed.digest then
          logger.info(s"Purge refused: the ${assets.size} assets it would take are not those counted for it")
          throw IllegalOperationException(Const.Msg.Err.PURGE_CHANGED)
        markForPurging(assets)
    })

  /**
   * Marks these assets of the Trash, whose rows are locked, for purging and takes them out of the recycled stats. From here they
   * are out of every library operation; the purge queue deletes their files and rows.
   */
  private def markForPurging(assets: List[Asset]): List[Asset] =
    if assets.nonEmpty then
      // Out of their Stacks too, so that no change of one writes an asset that the purge queue is about to delete
      val marked = Map(FieldConst.Asset.IS_PURGED -> true, FieldConst.Asset.STACK_PRIMARY_ID -> None)
      assetService.updateByQuery(Query.withIds(assets.map(_.persistedId).toSet), marked)

      statsService.transition(before = assets, after = Nil)
    assets

  /**
   * Purges Recoverable assets whose Recovery windows have ended, or that an Admin purges now, whose rows the caller's transaction
   * has locked as such (`AssetService.lockRecoverableAmong`): they are none any more, each row written once
   * (`AssetDao.endRecovery`), and where their files were is forgotten. Once that has committed they are handed to the purge
   * queue, as any asset marked for purging, whose first step moves the covers off their Faces; what was kept of their memberships
   * and covers goes with their rows. A server that stops between the two queues them at its next start ([[requeuePurgePending]]),
   * as they are not Recoverable assets any more.
   *
   * They were taken out of the stats when they were removed. One statement for each table however many they are, as a deleted
   * External folder may have as many as its directory had files. Answers how many.
   */
  def purgeRecoverable(assets: List[Asset]): Int =
    txManager.withTransaction {
      val assetIds = assets.map(_.persistedId).toSet
      assetDao.endRecovery(assetIds): Unit
      externalFileDao.dropPlaces(assetIds): Unit
      // With the Admin who purges them now, as the Trash's purge is queued with its account; the end of their windows has none
      txManager.afterCommit(queueForPurging(assets): Unit)
      assets.size
    }

  /**
   * The purge's last step for an asset: deletes its row, which cascades to its Faces and its Edit, and then the unnamed people it
   * leaves with no Face. A named person keeps their row and name with no Face, still someone a Face can be given to.
   *
   * The asset is locked first, as a library operation locks its assets before their people: marked for purging, it is in no
   * library operation, but an account write may hold it, rewriting the importer records or the owner of the account's assets.
   * Then the people of its Faces (`PersonService.lockAssetPeople`, whoever has the Faces once locked), before the delete
   * row-locks the Faces: people, then their Faces, the order a merge or a correction takes them in. A Face an import gives one of
   * them meanwhile either has committed, and they keep it, or waits and then finds them gone.
   *
   * Only a row so locked is deleted (`AssetService.lockPurged`). Any other is not found, and nothing of it is touched: one gone
   * already, one not marked for purging, and a Recoverable asset, which is marked so but is not purged while it is one.
   */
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

  /** Hands assets marked for purging to the purge queue, with the context account, if any, as the pipeline's */
  private def queueForPurging(assets: List[Asset], account: Option[User] = RequestContext.account.value): Int =
    val pipelineContext = PipelineContext(repository = RequestContext.getRepository, account = account)
    purgePipeline.enqueue(assets.map((_, pipelineContext)))

  /**
   * Queues again, in every repository, the assets marked for purging that are still there and not in the queue: the app stopped
   * before the purge queue deleted them, or their files or their row could not be deleted, those of a discarded import among them
   * ([[discardImport]]). For startup and the daily schedule, as `FolderService.deleteSpentFolders` is. They were taken out of the
   * stats when they were marked. A Recoverable asset is marked so too, and is left out: it is not purged while it is one.
   *
   * So is a Library that is not Reachable: its assets are queued once it is, as they would hold up the queue that all Libraries
   * share.
   */
  def requeuePurgePending(): Unit =
    repositoryService.forEachRepositoryOrLog("Queueing the assets marked for purging again") {
      repository => if fileStores.isReachable(repository) then queuePurgePending(repository)
    }

  /** [[requeuePurgePending]] for one Library, as its files can be reached again */
  def requeuePurgePending(repositoryId: String): Unit = repositoryService.inRepository(repositoryId)(queuePurgePending)

  private def queuePurgePending(repository: Repository): Unit =
    // No request queues them, so no account does: a Library has no owner to stand in for one
    val queued = queueForPurging(assetService.getPurgePending(), account = None)
    if queued > 0 then logger.info(s"Queueing again $queued assets that are marked for purging. Repo: ${repository.name}")

  /**
   * Undoes what an asset's import wrote, for an asset the pipeline dropped or a crash cut off; nothing for one never persisted or
   * already complete. In one transaction it locks the asset's row while it is unfinished, then the people of its faces (assets
   * before people, **Lock order**), so a face another import gives one of them meanwhile keeps that person; moves covers off its
   * faces as a purge does; gives back its face counts; and marks it for purging, so that its content can be imported again at
   * once. Its files go after the commit, and its row last. Stats need nothing: an asset counts once its import completes.
   *
   * With `mayStillArrive` an upload of one of its files has failed, which the Object store may finish all the same after they are
   * deleted. The row then stays, for a later purge to look for them once more ([[requeuePurgePending]]). With `keepsFiles` its
   * files stay, and its row goes at once, so that no later purge finds them by it.
   */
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

  /** Where a file cannot be deleted, as in an outage of its Object store, the asset is left for [[requeuePurgePending]] too */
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

  /**
   * Discards, in every repository, the imports a crash or a shutdown cut off before they completed ([[discardImport]]). On a
   * restored server that has not taken the files of a Library over, the original one may have completed them since the Backup, so
   * their files stay: they may be the only copy.
   */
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
