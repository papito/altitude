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
import altitude.core.models.Feature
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
  // How a path that overlaps an External folder's is refused, its reason a Watch folder's: see `directoriesInUse` for ours
  private val OVERLAP_WORDS = PathRules.OverlapWords(
    same = Const.Msg.Err.EXTERNAL_PATH_SAME,
    inside = Const.Msg.Err.EXTERNAL_PATH_INSIDE,
    contains = Const.Msg.Err.EXTERNAL_PATH_CONTAINS,
    reason = Const.ExternalFolder.PATH_OVERLAPS
  )

  /**
   * The same of one that was deleted and whose row is still there: through its Recovery window, and then until its purge is done.
   * The words follow on with what is left of it: `until` when it can be restored, as an instant, which the form shows as a day in
   * the viewer's zone (`includes/error_words`), and that Purge now frees the path sooner; or with none, as it was purged now or
   * its window has ended, that it is being purged.
   */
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

  /**
   * A further scan that follows one that was asked for or that a change started, `after` a while, if `isDue` says so of the files
   * as they are then. The explorer reads its tree often until the last of them is over: a longer wait here lengthens
   * `EXPECTED_FOR_MS` in `static/js/common/external-follower.js`.
   */
  private enum LookAgain(val after: FiniteDuration, val isDue: ExternalFileCounts => Boolean):
    /** At what was found new or changed, once it has rested */
    case AtUnread extends LookAgain((Const.ExternalFolder.REST_SECONDS + 1).seconds, files => files.unread + files.changed > 0)

    /** For what was found gone */
    case ForGone extends LookAgain((Const.ExternalFolder.GONE_REST_SECONDS + 1).seconds, _.gone > 0)

  /**
   * A scan to start: whether somebody asked for it, which makes its walk show as a Background task (**A scan**,
   * `docs/progress.md`), and the looks to follow it
   */
  private case class Upcoming(isAskedFor: Boolean, looks: List[LookAgain] = LookAgain.values.toList):
    /** The one scan that starts for both: asked for if either was, with the looks of the one that has more */
    def combinedWith(other: Upcoming): Upcoming =
      Upcoming(isAskedFor || other.isAskedFor, if looks.size < other.looks.size then other.looks else looks)

/**
 * External folders (`CONTEXT.md`): directories on the server that a Library shows as they are, each as a folder at its top level.
 * Nothing here writes to such a directory.
 *
 * An External folder is its configuration (`external_folder`), its folders (the top one, which has its name, and those that
 * mirror the directory below it) and its memory of the directory's files (`external_file`), each with the asset whose original it
 * is. `FolderService` writes the folders. The configuration is written here, where also its status is told. Each write of it is
 * an Admin's, which the route that calls it is to check, as a Watch folder's do.
 *
 * The rest is in classes of their own, each of which says what it does. Whoever needs one of them asks for it here:
 *
 *   - [[ExternalOriginals]]: the files as the originals of assets, described, remembered and served;
 *   - [[ExternalScan]]: the scan, which begins with a walk ([[ExternalRuns]]) that is remembered ([[ExternalMemory]]), and has
 *     the assets go with files that moved ([[ExternalMoves]]);
 *   - [[ExternalRemovals]]: the files that are gone, and the Removal hold with what an Admin decides on it;
 *   - [[ExternalRefreshes]]: the originals that were rewritten, whose assets are refreshed;
 *   - [[ExternalReturns]]: the files that come back, with which the Recoverable assets that a removal kept return whole;
 *   - [[ExternalPurges]]: the end of the Recovery windows, which purges the Recoverable assets that none came back for, and an
 *     Admin's Purge now, which ends them sooner;
 *   - [[ExternalWatchers]]: the watches of the directories, by which a change starts a scan early;
 *   - [[ExternalHistory]]: the External folder history, which each of them, and each write here, adds an entry to for a change it
 *     makes, in the transaction that makes it, which the daily job and the start prune, and which an Admin reads a page at a time
 *     ([[history]], [[entryFiles]]).
 */
