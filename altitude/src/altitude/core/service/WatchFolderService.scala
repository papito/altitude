package altitude.core.service

import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters._
import scala.util.Failure
import scala.util.Success
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.ImageException
import altitude.core.ImportDestinationException
import altitude.core.ImporterUnavailableException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.UnsupportedMediaTypeException
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.VideoException
import altitude.core.dao.WatchFolderDao
import altitude.core.dao.WatchFolderFileDao
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Import
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.NamedPath
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.User
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderCard
import altitude.core.models.WatchFolderFile
import altitude.core.models.WatchFolderSpec
import altitude.core.models.WatchFolderStatus
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.scan.DirectoryWalk
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.OwnerRules
import altitude.core.service.scan.PathRules
import altitude.core.service.scan.RealPaths
import altitude.core.service.scan.ScanRounds
import altitude.core.transactions.TransactionManager
import altitude.core.util.RelPath
import altitude.core.util.Util

object WatchFolderService:
  /** How a scan of a Watch folder ended */
  enum ScanResult:
    /** This many files were handed to the import pipeline */
    case Scanned(offered: Int)

    /**
     * A scan was already running, the server is stopping, or the Watch folder changed since the scan read it, and the next scan
     * reads it again
     */
    case NotStarted

    /** Not scanned, for the reason: paused, destination lost, directory unavailable, removed, or its path changed */
    case Blocked(reason: String)

  // A file of a Watch folder that is in the import pipeline, as it was when its copy was staged
  private case class InFlight(watchFolderId: String, relPath: String, source: Path, sizeBytes: Long, modifiedAt: FileTime)

  // A scan past its walk: the Watch folder as read, the directory's real path, the files to offer in path order, and the
  // scan's Import once opened
  private class Run(
      val repository: Repository,
      val watchFolder: WatchFolder,
      val owner: User,
      val root: Path,
      val files: List[Found],
      val pipeline: ImportPipelineService):
    val opened: AtomicReference[Option[Import]] = AtomicReference[Option[Import]](None)

  // What handing one file to the pipeline came to
  private enum Taken:
    // Staged and added to the scan's Import, to offer to the queue
    case Staged(element: TDataAssetWithContext, importFileId: String)
    // Left for a later scan, or recorded as failed: the scan goes on
    case Skipped
    // The Watch folder changed or the server is stopping: the scan ends
    case Stop

  // The state a file's memory takes once the file settles in the pipeline
  private enum Settled:
    case Handled, Final, Failed, Waiting, Untouched

  // A remembered file's last-seen stamp is refreshed only once it is this old, so a scan that finds nothing new writes no file
  // rows; forgetting absent files allows for it
  private val LAST_SEEN_STEP = java.time.Duration.ofDays(1)

  // How long a file must stay unchanged (size and modified time) between two scans before it is read. Far shorter than the
  // scan interval, so two scheduled scans always span it, and manual scans in quick succession cannot shorten it
  private val REST = java.time.Duration.ofSeconds(Const.WatchFolder.REST_SECONDS)

  // How a path that overlaps a Watch folder is refused
  private val OVERLAP_WORDS = PathRules.OverlapWords(
    same = Const.Msg.Err.WATCH_PATH_SAME,
    inside = Const.Msg.Err.WATCH_PATH_INSIDE,
    contains = Const.Msg.Err.WATCH_PATH_CONTAINS,
    reason = Const.WatchFolder.PATH_OVERLAPS
  )

  /** Why a scan of a Watch folder removed before or during it scans nothing */
  val REMOVED = "the Watch folder was removed"

  /** Why a scan of a Watch folder whose path an edit changed during it remembers nothing */
  val PATH_CHANGED = "the Watch folder's path was changed"

/**
 * Watch folders: server directories the app scans, each for one Library, importing the files that arrive. Files are only ever
 * copied out, and deleted only when the Watch folder deletes imported files.
 *
 * A scan walks the directory without following symbolic links and remembers each file by path, size and modified time
 * (`watch_folder_file`). A file unchanged for `REST` between two scans is staged and offered to the import queue as a file of the
 * scan's Import. The pipeline's last stage reports each outcome to [[settled]], which records it and deletes the source.
 */
