package altitude.core.service

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.Success
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.ExternalFileDao
import altitude.core.dao.ExternalFolderDao
import altitude.core.dao.ScannedDirectoryDao.Placed
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.AssetWork
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileCounts
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderOverview
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalHistoryCause
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalRestore
import altitude.core.models.HistoryPosition
import altitude.core.models.ImportOrigin
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.ToRestore
import altitude.core.models.UnreadableOriginals
import altitude.core.models.User
import altitude.core.service.scan.Availability
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWatch
import altitude.core.service.scan.ExternalHistory
import altitude.core.service.scan.ExternalHistory.Listed
import altitude.core.service.scan.ExternalHistory.why
import altitude.core.service.scan.ExternalMemory
import altitude.core.service.scan.ExternalMoves
import altitude.core.service.scan.ExternalPurges
import altitude.core.service.scan.ExternalRefreshes
import altitude.core.service.scan.ExternalRemovals
import altitude.core.service.scan.ExternalReturns
import altitude.core.service.scan.ExternalRuns
import altitude.core.service.scan.ExternalScan
import altitude.core.service.scan.ExternalWatchers
import altitude.core.service.scan.FilesInFlight
import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.OwnerRules
import altitude.core.service.scan.PathRules
import altitude.core.service.scan.RealPaths
import altitude.core.service.scan.ScanResult
import altitude.core.service.scan.ScanRounds
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object ExternalFolderService:
  private val OVERLAP_WORDS = PathRules.OverlapWords(
    same = Const.Msg.Err.EXTERNAL_PATH_SAME,
    inside = Const.Msg.Err.EXTERNAL_PATH_INSIDE,
    contains = Const.Msg.Err.EXTERNAL_PATH_CONTAINS,
    reason = Const.ExternalFolder.PATH_OVERLAPS
  )

  private def overlapWordsOfDeleted(until: Option[LocalDateTime]): PathRules.OverlapWords =
    val E = Const.Msg.Err
    val follows = until.fold(E.EXTERNAL_PATH_BEING_PURGED)(end => E.EXTERNAL_PATH_RESTORABLE.format(Util.instantOf(end)))
    PathRules.OverlapWords(
      same = E.EXTERNAL_PATH_DELETED_SAME + follows,
      inside = E.EXTERNAL_PATH_DELETED_INSIDE + follows,
      contains = E.EXTERNAL_PATH_DELETED_CONTAINS + follows,
      reason = Const.ExternalFolder.PATH_OVERLAPS
    )

  export ExternalMemory.PATH_CHANGED
  export ExternalMemory.REMOVED

  private enum LookAgain(val after: FiniteDuration, val isDue: ExternalFileCounts => Boolean):
    case AtUnread extends LookAgain((Const.ExternalFolder.REST_SECONDS + 1).seconds, files => files.unread + files.changed > 0)

    case ForGone extends LookAgain((Const.ExternalFolder.GONE_REST_SECONDS + 1).seconds, _.gone > 0)

  private case class Upcoming(isAskedFor: Boolean, looks: List[LookAgain] = LookAgain.values.toList):
    def combinedWith(other: Upcoming): Upcoming =
      Upcoming(isAskedFor || other.isAskedFor, if looks.size < other.looks.size then other.looks else looks)