class ExternalFolderService(val app: Altitude):
  import ExternalFolderService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  private val txManager: TransactionManager = app.txManager
  private val F = FieldConst.ExternalFolder
  private val E = Const.Msg.Err

  /** Where the directories a path may not overlap really are */
  protected def realPaths: RealPaths = app.realPaths

  /**
   * The threads that the scans run on, the import dispatcher's, as the pipeline's stages do: nothing blocks there waiting for the
   * queue, and none is held from one file to the next (`ScanRun.oneByOne`)
   */
  protected def threads: ExecutionContext = app.importDispatcher

  /** The time by which the changes in a directory wait for their turn, and by which it is told what a scan costs */
  protected def now(): Deadline = Deadline.now

  // What the External folder history records of each change, in its transaction
  private val externalHistory = ExternalHistory(app)

  // The rules of an External folder's owner, who owns the assets its scans add. A scan's pause for the owner and the turns of the
  // directory's availability are entries of the history, by no one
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

  // The tests read this field by its name (`TestContext.isExternalFolderWorking`)
  private val rounds = ScanRounds(
    "External folder",
    Settings.EXTERNAL_FOLDER_SCAN_INTERVAL,
    interval = () => app.settings.server.externalFolderScanInterval.minutes,
    scanAll = () => scanAll())

  private val originals = ExternalOriginals(app, open(_), isThere(_))
  export originals.{ contentOf, hasOriginal, linkOriginal, linkReturned, openOriginal, requireAsRead, setRefreshed, toImport }

  // Not private, or the compiler would keep no field of it: the tests wait for it to be empty (`TestContext.externalInFlight`)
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

  /**
   * Adds an External folder to the context repository, owned by the context account, with its top folder: a new folder of Browse
   * at the top level. The path must be an absolute, readable directory that overlaps neither the app's own directories, nor a
   * Watch folder of any Library, nor another External folder of this one (`PathRules.overlap`). The name must be one that no live
   * folder at the top level holds, and a recycled holder moves aside (`FolderService.externalName`). A `ValidationException`
   * names every refused field. An account that is no active Admin by then is refused (`OwnerRules.lockEditor`), since an owner
   * must be one.
   */
  def add(spec: ExternalFolderSpec): ExternalFolder =
    // Not in the transaction, which would stay open while it waits for a directory that hangs
    realPaths.askAhead(directoriesInUse(self = None), app.service.backup.destination)
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val valid = validated(spec, self = None)
      owners.lockEditor()
      // The two rows refer to each other: this one goes in first, and its key to the top folder is checked at the commit
      val added =
        dao.add(ExternalFolder(folderId = BaseDao.genId, path = valid.path, accountId = RequestContext.getAccount.persistedId))
      app.service.folder.addExternal(added, valid.name): Unit
      logger.info(
        s"Added External folder [${added.persistedId}] \"${valid.name}\" at ${added.path}. " +
          s"Repo: ${RequestContext.getRepository.persistedId}")
      added
    }

  /**
   * Edits an External folder under the rules of [[add]]: its top folder takes the name, and the context account owns it from here
   * on. The status reason and the last scan's note are cleared for the next scan to find again; the edit writes no pause, so one
   * paused or resumed meanwhile stays as that left it.
   *
   * An edit of the path forgets nothing: the directory may have been moved, and then each file is found again at its path or by
   * its content, whose asset keeps all it has. Or the path is wrong. So it counts as unproven until a scan has found every
   * original there (`ExternalFolder.isPathUnproven`, `Losses`), and no file counts as gone any more for what was found at the old
   * path, but those of a Removal hold.
   */
  def update(id: String, spec: ExternalFolderSpec): ExternalFolder =
    realPaths.askAhead(directoriesInUse(Some(id)), app.service.backup.destination)
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val stored = dao.getById(id)
      val valid = validated(spec, Some(stored))
      owners.lockEditor()
      // It may have been removed while this waited for the tree's turn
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

  /**
   * Pauses an External folder: no scan of it starts, and one that is running hands no more files to the pipeline. The history
   * records it unless the External folder was paused by an Admin already: a pause for its owner becomes the Admin's.
   */
  def pause(id: String): Unit =
    txManager.withTransaction {
      val before = locked(id)
      dao.setPaused(id, isPaused = true, reason = None): Unit
      if !before.isPaused || before.statusReason.isDefined then
        externalHistory.record(id, ExternalHistoryKind.Paused, externalHistory.admin): Unit
      txManager.afterCommit(watchers.drop(id))
      logger.info(s"Paused External folder [$id]")
    }

  /**
   * Resumes a paused External folder. One whose owner is no longer an active Admin (which paused it) passes to the context
   * account, since its assets need an owner. It decides on the External folder as its row lock finds it, after the editor's share
   * lock (**Lock order** in `docs/concurrency.md`): an edit committed meanwhile made its editor, an active Admin, the owner,
   * which stands. The pause was a gap in its scans, after which they count anew for every file that is gone
   * (`ExternalMemory.countAnew`). The history records it where it was paused.
   */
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

  /**
   * Has the files that failed read again, by the next scan, as never tried: those that no import takes or that could not be read,
   * and the originals that changed and could not be read since. Answers how many they are. It locks the External folder's row
   * first, so it takes its turn with a scan that writes the memory.
   */
  def retryFailed(id: String): Int =
    txManager.withTransaction {
      locked(id): Unit
      val retried = fileDao.rereadFailed(id)
      logger.info(s"External folder [$id]: $retried failed files are read again")
      retried
    }

  /**
   * Deletes an External folder, as an Admin has confirmed, with every asset it shows; answers how many assets. Nothing of its
   * directory is touched. Neither a Removal hold nor an unavailable directory stands in the way, since it is the Admin who asks.
   *
   * In one transaction it is marked as removed with the time, from which its Recovery window is counted; its folders go to the
   * Trash, where no list or count of folders has one, and nothing in the Trash restores one; and the assets it shows are kept as
   * Recoverable assets (`LibraryService.removeExternalAssets`), stamped with that time too, each with where its file was as its
   * memory has it. That memory stays whole: the deletion forgets no file. From the commit on it is as if it were gone: no list,
   * tree or picker has it, whatever names it finds nothing, and its name is free, as its path is for another External folder of
   * the Library. A Watch folder gets the path only once its row is gone (`everywhere`). A scan, an import or a refresh under way
   * finds it removed before it writes anything: each takes the tree's turn for that, as this does.
   *
   * No scan looks at it any more, so the windows of its Recoverable assets, those it kept and those that scans and Admins removed
   * before, end by the clock alone (`ExternalPurges`), unless an Admin purges it now ([[purgeNow]]). Its rows go once they are
   * purged, and not before its own window has ended or it was purged now ([[finishRemovals]]). Until then an Admin may restore
   * it, with the assets it kept ([[restore]]).
   */
  def remove(id: String): Int =
    var named = ""
    var assetIds = Set.empty[String]
    val at = Util.utcNow
    // Each joins the transaction of the removal. Its Recoverable assets stay as they are, each with its own window
    val removed = app.service.library.removeExternalAssets(id, at)(txManager.asReadOnly {
      val stored = dao.getById(id)
      named = s"External folder [$id] \"${app.service.folder.getById(stored.folderId).name}\" at ${stored.path}"
      assetIds = app.DAO.asset.getIdsOfExternalFolder(id, liveOnly = true)
      assetIds
    })(
      removedIds =>
        txManager.withTransaction {
          dao.setRemoved(id, at): Unit
          app.service.folder.recycleExternal(id)
          // Its files are the deleted External folder's memory, which it keeps, so the entry counts its assets and lists none
          externalHistory.record(id, ExternalHistoryKind.Deleted, externalHistory.admin, assets = Some(removedIds.size)): Unit
        })
    watchers.drop(id)
    availability.forget(id)
    removals.forgetReasons(id)
    moves.forget(assetIds)
    val until = RecoveryWindow.of(app.settings.server).endOf(at.toLocalDateTime)
    logger.info(s"Removed $named with $removed assets, kept as Recoverable assets until $until; the files in its directory stay")
    removed

  /**
   * Restores a deleted External folder within its Recovery window, as an Admin asks, whom the route that calls it is to check,
   * and answers which of its assets came back and which stay Recoverable assets, as other assets have their contents now
   * (`LibraryService.restoreExternalAssets`), with where the files of those are.
   *
   * It brings back what was, and no more: the assets that its deletion took, whole, with their folders, and its top folder at the
   * top level under its name; its Removal hold, a pause of an Admin's and a path that is not proven yet, as they were. A pause
   * for its owner, who can own it no longer, ends, and the Admin who restores it owns it from here on, as one who resumes it
   * would. Unless it is paused, a scan starts once it has committed, which catches up with what changed in the directory
   * meanwhile. Its deletion was a gap in its scans, after which they count anew for every file that is gone
   * (`ExternalMemory.countAnew`).
   *
   * It is refused (`IllegalOperationException`) once its window has ended, whether or not the daily job has purged its assets
   * yet, where an Admin purged it now, where it is in the Library already, and once its row is deleted, which its history alone
   * names then (`ExternalHistory.noRowOf`); and it is a `NotFoundException` where the Library never had such an External folder.
   * Where another holds its path or its name meanwhile, it is refused as an add is, in a `ValidationException` that names each:
   * the path where it overlaps the app's own directories, a Watch folder of any Library or a live External folder of this one, at
   * it, inside it or above it (`PathRules.overlap`), and the name where a live folder at the top level has it, a Triaged folder
   * too (`FolderService.externalName`), while a recycled one moves aside. The Admin renames or removes the other one first.
   * Whether the directory can be read is not asked: a drive that is away refuses nothing, and its scan finds the External folder
   * unavailable.
   *
   * The locks are an add's (**Lock order**): the turns of the paths, the tree and the name, the Admin's account, then the assets,
   * the External folder's row and its files. The daily job that ends the windows takes the row after the assets too, so the
   * window is asked again once the row is held: the job may have purged the assets by then.
   */
  def restore(id: String): ExternalRestore =
    // Not in the transaction, which would stay open while it waits for a directory that hangs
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
      val restored = app.service.library.restoreExternalAssets(deleted)

      // As the lock finds it: an account write may have paused it for its owner, or passed it on, since it was read
      val locked = dao.lockRemoved(id).getOrElse(throw dao.notFound(id))
      requireRestorable(locked, window)
      val (takesOver, isPaused) = restoredAs(locked)
      // While it is paused, a status reason is its owner's (`ExternalFolder`), so it goes with a pause that ends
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

  /**
   * What a Restore of the External folder would bring back, as its confirmation shows it before an Admin confirms, in one read:
   * how many of its assets come back, as [[restore]] takes them, whether it comes back paused, and why a Restore would be refused
   * now, where it would be by its window, a Purge now or a Restore that has come before. Whether another holds its path or its
   * name the Restore alone asks, as it asks it of the directories under their turn. Of an External folder that the Library has,
   * deleted or not; one whose row is gone, as its purge is done, is refused as [[restore]] refuses it, and any other is a
   * `NotFoundException`. An Admin's, as [[restore]] is.
   */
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

  // Why a Restore of the External folder as it is stored is refused, none where it is deleted, not purged now, and within its
  // window. Whether its path and its name are free is asked apart ([[requireFree]])
  private def refusalOf(stored: ExternalFolder, window: RecoveryWindow): Option[String] =
    if !stored.isRemoved then Some(E.EXTERNAL_FOLDER_NOT_DELETED)
    else if stored.isPurged then Some(E.EXTERNAL_FOLDER_PURGED)
    else if !stored.removedAt.map(window.endOf).exists(_.isAfter(Util.utcNow.toLocalDateTime)) then Some(E.RECOVERY_WINDOW_ENDED)
    else None

  private def requireRestorable(stored: ExternalFolder, window: RecoveryWindow): Unit =
    refusalOf(stored, window).foreach(why => throw IllegalOperationException(why))

  // Whether the Admin who restores the deleted External folder takes it over, as its owner can own it no longer, and whether it
  // comes back paused: a pause for that owner ends with it, as a resume would end it, and any other pause stays
  private def restoredAs(deleted: ExternalFolder): (Boolean, Boolean) =
    val takesOver = !OwnerRules.mayOwn(app.DAO.user.getById(deleted.accountId))
    // While it is paused, a status reason is its owner's (`ExternalFolder`)
    val endsPause = takesOver && deleted.isPaused && deleted.statusReason.isDefined
    (takesOver, deleted.isPaused && !endsPause)

  /**
   * Purges at once what the target keeps recoverable, as an Admin confirmed who was shown it ([[toPurgeNow]], whose `bound` is
   * `shown`), and answers the IDs of the assets (`ExternalPurges.purgeNow`). A deleted External folder that this purged now, as
   * itself or by the entry of its deletion, goes once the purge queue has taken its assets, or at once where it has none
   * ([[finishRemovals]]). An Admin's, whom the route that calls it is to check.
   */
  def purgeNow(target: PurgeNowTarget, shown: String): Set[String] =
    val purged = purges.purgeNow(target, shown)
    // An entry may be a deletion's, which stands for the deleted External folder
    if !target.isInstanceOf[PurgeNowTarget.Assets] then finishRemovals()
    purged

  // -- Its history -----------------------------------------------------------------------------------------------------------

  /**
   * A page of the External folder history that the filter keeps: of one External folder, removed or not, or of the whole Library,
   * every External folder of it, deleted ones and those whose rows are gone included; of the kinds and the days it names. `limit`
   * entries, newest first, from the newest or after the last of the page before (`before`), with where the next page begins, none
   * where no earlier ones follow (`ExternalHistory.entries`). Each page costs the entries it shows, however long the history is
   * and however many pages came before. Each says whether its External folder is deleted now. The entry of a deletion that stands
   * has the deleted External folder, which an Admin may restore within its window ([[restore]]) or purge now ([[purgeNow]]). Of
   * the context Library alone, so an External folder of another has none. An Admin's, whom the route that calls it is to check,
   * as the history holds paths on the server, file names and reasons: the service asks nothing of who calls it.
   */
  def history(
      filter: ExternalHistoryFilter,
      before: Option[ExternalHistoryPage.Before],
      limit: Int = Const.ExternalHistory.ENTRIES_PAGE): ExternalHistoryPage =
    externalHistory.entries(filter, before, limit)

  /**
   * The history that the filter keeps from the newest entry down to the one of this ID, which an Admin acted on, in one page, as
   * [[history]] shows it, with where the next page begins (`ExternalHistory.through`): it costs the entries it shows. An entry
   * that the context Library does not have is a `NotFoundException`. An Admin's, as [[history]] is.
   */
  def historyThrough(filter: ExternalHistoryFilter, entryId: String): ExternalHistoryPage =
    externalHistory.through(filter, entryId)

  /**
   * A page of the files of an entry of the context Library's history, with what became of each since: from its first file, or
   * from the one after the last of the page before (`after`), however many there are (`ExternalHistory.files`). Why a Recoverable
   * asset of the page whose window has ended stays one is asked as the daily job asks it, of those of the page alone
   * ([[ExternalPurges.heldOpen]]): that reads what the External folder remembers. An Admin's, as [[history]] is.
   */
  def entryFiles(entryId: String, after: Option[ExternalHistoryFiles.After] = None): ExternalHistoryFiles =
    externalHistory.files(entryId, after, purges.heldOpen)

  /**
   * The entry of the External folder's history in the context Library, whatever became of the External folder since: a
   * `NotFoundException` where the Library has no such entry, or not of that External folder. An Admin's, as [[history]] is.
   */
  def entryOf(externalFolderId: String, entryId: String): ExternalHistoryEntry =
    externalHistory.entryOf(externalFolderId, entryId)

  /**
   * Deletes each External folder of the context repository that was removed and is done with: its Recovery window has ended or an
   * Admin purged it now, and nothing is left of it to purge. Its folders and what it remembers of its files go with it, and its
   * Imports stay in the history, with the path they went into. It is asked after each purge of an External asset, after Purge now
   * of a deleted External folder, by the daily job and by each round of scans, the one at the start among them, which finishes
   * what a stop cut off. One that fails is logged and left for the next time, and keeps no other waiting.
   */
  def finishRemovals(): Unit =
    try
      val latestEnded = RecoveryWindow.of(app.settings.server).latestEnded(Util.utcNow.toLocalDateTime)
      txManager.asReadOnly(dao.cleared(latestEnded)).foreach(finishRemoval(_, latestEnded))
    catch case NonFatal(failure) => logger.error("Cannot read which removed External folders are to be deleted", failure)

  /**
   * The order of the locks is that of an account's delete (**Lock order** in `docs/concurrency.md`): the tree's turn, its row,
   * then its Imports. Each of them went into its top folder, so they are locked all at once, in ID order, as they let go of it
   * (`FolderService.deleteExternal`), before the delete of the row clears the External folder from them. What it remembers of its
   * files goes last, with its row: whatever writes a file and then an Import writes one in progress, and there is none.
   *
   * It was read as cleared before the tree's turn, and is asked again once its row is held: a Restore may have brought it back
   * meanwhile, as a window that a raised Setting has lengthened since is open again.
   */
  private def finishRemoval(id: String, latestEnded: java.time.LocalDateTime): Unit =
    try
      val isDeleted = txManager.withTransaction {
        app.service.folder.lockTree()
        // None where another call has come first, or a Restore
        dao.lock(id, toDelete = true).filter(_ => dao.isCleared(id, latestEnded)).exists {
          _ =>
            app.service.folder.deleteExternal(id)
            dao.deleteById(id) > 0
        }
      }
      if isDeleted then logger.info(s"Deleted External folder [$id], which was removed: nothing of it is left to purge")
    catch case NonFatal(failure) => logger.error(s"Cannot delete External folder [$id], which was removed", failure)

  // Says which removed External folders still wait, and for what. Within its Recovery window one waits for its end, and then for
  // the daily job to purge its Recoverable assets, which is told at DEBUG alone, as every deletion waits so for weeks. What else
  // holds one up is told at INFO: an asset marked for purging whose purge failed, which the daily job queues again, or an Import
  // of it still open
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

  /**
   * The External folder, or one that was deleted while its row is there: until its Recovery window has ended, or an Admin purged
   * it now, and its purge is done ([[finishRemovals]]). Where the context Library has neither, one whose deletion its history
   * names is refused as purged already, as Purge now and a Restore of it are (`ExternalHistory.noRowOf`), and any other is a
   * `NotFoundException`.
   */
  def getIncludingDeleted(id: String): ExternalFolder =
    txManager.asReadOnly {
      dao.find(id).orElse(dao.findRemoved(id)).getOrElse(throw externalHistory.noRowOf(id))
    }

  /**
   * The External folder with what its dialog shows of it, for an Admin alone: its path and its reasons are told nobody else. It
   * reads no directory, as to list one on a network mount may take minutes, so it is as old as the last scan.
   */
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

  /**
   * What its removal takes out of the Library: its live assets, with what people have made of them. Its Recoverable assets are
   * out of the Library already.
   */
  def workOf(id: String): AssetWork =
    txManager.asReadOnly {
      app.DAO.asset.getWork(app.DAO.asset.getIdsOfExternalFolder(dao.getById(id).persistedId, liveOnly = true))
    }

  // The External folder as its row lock finds it. A write that does not hold the tree's turn, which a removal takes, asks it
  private def locked(id: String): ExternalFolder = dao.lock(id).getOrElse(throw dao.notFound(id))

  /** The context repository's External folders, by path */
  def all(): List[ExternalFolder] =
    txManager.asReadOnly {
      dao.all()
    }

  /** The status of each External folder of the context repository, by the ID of its top folder, in one read of the database */
  def statuses(): Map[String, ExternalFolderStatus] =
    all().map(externalFolder => externalFolder.folderId -> statusOf(externalFolder)).toMap

  /** The status of the External folder of this ID, none where the context repository has none, as once it was removed */
  def statusIfAny(id: String): Option[ExternalFolderStatus] = txManager.asReadOnly(dao.find(id)).map(statusOf)

  /**
   * Which originals of the assets cannot be read, as far as the scans know, in one read of the database whatever their number,
   * and none where no asset is an External one. Whether one can be read at this moment is asked of the disk ([[hasOriginal]]).
   */
  def unreadable(assets: Iterable[Asset]): UnreadableOriginals =
    unreadableOf(assets.filter(_.isExternal).map(_.persistedId).toSet)

  /** [[unreadable]] of External assets given by their IDs */
  def unreadableOf(externalAssetIds: Set[String]): UnreadableOriginals =
    if externalAssetIds.isEmpty then UnreadableOriginals()
    else
      txManager.asReadOnly {
        fileDao.unreadableOf(externalAssetIds)
      }

  /**
   * The one place that says what status an External folder has. A pause comes first, since a status reason is the pause's while
   * there is one, and otherwise why the last scan found the directory unavailable. With Import off in its Library it reads as
   * paused, as it is scanned as little. A Removal hold waits for an Admin, or for the files, whether or not a scan is under way.
   * A scan under way says nothing of the first two: it clears the reason once it has walked the directory, and only then does it
   * read files.
   */
  private def statusOf(externalFolder: ExternalFolder): ExternalFolderStatus =
    if externalFolder.isPaused || !app.settings.library.has(Feature.Import) then ExternalFolderStatus.Paused
    else if externalFolder.isUnavailable then ExternalFolderStatus.Unavailable
    else if externalFolder.heldUpTo.isDefined then ExternalFolderStatus.OnHold
    else if rounds.scanning.contains(externalFolder.persistedId) then ExternalFolderStatus.Scanning
    else ExternalFolderStatus.Available

  /**
   * Pauses every External folder that `owner` owns, in every Library, in the transaction in which the Admin `by` deactivates or
   * demotes the account, for `reason`; one that an Admin paused stays paused by them. The history records each that it pauses
   * anew, or for another reason, before it is paused, in one statement for them all (`ExternalHistory.pausedFor`).
   */
  def pauseOwnedBy(owner: User, reason: String, by: User): Unit =
    externalHistory.pausedFor(owner, reason, by): Unit
    owners.pauseOwnedBy(owner.persistedId, reason)
    txManager.afterCommit(if watchers.ids.nonEmpty then dropWatchersOfOthers(_ => ()))

  /** Gives every External folder of a deleted account, in every Library, to the Admin who deletes it, in that transaction */
  def passOn(fromAccountId: String, toAccountId: String): Unit =
    owners.passOn(fromAccountId, toAccountId)

  /**
   * Every External folder of every Library, whatever its status: nothing may delete a file of its directory.
   *
   * One that was deleted is among them until its row is deleted ([[finishRemovals]]): through its Recovery window, as a Restore
   * would bring its assets back with their files, and then until the purge has taken them, or from an Admin's Purge now on. So
   * one whose directory cannot be listed holds up every Watch folder's deletions meanwhile, as a live one does. Then nothing
   * protects its directory, nor is anything to: no Library shows it, so it is a directory like any other. A Watch folder may be
   * added there, and one that has reached it by another path all along deletes what it has imported from there, as it was told
   * to. A file of it that such a Watch folder has in the pipeline at that moment is deleted too, but only where the Library keeps
   * its content by then: one that was found to be a copy of an External asset is final or is read again
   * (`WatchFolderService.settled`).
   */
  def everywhere(): List[Placed] =
    txManager.asReadOnly {
      dao.everywhere()
    }

  /** The directories of [[everywhere]], which no Watch folder's may overlap */
  def directories(): List[PathRules.InUse] = inUse(_ => true)

  private def inUse(isAmong: Placed => Boolean): List[PathRules.InUse] =
    val (window, now) = (RecoveryWindow.of(app.settings.server), Util.utcNow.toLocalDateTime)
    everywhere().filter(isAmong).map {
      placed =>
        val words = if placed.isRemoved then overlapWordsOfDeleted(placed.restorableUntil(window, now)) else OVERLAP_WORDS
        PathRules.InUse.of(placed, words)
    }

  /** What an External folder, of any Library, remembers of the files of its directory */
  def remembered(externalFolder: Placed): Iterable[ExternalFile] =
    RequestContext.repository.withValue(Some(app.service.repository.getById(externalFolder.repositoryId))) {
      txManager.asReadOnly {
        fileDao.memoryOf(externalFolder.id).values
      }
    }

  // -- Its files, while it takes any -------------------------------------------------------------------------------------------

  /**
   * The External folder while it takes files, or an `ExternalFolderClosedException`: it was removed, or is paused, since the
   * caller read it. It takes the folder tree's turn first, held until the caller's transaction ends, so a removal or an edit
   * under way is seen done, or waits.
   */
  def requireOpen(id: String): ExternalFolder =
    txManager.withTransaction {
      app.service.folder.lockTree()
      val externalFolder = dao.find(id).getOrElse(throw ExternalFolderClosedException(E.EXTERNAL_FOLDER_REMOVED))
      if externalFolder.isPaused then throw ExternalFolderClosedException(E.EXTERNAL_FOLDER_PAUSED)
      externalFolder
    }

  /**
   * [[requireOpen]] for a file that was read in the External folder's directory: it is refused also where an edit has led the
   * External folder to another one since. What is there now is for the next scan to read.
   */
  def requireOpenFor(file: ImportOrigin.Source.External): Unit =
    if requireOpen(file.externalFolderId).path != file.directory then throw ExternalFolderClosedException(E.EXTERNAL_FOLDER_MOVED)

  /** Describes a file of the directory as an asset ([[ExternalOriginals.describe]]), for the scans too */
  def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = originals.describe(externalFolder, file)

  /** Whether the directory is there, for [[ExternalOriginals.hasOriginal]] */
  protected def isThere(directory: Path): Boolean = Files.isDirectory(directory)

  /** Opens a file of the directory, for [[ExternalOriginals.openOriginal]] */
  protected def open(file: Path): FileChannel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

  // -- Scanning --------------------------------------------------------------------------------------------------------------

  /**
   * Starts the scans: a startup round now, catching up on what changed while the server was down, then one every
   * `external_folder.scan_interval` minutes (a Live Setting, read as each round is scheduled). `schedule` defers a round; a
   * caller may drive the rounds itself. With a `watch`, each directory that a scan has walked is watched from there on, so that a
   * change starts a scan early ([[ExternalWatchers]]).
   *
   * Once each scan of the startup round has ended, the Recovery windows that have ended are ended in every Library
   * ([[endRecoveryWindows]]): not before, as until a scan of this server has walked a directory, a file may have come back to it
   * while the server was down, and a drive that is away is not known to be. The future completes once they are.
   */
  def start(
      schedule: ScanRounds.Schedule = ScanRounds.onActorSystem(app.actorSystem)(using threads),
      watch: Option[DirectoryWatch.Open] = None): Future[Unit] =
    watch.foreach(watchers.start)
    rounds.start(schedule)
    // The startup round has started its scans by now, on this thread. Whatever became of them, a directory that no scan has
    // walked since the start ends no window
    lastRound.get.transform(_ => Success(if !rounds.isStopping then endRecoveryWindows()))(using threads)

  /**
   * Ends the Recovery windows that have ended in every Library, and purges their Recoverable assets
   * (`ExternalPurges.endWindows`), as once a day and after the scans of a start do. Then it deletes what is left of each deleted
   * External folder whose own window has ended with nothing left of it to purge ([[finishRemovals]]); one with assets is deleted
   * once the purge queue has taken them. A failure in one Library is logged and the next is still looked at.
   */
  def endRecoveryWindows(): Unit =
    try
      app.service.library.forEachRepository {
        repository =>
          try purges.endWindows(): Unit
          catch case NonFatal(e) => logger.error(s"Ending the Recovery windows failed. Repo: ${repository.name}", e)
          finishRemovals()
      }
    catch case NonFatal(e) => logger.error("Ending the Recovery windows of every repository failed", e)

  /**
   * No directory is watched and no scan starts from here on, and a scan that is running hands no more files to the pipeline: the
   * server is stopping
   */
  def stop(): Unit =
    watchers.stop()
    rounds.stop()

  /**
   * A round: deletes what is left of the External folders of every Library that were removed ([[finishRemovals]]), and scans
   * every other that is not paused; the scans run on, each on its own
   */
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

  /**
   * Scans those of one Library that are not paused, as its files can be reached again, and looks again as after a change in the
   * directory. Nothing before [[start]].
   */
  def scanLibrary(repositoryId: String): Unit =
    rounds.between(Duration.Zero)(app.service.library.inRepository(repositoryId) {
      repository => all().filterNot(_.isPaused).foreach(externalFolder => lookOnChange(repository, externalFolder.persistedId))
    })

  // The scans of the last round as one future, which completes once each has ended, however it ended: the start waits for those
  // of its own round
  private val lastRound = AtomicReference[Future[Unit]](Future.unit)

  // Does the work in each Library with those of its External folders that are not paused, and has no other watched any more: one
  // that was paused with its owner's account, or went with its Library
  private def dropWatchersOfOthers(work: List[ExternalFolder] => Unit): Unit =
    // Asked first: one that is added and scanned meanwhile is not among those found
    val watched = watchers.ids
    val toScan = mutable.Set.empty[String]
    app.service.library.forEachRepository {
      _ =>
        val open = all().filterNot(_.isPaused)
        toScan ++= open.map(_.persistedId)
        work(open)
    }
    (watched -- toScan).foreach(watchers.drop)

  /**
   * Starts a [[scan]] at once, as somebody has asked; one that is paused is an `IllegalOperationException`, any with the
   * Library's Import off a `FeatureOffException`, and any an `ObjectStoreException` while the Library is Unreachable. Import
   * turned on and the files' return each start a scan. Where one runs already it may have passed what this is asked for, as after
   * an edit of the path, or not know of it. So the answer is then `NotStarted`, and a scan starts as soon as that one has ended,
   * once for all who asked meanwhile.
   *
   * One scan alone shows little of what changed: a new file is read only by one that comes after its rest, and a file that is
   * gone is so only for a second scan that misses it. So this one is followed by those ([[LookAgain]]), each only where the one
   * before it has left something to find, where it would else wait for the next round.
   */
  def scanNow(id: String): Future[ScanResult] =
    app.settings.requireFeature(Feature.Import)
    if getById(id).isPaused then throw IllegalOperationException(E.EXTERNAL_FOLDER_PAUSED)
    app.service.fileStores.refuseUnreachable(RequestContext.getRepository)
    scanAndLookAgain(id, Upcoming(isAskedFor = true))

  // The scan that a change in the directory starts, or an outage that has ended, outside any request. The looks of an asked-for
  // scan follow it too
  private def lookOnChange(repository: Repository, id: String): Unit =
    RequestContext.repository.withValue(Some(repository))(scanAndLookAgain(id, Upcoming(isAskedFor = false))): Unit

  // The scan that waits for another of the same External folder to end, by the External folder's ID
  private val scansWaiting = ConcurrentHashMap[String, Upcoming]()

  // Each look comes once, so a file that changes all the time does not keep the scans going. A look does not count as asked for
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

  // -- The rules of a name and a path ------------------------------------------------------------------------------------------

  /**
   * The spec as stored, or a `ValidationException` naming every refused field. The name is read last, under the tree's turn and
   * its own (`FolderService.externalName`), which are held until the folder is written. So the caller holds no row yet (**Lock
   * order**), and the tree's turn, which imports and moves wait for, is not held while the directories are read.
   */
  private def validated(spec: ExternalFolderSpec, self: Option[ExternalFolder]): ExternalFolderSpec =
    val refused = ValidationException()

    val path = PathRules.accepted(spec.path)(pathProblem(_, OwnDirectories.of(app), directoriesInUse(self.flatMap(_.id))))
    path.left.foreach(error => refused.errors += F.PATH -> error)

    val name = topName(spec.name, self.map(_.folderId))
    name.left.foreach(error => refused.errors += F.NAME -> error)

    refused.trigger()
    ExternalFolderSpec(name.toOption.get, path.toOption.get)

  /**
   * The name as the top folder of an External folder takes it, other than the one `topId`, or why not
   * (`FolderService.externalName`, which takes the tree's turn and the name's)
   */
  private def topName(name: String, topId: Option[String]): Either[String, String] =
    if name.trim.isEmpty then Left(Const.Msg.Err.VALUE_REQUIRED)
    else
      try Right(app.service.folder.externalName(name, topId))
      catch
        case invalid: ValidationException => Left(invalid.message)
        case taken: DuplicateException => Left(taken.message.getOrElse(Const.Msg.Err.FOLDER_NAME_EXISTS))

  /**
   * Refuses a Restore of the deleted External folder, in a `ValidationException` that names each, where its path overlaps another
   * directory in use as an add's would, and where its top folder's name is held as it would be for an add: whether its directory
   * can be read is not asked ([[restore]])
   */
  private def requireFree(deleted: ExternalFolder, name: String): Unit =
    val refused = ValidationException()
    PathRules
      .overlap(Path.of(deleted.path), OwnDirectories.of(app), directoriesInUse(deleted.id), realPaths)
      .foreach(problem => refused.errors += F.PATH -> problem.error)
    topName(name, Some(deleted.folderId)).left.foreach(error => refused.errors += F.NAME -> error)
    refused.trigger()

  /** What keeps the path from being an External folder's, if anything: the rules of any directory the app scans */
  private def pathProblem(path: Path, own: OwnDirectories, inUse: => List[PathRules.InUse]): Option[PathRules.PathProblem] =
    PathRules.unreadable(path).orElse(PathRules.overlap(path, own, inUse, realPaths))

  /**
   * The directories in use that an External folder's may not overlap: the Watch folders' of every Library, which may delete what
   * they import, and those of this one's External folders but `self` and those that were removed. Another Library may show the
   * same directory. Each has the reason an External folder is unavailable for when its directory comes to overlap it, where the
   * kind's own is a Watch folder's.
   */
  private def directoriesInUse(self: Option[String]): List[PathRules.InUse] =
    def forReason(reason: String)(inUse: PathRules.InUse) = inUse.copy(words = inUse.words.copy(reason = reason))

    val context = RequestContext.getRepository.persistedId
    app.service.watchFolder.directories().map(forReason(Const.ExternalFolder.PATH_OVERLAPS_WATCH_FOLDER)) :::
      inUse(placed => placed.repositoryId == context && !placed.isRemoved && !self.contains(placed.id))
        .map(forReason(Const.ExternalFolder.PATH_OVERLAPS_ANOTHER))
