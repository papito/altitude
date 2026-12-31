package altitude.core.service

import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters._
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.dao.ScannedDirectoryDao.Placed
import altitude.core.dao.WatchFolderDao
import altitude.core.dao.WatchFolderFileDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.DeletedExternalFolder
import altitude.core.models.Folder
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryProperty
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportSource
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.NamedPath
import altitude.core.models.OriginalFile
import altitude.core.models.RecoveryWindow
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.User
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderCard
import altitude.core.models.WatchFolderFile
import altitude.core.models.WatchFolderSpec
import altitude.core.models.WatchFolderStatus
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.DropCause.Kind
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.scan.Availability
import altitude.core.service.scan.Compared
import altitude.core.service.scan.DirectoryWalk
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.Listings
import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.OwnerRules
import altitude.core.service.scan.PathRules
import altitude.core.service.scan.RealPaths
import altitude.core.service.scan.ScanRounds
import altitude.core.service.scan.ScanRun
import altitude.core.service.scan.ScanRun.Taken
import altitude.core.service.scan.ShownFiles
import altitude.core.service.scan.ShownFiles.Verdict
import altitude.core.transactions.TransactionManager
import altitude.core.util.DaemonThreads
import altitude.core.util.Sha256
import altitude.core.util.Util

object WatchFolderService:
  export altitude.core.service.scan.ScanResult

  private case class InFlight(watchFolderId: String, file: Found, foundAt: Instant)

  private case class Due(files: List[InFlight], kept: List[InFlight])

  private class Run(val watchFolder: WatchFolder, val files: List[Found], val foundAt: Map[String, Instant], val scan: ScanRun)

  private enum Settled:
    case InLibrary(file: OriginalFile)
    case Now(state: WatchFileState)
    case Failed, Untouched

  private val LAST_SEEN_STEP = java.time.Duration.ofDays(1)

  // NFS and SMB clients can list a directory from a cache that is up to a minute old. Without this wait, a new file that an
  // External folder has as well could look absent from it, and be deleted.
  private val REST_TO_DELETE = java.time.Duration.ofSeconds(Const.WatchFolder.REST_TO_DELETE_SECONDS)

  private val OVERLAP_WORDS = PathRules.OverlapWords(
    same = Const.Msg.Err.WATCH_PATH_SAME,
    inside = Const.Msg.Err.WATCH_PATH_INSIDE,
    contains = Const.Msg.Err.WATCH_PATH_CONTAINS,
    reason = Const.WatchFolder.PATH_OVERLAPS
  )

  val REMOVED = "the Watch folder was removed"

  val PATH_CHANGED = "the Watch folder's path was changed"

