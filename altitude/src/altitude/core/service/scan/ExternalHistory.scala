package altitude.core.service.scan

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.dao.AssetDao.Standing
import altitude.core.dao.ExternalHistoryDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalDeletion
import altitude.core.models.ExternalHistoryCause
import altitude.core.models.ExternalHistoryCounts
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFate
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.ExternalHistoryFileShown
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.ExternalHistoryShown
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.User
import altitude.core.models.WindowOpen
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object ExternalHistory:
  /** A file of an entry; `reason` only where the entry's kind does not say why */
  case class Listed(relPath: String, assetId: Option[String] = None, reason: Option[ExternalHistoryReason] = None)

  def why(cause: Product): Option[ExternalHistoryReason] = Some(ExternalHistoryReason.of(cause))

  /**
   * Why Recoverable assets of an External folder past their Recovery windows, by their IDs, are not purged yet: none for one that
   * nothing holds, which the daily job's next run purges (`ExternalPurges.heldOpen`)
   */
  type WhyHeldOpen = (String, Set[String]) => Map[String, Option[WindowOpen]]

/**
 * The writes and an Admin's reads of the External folder history (`ExternalHistoryKind`). A writer calls it in the transaction of
 * the change it records, so a change that rolls back records nothing, and one whose record fails is not made.
 */