class WatchFolderService(val app: Altitude):
  import WatchFolderService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: WatchFolderDao = app.DAO.watchFolder
  private val fileDao: WatchFolderFileDao = app.DAO.watchFolderFile
  private val txManager: TransactionManager = app.txManager
  private val F = FieldConst.WatchFolder

  // Scan work runs on the import dispatcher, as the pipeline's stages do; nothing blocks there waiting for the queue
  private given ExecutionContext = app.importDispatcher

  /** Where the directories a path may not overlap really are */
  protected def realPaths: RealPaths = app.realPaths

  // The rules of a Watch folder's owner, who owns the assets it imports
  private val owners = OwnerRules(app, dao, "Watch folder")

  private val rounds = ScanRounds(
    "Watch folder",
    Settings.WATCH_FOLDER_SCAN_INTERVAL,
    interval = () => app.settings.current.watchFolderScanInterval.minutes,
    scanAll = () => scanAll())

  // The IDs of the Watch folders being scanned
  private val scanning = rounds.scanning

  // Files in the import pipeline, by Import file ID: a scan does not offer one again, and [[settled]] finds it here. In memory,
  // as the pipeline is, so nothing is in flight at startup.
  private val inFlight = ConcurrentHashMap[String, InFlight]()

  // Why each Watch folder was last not scanned, so the log says it once per change
  private val notScanned = ConcurrentHashMap[String, String]()

  private val listeners = CopyOnWriteArrayList[String => Unit]()

  /**
   * Adds a Watch folder to the context repository, owned by the context account. The path must be an absolute, readable directory
   * (writable when it deletes imported files) that overlaps neither the app's own directories nor another Watch folder or an
   * External folder of any Library, by real path; the destination must not be in the Trash. A `ValidationException` names every
   * refused field. An account that is no active Admin by then is refused (`OwnerRules.lockEditor`), since an owner must be one.
   */
  def add(spec: WatchFolderSpec): WatchFolder =
    // Not in the transaction, which would stay open while it waits for a directory that hangs
    realPaths.askAhead(inUse(self = None))
    txManager.withTransaction {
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

  /**
   * Edits a Watch folder under the rules of [[add]]; the context account owns it from here on. A changed path forgets the old
   * directory's files. Switching deletion on makes its handled files read again, so each is checked against the Library (and
   * re-imported if its asset is gone) before it is deleted, never on the memory's word alone. The status reason is cleared for
   * the next scan to find again; the edit writes no pause, so one paused or resumed meanwhile stays as that left it.
   */
  def update(id: String, spec: WatchFolderSpec): WatchFolder =
    realPaths.askAhead(inUse(Some(id)))
    txManager.withTransaction {
      dao.lockPaths()
      val stored = dao.getById(id)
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
      edited.copy(statusReason = None)
    }

  /**
   * Removes a Watch folder and its memory; its directory's files and its Imports stay. A file still in the pipeline is imported
   * but not deleted.
   *
   * The row's delete clears the Watch folder from its Imports, which are locked first (`ImportDao.lockOfWatchFolder`), and after
   * the row itself, as an account's delete writes its Watch folders before its Imports (**Lock order**).
   */
  def remove(id: String): Unit =
    txManager.withTransaction {
      val stored = locked(id, toDelete = true)
      app.DAO.imports.lockOfWatchFolder(id)
      dao.deleteById(id): Unit
      notScanned.remove(id): Unit
      logger.info(s"Removed Watch folder [$id] \"${stored.name}\" at ${stored.path}; its files and its Imports stay")
      changed()
    }

  /** Pauses a Watch folder: no scan of it starts, and one that is running hands no more files to the pipeline */
  def pause(id: String): Unit =
    txManager.withTransaction {
      BaseService.requireFound(dao.tableName, id, dao.setPaused(id, isPaused = true, reason = None)): Unit
      logger.info(s"Paused Watch folder [$id]")
      changed()
    }

  /**
   * Resumes a paused Watch folder. One whose owner is no longer an active Admin (which paused it) passes to the context account,
   * since its assets need an owner. It decides on the Watch folder as its row lock finds it, after the editor's share lock
   * (**Lock order**): an edit committed meanwhile made its editor, an active Admin, the owner, which stands, and one removed
   * meanwhile is a `NotFoundException`.
   */
  def resume(id: String): Unit =
    txManager.withTransaction {
      owners.lockEditor()
      owners.takeOver(id, locked(id).accountId)
      dao.setPaused(id, isPaused = false, reason = None): Unit
      logger.info(s"Resumed Watch folder [$id]")
      changed()
    }

  /**
   * The Watch folder as its row lock finds it (`WatchFolderDao.lock`), or `NotFoundException`. A write of its files takes it
   * first, as an edit, a removal and a scan's `remember` write the row before the files (**Lock order**).
   */
  private def locked(id: String, toDelete: Boolean = false): WatchFolder =
    dao.lock(id, toDelete).getOrElse(throw NotFoundException(s"Cannot find record in '${dao.tableName}' with ID [$id]"))

  /**
   * Makes the Watch folder's failed files (final, to retry and parked) read again, as never tried; returns how many. It locks the
   * Watch folder's row first, so it takes its turn with a scan writing the memory.
   */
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

  /** The context repository's Watch folders as the Import page's cards show them, by name */
  def cards(): List[WatchFolderCard] =
    txManager.asReadOnly {
      val counts = app.DAO.imports.countsByWatchFolder()
      dao.all().map {
        watchFolder =>
          val destination = watchFolder.destFolderId.map(app.service.folder.getById)
          val (status, reason) = statusOf(watchFolder, destination)
          val (imported, failed) = counts.getOrElse(watchFolder.persistedId, (0, 0))
          WatchFolderCard(
            watchFolder,
            status,
            reason,
            destination = destination.map(folder => app.service.imports.pathOf(folder.persistedId, NamedPath.SEPARATOR)),
            lastScanAt = watchFolder.lastScanAt.map(Util.instantOf),
            isScanning = scanning.contains(watchFolder.persistedId),
            imported = imported,
            failed = failed
          )
      }
    }

  /**
   * Status and reason. A destination in the Trash pauses it without storing anything, so it resumes once the folder is restored
   * or replaced; a stored status reason means its last scan found the directory, or part of it, unavailable.
   */
  private def statusOf(watchFolder: WatchFolder, destination: Option[Folder]): (WatchFolderStatus, Option[String]) =
    if watchFolder.isPaused then (WatchFolderStatus.Paused, watchFolder.statusReason)
    else if destination.exists(_.isRecycled) then (WatchFolderStatus.Paused, Some(Const.WatchFolder.DESTINATION_LOST))
    else
      watchFolder.statusReason.fold((WatchFolderStatus.Watching, None))(reason => (WatchFolderStatus.Unavailable, Some(reason)))

  /** The context repository's Watch folders whose destination is the folder or a folder below it, by name */
  def targeting(folderId: String): List[WatchFolder] =
    txManager.asReadOnly {
      dao.targeting(app.service.folder.getChildrenRecursive(folderId).map(_.persistedId).toSet + folderId)
    }

  /**
   * How many files a scan would find at the path now, to name before imported files are deleted; None for a path that cannot be a
   * Watch folder's (`self` is the one being edited)
   */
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

  /** Pauses every Watch folder the account owns, in every Library, in the transaction that deactivates or demotes it */
  def pauseOwnedBy(accountId: String, reason: String): Unit =
    owners.pauseOwnedBy(accountId, reason)

  /** Gives every Watch folder of a deleted account, in every Library, to the Admin who deletes it, in that transaction */
  def passOn(fromAccountId: String, toAccountId: String): Unit =
    owners.passOn(fromAccountId, toAccountId)

  /**
   * Forgets, in every repository, remembered files absent for `days`. What a Watch folder's last scan found is never forgotten,
   * so one that is not being scanned keeps its memory. Each Watch folder is one transaction that locks its row first and reads
   * its last scan from the row as locked, so it takes its turn with a scan writing the memory.
   */
  def forgetAbsent(days: Int): Unit =
    val cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusDays(days)
    app.service.library.forEachRepository {
      repository =>
        val forgotten = txManager
          .asReadOnly(dao.all())
          .map {
            listed =>
              txManager.withTransaction {
                // A Watch folder removed since the list forgets nothing
                dao.lock(listed.persistedId).flatMap(_.lastScanAt).fold(0) {
                  lastScanAt =>
                    // A file the last scan found is stamped within a step of it
                    val absentAtLastScan = Util.instantOf(lastScanAt).atOffset(ZoneOffset.UTC).minus(LAST_SEEN_STEP)
                    val before = if absentAtLastScan.isBefore(cutoff) then absentAtLastScan else cutoff
                    fileDao.forgetLastSeenBefore(listed.persistedId, before)
                }
              }
          }
          .sum
        if forgotten > 0 then logger.info(s"Forgot $forgotten Watch folder files absent for $days days. Repo: ${repository.name}")
    }

  /** Calls `listener` with the repository ID on every change to a Library's Watch folders, scans starting and ending included */
  def onChange(listener: String => Unit): Unit = listeners.add(listener): Unit

  // Tells the listeners once the transaction that changes a Watch folder has committed
  private def changed(): Unit =
    val repositoryId = RequestContext.getRepository.persistedId
    txManager.afterCommit(tell(repositoryId))

  private def tell(repositoryId: String): Unit = listeners.forEach(_(repositoryId))

  // -- The path rules --------------------------------------------------------------------------------------------------------

  /**
   * The spec as stored, or a `ValidationException` naming every refused field. A destination is read last, under the tree's turn
   * (`FolderService.lockTree`), which is held until the Watch folder is written: a delete of the folder at the same time is seen
   * here, or waits and then finds it a destination, as the sweep of spent folders does. So the caller holds no row yet (**Lock
   * order**), and the turn, which imports and moves wait for, is not held while the directories are read.
   */
  private def validated(spec: WatchFolderSpec, self: Option[WatchFolder]): WatchFolderSpec =
    val refused = ValidationException()

    val name = spec.name.trim
    if name.isEmpty then refused.errors += F.NAME -> Const.Msg.Err.VALUE_REQUIRED
    else
      // Each scan's Import takes the name, so it holds no control character either, as no name does
      try Validators.validName(name, F.NAME, Api.Constraints.MAX_WATCH_FOLDER_NAME_LENGTH): Unit
      catch case invalid: ValidationException => refused.errors ++= invalid.errors

    val path = PathRules.accepted(spec.path) {
      pathProblem(_, spec.deletesImported, inUse(self.flatMap(_.id)), OwnDirectories.of(app))
    }
    path.left.foreach(error => refused.errors += F.PATH -> error)

    spec.destFolderId.foreach {
      folderId =>
        app.service.folder.lockTree()
        // Not found, for a folder that is not the repository's
        try app.service.folder.requireDestination(folderId): Unit
        catch case noDestination: IllegalOperationException => refused.errors += F.DEST_FOLDER_ID -> noDestination.msg
    }

    refused.trigger()
    spec.copy(name = name, path = path.toOption.get)

  /**
   * The directories in use that a Watch folder's may not overlap, in any Library: every other Watch folder's (`self` is left out)
   * and every External folder's, whose files nothing may delete
   */
  private def inUse(self: Option[String]): List[PathRules.InUse] =
    directories(self) ::: app.service.externalFolder.directories()

  /** The directory of every Watch folder of every Library but `except`, which no other that the app scans may overlap */
  def directories(except: Option[String] = None): List[PathRules.InUse] =
    txManager.asReadOnly {
      dao.everywhere().filterNot(placed => except.contains(placed.id)).map(PathRules.InUse.of(_, OVERLAP_WORDS))
    }

  /**
   * What keeps the path from being a Watch folder's, if anything: the rules of any directory the app scans, and of one whose
   * imported files are deleted, that the server can write to it
   */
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

  // -- Scanning --------------------------------------------------------------------------------------------------------------

  /**
   * Starts the scans: a startup round now, catching up on what arrived while the server was down, then one every
   * `watch_folder.scan_interval` minutes (a Live Setting, read as each round is scheduled). `schedule` defers a round; a caller
   * may drive the rounds itself.
   */
  def start(schedule: ScanRounds.Schedule = ScanRounds.onActorSystem(app.actorSystem)): Unit =
    DirectoryWalk.warnOfFileNameEncoding()
    rounds.start(schedule)

  /** No scan starts from here on, and a scan that is running hands no more files to the pipeline: the server is stopping */
  def stop(): Unit = rounds.stop()

  /** Scans every Watch folder of every Library that is not paused; the scans run on, each on its own */
  def scanAll(): Unit =
    app.service.library.forEachRepository {
      _ => txManager.asReadOnly(dao.all()).filterNot(_.isPaused).foreach(watchFolder => scan(watchFolder.persistedId))
    }

  /** Starts a [[scan]] at once; one paused, or with its destination in the Trash, is an `IllegalOperationException` */
  def scanNow(id: String): Future[ScanResult] =
    txManager.asReadOnly {
      val watchFolder = dao.getById(id)
      if watchFolder.isPaused then throw IllegalOperationException(Const.Msg.Err.WATCH_FOLDER_PAUSED)
      if watchFolder.destFolderId.map(app.service.folder.getById).exists(_.isRecycled) then
        throw IllegalOperationException(Const.Msg.Err.DESTINATION_IN_TRASH)
    }
    scan(id)

  /**
   * Scans a Watch folder of the context repository, one scan of it at a time. The future completes once the last file is handed
   * to the import queue; the scan's Import closes when the last of them settles.
   *
   * A Watch folder that is paused, whose owner is no active Admin (which pauses it), whose destination is in the Trash, or whose
   * directory is unavailable is not scanned, and its memory is untouched; unavailability is stored as its status reason. Offers
   * wait for the queue without holding an import dispatcher thread, which the pipeline's stages need to make room.
   */
  def scan(id: String, pipeline: ImportPipelineService = app.service.importPipeline): Future[ScanResult] =
    val repository = RequestContext.getRepository
    val started = rounds.scan(id) {
      tell(repository.persistedId)
      Future(prepare(repository, id, pipeline)).flatMap {
        case Left(blocked) => Future.successful(blocked)
        case Right(run) => offerAll(run)
      }
    }

    started.fold(Future.successful(ScanResult.NotStarted)) {
      _.andThen {
        case result =>
          result.failed.foreach(e => logger.error(s"The scan of Watch folder [$id] failed", e))
          tell(repository.persistedId)
      }
    }

  // The repository as the context of a scan's work that is nobody's yet
  private def inRepository[A](repository: Repository)(work: => A): A =
    PipelineUtils.withContext(PipelineContext(repository, account = None))(work)

  // The repository and the Watch folder's owner, with an Admin's Permissions, as the context of a scan's imports
  private def asOwner[A](run: Run)(work: => A): A =
    PipelineUtils.withContext(PipelineContext(run.repository, Some(run.owner), Permissions.all))(work)

  // A scan up to its walk: why the Watch folder is not scanned, or the scan with the files to hand to the pipeline
  private def prepare(repository: Repository, id: String, pipeline: ImportPipelineService): Either[ScanResult, Run] =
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
          // None when the owner it read can no longer own it, yet it is no longer theirs or theirs to pause either
          val heldBack: Option[Option[String]] =
            if watchFolder.isPaused then Some(Some(watchFolder.statusReason.getOrElse(WatchFolderStatus.Paused.label)))
            else if !OwnerRules.mayOwn(owner) then
              owners.pauseFor(id, owner.persistedId).map {
                reason =>
                  changed()
                  Some(reason)
              }
            else if destination.exists(_.isRecycled) then Some(Some(Const.WatchFolder.DESTINATION_LOST))
            else Some(None)

          heldBack match
            case None =>
              logger.info(
                s"Watch folder [$id] \"${watchFolder.name}\" changed since its scan read it, which is not started: the next " +
                  "one reads it again")
              Left(ScanResult.NotStarted)
            case Some(Some(reason)) =>
              if notScanned.put(id, reason) != reason then
                logger.info(s"Watch folder [$id] \"${watchFolder.name}\" is not scanned: $reason")
              Left(ScanResult.Blocked(reason))
            case Some(None) =>
              if notScanned.remove(id) != null then logger.info(s"Watch folder [$id] \"${watchFolder.name}\" is scanned again")
              val path = Path.of(watchFolder.path)
              val own = OwnDirectories.of(app)

              def unavailable(reason: String): Either[ScanResult, Run] =
                available(watchFolder, Some(reason))
                Left(ScanResult.Blocked(reason))

              pathProblem(path, watchFolder.deletesImported, others, own) match
                case Some(problem) => unavailable(problem.reason)
                case None =>
                  val root = path.toRealPath()
                  // Before the walk: no file of it is looked at earlier than this
                  val walkStarted = Instant.now()
                  val walked = DirectoryWalk.walk(root, own)
                  walked.own match
                    // Nothing of such a directory is remembered or read, the files beside the app's own included
                    case Some(met) => unavailable(Const.WatchFolder.PATH_HOLDS_DATA.format(met))
                    case None =>
                      txManager.withTransaction(remember(watchFolder, walked.files, walkStarted, walked.problem)) match
                        case Left(reason) =>
                          logger.info(s"Watch folder [$id] \"${watchFolder.name}\" is not scanned, as during its walk $reason")
                          Left(ScanResult.Blocked(reason))
                        case Right(files) =>
                          logger.debug(
                            s"Watch folder [$id] \"${watchFolder.name}\": ${walked.files.size} files found, ${files.size} to read")
                          Right(Run(repository, watchFolder, owner, root, files, pipeline))
    }

  // The Watch folder, unless it was removed
  private def find(id: String): Option[WatchFolder] =
    try Some(dao.getById(id))
    catch case _: NotFoundException => None

  /**
   * Stores and logs a change in the directory's availability: `problem` is why it is unavailable, in whole or in part
   * (directories and files a scan went past), or None. Only a problem other than the one the scan read is written, so a scan that
   * finds it as before writes nothing; then the row decides, not that earlier read, and a paused Watch folder keeps its pause's
   * reason. The log escapes the problem, which may name a file as a name on disk spells it (`Util.printable`).
   */
  private def available(watchFolder: WatchFolder, problem: Option[String]): Unit =
    val isChanged = watchFolder.statusReason != problem && txManager.withTransaction {
      val updated = dao.setStatusReason(watchFolder.persistedId, problem) > 0
      if updated then changed()
      updated
    }
    if isChanged then
      val named = s"Watch folder [${watchFolder.persistedId}] \"${watchFolder.name}\" at ${watchFolder.path}"
      problem match
        case Some(reason) => logger.warn(s"$named is unavailable: ${Util.printable(reason, reason.length * 6)}")
        case None => logger.warn(s"$named is available again")

  /**
   * Records what a walk found, in the caller's transaction, and returns the files to read, in path order. A changed size or
   * modified time makes a new file, whatever became of it before. A remembered file is read when it is to be retried, or when it
   * is seen and has rested: last seen at least `REST` before `walkStarted`, so the two looks are that far apart however long the
   * walks took. One to be retried is passed over while an External folder has the name of its folder, as it would only be refused
   * again, in an Import of every scan ([[take]]). A file still in the pipeline is not read again. The status reason becomes
   * `problem` unless it is paused by then; the memory is read streamed into a map, and the changed files are written in one
   * batch.
   *
   * The Watch folder's row is written first, as an edit and a removal of it write it first, so the two take turns instead of each
   * holding rows the other waits on, and only while its path is the one walked. Otherwise nothing is remembered, and the reason
   * is returned: the Watch folder was removed meanwhile, or an edit moved it to another directory and forgot the old one's files,
   * which the walk found.
   */
  private def remember(
      watchFolder: WatchFolder,
      found: List[Found],
      walkStarted: Instant,
      problem: Option[String]): Either[String, List[Found]] =
    val id = watchFolder.persistedId
    val now = Util.utcNow
    if dao.scanned(id, now, watchFolder.path) == 0 then return Left(if find(id).isEmpty then REMOVED else PATH_CHANGED)

    val stale = now.minus(LAST_SEEN_STEP).toInstant
    val restedBy = walkStarted.minus(REST)
    // In-flight files are read before the rows: a file leaves the pipeline only after its row is written ([[settled]]), so one
    // settling in between still counts as in flight. The other order could offer it twice.
    val flying = inFlight.values.asScala.filter(_.watchFolderId == id).map(_.relPath).toSet
    val remembered = fileDao.memoryOf(id)

    val fresh = mutable.ListBuffer[WatchFolderFile]()
    val changedFiles = mutable.ListBuffer[WatchFolderFile]()
    val foundAgain = mutable.ListBuffer[String]()
    val toRead = mutable.ListBuffer[Found]()

    // Asked once for each directory directly under the watched one, the only ones that can meet an External folder
    val inTheWay = mutable.Map[Option[String], Boolean]()
    def waits(file: Found): Boolean =
      val folders = foldersOf(file)
      inTheWay.getOrElseUpdate(
        folders.headOption,
        app.service.imports.externalInTheWay(watchFolder.destFolderId, folders).isDefined)

    found.foreach {
      file =>
        val modifiedAt = file.modifiedAt.toMillis
        remembered.get(file.relPath) match
          case None =>
            fresh += WatchFolderFile(
              watchFolderId = id,
              relPath = file.relPath,
              sizeBytes = file.sizeBytes,
              modifiedAt = modifiedAt)
          case Some(known) if known.sizeBytes != file.sizeBytes || known.modifiedAt != modifiedAt =>
            changedFiles += known.copy(sizeBytes = file.sizeBytes, modifiedAt = modifiedAt)
          case Some(known) =>
            val lastSeen = known.lastSeenAt.map(Util.instantOf)
            if lastSeen.forall(_.isBefore(stale)) then foundAgain += file.relPath
            val isDue = known.state match
              case WatchFileState.Retry => !waits(file)
              case WatchFileState.Seen => lastSeen.forall(!_.isAfter(restedBy))
              case _ => false
            if isDue && !flying.contains(file.relPath) then toRead += file
    }

    fileDao.addAll(fresh.toList, now)
    fileDao.changed(id, changedFiles.toList, now)
    fileDao.seenAgain(id, foundAgain.toList, now): Unit
    available(watchFolder, problem)
    Right(toRead.toList)

  // Offers the files one after another, each waiting for the queue without holding a thread, then marks the scan's Import
  // complete, if it opened one; it closes once its last file settles
  private def offerAll(run: Run): Future[ScanResult] =
    def next(remaining: List[Found], offered: Int): Future[Int] =
      remaining match
        case Nil => Future.successful(offered)
        case file :: rest =>
          Future(take(run, file)).flatMap {
            case Taken.Stop => Future.successful(offered)
            case Taken.Skipped => next(rest, offered)
            case Taken.Staged(element, importFileId) =>
              run.pipeline.addToQueue(element).transformWith {
                case Success(_) => next(rest, offered + 1)
                // The queue is closed or down, which is no fault of the file: the scan ends here
                case Failure(refusal) => Future(refused(run, file, importFileId, refusal)).map(_ => offered)
              }
          }

    next(run.files, offered = 0).transform {
      result =>
        try run.opened.get.foreach(opened => asOwner(run)(app.service.imports.close(opened.persistedId)))
        catch
          case NonFatal(e) =>
            logger.error(s"Closing the Import of a scan of Watch folder [${run.watchFolder.persistedId}] failed", e)
        result.map(ScanResult.Scanned(_))
    }

  /**
   * Stages one file as the Watch folder's owner and adds it to the scan's Import; the file is never moved, so its source is the
   * retry. The scan ends if the server is stopping or the Watch folder changed since the scan read it. A file that is gone or
   * changed since the walk, or while being copied, is left for a later scan; one that cannot be read fails in the Import and
   * counts as an attempt. One whose folder has the name of an External folder fails in the Import unread
   * (`ImportService.externalInTheWay`), which counts as none: it is to be retried, by the first scan that finds the name free.
   */
  private def take(run: Run, file: Found): Taken =
    asOwner(run) {
      if rounds.isStopping || !isAsScanned(run) then Taken.Stop
      else if !isAsFound(file) then Taken.Skipped
      else
        var staged: Option[Path] = None
        try
          val folders = foldersOf(file)
          app.service.imports.externalInTheWay(run.watchFolder.destFolderId, folders) match
            case Some(reason) =>
              logger.info(
                s"A file of Watch folder [${run.watchFolder.persistedId}] is not read, as an External folder has the name of its " +
                  s"folder: ${Util.printable(file.relPath, Const.ScannedDirectory.MAX_PATH_BYTES)}")
              unread(run, file, reason)(fileDao.setState(_, _, _, _, WatchFileState.Retry))
              Taken.Skipped
            case None =>
              staged = Some(Using.resource(Files.newInputStream(file.path, LinkOption.NOFOLLOW_LINKS))(app.service.staging.stage))
              if Files.size(staged.get) != file.sizeBytes || !isAsFound(file) then
                logger.debug(s"${file.path} changed while it was copied: left for a later scan")
                staged.foreach(app.service.staging.discard)
                Taken.Skipped
              else
                val described = app.service.library.stagedFileToAsset(file.path.getFileName.toString, staged.get)
                val importFile = app.service.imports.addFile(importOf(run).persistedId, file.relPath, file.sizeBytes)
                inFlight.put(
                  importFile.persistedId,
                  InFlight(run.watchFolder.persistedId, file.relPath, file.path, file.sizeBytes, file.modifiedAt)): Unit
                val origin = ImportOrigin(importFile.persistedId, folders, Some(file.path))
                Taken.Staged(
                  (described.copy(origin = Some(origin)), PipelineContext(run.repository, Some(run.owner), Permissions.all)),
                  importFile.persistedId)
        catch
          case _: NoSuchFileException =>
            staged.foreach(app.service.staging.discard)
            Taken.Skipped
          // The destination went to the Trash since the check above: the Import cannot be opened
          case _: IllegalOperationException =>
            staged.foreach(app.service.staging.discard)
            Taken.Stop
          case NonFatal(failure) =>
            staged.foreach(app.service.staging.discard)
            unreadable(run, file, failure)
            Taken.Skipped
    }

  // The scan's Import, opened by the first file that needs it, expecting all the files the scan is about to offer
  private def importOf(run: Run): Import =
    run.opened.get.getOrElse {
      val opened = app.service.imports.open(
        ImportSource.WatchFolder,
        name = Some(run.watchFolder.name),
        destFolderId = run.watchFolder.destFolderId,
        watchFolderId = run.watchFolder.id,
        expectedFiles = Some(run.files.size)
      )
      run.opened.set(Some(opened))
      opened
    }

  // Whether the Watch folder is still to be scanned as the scan read it
  private def isAsScanned(run: Run): Boolean =
    txManager.asReadOnly {
      find(run.watchFolder.persistedId).exists {
        now =>
          !now.isPaused && now.path == run.watchFolder.path && now.destFolderId == run.watchFolder.destFolderId &&
          now.accountId == run.watchFolder.accountId && !now.destFolderId.map(app.service.folder.getById).exists(_.isRecycled)
      }
    }

  // Whether the file is still the regular file the walk found, not a symbolic link
  private def isAsFound(file: Found): Boolean = DirectoryWalk.isUnchanged(file.path, file.sizeBytes, file.modifiedAt)

  // The names of the folders the file is in under the watched directory, the outermost first
  private def foldersOf(file: Found): List[String] = file.relPath.split(RelPath.SEPARATOR).toList.init

  // A file that could not be staged or described: failed in the scan's Import and counted as an attempt
  private def unreadable(run: Run, file: Found, failure: Throwable): Unit =
    logger.warn(s"Cannot read ${file.path} of Watch folder [${run.watchFolder.persistedId}]", failure)
    unread(run, file, Const.WatchFolder.UNREADABLE_FILE)(fileDao.failed(_, _, _, _, Const.WatchFolder.MAX_ATTEMPTS))

  /**
   * Records a file that never gets to the pipeline as failed in the scan's Import, and what the memory keeps of it: `remember`
   * takes the Watch folder's ID, the file's path, size and modified time, as the writes of `WatchFolderFileDao` do
   */
  private def unread(run: Run, file: Found, reason: String)(remember: (String, String, Long, Long) => Int): Unit =
    val anImport = importOf(run)
    txManager.withTransaction {
      val importFile = app.service.imports.addFile(anImport.persistedId, file.relPath, file.sizeBytes)
      app.service.imports.settle(importFile.persistedId, ImportOutcome.Failed, reason = Some(reason))
      remember(run.watchFolder.persistedId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis): Unit
    }

  // A file the queue refused: its Import file is failed, since nothing else would settle it, and its memory is untouched, so a
  // later scan reads it with no attempt counted
  private def refused(run: Run, file: Found, importFileId: String, refusal: Throwable): Unit =
    inFlight.remove(importFileId): Unit
    logger.warn(s"The scan of Watch folder [${run.watchFolder.persistedId}] ends at ${file.relPath}: the import queue refused it")
    asOwner(run) {
      app.service.imports.settle(importFileId, ImportOutcome.Failed, reason = Some(PipelineUtils.dropReason(Some(refusal))))
    }

  // -- The pipeline's end ----------------------------------------------------------------------------------------------------

  /**
   * Records what became of a Watch folder's file, called by the pipeline's last working stage once its import or drop has
   * committed (`cause` is why it was dropped). Imported files and duplicates of a completed asset are handled; files that can
   * never import are final until they change; failures that are the Watch folder's fault rather than the file's leave the memory
   * untouched; one whose folder's name an External folder took meanwhile is to be retried once the name is free, with no attempt
   * counted, as [[take]] has it; any other failure is an attempt, parked at `Const.WatchFolder.MAX_ATTEMPTS`.
   *
   * After commit, a handled file is deleted if the Watch folder deletes imported files. One removed meanwhile records nothing; a
   * paused one that deletes leaves the memory as is, so the file is read again and deleted once it resumes.
   */
  def settled(origin: ImportOrigin, asset: Asset, cause: Option[Throwable]): Unit =
    // The file is in the pipeline until all of this is done
    try Option(inFlight.get(origin.importFileId)).foreach(settle(_, asset, cause))
    finally inFlight.remove(origin.importFileId): Unit

  private def settle(file: InFlight, asset: Asset, cause: Option[Throwable]): Unit =
    val modifiedAt = file.modifiedAt.toMillis
    val deleting = txManager.withTransaction {
      find(file.watchFolderId).flatMap {
        watchFolder =>
          whatBecame(file, asset, cause) match
            case Settled.Handled if watchFolder.deletesImported && watchFolder.isPaused =>
              logger.info(s"${file.source} is not deleted while its Watch folder is paused: it is read again once it resumes")
              None
            case Settled.Handled =>
              fileDao.setState(file.watchFolderId, file.relPath, file.sizeBytes, modifiedAt, WatchFileState.Handled): Unit
              Option.when(watchFolder.deletesImported)(watchFolder)
            case Settled.Final =>
              fileDao.setState(file.watchFolderId, file.relPath, file.sizeBytes, modifiedAt, WatchFileState.Final): Unit
              None
            case Settled.Waiting =>
              fileDao.setState(file.watchFolderId, file.relPath, file.sizeBytes, modifiedAt, WatchFileState.Retry): Unit
              None
            case Settled.Failed =>
              fileDao.failed(file.watchFolderId, file.relPath, file.sizeBytes, modifiedAt, Const.WatchFolder.MAX_ATTEMPTS): Unit
              None
            case Settled.Untouched => None
      }
    }
    deleting.foreach(deleteSource(_, file))

  private def whatBecame(file: InFlight, asset: Asset, cause: Option[Throwable]): Settled =
    cause match
      case None => Settled.Handled
      // Only a copy whose own import is complete stands for the file: one still in the pipeline may yet fail
      case Some(_: DuplicateException) =>
        app.service.asset.getByChecksum(asset.checksum).filter(_.isPipelineProcessed) match
          case Some(existing) if isStoredFileOf(existing, file.source) =>
            logger.warn(
              s"${file.source} is the stored file of asset [${existing.persistedId}] itself, under another path: Watch folder " +
                s"[${file.watchFolderId}] reads the app's own store. It is not deleted, and not read again until it changes")
            Settled.Final
          case Some(_) => Settled.Handled
          case None => Settled.Untouched
      case Some(_: UnsupportedMediaTypeException | _: ImageException | _: VideoException) => Settled.Final
      case Some(_: ImporterUnavailableException) => Settled.Untouched
      case Some(lost: ImportDestinationException) if lost.getMessage == Const.Msg.Err.DESTINATION_IN_TRASH => Settled.Untouched
      case Some(refused: ImportDestinationException) if refused.getMessage == ImportService.EXTERNAL_IN_THE_WAY => Settled.Waiting
      case Some(_) => Settled.Failed

  /**
   * Whether the file is the asset's stored file under another path (a hard link, a second mount), which deleting would take from
   * the Library. An I/O error counts as yes: nothing is deleted on a doubt.
   */
  private def isStoredFileOf(asset: Asset, source: Path): Boolean =
    val stored = app.service.fileStore.assetFile(asset.persistedId)
    try Files.exists(stored) && Files.isSameFile(source, stored)
    catch
      case failure: IOException =>
        logger.warn(s"Cannot tell $source from the stored file of asset [${asset.persistedId}]", failure)
        true

  /**
   * Deletes a handled file, then the directories it leaves empty, up to the watched directory. Only the file that was imported is
   * deleted: under the directory's real path, below no symbolic link, unchanged since staging, and outside the app's own
   * directories by any path. A failed delete is logged and the file stays remembered as handled.
   */
  private def deleteSource(watchFolder: WatchFolder, file: InFlight): Unit =
    val source = file.source
    try
      val root = Path.of(watchFolder.path).toRealPath()
      val parent = source.getParent
      if parent == null || source == root || !source.startsWith(root) || parent.toRealPath() != parent then
        logger.warn(s"$source is not in the directory of Watch folder [${watchFolder.persistedId}] any more: not deleted")
      else if !DirectoryWalk.isUnchanged(source, file.sizeBytes, file.modifiedAt) then
        logger.info(s"$source changed since it was read, or is gone: not deleted")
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

  // Removes empty directories upward, keeping `root` and stopping at a non-empty directory or a symbolic link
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