class ExternalFolderService(val app: Altitude):
  import ExternalFolderService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  private val txManager: TransactionManager = app.txManager
  private val F = FieldConst.ExternalFolder
  private val E = Const.Msg.Err

  protected def realPaths: RealPaths = app.realPaths

  protected def threads: ExecutionContext = app.importDispatcher

  protected def now(): Deadline = Deadline.now

  private val externalHistory = ExternalHistory(app)

  private val owners = OwnerRules(
    app,
    dao,
    "External folder",
    pausedForOwner = (id, owner, reason) =>
      externalHistory.record(
        id,
        ExternalHistoryKind.Paused,
        None,
        why(ExternalHistoryCause.pausedFor(reason, AccountSnapshot.of(owner))))
  )
  private val availability = Availability(
    app,
    dao,
    owners,
    "External folder",
    flipped = (id, problem) =>
      problem match
        case Some(reason) =>
          externalHistory.record(id, ExternalHistoryKind.Unavailable, None, why(ExternalHistoryCause.Problem(reason)))
        case None => externalHistory.record(id, ExternalHistoryKind.Available, None)
  )

  private val rounds = ScanRounds(
    "External folder",
    Settings.EXTERNAL_FOLDER_SCAN_INTERVAL,
    interval = () => app.settings.server.externalFolderScanInterval.minutes,
    scanAll = () => scanAll())

  private val originals = ExternalOriginals(app, open(_), isThere(_))
  export originals.{ contentOf, hasOriginal, linkOriginal, linkReturned, openOriginal, requireAsRead, setRefreshed, toImport }

  // If this were fully private, the Scala compiler would keep no field for it, and the tests read it by reflection
  private[service] val inFlight = FilesInFlight()
  private val memory = ExternalMemory(app, availability, inFlight)
  private val runs = ExternalRuns(
    app,
    rounds,
    availability,
    memory,
    problemOf =
      (externalFolder, own) => pathProblem(Path.of(externalFolder.path), own, directoriesInUse(externalFolder.id)).map(_.reason),
    describe = describe(_, _),
    now = () => now()
  )
  private val refreshes = ExternalRefreshes(app, inFlight)
  private val moves = ExternalMoves(app, memory, inFlight, refreshes)
  private val removals = ExternalRemovals(app, rounds, runs, memory, moves, externalHistory)
  private val returns = ExternalReturns(app, externalHistory)
  private val purges = ExternalPurges(app, memory, externalHistory)
  private val watchers = ExternalWatchers(rounds, look = lookOnChange(_, _), now = () => now())
  private val scans = ExternalScan(app, rounds, runs, memory, moves, removals, refreshes, returns, inFlight, watchers, threads)
  export externalHistory.prune as pruneHistory
  export purges.{ endWindows, toPurgeNow }
  export refreshes.ended as refreshEnded
  export removals.{ acceptChanges, holdInDetail, removalHold, removeGone }
  export scans.{ scan, settled }

  def add(spec: ExternalFolderSpec): ExternalFolder =
    realPaths.askAhead(directoriesInUse(self = None), app.service.backup.destination)
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val valid = validated(spec, self = None)
      owners.lockEditor()
      val added =
        dao.add(ExternalFolder(folderId = BaseDao.genId, path = valid.path, accountId = RequestContext.getAccount.persistedId))
      app.service.folder.addExternal(added, valid.name): Unit
      logger.info(
        s"Added External folder [${added.persistedId}] \"${valid.name}\" at ${added.path}. " +
          s"Repo: ${RequestContext.getRepository.persistedId}")
      added
    }

  def update(id: String, spec: ExternalFolderSpec): ExternalFolder =
    realPaths.askAhead(directoriesInUse(Some(id)), app.service.backup.destination)
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val stored = dao.getById(id)
      val valid = validated(spec, Some(stored))
      owners.lockEditor()
      locked(id): Unit
      app.service.folder.renameExternal(stored, valid.name): Unit
      dao.update(stored.copy(path = valid.path, accountId = RequestContext.getAccount.persistedId)): Unit
      if valid.path != stored.path then
        fileDao.lookAgain(id): Unit
        externalHistory.record(
          id,
          ExternalHistoryKind.PathEdited,
          externalHistory.admin,
          why(ExternalHistoryCause.MovedFrom(stored.path))): Unit
        txManager.afterCommit(watchers.drop(id))

      val moved = if valid.path == stored.path then "" else s", moved from ${stored.path}"
      logger.info(s"Edited External folder [$id] \"${valid.name}\" at ${valid.path}$moved")
      dao.getById(id)
    }

  def pause(id: String): Unit =
    txManager.withTransaction {
      val before = locked(id)
      dao.setPaused(id, isPaused = true, reason = None): Unit
      if !before.isPaused || before.statusReason.isDefined then
        externalHistory.record(id, ExternalHistoryKind.Paused, externalHistory.admin): Unit
      txManager.afterCommit(watchers.drop(id))
      logger.info(s"Paused External folder [$id]")
    }

  def resume(id: String): Unit =
    txManager.withTransaction {
      owners.lockEditor()
      val before = locked(id)
      owners.takeOver(id, before.accountId)
      dao.setPaused(id, isPaused = false, reason = None): Unit
      if before.isPaused then externalHistory.record(id, ExternalHistoryKind.Resumed, externalHistory.admin): Unit
      memory.countAnew(id)
      logger.info(s"Resumed External folder [$id]")
    }

  def retryFailed(id: String): Int =
    txManager.withTransaction {
      locked(id): Unit
      val retried = fileDao.rereadFailed(id)
      logger.info(s"External folder [$id]: $retried failed files are read again")
      retried
    }

  def remove(id: String): Int =
    var named = ""
    var assetIds = Set.empty[String]
    val at = Util.utcNow
    val removed = app.service.externalAsset.removeExternalAssets(id, at)(txManager.asReadOnly {
      val stored = dao.getById(id)
      named = s"External folder [$id] \"${app.service.folder.getById(stored.folderId).name}\" at ${stored.path}"
      assetIds = app.DAO.asset.getIdsOfExternalFolder(id, liveOnly = true)
      assetIds
    })(
      removedIds =>
        txManager.withTransaction {
          dao.setRemoved(id, at): Unit
          app.service.folder.recycleExternal(id)
          externalHistory.record(id, ExternalHistoryKind.Deleted, externalHistory.admin, assets = Some(removedIds.size)): Unit
        })
    watchers.drop(id)
    availability.forget(id)
    removals.forgetReasons(id)
    moves.forget(assetIds)
    val until = RecoveryWindow.of(app.settings.server).endOf(at.toLocalDateTime)
    logger.info(s"Removed $named with $removed assets, kept as Recoverable assets until $until; the files in its directory stay")
    removed

  def restore(id: String): ExternalRestore =
    realPaths.askAhead(directoriesInUse(Some(id)), app.service.backup.destination)
    val window = RecoveryWindow.of(app.settings.server)
    val by = RequestContext.getAccount.persistedId
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      app.service.folder.lockTree()
      val deleted = dao.findRemoved(id).orElse(dao.find(id)).getOrElse(throw externalHistory.noRowOf(id))
      requireRestorable(deleted, window)
      val name = app.service.folder.getById(deleted.folderId).name
      requireFree(deleted, name)
      owners.lockEditor()
      val restored = app.service.externalAsset.restoreExternalAssets(deleted)

      val locked = dao.lockRemoved(id).getOrElse(throw dao.notFound(id))
      requireRestorable(locked, window)
      val (takesOver, isPaused) = restoredAs(locked)
      val endsPause = locked.isPaused && !isPaused
      dao.setRestored(
        id,
        accountId = if takesOver then by else locked.accountId,
        isPaused = isPaused,
        statusReason = if endsPause then None else locked.statusReason): Unit
      fileDao.setDuplicates(restored.contentTaken.keySet): Unit
      memory.countAnew(id)
      val places = fileDao.placesOf(restored.contentTaken.keySet)
      val staying = restored.contentTaken.toList.flatMap {
        (assetId, holderId) =>
          val taken = ExternalReturns.Why.ContentTaken(assetId, holderId, isNewContent = false)
          places.get(assetId).map(Listed(_, Some(assetId), why(taken)))
      }
      externalHistory.record(
        id,
        ExternalHistoryKind.Restored,
        externalHistory.admin,
        assets = Some(restored.restored.size),
        files = staying): Unit

      txManager.afterCommit {
        val taken =
          if restored.contentTaken.isEmpty then ""
          else
            s", and ${restored.contentTaken.size} stay Recoverable assets, as other assets have their contents: " +
              Util.inBrief(restored.contentTaken.keys)
        logger.info(
          s"Restored External folder [$id] \"$name\" at ${deleted.path}, as account [$by] asked: " +
            s"${restored.restored.size} assets came back$taken")
        if takesOver then logger.info(s"External folder [$id] is owned by account [$by] from here on, who restored it")
        if !isPaused then
          try scanAndLookAgain(id, Upcoming(isAskedFor = true)): Unit
          catch case NonFatal(e) => logger.warn(s"No scan of External folder [$id] started as it was restored", e)
      }
      restored.copy(relPaths = places)
    }

  def toRestore(id: String): ToRestore =
    val window = RecoveryWindow.of(app.settings.server)
    txManager.asReadOnly {
      val stored = dao.findRemoved(id).orElse(dao.find(id)).getOrElse(throw externalHistory.noRowOf(id))
      ToRestore(
        stored,
        name = app.service.folder.getById(stored.folderId).name,
        assets = fileDao.recoverableRemembered(id).size,
        isPaused = restoredAs(stored)._2,
        refusal = refusalOf(stored, window)
      )
    }

  private def refusalOf(stored: ExternalFolder, window: RecoveryWindow): Option[String] =
    if !stored.isRemoved then Some(E.EXTERNAL_FOLDER_NOT_DELETED)
    else if stored.isPurged then Some(E.EXTERNAL_FOLDER_PURGED)
    else if !stored.removedAt.map(window.endOf).exists(_.isAfter(Util.utcNow.toLocalDateTime)) then Some(E.RECOVERY_WINDOW_ENDED)
    else None

  private def requireRestorable(stored: ExternalFolder, window: RecoveryWindow): Unit =
    refusalOf(stored, window).foreach(why => throw IllegalOperationException(why))

  private def restoredAs(deleted: ExternalFolder): (Boolean, Boolean) =
    val takesOver = !OwnerRules.mayOwn(app.DAO.user.getById(deleted.accountId))
    val endsPause = takesOver && deleted.isPaused && deleted.statusReason.isDefined
    (takesOver, deleted.isPaused && !endsPause)

  def purgeNow(target: PurgeNowTarget, shown: String): Set[String] =
    val purged = purges.purgeNow(target, shown)
    if !target.isInstanceOf[PurgeNowTarget.Assets] then finishRemovals()
    purged

  def history(
      filter: ExternalHistoryFilter,
      before: Option[HistoryPosition],
      limit: Int = Const.ExternalHistory.ENTRIES_PAGE): ExternalHistoryPage =
    externalHistory.entries(filter, before, limit)

  def historyThrough(filter: ExternalHistoryFilter, entryId: String): ExternalHistoryPage =
    externalHistory.through(filter, entryId)

  def entryFiles(entryId: String, after: Option[ExternalHistoryFiles.After] = None): ExternalHistoryFiles =
    externalHistory.files(entryId, after, purges.heldOpen)

  def entryOf(externalFolderId: String, entryId: String): ExternalHistoryEntry =
    externalHistory.entryOf(externalFolderId, entryId)

  def finishRemovals(): Unit =
    try
      val latestEnded = RecoveryWindow.of(app.settings.server).latestEnded(Util.utcNow.toLocalDateTime)
      txManager.asReadOnly(dao.cleared(latestEnded)).foreach(finishRemoval(_, latestEnded))
    catch case NonFatal(failure) => logger.error("Cannot read which removed External folders are to be deleted", failure)

  private def finishRemoval(id: String, latestEnded: java.time.LocalDateTime): Unit =
    try
      val isDeleted = txManager.withTransaction {
        app.service.folder.lockTree()
        dao.lock(id, toDelete = true).filter(_ => dao.isCleared(id, latestEnded)).exists {
          _ =>
            app.service.folder.deleteExternal(id)
            dao.deleteById(id) > 0
        }
      }
      if isDeleted then logger.info(s"Deleted External folder [$id], which was removed: nothing of it is left to purge")
    catch case NonFatal(failure) => logger.error(s"Cannot delete External folder [$id], which was removed", failure)

  private def logUnfinished(): Unit =
    val window = RecoveryWindow.of(app.settings.server)
    val now = Util.utcNow.toLocalDateTime
    txManager.asReadOnly(dao.removed().map(one => (one, app.DAO.asset.countOfExternalFolder(one.persistedId)))).foreach {
      case (removed, (recoverable, toPurge)) =>
        val waits = s"External folder [${removed.persistedId}] at ${removed.path} was removed and waits for"
        removed.removedAt.filter(_ => !removed.isPurged).map(window.endOf).filter(_.isAfter(now)) match
          case _ if toPurge > 0 => logger.info(s"$waits $toPurge of its assets to be purged")
          case Some(end) => logger.debug(s"$waits its Recovery window to end at $end, with $recoverable Recoverable assets")
          case None if recoverable > 0 => logger.debug(s"$waits the daily job to purge its $recoverable Recoverable assets")
          case None => logger.info(s"$waits an Import of it to close")
    }

  def getById(id: String): ExternalFolder =
    txManager.asReadOnly {
      dao.getById(id)
    }

  def getIncludingDeleted(id: String): ExternalFolder =
    txManager.asReadOnly {
      dao.find(id).orElse(dao.findRemoved(id)).getOrElse(throw externalHistory.noRowOf(id))
    }

  def overview(id: String): ExternalFolderOverview =
    txManager.asReadOnly {
      val externalFolder = dao.getById(id)
      ExternalFolderOverview(
        externalFolder,
        name = app.service.folder.getById(externalFolder.folderId).name,
        status = statusOf(externalFolder),
        files = fileDao.countsOf(id),
        unreadable = dao.closedDirectories(id).map(_.relPath).sorted,
        hold = holdInDetail(id),
        window = RecoveryWindow.of(app.settings.server),
        watchProblem = watchers.problemOf(id)
      )
    }

  def workOf(id: String): AssetWork =
    txManager.asReadOnly {
      app.DAO.asset.getWork(app.DAO.asset.getIdsOfExternalFolder(dao.getById(id).persistedId, liveOnly = true))
    }

  private def locked(id: String): ExternalFolder = dao.lock(id).getOrElse(throw dao.notFound(id))

  def all(): List[ExternalFolder] =
    txManager.asReadOnly {
      dao.all()
    }

  def statuses(): Map[String, ExternalFolderStatus] =
    all().map(externalFolder => externalFolder.folderId -> statusOf(externalFolder)).toMap

  def statusIfAny(id: String): Option[ExternalFolderStatus] = txManager.asReadOnly(dao.find(id)).map(statusOf)

  def unreadable(assets: Iterable[Asset]): UnreadableOriginals =
    unreadableOf(assets.filter(_.isExternal).map(_.persistedId).toSet)

  def unreadableOf(externalAssetIds: Set[String]): UnreadableOriginals =
    if externalAssetIds.isEmpty then UnreadableOriginals()
    else
      txManager.asReadOnly {
        fileDao.unreadableOf(externalAssetIds)
      }

  private def statusOf(externalFolder: ExternalFolder): ExternalFolderStatus =
    if externalFolder.isPaused || !app.isImportEnabled then ExternalFolderStatus.Paused
    else if externalFolder.isUnavailable then ExternalFolderStatus.Unavailable
    else if externalFolder.heldUpTo.isDefined then ExternalFolderStatus.OnHold
    else if rounds.scanning.contains(externalFolder.persistedId) then ExternalFolderStatus.Scanning
    else ExternalFolderStatus.Available

  def pauseOwnedBy(owner: User, reason: String, by: User): Unit =
    externalHistory.pausedFor(owner, reason, by): Unit
    owners.pauseOwnedBy(owner.persistedId, reason)
    txManager.afterCommit(if watchers.ids.nonEmpty then dropWatchersOfOthers(_ => ()))

  def passOn(fromAccountId: String, toAccountId: String): Unit =
    owners.passOn(fromAccountId, toAccountId)

  def everywhere(): List[Placed] =
    txManager.asReadOnly {
      dao.everywhere()
    }

  def directories(): List[PathRules.InUse] = inUse(_ => true)

  private def inUse(isAmong: Placed => Boolean): List[PathRules.InUse] =
    val (window, now) = (RecoveryWindow.of(app.settings.server), Util.utcNow.toLocalDateTime)
    everywhere().filterNot(_.isLibraryDeleted).filter(isAmong).map {
      placed =>
        val words = if placed.isRemoved then overlapWordsOfDeleted(placed.restorableUntil(window, now)) else OVERLAP_WORDS
        PathRules.InUse.of(placed, words)
    }

  def remembered(externalFolder: Placed): Iterable[ExternalFile] =
    txManager.asReadOnly {
      RequestContext.repository.withValue(Some(app.DAO.repository.getStored(externalFolder.repositoryId))) {
        fileDao.memoryOf(externalFolder.id).values
      }
    }

  def requireOpen(id: String): ExternalFolder =
    txManager.withTransaction {
      app.service.folder.lockTree()
      val externalFolder = dao.find(id).getOrElse(throw ExternalFolderClosedException(E.EXTERNAL_FOLDER_REMOVED))
      if externalFolder.isPaused then throw ExternalFolderClosedException(E.EXTERNAL_FOLDER_PAUSED)
      externalFolder
    }

  def requireOpenFor(file: ImportOrigin.Source.External): Unit =
    if requireOpen(file.externalFolderId).path != file.directory then throw ExternalFolderClosedException(E.EXTERNAL_FOLDER_MOVED)

  def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = originals.describe(externalFolder, file)

  protected def isThere(directory: Path): Boolean = Files.isDirectory(directory)

  protected def open(file: Path): FileChannel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

  def start(
      schedule: ScanRounds.Schedule = ScanRounds.onActorSystem(app.actorSystem)(using threads),
      watch: Option[DirectoryWatch.Open] = None): Future[Unit] =
    watch.foreach(watchers.start)
    rounds.start(schedule)
    lastRound.get.transform(_ => Success(if !rounds.isStopping then endRecoveryWindows()))(using threads)

  def endRecoveryWindows(): Unit =
    try
      app.service.repository.forEachRepository {
        repository =>
          try purges.endWindows(): Unit
          catch case NonFatal(e) => logger.error(s"Ending the Recovery windows failed. Repo: ${repository.name}", e)
          finishRemovals()
      }
    catch case NonFatal(e) => logger.error("Ending the Recovery windows of every repository failed", e)

  def stop(): Unit =
    watchers.stop()
    rounds.stop()

  def scanAll(): Unit =
    given ExecutionContext = threads
    val scans = mutable.ListBuffer[Future[ScanResult]]()
    dropWatchersOfOthers {
      toScan =>
        finishRemovals()
        logUnfinished()
        scans ++= toScan.map(externalFolder => scan(externalFolder.persistedId))
    }
    lastRound.set(Future.sequence(scans.map(_.transform(_ => Success(())))).map(_ => ()))

  def scanLibrary(repositoryId: String): Unit =
    rounds.between(Duration.Zero)(app.service.repository.inRepository(repositoryId) {
      repository => all().filterNot(_.isPaused).foreach(externalFolder => lookOnChange(repository, externalFolder.persistedId))
    })

  private val lastRound = AtomicReference[Future[Unit]](Future.unit)

  private def dropWatchersOfOthers(work: List[ExternalFolder] => Unit): Unit =
    val watched = watchers.ids
    val toScan = mutable.Set.empty[String]
    app.service.repository.forEachRepository {
      _ =>
        val open = all().filterNot(_.isPaused)
        toScan ++= open.map(_.persistedId)
        work(open)
    }
    (watched -- toScan).foreach(watchers.drop)

  def scanNow(id: String): Future[ScanResult] =
    if statusOf(getById(id)) == ExternalFolderStatus.Paused then throw IllegalOperationException(E.EXTERNAL_FOLDER_PAUSED)
    app.service.fileStores.refuseUnreachable(RequestContext.getRepository)
    scanAndLookAgain(id, Upcoming(isAskedFor = true))

  private def lookOnChange(repository: Repository, id: String): Unit =
    RequestContext.repository.withValue(Some(repository))(scanAndLookAgain(id, Upcoming(isAskedFor = false))): Unit

  private val scansWaiting = ConcurrentHashMap[String, Upcoming]()

  private def scanAndLookAgain(id: String, upcoming: Upcoming): Future[ScanResult] =
    val repository = RequestContext.getRepository
    def later(next: Upcoming): Unit =
      RequestContext.repository.withValue(Some(repository))(scanAndLookAgain(id, next)): Unit

    def afterTheOneThatRuns(): Unit =
      scansWaiting.merge(id, upcoming, _.combinedWith(_)): Unit
      rounds.afterScan(id)(Option(scansWaiting.remove(id)).foreach(later))
      logger.debug(s"A scan of External folder [$id] waits for the running one to end")

    scan(id, whereOneRuns = afterTheOneThatRuns(), isAskedFor = upcoming.isAskedFor).andThen {
      case Success(ScanResult.Scanned(_)) =>
        RequestContext.repository.withValue(Some(repository)) {
          val files = txManager.asReadOnly(fileDao.countsOf(id))
          upcoming.looks.dropWhile(!_.isDue(files)) match
            case look :: rest => rounds.between(look.after)(later(Upcoming(isAskedFor = false, rest)))
            case Nil =>
        }
    }(using threads)

  private def validated(spec: ExternalFolderSpec, self: Option[ExternalFolder]): ExternalFolderSpec =
    val refused = ValidationException()

    val path = PathRules.accepted(spec.path)(pathProblem(_, OwnDirectories.of(app), directoriesInUse(self.flatMap(_.id))))
    path.left.foreach(error => refused.errors += F.PATH -> error)

    val name = topName(spec.name, self.map(_.folderId))
    name.left.foreach(error => refused.errors += F.NAME -> error)

    refused.trigger()
    ExternalFolderSpec(name.toOption.get, path.toOption.get)

  private def topName(name: String, topId: Option[String]): Either[String, String] =
    if name.trim.isEmpty then Left(Const.Msg.Err.VALUE_REQUIRED)
    else
      try Right(app.service.folder.externalName(name, topId))
      catch
        case invalid: ValidationException => Left(invalid.message)
        case taken: DuplicateException => Left(taken.message.getOrElse(Const.Msg.Err.FOLDER_NAME_EXISTS))

  private def requireFree(deleted: ExternalFolder, name: String): Unit =
    val refused = ValidationException()
    PathRules
      .overlap(Path.of(deleted.path), OwnDirectories.of(app), directoriesInUse(deleted.id), realPaths)
      .foreach(problem => refused.errors += F.PATH -> problem.error)
    topName(name, Some(deleted.folderId)).left.foreach(error => refused.errors += F.NAME -> error)
    refused.trigger()

  private def pathProblem(path: Path, own: OwnDirectories, inUse: => List[PathRules.InUse]): Option[PathRules.PathProblem] =
    PathRules.unreadable(path).orElse(PathRules.overlap(path, own, inUse, realPaths))

  private def directoriesInUse(self: Option[String]): List[PathRules.InUse] =
    def forReason(reason: String)(inUse: PathRules.InUse) = inUse.copy(words = inUse.words.copy(reason = reason))

    val context = RequestContext.getRepository.persistedId
    app.service.watchFolder.directories().map(forReason(Const.ExternalFolder.PATH_OVERLAPS_WATCH_FOLDER)) :::
      inUse(placed => placed.repositoryId == context && !placed.isRemoved && !self.contains(placed.id))
        .map(forReason(Const.ExternalFolder.PATH_OVERLAPS_ANOTHER))