class ExternalHistory(app: Altitude):
  import ExternalHistory.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val dao: ExternalHistoryDao = app.DAO.externalHistory
  private val Kind = ExternalHistoryKind
  private val Fate = ExternalHistoryFate

  /** The Admin who makes a change, as the request has the account */
  def admin: Option[AccountSnapshot] = Some(AccountSnapshot.of(RequestContext.getAccount))

  /**
   * Records a change of the External folder of the context repository, removed or not, in the caller's transaction, and answers
   * the entry's ID. One that the Library does not have is a `NotFoundException`, as the change has written or locked its row.
   */
  def record(
      externalFolderId: String,
      kind: ExternalHistoryKind,
      actor: Option[AccountSnapshot],
      reason: Option[ExternalHistoryReason] = None,
      assets: Option[Int] = None,
      files: Seq[Listed] = Nil): String =
    txManager.withTransaction {
      val id = dao
        .addOf(externalFolderId, kind, actor, reason, assets)
        .getOrElse(throw app.DAO.externalFolder.notFound(externalFolderId))
      addTo(id, files)
      id
    }

  /** Adds the files to the entry, in the caller's transaction: only the returns of a scan add to one written before */
  def addTo(entryId: String, files: Seq[Listed]): Unit =
    if files.nonEmpty then
      txManager.withTransaction {
        dao.addFiles(
          files.map(
            file => ExternalHistoryFile(entryId = entryId, relPath = file.relPath, assetId = file.assetId, reason = file.reason)))
      }

  /**
   * Records the pause of every External folder of `owner`, in every Library, that a pause for `statusReason` changes, in the
   * account write of `by` that deactivates or demotes the account, before the pause writes them: one statement, which is scoped
   * to no Library. Answers how many.
   */
  def pausedFor(owner: User, statusReason: String, by: User): Int =
    txManager.withTransaction {
      val reason = ExternalHistoryReason.of(ExternalHistoryCause.pausedFor(statusReason, AccountSnapshot.of(owner)))
      dao.addPausedFor(owner.persistedId, statusReason, Some(AccountSnapshot.of(by)), reason)
    }

  /**
   * Deletes, in every Library, the entries older than `external_folder.history_days` (0 keeps all), with their files, but none
   * that a Recoverable asset needs: what can still come back, or be purged now from the history, keeps its entry
   * (`ExternalHistoryDao.prune`). A Library whose prune fails is logged and the next still pruned: the daily job must not stop.
   */
  def prune(): Unit =
    try
      val days = app.settings.current.externalFolderHistoryDays
      if days == 0 then logger.debug("The External folder history is kept forever: nothing to prune")
      else
        val before = Util.utcNow.minusDays(days)
        app.service.library.forEachRepository {
          repository =>
            try
              val pruned = txManager.withTransaction(dao.prune(before))
              val repo = s"Repo: ${repository.name}"
              if pruned > 0 then
                val entries = Util.counted(pruned, "entry", "entries")
                logger.info(s"Pruned $entries of the External folder history older than $days days. $repo")
              else logger.debug(s"No entry of the External folder history older than $days days to prune. $repo")
            catch case NonFatal(e) => logger.error(s"Pruning the External folder history failed. Repo: ${repository.name}", e)
        }
    catch case NonFatal(e) => logger.error("Pruning the External folder history of every repository failed", e)

  // -- Its reads ---------------------------------------------------------------------------------------------------------------

  /**
   * A page of the entries that the filter keeps (`ExternalHistoryFilter`), of one External folder, removed or not, or of the
   * whole context Library, deleted External folders' included: newest first, from after `before`. Three statements however long
   * the history, and where any is a deletion, one more, and one for each External folder whose deletion is on the page.
   */
  def entries(
      filter: ExternalHistoryFilter,
      before: Option[ExternalHistoryPage.Before],
      limit: Int = Const.ExternalHistory.ENTRIES_PAGE): ExternalHistoryPage =
    txManager.asReadOnly {
      val read = dao.page(filter, before, limit + 1)
      val listed = read.take(limit)
      shownOf(listed, next = Option.when(read.size > limit)(cursorAfter(listed.last)))
    }

  /**
   * Every entry that the filter keeps from the newest down to and including the entry of this ID, as [[entries]] shows them, in
   * one page however many. The next page begins after the last of them, or after that entry where the filter keeps none. An
   * entry that the Library does not have is a `NotFoundException`.
   */
  def through(filter: ExternalHistoryFilter, entryId: String): ExternalHistoryPage =
    txManager.asReadOnly {
      val listed = dao.through(filter, entryId)
      val after = cursorAfter(listed.lastOption.getOrElse(dao.getById(entryId)))
      shownOf(listed, next = Option.when(dao.page(filter, Some(after), 1).nonEmpty)(after))
    }

  private def shownOf(listed: List[ExternalHistoryEntry], next: Option[ExternalHistoryPage.Before]): ExternalHistoryPage =
    val counts = dao.countsOf(listed.map(_.persistedId).toSet)
    // Of a deleted one, the row is there until it is purged, but not among the live
    val live = if listed.isEmpty then Set.empty else app.DAO.externalFolder.all().map(_.persistedId).toSet
    val deletions = deletionsOf(listed.filter(_.kind == Kind.Deleted))
    val entries = listed.map {
      entry =>
        val files = ExternalHistoryCounts(counts.getOrElse(entry.persistedId, Map.empty))
        ExternalHistoryShown(entry, files, deletions.get(entry.persistedId), !live.contains(entry.externalFolderId))
    }
    ExternalHistoryPage(entries, next)

  private def cursorAfter(entry: ExternalHistoryEntry): ExternalHistoryPage.Before =
    ExternalHistoryPage.Before(entry.createdAt.get, entry.persistedId)

  /**
   * A page of the files of the entry of the context Library, from after `after`, each with what became of it ([[fatesOf]]). The
   * entry of a deletion lists no files of its own: it has the originals that the deleted External folder remembers while its
   * deletion stands and its window runs (`ExternalDeletion.isOpen`), none after. `heldOpen` is asked only of the page's
   * Recoverable assets past their windows. An entry that the Library does not have is a `NotFoundException`.
   */
  def files(entryId: String, after: Option[ExternalHistoryFiles.After], heldOpen: WhyHeldOpen): ExternalHistoryFiles =
    txManager.asReadOnly {
      val entry = dao.getById(entryId)
      val page = Const.ExternalHistory.FILES_PAGE
      val read =
        if entry.kind == Kind.Deleted then remembered(entry, after.map(_.relPath), page + 1)
        else dao.filesOf(entryId, after.map(from => (from.relPath, from.fileId)), page + 1)
      val files = read.take(page)
      val next = Option.when(read.size > page)(ExternalHistoryFiles.After(files.last.relPath, files.last.persistedId))
      val fates = fatesOf(entry, files, heldOpen)
      ExternalHistoryFiles(entry, files.zip(fates).map(ExternalHistoryFileShown(_, _)), next)
    }

  /**
   * What Purge now of the entry of the External folder takes (`PurgeNowTarget.Entry`): for the entry of a deletion, the deleted
   * External folder, while that deletion stands; for any other, the Recoverable assets of its files that it shows as such
   * ([[files]]), all of them however many. The entry of a deletion that a Restore undid, the External folder being deleted anew
   * since, is refused as a restored one is (`IllegalOperationException`). An entry that the Library does not have, or not of that
   * External folder, is a `NotFoundException`. An entry is never written again, so the caller may read this before it takes a
   * turn or a lock: what it answers is then decided on under them.
   */
  def purgeTargetOf(externalFolderId: String, entryId: String): PurgeNowTarget.Resolved =
    txManager.asReadOnly {
      val entry = entryOf(externalFolderId, entryId)
      if entry.kind == Kind.Deleted then
        // A Restore undid it where a later deletion stands. One whose External folder is not deleted any more, or was purged now,
        // is refused as the deleted External folder then is
        val isUndone =
          app.DAO.externalFolder.findRemoved(externalFolderId).isDefined && !deletionsOf(List(entry)).contains(entry.persistedId)
        if isUndone then throw IllegalOperationException(Const.Msg.Err.EXTERNAL_FOLDER_RESTORED)
        new PurgeNowTarget.Deleted(externalFolderId)
      else
        // Of those alone whose assets are Recoverable assets now: what became of any other is no such asset
        val files = dao.recoverableFilesOf(entryId)
        val fates = fatesOf(entry, files, heldOpen = (_, _) => Map.empty)
        val recoverable = files.zip(fates).collect { case (file, fate) if fate.isRecoverable => file.assetId.get }
        new PurgeNowTarget.Assets(externalFolderId, recoverable.toSet)
    }

  /**
   * What a read of the External folder throws where the context Library has no row of it. The row goes only after a deletion and
   * a purge, so one whose deletion the history names is refused as purged already (`IllegalOperationException`), which tells an
   * Admin acting on a page of the history why. Any other is a `NotFoundException`, as the Library never had it.
   */
  def noRowOf(externalFolderId: String): Exception =
    txManager.asReadOnly {
      if dao.lastOf(externalFolderId, Kind.Deleted).isDefined then IllegalOperationException(Const.Msg.Err.EXTERNAL_FOLDER_PURGED)
      else app.DAO.externalFolder.notFound(externalFolderId)
    }

  /**
   * The entry of the External folder's history, whatever became of the External folder since. One that the context Library does
   * not have, or not of that External folder, is a `NotFoundException`.
   */
  def entryOf(externalFolderId: String, entryId: String): ExternalHistoryEntry =
    txManager.asReadOnly {
      val entry = dao.getById(entryId)
      if entry.externalFolderId != externalFolderId then throw BaseDao.notFound(dao.tableName, entryId)
      entry
    }

  /**
   * The deletions that stand, by their entries' IDs: the External folder is deleted still and the entry is its last deletion. One
   * that a Restore undid has none: the External folder was restored, or deleted again since. "Last" is by the order of the
   * entries, not by `removedAt`, which is set before its entry is written.
   */
  private def deletionsOf(deletions: List[ExternalHistoryEntry]): Map[String, ExternalDeletion] =
    if deletions.isEmpty then return Map.empty

    val deleted = app.DAO.externalFolder.removed().map(folder => folder.persistedId -> folder).toMap
    val asked = deletions.map(_.persistedId).toSet
    val window = RecoveryWindow.of(app.settings.current)
    deletions
      .map(_.externalFolderId)
      .distinct
      .flatMap(deleted.get)
      .flatMap {
        folder =>
          for
            last <- dao.lastOf(folder.persistedId, Kind.Deleted)
            if asked.contains(last)
            removedAt <- folder.removedAt
          yield last -> ExternalDeletion(window.endOf(removedAt), folder.isPurged)
      }
      .toMap

  // The deleted External folder's originals, unchanged since its deletion, dated at the entry so later entries order after them
  private def remembered(entry: ExternalHistoryEntry, after: Option[String], limit: Int): List[ExternalHistoryFile] =
    val id = entry.externalFolderId
    val deletion = deletionsOf(List(entry)).get(entry.persistedId)
    if !deletion.exists(_.isOpen(Util.utcNow.toLocalDateTime)) then Nil
    else
      app.DAO.externalFile.originalsAfter(id, after, limit).map {
        original =>
          ExternalHistoryFile(
            id = original.id,
            entryId = entry.persistedId,
            relPath = original.relPath,
            assetId = original.assetId,
            createdAt = entry.createdAt)
      }

  /**
   * What became of each file since its entry ([[ExternalHistoryFate]]), in order: the first change of its asset that a later
   * entry made, or else what the asset is now. Two statements however many files, plus what `heldOpen` reads for assets past their
   * windows. The entry's own files are left out, so a large entry is not read again per file: only a scan's returns list an asset
   * twice, a file that did not bring it back and one that did, and then what the asset is now tells.
   */
  private def fatesOf(
      entry: ExternalHistoryEntry,
      files: List[ExternalHistoryFile],
      heldOpen: WhyHeldOpen): List[ExternalHistoryFate] =
    val assetIds = files.flatMap(_.assetId).toSet
    val standing = app.DAO.asset.standingOf(assetIds)
    val naming = dao.naming(assetIds, besides = entry.persistedId).groupBy(_._1.assetId.get)
    val window = RecoveryWindow.of(app.settings.current)
    val now = Util.utcNow.toLocalDateTime
    val fates = files.map {
      file =>
        file.assetId.fold(Fate.NoAsset) {
          assetId => changeAfter(file, naming.getOrElse(assetId, Nil)).getOrElse(fateOf(standing.get(assetId), window, now))
        }
    }

    val overdue = files.zip(fates).collect { case (file, Fate.HeldOpen(_, _)) => file.assetId.get }.toSet
    if overdue.isEmpty then fates
    else
      val held = heldOpen(entry.externalFolderId, overdue)
      files.zip(fates).map {
        case (file, Fate.HeldOpen(ended, _)) => Fate.HeldOpen(ended, held.get(file.assetId.get).flatten)
        case (_, fate) => fate
      }

  // By each file's own time, not its entry's: a scan's returns add each file to their entry at its own time
  private def isAfter(file: ExternalHistoryFile, other: ExternalHistoryFile): Boolean =
    val (at, otherAt) = (file.createdAt.get, other.createdAt.get)
    at.isAfter(otherAt) || at.isEqual(otherAt) && file.persistedId > other.persistedId

  private def changeAfter(
      file: ExternalHistoryFile,
      naming: List[(ExternalHistoryFile, ExternalHistoryEntry)]): Option[ExternalHistoryFate] =
    naming
      .filter((later, _) => isAfter(later, file))
      .sortWith((one, other) => isAfter(other._1, one._1))
      .iterator
      .flatMap(changeOf)
      .nextOption()

  /**
   * The change of its asset that a file of an entry says, if any. A scan's removal lists only files it took; an Admin's lists
   * those it kept too, with a reason. A scan's returns list each file with how it was told, and only `ExternalReturns.CAME_BACK`
   * brought the asset back. A reason whose code the code no longer knows says no change.
   */
  private def changeOf(file: ExternalHistoryFile, entry: ExternalHistoryEntry): Option[ExternalHistoryFate] =
    entry.kind match
      case Kind.Removed => Some(Fate.Removed(entry))
      case Kind.RemovedGone if file.reason.isEmpty => Some(Fate.Removed(entry))
      case Kind.Returned if file.reason.exists(reason => ExternalReturns.CAME_BACK.contains(reason.code)) =>
        Some(Fate.CameBack(entry))
      case Kind.PurgedNow => Some(Fate.PurgedNow(entry))
      case Kind.WindowEnded => Some(Fate.WindowEnded(entry))
      case _ => None

  private def fateOf(standing: Option[Standing], window: RecoveryWindow, now: java.time.LocalDateTime): ExternalHistoryFate =
    standing match
      case None | Some(Standing.Purging) => Fate.Purged
      case Some(Standing.Live) => Fate.InLibrary
      case Some(Standing.Recoverable(removedAt)) =>
        val until = window.endOf(removedAt)
        if until.isAfter(now) then Fate.Recoverable(until) else Fate.HeldOpen(until, heldBy = None)