class WatchFolderService(val app: Altitude):
  import WatchFolderService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: WatchFolderDao = app.DAO.watchFolder
  private val fileDao: WatchFolderFileDao = app.DAO.watchFolderFile
  private val txManager: TransactionManager = app.txManager
  private val F = FieldConst.WatchFolder

  private given ExecutionContext = app.importDispatcher

  protected def realPaths: RealPaths = app.realPaths

  protected val listings: Listings = Listings()

  private val deletions: ExecutionContext =
    ExecutionContext.fromExecutor(Executors.newSingleThreadExecutor(DaemonThreads.named("watch-folder-deletions")))

  private def history: LibraryHistoryService = app.service.libraryHistory

  private val owners = OwnerRules(app, dao, "Watch folder")
  private val availability = Availability(app, dao, owners, "Watch folder", changed = () => changed())

  private val rounds = ScanRounds(
    "Watch folder",
    Settings.WATCH_FOLDER_SCAN_INTERVAL,
    interval = () => app.settings.server.watchFolderScanInterval.minutes,
    scanAll = () => scanAll())

  private val scanning = rounds.scanning

  private val inFlight = ConcurrentHashMap[String, InFlight]()

  private val keeping = ConcurrentHashMap[(String, String), Option[Path]]()

  private lazy val shown = ShownFiles(app, listings)

  private val listeners = CopyOnWriteArrayList[String => Unit]()

  def add(spec: WatchFolderSpec): WatchFolder =
    realPaths.askAhead(inUse(self = None), app.service.backup.destination)
    history.recording[WatchFolder](
      added => history.entryBetween(HistoryAction.WatchFolderAdded, Map.empty, propertiesOf(added))) {
      dao.lockPaths()
      val valid = validated(spec, self = None)
      owners.lockEditor()
      val added = dao.add(
        WatchFolder(
          name = valid.name,
          path = valid.path,
          destFolderId = valid.destFolderId,
          deletesImported = valid.deletesImported,
          accountId = RequestContext.getAccount.persistedId
        ))
      logger.info(
        s"Added Watch folder [${added.persistedId}] \"${added.name}\" at ${added.path}${deletion(added)}. " +
          s"Repo: ${RequestContext.getRepository.persistedId}")
      changed()
      added
    }

  private def deletion(watchFolder: WatchFolder): String =
    if watchFolder.deletesImported then ", deleting imported files" else ""

  def update(id: String, spec: WatchFolderSpec): WatchFolder =
    realPaths.askAhead(inUse(Some(id)), app.service.backup.destination)
    history.recordingWith[WatchFolder, Map[HistoryProperty, List[String]]] {
      (edited, former) => history.entryBetween(HistoryAction.WatchFolderEdited, former, propertiesOf(edited))
    } {
      dao.lockPaths()
      val stored = dao.getById(id)
      val former = propertiesOf(stored)
      val valid = validated(spec, Some(stored))
      owners.lockEditor()
      val edited = stored.copy(
        name = valid.name,
        path = valid.path,
        destFolderId = valid.destFolderId,
        deletesImported = valid.deletesImported,
        accountId = RequestContext.getAccount.persistedId
      )
      BaseService.requireFound(dao.tableName, id, dao.update(edited)): Unit

      if edited.path != stored.path then
        val forgotten = fileDao.forgetAll(id)
        logger.info(s"Watch folder [$id] moved from ${stored.path} to ${edited.path}: forgot $forgotten files of the old path")
      else if edited.deletesImported && !stored.deletesImported then
        val reread = fileDao.reread(id, Set(WatchFileState.Handled))
        logger.info(s"Watch folder [$id] deletes imported files from now on: $reread files it had imported are read again")

      logger.info(s"Edited Watch folder [$id] \"${edited.name}\" at ${edited.path}${deletion(edited)}")
      changed()
      (edited.copy(statusReason = None), former)
    }

  private def propertiesOf(watchFolder: WatchFolder): Map[HistoryProperty, List[String]] =
    Map(
      HistoryProperty.Name -> List(watchFolder.name),
      HistoryProperty.Folder -> app.service.folder.pathsOf(watchFolder.destFolderId.toSet).values.toList,
      HistoryProperty.Path -> List(watchFolder.path),
      HistoryProperty.DeletesImported -> List(watchFolder.deletesImported.toString)
    )

  def remove(id: String): Unit =
    history.recording[Option[LibraryHistoryEntry]](identity) {
      val stored = locked(id, toDelete = true)
      val entry = history.entryBetween(HistoryAction.WatchFolderRemoved, propertiesOf(stored), Map.empty)
      app.DAO.imports.lockOfWatchFolder(id)
      dao.deleteById(id): Unit
      availability.forget(id)
      keeping.keySet.removeIf(_._1 == id): Unit
      logger.info(s"Removed Watch folder [$id] \"${stored.name}\" at ${stored.path}; its files and its Imports stay")
      changed()
      entry
    }: Unit

  def pause(id: String): Unit =
    history.recording[WatchFolder](
      former => Option.unless(former.isPaused)(history.entryNaming(HistoryAction.WatchFolderPaused, former.name))) {
      val former = locked(id)
      dao.setPaused(id, isPaused = true, reason = None): Unit
      logger.info(s"Paused Watch folder [$id]")
      changed()
      former
    }: Unit

  def resume(id: String): Unit =
    history.recording[WatchFolder](
      former => Option.when(former.isPaused)(history.entryNaming(HistoryAction.WatchFolderResumed, former.name))) {
      owners.lockEditor()
      val former = locked(id)
      owners.takeOver(id, former.accountId)
      dao.setPaused(id, isPaused = false, reason = None): Unit
      logger.info(s"Resumed Watch folder [$id]")
      changed()
      former
    }: Unit

  private def locked(id: String, toDelete: Boolean = false): WatchFolder =
    dao.lock(id, toDelete).getOrElse(throw BaseDao.notFound(dao.tableName, id))

  def retryFailed(id: String): Int =
    txManager.withTransaction {
      locked(id): Unit
      val retried = fileDao.reread(id, Set(WatchFileState.Final, WatchFileState.Retry, WatchFileState.Parked))
      logger.info(s"Watch folder [$id]: $retried failed files are read again")
      retried
    }

  def getById(id: String): WatchFolder =
    txManager.asReadOnly {
      dao.getById(id)
    }

  def cards(): List[WatchFolderCard] =
    txManager.asReadOnly {
      val counts = app.DAO.imports.countsByWatchFolder()
      dao.all().map {
        watchFolder =>
          val destination = watchFolder.destFolderId.map(app.service.folder.getById)
          val (status, reason) = statusOf(watchFolder, destination)
          val (imported, failed) = counts.getOrElse(watchFolder.persistedId, (0, 0))
          val isKept = watchFolder.deletesImported && isKeeping(watchFolder.persistedId)
          WatchFolderCard(
            watchFolder,
            status,
            reason,
            destination = destination.map(folder => app.service.imports.pathOf(folder.persistedId, NamedPath.SEPARATOR)),
            lastScanAt = watchFolder.lastScanAt.map(Util.instantOf),
            isScanning = scanning.contains(watchFolder.persistedId),
            imported = imported,
            failed = failed,
            isKeeping = isKept,
            heldUpBy = if isKept then deletedAmong(keptFor(watchFolder.persistedId)) else Nil
          )
      }
    }

  private def deletedAmong(keptFor: List[Placed]): List[DeletedExternalFolder] =
    val (window, now) = (RecoveryWindow.of(app.settings.server), Util.utcNow.toLocalDateTime)
    val context = RequestContext.getRepository.persistedId
    keptFor.filter(_.isRemoved).map {
      placed =>
        val library = Option.unless(placed.repositoryId == context)(placed.repositoryName)
        DeletedExternalFolder(placed.name, library, placed.restorableUntil(window, now))
    }

  def keptFor(watchFolderId: String): List[Placed] =
    val directories = keeping.asScala.collect { case ((id, _), Some(directory)) if id == watchFolderId => directory }.toSet
    if directories.isEmpty then Nil
    else app.service.externalFolder.everywhere().filter(placed => directories.contains(Path.of(placed.path)))

  private def statusOf(watchFolder: WatchFolder, destination: Option[Folder]): (WatchFolderStatus, Option[String]) =
    if watchFolder.isPaused then (WatchFolderStatus.Paused, watchFolder.statusReason)
    else if destination.exists(_.isRecycled) then (WatchFolderStatus.Paused, Some(Const.WatchFolder.DESTINATION_LOST))
    else
      watchFolder.statusReason.fold((WatchFolderStatus.Watching, None))(reason => (WatchFolderStatus.Unavailable, Some(reason)))

  def targeting(folderId: String): List[WatchFolder] =
    txManager.asReadOnly {
      dao.targeting(app.service.folder.getChildrenRecursive(folderId).map(_.persistedId).toSet + folderId)
    }

  def fileCount(path: String, self: Option[String] = None): Option[Int] =
    val others = txManager.asReadOnly(inUse(self))
    val own = OwnDirectories.of(app)
    PathRules
      .parsed(path)
      .toOption
      .filter(pathProblem(_, deletesImported = false, others, own).isEmpty)
      .map(path => DirectoryWalk.walk(path.toRealPath(), own))
      .filter(_.own.isEmpty)
      .map(_.files.size)

  def pauseOwnedBy(accountId: String, reason: String): Unit =
    owners.pauseOwnedBy(accountId, reason)

  def passOn(fromAccountId: String, toAccountId: String): Unit =
    owners.passOn(fromAccountId, toAccountId)

  def forgetAbsent(days: Int): Unit =
    val cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusDays(days)
    app.service.repository.forEachRepository {
      repository =>
        val forgotten = txManager
          .asReadOnly(dao.all())
          .map {
            listed =>
              txManager.withTransaction {
                dao.lock(listed.persistedId).flatMap(_.lastScanAt).fold(0) {
                  lastScanAt =>
                    val absentAtLastScan = Util.instantOf(lastScanAt).atOffset(ZoneOffset.UTC).minus(LAST_SEEN_STEP)
                    val before = if absentAtLastScan.isBefore(cutoff) then absentAtLastScan else cutoff
                    fileDao.forgetLastSeenBefore(listed.persistedId, before)
                }
              }
          }
          .sum
        if forgotten > 0 then logger.info(s"Forgot $forgotten Watch folder files absent for $days days. Repo: ${repository.name}")
    }

  def onChange(listener: String => Unit): Unit = listeners.add(listener): Unit

  private def changed(): Unit =
    val repositoryId = RequestContext.getRepository.persistedId
    txManager.afterCommit(tell(repositoryId))

  private def tell(repositoryId: String): Unit = listeners.forEach(_(repositoryId))

  private def validated(spec: WatchFolderSpec, self: Option[WatchFolder]): WatchFolderSpec =
    val refused = ValidationException()

    val name = spec.name.trim
    if name.isEmpty then refused.errors += F.NAME -> Const.Msg.Err.VALUE_REQUIRED
    else
      try Validators.validName(name, F.NAME, Api.Constraints.MAX_WATCH_FOLDER_NAME_LENGTH): Unit
      catch case invalid: ValidationException => refused.errors ++= invalid.errors

    val path = PathRules.accepted(spec.path) {
      pathProblem(_, spec.deletesImported, inUse(self.flatMap(_.id)), OwnDirectories.of(app))
    }
    path.left.foreach(error => refused.errors += F.PATH -> error)

    spec.destFolderId.foreach {
      folderId =>
        app.service.folder.lockTree()
        try app.service.folder.requireDestination(folderId): Unit
        catch
          case noDestination: IllegalOperationException =>
            val why =
              if noDestination.msg == Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY then Const.Msg.Err.WATCH_DESTINATION_EXTERNAL
              else noDestination.msg
            refused.errors += F.DEST_FOLDER_ID -> why
    }

    refused.trigger()
    spec.copy(name = name, path = path.toOption.get)

  def inUse(self: Option[String] = None): List[PathRules.InUse] =
    directories(self) ::: app.service.externalFolder.directories()

  def directories(except: Option[String] = None): List[PathRules.InUse] =
    txManager.asReadOnly {
      dao
        .everywhere()
        .filterNot(placed => placed.isLibraryDeleted || except.contains(placed.id))
        .map(PathRules.InUse.of(_, OVERLAP_WORDS))
    }

  private def pathProblem(
      path: Path,
      deletesImported: Boolean,
      inUse: List[PathRules.InUse],
      own: OwnDirectories): Option[PathRules.PathProblem] =
    PathRules
      .unreadable(path)
      .orElse(Option.when(deletesImported && !Files.isWritable(path)) {
        PathRules.PathProblem(Const.Msg.Err.WATCH_PATH_UNWRITABLE, Const.WatchFolder.PATH_UNWRITABLE)
      })
      .orElse(PathRules.overlap(path, own, inUse, realPaths))

  def start(schedule: ScanRounds.Schedule = ScanRounds.onActorSystem(app.actorSystem)): Unit =
    DirectoryWalk.warnOfFileNameEncoding()
    rounds.start(schedule)

  def stop(): Unit = rounds.stop()

  def scanAll(): Unit =
    shown.forgetOld()
    app.service.repository.forEachRepository(_ => idsToScan().foreach(scan(_)))

  def scanLibrary(repositoryId: String): Unit =
    rounds.between(Duration.Zero)(app.service.repository.inRepository(repositoryId) {
      repository => idsToScan().foreach(id => rounds.afterScan(id)(inRepository(repository)(scan(id): Unit)))
    })

  private def idsToScan(): List[String] =
    txManager.asReadOnly(dao.all()).filterNot(_.isPaused).map(_.persistedId)

  def scanNow(id: String): Future[ScanResult] =
    txManager.asReadOnly {
      val watchFolder = dao.getById(id)
      if watchFolder.isPaused then throw IllegalOperationException(Const.Msg.Err.WATCH_FOLDER_PAUSED)
      if watchFolder.destFolderId.map(app.service.folder.getById).exists(_.isRecycled) then
        throw IllegalOperationException(Const.Msg.Err.DESTINATION_IN_TRASH)
    }
    app.service.fileStores.refuseUnreachable(RequestContext.getRepository)
    scan(id, isAskedFor = true)

  def scan(
      id: String,
      pipeline: ImportPipelineService = app.service.importPipeline,
      isAskedFor: Boolean = false): Future[ScanResult] =
    val repository = RequestContext.getRepository
    val started = rounds.scan(id) {
      tell(repository.persistedId)
      Future(prepare(repository, id, pipeline, isAskedFor)).flatMap {
        case Left(blocked) => Future.successful(blocked)
        case Right(run) => run.scan.offerAll(run.files)(take(run, _))(refused = inFlight.remove(_): Unit)
      }
    }

    started.fold(Future.successful(ScanResult.NotStarted)) {
      _.andThen {
        case result =>
          result.failed.foreach(e => logger.error(s"The scan of Watch folder [$id] failed", e))
          tell(repository.persistedId)
      }
    }

  private def inRepository[A](repository: Repository)(work: => A): A =
    PipelineUtils.withContext(PipelineContext(repository, account = None))(work)

  private def prepare(
      repository: Repository,
      id: String,
      pipeline: ImportPipelineService,
      isAskedFor: Boolean): Either[ScanResult, Run] =
    inRepository(repository) {
      val read = txManager.asReadOnly {
        find(id).map {
          watchFolder =>
            (
              watchFolder,
              app.DAO.user.getById(watchFolder.accountId),
              watchFolder.destFolderId.map(app.service.folder.getById),
              inUse(watchFolder.id))
        }
      }

      read match
        case None => Left(ScanResult.Blocked(REMOVED))
        case Some((watchFolder, owner, destination, others)) =>
          val lost = Option.when(destination.exists(_.isRecycled))(Const.WatchFolder.DESTINATION_LOST)
          availability.heldBack(watchFolder, watchFolder.name, owner, lost) match
            case Some(result) => Left(result)
            case None =>
              val own = OwnDirectories.of(app)
              pathProblem(Path.of(watchFolder.path), watchFolder.deletesImported, others, own) match
                case Some(problem) => unavailable(watchFolder, problem.reason)
                case None =>
                  val library = TaskScope.Library(repository.persistedId)
                  val task = TaskOf(TaskClass.WatchFolder, TaskPhase.Scanning, library, Some(watchFolder.name))
                  app.service.progress.track(task, isReported = isAskedFor) {
                    walkAndRemember(repository, watchFolder, owner, own, pipeline, _)
                  }
    }

  private def unavailable(watchFolder: WatchFolder, reason: String): Either[ScanResult, Run] =
    availability.store(watchFolder, watchFolder.name, Some(reason))
    Left(ScanResult.Blocked(reason))

  private def walkAndRemember(
      repository: Repository,
      watchFolder: WatchFolder,
      owner: User,
      own: OwnDirectories,
      pipeline: ImportPipelineService,
      task: TaskHandle): Either[ScanResult, Run] =
    val id = watchFolder.persistedId
    val root = Path.of(watchFolder.path).toRealPath()
    val walkStarted = Instant.now()
    val walked = DirectoryWalk.walk(root, own, onFile = () => task.advance())
    walked.own match
      case Some(met) => unavailable(watchFolder, Const.WatchFolder.PATH_HOLDS_DATA.format(met))
      case None =>
        txManager.withTransaction(remember(watchFolder, walked.files, walkStarted, walked.problem)) match
          case Left(reason) =>
            logger.info(s"Watch folder [$id] \"${watchFolder.name}\" is not scanned, as during its walk $reason")
            Left(ScanResult.Blocked(reason))
          case Right(due) =>
            logger.debug(
              s"Watch folder [$id] \"${watchFolder.name}\": ${walked.files.size} files found, ${due.files.size} " +
                s"to read, ${due.kept.size} imported and kept")
            for kept <- due.kept do whenListed(s"$id/${kept.file.relPath}", kept)(recheck(kept))
            Right(
              Run(
                watchFolder,
                due.files.map(_.file),
                due.files.map(one => one.file.relPath -> one.foundAt).toMap,
                runOf(repository, watchFolder, owner, due.files.size, pipeline)
              ))

  private def runOf(
      repository: Repository,
      watchFolder: WatchFolder,
      owner: User,
      expectedFiles: Int,
      pipeline: ImportPipelineService): ScanRun =
    ScanRun(app, repository, owner, pipeline, s"Watch folder [${watchFolder.persistedId}]") {
      app.service.imports.open(
        ImportSource.WatchFolder,
        name = Some(watchFolder.name),
        destFolderId = watchFolder.destFolderId,
        watchFolderId = watchFolder.id,
        expectedFiles = Some(expectedFiles)
      )
    }

  private def find(id: String): Option[WatchFolder] =
    try Some(dao.getById(id))
    catch case _: NotFoundException => None

  private def remember(
      watchFolder: WatchFolder,
      found: List[Found],
      walkStarted: Instant,
      problem: Option[String]): Either[String, Due] =
    val id = watchFolder.persistedId
    val now = Util.utcNow
    val locked = dao.lock(id) match
      case None => return Left(REMOVED)
      case Some(row) if row.path != watchFolder.path => return Left(PATH_CHANGED)
      case Some(row) => row

    val stale = now.minus(LAST_SEEN_STEP).toInstant
    val restedBy = walkStarted.minus(Const.WatchFolder.REST)
    val flying = inFlight.values.asScala.filter(_.watchFolderId == id).map(_.file.relPath).toSet
    val remembered = fileDao.memoryOf(id)

    val foundAgain = mutable.ListBuffer[String]()
    val toRead = mutable.ListBuffer[InFlight]()
    val kept = mutable.ListBuffer[InFlight]()

    val inTheWay = mutable.Map[Option[String], Boolean]()
    def waits(file: Found): Boolean =
      inTheWay.getOrElseUpdate(
        file.folders.headOption,
        app.service.imports.externalInTheWay(watchFolder.destFolderId, file.folders).isDefined)

    val files = Compared.of(found, remembered)
    files.same.foreach {
      (file, known) =>
        val lastSeen = known.lastSeenAt.map(Util.instantOf)
        if lastSeen.forall(_.isBefore(stale)) then foundAgain += file.relPath
        val one = InFlight(id, file, foundAt = lastSeen.getOrElse(walkStarted))
        known.state match
          case _ if flying.contains(file.relPath) => ()
          case WatchFileState.Retry => if !waits(file) then toRead += one
          case WatchFileState.Seen => if lastSeen.forall(!_.isAfter(restedBy)) then toRead += one
          case WatchFileState.Imported => if watchFolder.deletesImported then kept += one
          case WatchFileState.Handled | WatchFileState.Final | WatchFileState.Parked => ()
    }

    val fresh = files.fresh.map {
      file =>
        WatchFolderFile(
          watchFolderId = id,
          relPath = file.relPath,
          sizeBytes = file.sizeBytes,
          modifiedAt = file.modifiedAt.toMillis)
    }
    val changedFiles =
      files.changed.map((file, known) => known.copy(sizeBytes = file.sizeBytes, modifiedAt = file.modifiedAt.toMillis))
    fileDao.addAll(fresh, now)
    fileDao.changed(id, changedFiles, now)
    fileDao.seenAgain(id, foundAgain.toList, now): Unit
    dao.scanned(id, now, availability.afterScan(locked, watchFolder.name, problem)): Unit
    val stillKept = kept.iterator.map(_.file.relPath).toSet ++ flying
    keeping.keySet.removeIf((watchFolderId, relPath) => watchFolderId == id && !stillKept.contains(relPath)): Unit
    Right(Due(toRead.toList, kept.toList))

  private def take(run: Run, file: Found): Taken =
    if rounds.isStopping || !app.service.fileStores.isReachable(run.scan.repository) || !isAsScanned(run) then Taken.Stop
    else if !file.isAsFound then Taken.Skipped
    else
      var staged: Option[Path] = None
      try
        app.service.imports.externalInTheWay(run.watchFolder.destFolderId, file.folders) match
          case Some(reason) =>
            logger.info(
              s"A file of Watch folder [${run.watchFolder.persistedId}] is not read, as an External folder has the name of its " +
                s"folder: ${file.logged}")
            unread(run, file, reason)(fileDao.setState(_, _, _, _, WatchFileState.Retry))
            Taken.Skipped
          case None =>
            staged = Some(Using.resource(Files.newInputStream(file.path, LinkOption.NOFOLLOW_LINKS))(app.service.staging.stage))
            if Files.size(staged.get) != file.sizeBytes || !file.isAsFound then
              logger.debug(s"${file.path} changed while it was copied: left for a later scan")
              staged.foreach(app.service.staging.discard)
              Taken.Skipped
            else
              val described = app.service.intake.fileToAsset(file.path.getFileName.toString, staged.get)
              val importFile = app.service.imports.addFile(run.scan.importOfScan.persistedId, file.relPath, file.sizeBytes)
              val foundAt = run.foundAt(file.relPath)
              inFlight.put(importFile.persistedId, InFlight(run.watchFolder.persistedId, file, foundAt)): Unit
              val origin = ImportOrigin(importFile.persistedId, file.folders, ImportOrigin.Source.Watched(file.path))
              Taken.Described(described.copy(origin = Some(origin)), importFile.persistedId)
      catch
        case _: NoSuchFileException =>
          staged.foreach(app.service.staging.discard)
          Taken.Skipped
        case refused: IllegalOperationException =>
          logger.info(s"Watch folder [${run.watchFolder.persistedId}] stops its scan: ${refused.getMessage}")
          staged.foreach(app.service.staging.discard)
          Taken.Stop
        case NonFatal(failure) =>
          staged.foreach(app.service.staging.discard)
          val cause = DropCause.of(failure)
          cause.kind match
            case Kind.NoFaultOfFile =>
              logger.warn(s"Cannot store ${file.logged} of Watch folder [${run.watchFolder.persistedId}]", failure)
              unread(run, file, cause.reason)((_, _, _, _) => 0)
            case Kind.Duplicate | Kind.Unsupported | Kind.Undecodable | Kind.ExternalInTheWay | Kind.FaultOfFile =>
              unreadable(run, file, failure)
          Taken.Skipped

  private def isAsScanned(run: Run): Boolean =
    txManager.asReadOnly {
      find(run.watchFolder.persistedId).exists {
        now =>
          !now.isPaused && now.path == run.watchFolder.path && now.destFolderId == run.watchFolder.destFolderId &&
          now.accountId == run.watchFolder.accountId && !now.destFolderId.map(app.service.folder.getById).exists(_.isRecycled)
      }
    }

  private def unreadable(run: Run, file: Found, failure: Throwable): Unit =
    logger.warn(s"Cannot read ${file.path} of Watch folder [${run.watchFolder.persistedId}]", failure)
    unread(run, file, Const.WatchFolder.UNREADABLE_FILE)(fileDao.failed(_, _, _, _, Const.WatchFolder.MAX_ATTEMPTS))

  private def unread(run: Run, file: Found, reason: String)(remember: (String, String, Long, Long) => Int): Unit =
    run.scan.importOfScan: Unit
    txManager.withTransaction {
      run.scan.failUnread(file, reason)
      remember(run.watchFolder.persistedId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis): Unit
    }

  def settled(origin: ImportOrigin, asset: Asset, cause: Option[DropCause]): Unit =
    val key = origin.importFileId
    Option(inFlight.get(key)).foreach {
      flown =>
        def hasNoExternalFolder = app.service.externalFolder.everywhere().isEmpty
        var isHandedOver = false
        try
          settle(flown, asset, cause).foreach {
            keeper =>
              if hasNoExternalFolder then judge(flown, keeper)(hasNoExternalFolder)
              else
                isHandedOver = true
                whenListed(key, flown)(judge(flown, keeper)(isToGo(flown, Some(asset.checksum))))
          }
        finally if !isHandedOver then inFlight.remove(key): Unit
    }

  private def settle(flown: InFlight, asset: Asset, cause: Option[DropCause]): Option[OriginalFile] =
    txManager.withTransaction {
      find(flown.watchFolderId).flatMap {
        watchFolder =>
          whatBecame(flown, asset, cause) match
            case Settled.InLibrary(_) if watchFolder.deletesImported && watchFolder.isPaused =>
              logger.info(s"${flown.file.path} is not deleted while its Watch folder is paused: it is read again once it resumes")
              None
            case Settled.InLibrary(keeper) if watchFolder.deletesImported =>
              record(flown, WatchFileState.Imported)
              Some(keeper)
            case Settled.InLibrary(_) =>
              record(flown, WatchFileState.Handled)
              None
            case Settled.Now(state) =>
              record(flown, state)
              None
            case Settled.Failed =>
              import flown.file.*
              fileDao.failed(flown.watchFolderId, relPath, sizeBytes, modifiedAt.toMillis, Const.WatchFolder.MAX_ATTEMPTS): Unit
              None
            case Settled.Untouched => None
      }
    }

  private def record(flown: InFlight, state: WatchFileState): Unit =
    txManager.withTransaction {
      import flown.file.*
      fileDao.setState(flown.watchFolderId, relPath, sizeBytes, modifiedAt.toMillis, state): Unit
    }
    if state != WatchFileState.Imported && keeping.remove((flown.watchFolderId, flown.file.relPath)) != null &&
      !isKeeping(flown.watchFolderId)
    then tell(RequestContext.getRepository.persistedId)

  private def whatBecame(flown: InFlight, asset: Asset, cause: Option[DropCause]): Settled =
    cause.map(_.kind) match
      case None => Settled.InLibrary(asset)
      case Some(Kind.Duplicate) => whatCopyBecame(flown, asset.checksum)
      case Some(Kind.Unsupported | Kind.Undecodable) => Settled.Now(WatchFileState.Final)
      case Some(Kind.ExternalInTheWay) => Settled.Now(WatchFileState.Retry)
      case Some(Kind.NoFaultOfFile) => Settled.Untouched
      case Some(Kind.FaultOfFile) => Settled.Failed

  private def whatCopyBecame(flown: InFlight, checksum: String): Settled =
    app.service.asset.getByChecksum(checksum).filter(_.isPipelineProcessed) match
      case Some(existing) if existing.isExternal =>
        logger.info(
          s"${flown.file.path} of Watch folder [${flown.watchFolderId}] has the content of asset [${existing.persistedId}], " +
            "whose original an External folder has and the Library does not keep. It is not deleted, and not read again until it " +
            "changes")
        Settled.Now(WatchFileState.Final)
      case Some(existing) => app.service.asset.fileWithContent(existing, checksum).fold(Settled.Untouched)(Settled.InLibrary(_))
      case None => Settled.Untouched

  private def whenListed(key: String, flown: InFlight)(work: => Unit): Unit =
    val repository = RequestContext.getRepository
    inFlight.put(key, flown): Unit
    def landed(): Unit = inFlight.remove(key): Unit

    var isUnderWay = false
    try
      deletions.execute {
        () =>
          try inRepository(repository)(work)
          catch
            case NonFatal(failure) =>
              logger.warn(s"Could not delete ${flown.file.path} of Watch folder [${flown.watchFolderId}]", failure)
          finally landed()
      }
      isUnderWay = true
    finally if !isUnderWay then landed()

  private def judge(flown: InFlight, original: OriginalFile)(isNoExternalFile: => Boolean): Unit =
    if isStored(flown, original) && isNoExternalFile then
      txManager.asReadOnly(find(flown.watchFolderId).filter(_ => isInLibrary(original))).foreach {
        watchFolder =>
          if watchFolder.deletesImported && !watchFolder.isPaused && !rounds.isStopping then
            record(flown, WatchFileState.Handled)
            deleteSource(watchFolder, flown.file)
      }

  private def isInLibrary(original: OriginalFile): Boolean =
    try
      app.service.asset.fileOf(app.service.asset.getById(original.assetId), original.fileKey): Unit
      true
    catch case _: NotFoundException => false

  private def isStored(flown: InFlight, original: OriginalFile): Boolean =
    def spared(what: String): Boolean =
      logger.warn(
        s"${flown.file.path} of Watch folder [${flown.watchFolderId}] $what. It is not deleted, and not read again " +
          "until it changes")
      record(flown, WatchFileState.Final)
      false
    try
      if FileStoreService.looksStored(flown.file.path) then
        spared("has the name and the directory of a file that Altitude stores: the Watch folder may read a store or a copy of it")
      else
        val store = app.service.fileStore
        if store.isOriginal(original, flown.file.path) then
          spared(s"is the stored file of asset [${original.assetId}] itself, under another path")
        else
          val size = Using.resource(store.openOriginal(original))(_.size)
          if size != original.sizeBytes then keepUnstored(flown, original, s"it has $size bytes instead of ${original.sizeBytes}")
          size == original.sizeBytes
    catch
      case _: NotFoundException =>
        keepUnstored(flown, original, "it is missing")
        false
      case failure: StorageException =>
        keepUnstored(flown, original, failure.msg)
        false

  private def keepUnstored(flown: InFlight, original: OriginalFile, why: String): Unit =
    val before = Option(keeping.put((flown.watchFolderId, flown.file.relPath), None))
    val message =
      s"${flown.file.path} of Watch folder [${flown.watchFolderId}] is kept for now, as the store does not have the " +
        s"whole original of asset [${original.assetId}]: $why"
    if before.contains(None) then logger.debug(message) else logger.warn(message)
    if before.flatten.isDefined && !isKeeping(flown.watchFolderId) then tell(RequestContext.getRepository.persistedId)

  private def recheck(flown: InFlight): Unit =
    if isToGo(flown, checksum = None) && flown.file.isAsFound then
      val checksum = Sha256.hex(flown.file.path)
      whatCopyBecame(flown, checksum) match
        case Settled.InLibrary(original) => judge(flown, original)(isToGo(flown, Some(checksum)))
        case Settled.Now(state) => record(flown, state)
        case Settled.Failed | Settled.Untouched => record(flown, WatchFileState.Seen)

  private def isToGo(flown: InFlight, checksum: Option[String]): Boolean =
    !rounds.isStopping && {
      shown.verdictOn(flown.file, since = flown.foundAt.plus(REST_TO_DELETE), checksum) match
        case unknown: Verdict.Unknown =>
          keep(flown, unknown)
          false
        case Verdict.Shown(directory) =>
          logger.warn(s"${flown.file.path} may be a file of an External folder's directory, $directory, which Watch folder " +
            s"[${flown.watchFolderId}] has come to reach by another path. It is not deleted, and not read again until it changes")
          record(flown, WatchFileState.Final)
          false
        case Verdict.NotShown => true
    }

  private def keep(flown: InFlight, unknown: Verdict.Unknown): Unit =
    val isFirst = !isKeeping(flown.watchFolderId)
    val why = s"${unknown.directory}: ${Util.printable(unknown.reason, unknown.reason.length * 6)}"
    keeping.put((flown.watchFolderId, flown.file.relPath), Some(unknown.directory)): Unit
    logger.debug(s"${flown.file.path} is kept for now. $why")
    if isFirst then
      logger.info(
        s"Watch folder [${flown.watchFolderId}] keeps files it has imported for now, as an External folder may have them. $why")
      tell(RequestContext.getRepository.persistedId)

  private def isKeeping(watchFolderId: String): Boolean =
    keeping.asScala.exists { case ((id, _), directory) => id == watchFolderId && directory.isDefined }

  private def deleteSource(watchFolder: WatchFolder, file: Found): Unit =
    val source = file.path
    try
      val root = Path.of(watchFolder.path).toRealPath()
      val parent = source.getParent
      if !DirectoryWalk.isWithin(root, source) then
        logger.warn(s"$source is not in the directory of Watch folder [${watchFolder.persistedId}] any more: not deleted")
      else if !file.isAsFound then logger.info(s"$source changed since it was read, or is gone: not deleted")
      else if OwnDirectories.of(app).at(parent).isDefined then
        logger.warn(
          s"$source is in a directory of the app's own data, which Watch folder [${watchFolder.persistedId}] reaches under " +
            "another path: not deleted")
      else
        Files.delete(source)
        logger.debug(s"Deleted $source, imported by Watch folder [${watchFolder.persistedId}]")
        removeEmptied(parent, root)
    catch
      case _: NoSuchFileException => logger.debug(s"$source is gone, or its directory is: nothing to delete")
      case NonFatal(failure) => logger.warn(s"Could not delete $source of Watch folder [${watchFolder.persistedId}]", failure)

  @tailrec private def removeEmptied(directory: Path, root: Path): Unit =
    if directory != root && directory.startsWith(root) && !Files.isSymbolicLink(directory) then
      val removed =
        try
          Files.delete(directory)
          logger.debug(s"Removed $directory, left empty in a Watch folder")
          true
        catch
          case _: DirectoryNotEmptyException => false
          case failure: IOException =>
            logger.warn(s"Could not remove the emptied $directory", failure)
            false
      if removed then removeEmptied(directory.getParent, root)
