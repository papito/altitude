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
import altitude.core.models.Feature
import altitude.core.models.Folder
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportSource
import altitude.core.models.NamedPath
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

  // A file of a Watch folder that is in the import pipeline, or imported and about to be deleted, as the walk found it; `foundAt`
  // is when a scan first found it so
  private case class InFlight(watchFolderId: String, file: Found, foundAt: Instant)

  // What a walk found to do, in path order: the files to read, and those that an earlier scan imported and kept
  private case class Due(files: List[InFlight], kept: List[InFlight])

  // A scan past its walk, with the files to read; `foundAt` is when each was first found as it is, by its path
  private class Run(val watchFolder: WatchFolder, val files: List[Found], val foundAt: Map[String, Instant], val scan: ScanRun)

  // What becomes of a file's memory once the file settles in the pipeline: handled or to be deleted, as the asset has its content;
  // the state it takes; one more attempt; or nothing
  private enum Settled:
    case InLibrary(asset: Asset)
    case Now(state: WatchFileState)
    case Failed, Untouched

  // A remembered file's last-seen stamp is refreshed only once it is this old, so a scan that finds nothing new writes no file
  // rows; forgetting absent files allows for it
  private val LAST_SEEN_STEP = java.time.Duration.ofDays(1)

  // How long after a scan first found a file the directory of an External folder is listed at the earliest, to see whether it has
  // the file before that is deleted ([[ShownFiles]]). A network file system may go on listing a directory as it was for a while:
  // up to a minute for NFS, and about half of one for SMB on Linux, though for longer there while something keeps looking at the
  // directory, which no rest covers (docs/READINESS.md). Short of the shortest scan interval, 2 minutes
  private val REST_TO_DELETE = java.time.Duration.ofSeconds(Const.WatchFolder.REST_TO_DELETE_SECONDS)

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
 * (`watch_folder_file`). A file unchanged for `Const.WatchFolder.REST` between two scans is staged and offered to the import
 * queue as a file of the scan's Import. The pipeline's last stage reports each outcome to [[settled]], which records it and has
 * the source deleted.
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

  /** What lists the External folders' directories before a file is deleted */
  protected val listings: Listings = Listings()

  // Where there is an External folder, imported files are deleted one after another on a thread of their own, which waits for the
  // listings of the External folders' directories: these may take long, or hang, and no import is to wait for them
  private val deletions: ExecutionContext =
    ExecutionContext.fromExecutor(Executors.newSingleThreadExecutor(DaemonThreads.named("watch-folder-deletions")))

  // The rules of a Watch folder's owner, who owns the assets it imports
  private val owners = OwnerRules(app, dao, "Watch folder")
  private val availability = Availability(app, dao, owners, "Watch folder", changed = () => changed())

  private val rounds = ScanRounds(
    "Watch folder",
    Settings.WATCH_FOLDER_SCAN_INTERVAL,
    interval = () => app.settings.server.watchFolderScanInterval.minutes,
    scanAll = () => scanAll())

  // The IDs of the Watch folders being scanned. The tests read this field by its name (`TestContext.isWatchFolderWorking`)
  private val scanning = rounds.scanning

  // Files in the import pipeline or about to be deleted, by Import file ID: a scan does not offer one again, and [[settled]]
  // finds it here. In memory, as the pipeline is, so nothing is in flight at startup. The tests read this
  // field, and the `watchFolderId` of each, by their names (`TestContext.filesInFlight`).
  private val inFlight = ConcurrentHashMap[String, InFlight]()

  // The imported files that are kept for now, by Watch folder ID and path: each with the External folder's directory that could not
  // say whether it has it, the last time it was asked ([[isToGo]]), or with none, as the store does not have its original whole
  // ([[isStored]])
  private val keeping = ConcurrentHashMap[(String, String), Option[Path]]()

  // Lazy, as it takes the listings, which a test may supply
  private lazy val shown = ShownFiles(app, listings)

  private val listeners = CopyOnWriteArrayList[String => Unit]()

  /**
   * Adds a Watch folder to the context repository, owned by the context account. The path must be an absolute, readable directory
   * (writable when it deletes imported files) that overlaps neither the app's own directories nor another Watch folder or an
   * External folder of any Library (`PathRules.overlap`); the destination must not be in the Trash. A `ValidationException` names
   * every refused field. An account that is no active Admin by then is refused (`OwnerRules.lockEditor`), since an owner must be
   * one.
   */
  def add(spec: WatchFolderSpec): WatchFolder =
    // Not in the transaction, which would stay open while it waits for a directory that hangs
    realPaths.askAhead(inUse(self = None), app.service.backup.destination)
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
    realPaths.askAhead(inUse(Some(id)), app.service.backup.destination)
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
      availability.forget(id)
      keeping.keySet.removeIf(_._1 == id): Unit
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
    dao.lock(id, toDelete).getOrElse(throw BaseDao.notFound(dao.tableName, id))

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

  /** The deleted External folders among those that a Watch folder keeps imported files for, as its card names them */
  private def deletedAmong(keptFor: List[Placed]): List[DeletedExternalFolder] =
    val (window, now) = (RecoveryWindow.of(app.settings.server), Util.utcNow.toLocalDateTime)
    val context = RequestContext.getRepository.persistedId
    keptFor.filter(_.isRemoved).map {
      placed =>
        val library = Option.unless(placed.repositoryId == context)(placed.repositoryName)
        DeletedExternalFolder(placed.name, library, placed.restorableUntil(window, now))
    }

  /**
   * The External folders, of any Library, that the Watch folder keeps imported files for: those whose directories could not say
   * whether they have one of them, the last time each file was asked ([[isToGo]]). A deleted one is among them, with when it was
   * deleted and whether it was purged now, until its rows are gone (`ExternalFolderService.everywhere`); one that is gone is not,
   * though a file may stay kept for it until the next scan has it looked at again. Each comes with its directory and its Library,
   * which every holder of Import who reads the card may not be shown (**Do**, `docs/watch-folders.md`).
   */
  def keptFor(watchFolderId: String): List[Placed] =
    val directories = keeping.asScala.collect { case ((id, _), Some(directory)) if id == watchFolderId => directory }.toSet
    if directories.isEmpty then Nil
    else app.service.externalFolder.everywhere().filter(placed => directories.contains(Path.of(placed.path)))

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

  /**
   * Pauses every Watch folder the account owns, in every Library, in the transaction that deactivates or demotes it. One that an
   * Admin paused stays paused by them
   */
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
        catch
          case noDestination: IllegalOperationException =>
            val why =
              if noDestination.msg == Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY then Const.Msg.Err.WATCH_DESTINATION_EXTERNAL
              else noDestination.msg
            refused.errors += F.DEST_FOLDER_ID -> why
    }

    refused.trigger()
    spec.copy(name = name, path = path.toOption.get)

  /**
   * The directories in use that a Watch folder's may not overlap, in any Library: every other Watch folder's (`self` is left out)
   * and every External folder's, whose files nothing may delete. The Backups' destination may not overlap them either.
   */
  def inUse(self: Option[String] = None): List[PathRules.InUse] =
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
    shown.forgetOld()
    app.service.library.forEachRepository(_ => idsToScan().foreach(scan(_)))

  /** Scans those of one Library as a round does, as its files can be reached again. Nothing before [[start]]. */
  def scanLibrary(repositoryId: String): Unit =
    rounds.between(Duration.Zero)(app.service.library.inRepository(repositoryId) {
      // A scan that runs may have been held back, or have passed files, before they could be reached
      repository => idsToScan().foreach(id => rounds.afterScan(id)(inRepository(repository)(scan(id): Unit)))
    })

  private def idsToScan(): List[String] =
    txManager.asReadOnly(dao.all()).filterNot(_.isPaused).map(_.persistedId)

  /**
   * Starts a [[scan]] at once; one paused, or with its destination in the Trash, is an `IllegalOperationException`, and any an
   * `ObjectStoreException` while the Library is Unreachable
   */
  def scanNow(id: String): Future[ScanResult] =
    txManager.asReadOnly {
      val watchFolder = dao.getById(id)
      if watchFolder.isPaused then throw IllegalOperationException(Const.Msg.Err.WATCH_FOLDER_PAUSED)
      if watchFolder.destFolderId.map(app.service.folder.getById).exists(_.isRecycled) then
        throw IllegalOperationException(Const.Msg.Err.DESTINATION_IN_TRASH)
    }
    app.service.fileStores.refuseUnreachable(RequestContext.getRepository)
    scan(id, isAskedFor = true)

  /**
   * Scans a Watch folder of the context repository, one scan of it at a time. The future completes once the last file is handed
   * to the import queue; the scan's Import closes when the last of them settles. The files that an earlier scan imported and that
   * were kept are looked at again beside it ([[recheck]]), which no scan and no import waits for.
   *
   * A Watch folder that is paused, whose owner is no active Admin (which pauses it), whose destination is in the Trash, whose
   * Library has Import off or files that cannot be reached, or whose directory is unavailable is not scanned, and its memory is
   * untouched; unavailability is stored as its status reason. Offers wait for the queue without holding an import dispatcher
   * thread, which the pipeline's stages need to make room.
   *
   * The walk of a scan that somebody asked for (`isAskedFor`), never a round's, shows as a Background task (**A scan**,
   * `docs/progress.md`).
   */
  def scan(
      id: String,
      pipeline: ImportPipelineService = app.service.importPipeline,
      isAskedFor: Boolean = false): Future[ScanResult] =
    val repository = RequestContext.getRepository
    // With Import off no page shows the cards, and one that was left open would be refused them on every round
    val hasCards = app.settings.library.has(Feature.Import)
    def tellCards(): Unit = if hasCards then tell(repository.persistedId)
    val started = rounds.scan(id) {
      tellCards()
      Future(prepare(repository, id, pipeline, isAskedFor)).flatMap {
        case Left(blocked) => Future.successful(blocked)
        case Right(run) => run.scan.offerAll(run.files)(take(run, _))(refused = inFlight.remove(_): Unit)
      }
    }

    started.fold(Future.successful(ScanResult.NotStarted)) {
      _.andThen {
        case result =>
          result.failed.foreach(e => logger.error(s"The scan of Watch folder [$id] failed", e))
          tellCards()
      }
    }

  // The repository as the context of a scan's work that is nobody's yet
  private def inRepository[A](repository: Repository)(work: => A): A =
    PipelineUtils.withContext(PipelineContext(repository, account = None))(work)

  // A scan up to its walk: why the Watch folder is not scanned, or the scan with the files to hand to the pipeline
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

  /**
   * Walks the directory of a Watch folder that may be scanned, and remembers what it found. Returns the scan with the files to
   * hand to the pipeline, or why nothing is remembered. `task` counts the files as they are found.
   */
  private def walkAndRemember(
      repository: Repository,
      watchFolder: WatchFolder,
      owner: User,
      own: OwnDirectories,
      pipeline: ImportPipelineService,
      task: TaskHandle): Either[ScanResult, Run] =
    val id = watchFolder.persistedId
    val root = Path.of(watchFolder.path).toRealPath()
    // Before the walk: no file of it is looked at earlier than this
    val walkStarted = Instant.now()
    val walked = DirectoryWalk.walk(root, own, onFile = () => task.advance())
    walked.own match
      // Nothing of such a directory is remembered or read, the files beside the app's own included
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

  // The scan's Import is opened by the first file that needs it, expecting all the files the scan is about to offer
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

  // The Watch folder, unless it was removed
  private def find(id: String): Option[WatchFolder] =
    try Some(dao.getById(id))
    catch case _: NotFoundException => None

  /**
   * Records what a walk found, in the caller's transaction, and returns the files to read and those imported that are still to be
   * deleted. A changed size or modified time makes a new file, whatever became of it before. A remembered file is read when it is
   * to be retried, or when it is seen and has rested: last seen at least `Const.WatchFolder.REST` before `walkStarted`, so the
   * two looks are that far apart however long the walks took. One to be retried is passed over while an External folder has the
   * name of its folder, as it would only be refused again, in an Import of every scan ([[take]]). A file still in the pipeline,
   * or about to be deleted, is in neither. The status reason becomes `problem` unless it is paused by then; the memory is read
   * streamed into a map, and the changed files are written in one batch.
   *
   * The Watch folder's row is locked first, as an edit and a removal of it write it first, so the two take turns instead of each
   * holding rows the other waits on, and is written once, last, only while its path is the one walked: a second write of a row in
   * one transaction share-locks its owner's account, which a write of that account holds (**Lock order**). Otherwise nothing is
   * remembered, and the reason is returned: the Watch folder was removed meanwhile, or an edit moved it to another directory and
   * forgot the old one's files, which the walk found.
   */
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
    // In-flight files are read before the rows: a file leaves the pipeline only after its row is written ([[settled]]), so one
    // settling in between still counts as in flight. The other order could offer it twice.
    val flying = inFlight.values.asScala.filter(_.watchFolderId == id).map(_.file.relPath).toSet
    val remembered = fileDao.memoryOf(id)

    val foundAgain = mutable.ListBuffer[String]()
    val toRead = mutable.ListBuffer[InFlight]()
    val kept = mutable.ListBuffer[InFlight]()

    // Asked once for each directory directly under the watched one, the only ones that can meet an External folder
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
    // A kept file that is no more, or is another by now, is kept no more
    val stillKept = kept.iterator.map(_.file.relPath).toSet ++ flying
    keeping.keySet.removeIf((watchFolderId, relPath) => watchFolderId == id && !stillKept.contains(relPath)): Unit
    Right(Due(toRead.toList, kept.toList))

  /**
   * Stages one file, as the Watch folder's owner, and adds it to the scan's Import; the file is never moved, so its source is the
   * retry. The scan ends if the server is stopping, the Library's directories are not scanned any more or the Watch folder
   * changed since the scan read it. A file that is gone or changed since the walk, or while being copied, is left for a later
   * scan; one that cannot be read fails in the Import and counts as an attempt, and one that the app cannot store fails in it and
   * counts as none. One whose folder has the name of an External folder fails in the Import unread
   * (`ImportService.externalInTheWay`), which counts as none: it is to be retried, by the first scan that finds the name free.
   */
  private def take(run: Run, file: Found): Taken =
    if rounds.isStopping || Availability.whyNoneIsScanned(app).isDefined || !isAsScanned(run) then Taken.Stop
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
              val described = app.service.library.fileToAsset(file.path.getFileName.toString, staged.get)
              val importFile = app.service.imports.addFile(run.scan.importOfScan.persistedId, file.relPath, file.sizeBytes)
              val foundAt = run.foundAt(file.relPath)
              inFlight.put(importFile.persistedId, InFlight(run.watchFolder.persistedId, file, foundAt)): Unit
              val origin = ImportOrigin(importFile.persistedId, file.folders, ImportOrigin.Source.Watched(file.path))
              Taken.Described(described.copy(origin = Some(origin)), importFile.persistedId)
      catch
        case _: NoSuchFileException =>
          staged.foreach(app.service.staging.discard)
          Taken.Skipped
        // The destination went to the Trash since the check above, or the scan's Import was closed: no file can join it
        case refused: IllegalOperationException =>
          logger.info(s"Watch folder [${run.watchFolder.persistedId}] stops its scan: ${refused.getMessage}")
          staged.foreach(app.service.staging.discard)
          Taken.Stop
        case NonFatal(failure) =>
          staged.foreach(app.service.staging.discard)
          val cause = DropCause.of(failure)
          cause.kind match
            // The file stays as it is remembered, for every later scan to try again
            case Kind.NoFaultOfFile =>
              logger.warn(s"Cannot store ${file.logged} of Watch folder [${run.watchFolder.persistedId}]", failure)
              unread(run, file, cause.reason)((_, _, _, _) => 0)
            case Kind.Duplicate | Kind.Unsupported | Kind.Undecodable | Kind.ExternalInTheWay | Kind.FaultOfFile =>
              unreadable(run, file, failure)
          Taken.Skipped

  // Whether the Watch folder is still to be scanned as the scan read it
  private def isAsScanned(run: Run): Boolean =
    txManager.asReadOnly {
      find(run.watchFolder.persistedId).exists {
        now =>
          !now.isPaused && now.path == run.watchFolder.path && now.destFolderId == run.watchFolder.destFolderId &&
          now.accountId == run.watchFolder.accountId && !now.destFolderId.map(app.service.folder.getById).exists(_.isRecycled)
      }
    }

  // A file that could not be staged or described: failed in the scan's Import and counted as an attempt
  private def unreadable(run: Run, file: Found, failure: Throwable): Unit =
    logger.warn(s"Cannot read ${file.path} of Watch folder [${run.watchFolder.persistedId}]", failure)
    unread(run, file, Const.WatchFolder.UNREADABLE_FILE)(fileDao.failed(_, _, _, _, Const.WatchFolder.MAX_ATTEMPTS))

  /**
   * Records a file that never gets to the pipeline as failed in the scan's Import (`ScanRun.failUnread`), and what the memory
   * keeps of it: `remember` takes the Watch folder's ID, the file's path, size and modified time, as the writes of
   * `WatchFolderFileDao` do. The Import is written before the file, as a removal of the Watch folder locks its Imports before the
   * delete of its row takes its files (**Lock order**).
   */
  private def unread(run: Run, file: Found, reason: String)(remember: (String, String, Long, Long) => Int): Unit =
    run.scan.importOfScan: Unit
    txManager.withTransaction {
      run.scan.failUnread(file, reason)
      remember(run.watchFolder.persistedId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis): Unit
    }

  // -- The pipeline's end ----------------------------------------------------------------------------------------------------

  /**
   * Records what became of a Watch folder's file, called by the pipeline's last working stage once its import or drop has
   * committed (`cause` is why it was dropped). Imported files and duplicates of a completed asset are handled; a duplicate of an
   * asset whose original the Library does not keep, an External folder's file, is final, and so never deleted: it may be the last
   * copy; files that can never import are final until they change; a failure that says nothing of the file
   * (`DropCause.Kind.NoFaultOfFile`), such as a stop or the app's own store or database failing, leaves the memory untouched; one
   * whose folder's name an External folder took meanwhile is to be retried once the name is free, with no attempt counted, as
   * [[take]] has it; any other failure is an attempt, parked at `Const.WatchFolder.MAX_ATTEMPTS`.
   *
   * A handled file of a Watch folder that deletes is remembered as imported first, and once that has committed it is judged and
   * deleted ([[judge]]): by this thread where there is no External folder on the server, else on another. One removed meanwhile
   * records nothing; one that deletes and [[isAtRest]] leaves the memory as is, so the file is read again and deleted once it is
   * scanned again.
   */
  def settled(origin: ImportOrigin, asset: Asset, cause: Option[DropCause]): Unit =
    val key = origin.importFileId
    Option(inFlight.get(key)).foreach {
      flown =>
        def hasNoExternalFolder = app.service.externalFolder.everywhere().isEmpty
        var isHandedOver = false
        try
          settle(flown, asset, cause).foreach {
            keeper =>
              // Asked again after the store: for an External folder added meanwhile, the file waits for the next scan
              if hasNoExternalFolder then judge(flown, keeper)(hasNoExternalFolder)
              else
                isHandedOver = true
                whenListed(key, flown)(judge(flown, keeper)(isToGo(flown, Some(asset.checksum))))
          }
        finally if !isHandedOver then inFlight.remove(key): Unit
    }

  // Records what became of the file; answers the asset that has its content, where the file is to be deleted
  private def settle(flown: InFlight, asset: Asset, cause: Option[DropCause]): Option[Asset] =
    txManager.withTransaction {
      find(flown.watchFolderId).flatMap {
        watchFolder =>
          whatBecame(flown, asset, cause) match
            case Settled.InLibrary(_) if watchFolder.deletesImported && isAtRest(watchFolder) =>
              logger.info(
                s"${flown.file.path} is not deleted while its Watch folder is paused or its Library has Import off: the next " +
                  "scan reads it again")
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

  // Whether nothing is to touch its directory until it is scanned again
  private def isAtRest(watchFolder: WatchFolder): Boolean =
    watchFolder.isPaused || !app.settings.library.has(Feature.Import)

  // Writes the file's state. One that is not imported any more, but handled, final or to be read again, is kept no more either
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

  // The same of a file whose content the Library has already, by its checksum. Only a copy whose own import is complete stands
  // for the file: one still in the pipeline may yet fail
  private def whatCopyBecame(flown: InFlight, checksum: String): Settled =
    app.service.asset.getByChecksum(checksum).filter(_.isPipelineProcessed) match
      // The Library does not keep that content, so nothing would once the External folder's file goes
      case Some(existing) if existing.isExternal =>
        logger.info(
          s"${flown.file.path} of Watch folder [${flown.watchFolderId}] has the content of asset [${existing.persistedId}], " +
            "whose original an External folder has and the Library does not keep. It is not deleted, and not read again until it " +
            "changes")
        Settled.Now(WatchFileState.Final)
      case Some(existing) => Settled.InLibrary(existing)
      case None => Settled.Untouched

  // -- Deletion --------------------------------------------------------------------------------------------------------------

  /**
   * Does the work on the thread of the deletions, with the repository as its context, as it may wait for the directory of an
   * External folder. Until it is done the file is in flight, under the key: no scan has it looked at again meanwhile, so the work
   * that waits for a directory that is slow or hangs does not grow from scan to scan. Where the work fails, the file stays
   * imported, for a later scan to have it looked at again.
   */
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

  /**
   * Deletes an imported file whose content the asset has, if the store has the asset's original ([[isStored]]) and no External
   * folder has the file. Called in no transaction, which would hold its locks while the store and the listings are waited for.
   */
  private def judge(flown: InFlight, asset: Asset)(isNoExternalFile: => Boolean): Unit =
    if isStored(flown, asset) && isNoExternalFile then
      // As it is now: the store and the listings may have taken a while. A purge marks its asset before it deletes the original,
      // so that of an asset not marked by now is still there
      txManager.asReadOnly(find(flown.watchFolderId).filter(_ => isInLibrary(asset))).foreach {
        watchFolder =>
          if watchFolder.deletesImported && !isAtRest(watchFolder) && !rounds.isStopping then
            record(flown, WatchFileState.Handled)
            deleteSource(watchFolder, flown.file)
      }

  // Whether the asset is still there and not marked for purging
  private def isInLibrary(asset: Asset): Boolean =
    try
      app.service.asset.getById(asset.persistedId): Unit
      true
    catch case _: NotFoundException => false

  /**
   * Whether the store has the asset's original, with the asset's size, and the file is neither that original itself nor may be a
   * stored file of any Library or store, which deleting it would take from there: such a file becomes final. While the original
   * is missing, has another size or cannot be read, the file stays imported, and the next scan has it looked at again
   * ([[recheck]]).
   */
  private def isStored(flown: InFlight, asset: Asset): Boolean =
    val assetId = asset.persistedId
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
        if store.isOriginal(assetId, flown.file.path) then
          spared(s"is the stored file of asset [$assetId] itself, under another path")
        else
          val size = Using.resource(store.openOriginal(assetId))(_.size)
          if size != asset.sizeBytes then keepUnstored(flown, asset, s"it has $size bytes instead of ${asset.sizeBytes}")
          size == asset.sizeBytes
    catch
      case _: NotFoundException =>
        keepUnstored(flown, asset, "it is missing")
        false
      case failure: StorageException =>
        keepUnstored(flown, asset, failure.msg)
        false

  // Warns of each file once, not at every scan that finds the original no better
  private def keepUnstored(flown: InFlight, asset: Asset, why: String): Unit =
    val before = Option(keeping.put((flown.watchFolderId, flown.file.relPath), None))
    val message =
      s"${flown.file.path} of Watch folder [${flown.watchFolderId}] is kept for now, as the store does not have the " +
        s"whole original of asset [${asset.persistedId}]: $why"
    if before.contains(None) then logger.debug(message) else logger.warn(message)
    if before.flatten.isDefined && !isKeeping(flown.watchFolderId) then tell(RequestContext.getRepository.persistedId)

  /**
   * Looks again at a file that was imported and kept, as a scan finds it: whether it is to go, and if so whether the Library has
   * its content still, which is read for it, so that nothing is deleted on the memory's word alone. A file whose content the
   * Library has no longer is to be imported again, by the next scan.
   */
  private def recheck(flown: InFlight): Unit =
    if isToGo(flown, checksum = None) && flown.file.isAsFound then
      val checksum = Sha256.hex(flown.file.path)
      whatCopyBecame(flown, checksum) match
        case Settled.InLibrary(asset) => judge(flown, asset)(isToGo(flown, Some(checksum)))
        case Settled.Now(state) => record(flown, state)
        case Settled.Failed | Settled.Untouched => record(flown, WatchFileState.Seen)

  /**
   * Whether no External folder has the file: it is listed in the directory of none, and every one could be listed after the file
   * had rested for `REST_TO_DELETE` ([[ShownFiles]]). One that an External folder may have becomes final, so no later scan looks
   * at it. While it cannot be told, the file stays imported, and the next scan has it looked at again ([[recheck]]): it is kept
   * for now, which the Watch folder's card says, and the log once for all the files of one. So it stays where the server is
   * stopping.
   */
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

  // Whether any imported file of the Watch folder is kept for now for an External folder
  private def isKeeping(watchFolderId: String): Boolean =
    keeping.asScala.exists { case ((id, _), directory) => id == watchFolderId && directory.isDefined }

  /**
   * Deletes a handled file that no External folder has, then the directories it leaves empty, up to the watched directory. Only
   * the file that was imported is deleted: under the directory's real path, below no symbolic link, unchanged since staging, and
   * outside the app's own directories by any path. A failed delete is logged and the file stays remembered as handled.
   */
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

  /**
   * Removes empty directories upward, from the one a file was just deleted from, keeping `root` and stopping at a non-empty
   * directory or at a symbolic link.
   *
   * None of them is in an External folder's directory, so nothing is asked of those again. The file was in none of them, under
   * any path. Had the directory it was in been one's, or lain in it, the file would have been in that too; and so for each
   * directory above, which has the file below it as well. Nor does one go that has an External folder's directory below it, since
   * it is not empty.
   */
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
