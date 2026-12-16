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
  /** A file of an entry, as its writer lists it: its path, its asset, if any, and why, where the entry's kind does not say it */
  case class Listed(relPath: String, assetId: Option[String] = None, reason: Option[ExternalHistoryReason] = None)

  /** The reason that the case of an enum stands for (`ExternalHistoryReason.of`), as a writer gives one */
  def why(cause: Product): Option[ExternalHistoryReason] = Some(ExternalHistoryReason.of(cause))

  /**
   * Why Recoverable assets of an External folder whose Recovery windows have ended, by their IDs, are not purged yet, as the
   * daily job would find it now: none for one that nothing holds, which its next run purges (`ExternalPurges.heldOpen`)
   */
  type WhyHeldOpen = (String, Set[String]) => Map[String, Option[WindowOpen]]

/**
 * The External folder history (`ExternalHistoryKind`): its writes, which its writers call in the transaction of the change each
 * records, so a change that rolls back records nothing, and one whose record fails is not made, and its reads, an Admin's. An
 * entry is written once, with all of its files, in one statement for each table however many they are; but the returns of a scan,
 * whose entry the first of them opens, and each adds its file to in a transaction of its own (`ExternalReturns`).
 *
 * An entry keeps the External folder's name and path as the transaction has them, which the statement that writes it reads: as
 * they are after the change, a path edit's included, which keeps the path it led from as its reason. Who acted is the Admin of
 * the request ([[admin]]), or the Admin who writes the owner's account ([[pausedFor]]), and none for a scan and the daily job.
 *
 * The daily job and the start delete the entries past `external_folder.history_days` ([[prune]]).
 *
 * An Admin reads it a page at a time ([[entries]], [[through]], [[files]]), each read in a fixed number of statements, by the
 * order of an index, whatever comes before or after the page. Nothing is stored of what became of a file since its entry: it is
 * read as it is shown, from the file's asset as it is now and from the entries after its own that name the asset
 * ([[ExternalHistoryFate]]), and the counts of an entry's files are counted as it is read. A reason is read as the code and the
 * parameters it was stored with, so one whose code the code no longer knows, as where a case was renamed since, is shown as
 * stored.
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
   * Deletes, in every Library, the entries older than `external_folder.history_days` as it is now, with their files; 0 keeps
   * every entry. One that a Recoverable asset needs stays however old it is, so what can still come back, or be purged now from
   * the history, keeps its entry: one that lists the asset's file, and a deletion while its External folder has one, as it lists
   * no files of its own (`ExternalHistoryDao.prune`). One statement for each Library; one that fails is logged and the next
   * Library is still pruned, as the daily job must not stop for it.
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
   * A page of the entries of the External folder history that the filter keeps (`ExternalHistoryFilter`), of one External folder,
   * removed or not, or of the context Library, which has those of every External folder, deleted ones too: `limit` of them,
   * newest first, from the newest or from the entry after the last of the page before (`before`). Each with how many files it
   * lists, counted as it is read, and for the entry of a deletion that stands, the deleted External folder as an Admin may
   * restore it or purge it now. Whether earlier entries follow, and so where the next page begins, is read with them, by one
   * more. In two statements however many entries the history and the pages before have, the entries and one count of the files of
   * them all, and where any is a deletion, one for the deleted External folders and one for the last deletion of each of them
   * that is on the page.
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
   * Every entry that the filter keeps from the newest down to the entry of this ID, as [[entries]] shows them, in one page
   * however many they are: that entry too where the filter keeps it, and none older (`ExternalHistoryDao.through`). Whether
   * earlier entries follow is read after them, by one more, and so where the next page begins: after the last of them, or where
   * the filter keeps none of them, after that entry. An entry that the Library does not have is a `NotFoundException`.
   */
  def through(filter: ExternalHistoryFilter, entryId: String): ExternalHistoryPage =
    txManager.asReadOnly {
      val listed = dao.through(filter, entryId)
      // Where the filter keeps none of them, the entry itself, read by its key: it keeps none newer than that either
      val after = cursorAfter(listed.lastOption.getOrElse(dao.getById(entryId)))
      shownOf(listed, next = Option.when(dao.page(filter, Some(after), 1).nonEmpty)(after))
    }

  // The entries as a page shows them: each with the counts of its files, and for a deletion that stands, the deleted External
  // folder. One statement for the counts of them all, and two where any is a deletion
  private def shownOf(listed: List[ExternalHistoryEntry], next: Option[ExternalHistoryPage.Before]): ExternalHistoryPage =
    val counts = dao.countsOf(listed.map(_.persistedId).toSet)
    val deletions = deletionsOf(listed.filter(_.kind == Kind.Deleted))
    val entries = listed.map {
      entry =>
        val files = ExternalHistoryCounts(counts.getOrElse(entry.persistedId, Map.empty))
        ExternalHistoryShown(entry, files, deletions.get(entry.persistedId))
    }
    ExternalHistoryPage(entries, next)

  // Where the page after the entry begins
  private def cursorAfter(entry: ExternalHistoryEntry): ExternalHistoryPage.Before =
    ExternalHistoryPage.Before(entry.createdAt.get, entry.persistedId)

  /**
   * A page of the files of the entry of the context Library (`Const.ExternalHistory.FILES_PAGE` of them), from the first or from
   * the one `after` the last of the page before, with what became of each since ([[fatesOf]]). The entry of a deletion, which
   * lists no files of its own, has those that the deleted External folder remembers as the originals of its assets, while its
   * deletion stands and its window runs (`ExternalDeletion.isOpen`), and none after that. Whether a page follows is read with the
   * page, by one more file. `heldOpen` is asked why those Recoverable assets of the page whose windows have ended are not purged
   * yet, of them alone. An entry that the Library does not have is a `NotFoundException`.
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
   * What a read of the External folder throws where the context Library has no row of it. Its row goes only once it was deleted
   * and then purged, at the end of its Recovery window or by Purge now (`ExternalFolderService.finishRemovals`), so one whose
   * deletion the Library's history names is refused as purged already (`IllegalOperationException`), which says why to an Admin
   * who acts on what the history showed of it. Any other is a `NotFoundException`, as the Library never had it.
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
   * The deletions that the entries of deletions stand for, by the IDs of those of them that stand: their External folders are
   * deleted still, and each is its External folder's last deletion. One that a Restore undid has none: the External folder was
   * restored, or deleted again by a later entry. Told by the order of the entries, not by when the External folders were deleted,
   * which their entries are written after, and from which their windows are counted.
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

  // The files of the entry of a deletion while it stands and its window runs: the originals that the deleted External folder
  // remembers, its memory being as the deletion left it, each as a file of the entry, of the entry's time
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
   * What became of each of the files of the entry since ([[ExternalHistoryFate]]), in their order: the first change of its asset
   * that a later entry made, or else what the asset is now. In two statements however many files they are, the assets by their
   * keys and the files of other entries that name them by their index; and where any Recoverable asset among them is past the end
   * of its window, what `heldOpen` reads for those alone. The entry's own files are left out, so that a large entry is not read
   * again for each of its files: only the returns of a scan list an asset twice, a file that did not bring it back and one that
   * did, and then what the asset is now tells what became of it.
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

  // Whether a file was written after another, by its time and then its ID: the files of one entry after those of the entries
  // written before it, and each file that the returns of a scan add to their entry at its own time
  private def isAfter(file: ExternalHistoryFile, other: ExternalHistoryFile): Boolean =
    val (at, otherAt) = (file.createdAt.get, other.createdAt.get)
    at.isAfter(otherAt) || at.isEqual(otherAt) && file.persistedId > other.persistedId

  // The first change of the file's asset that a file of the history written after it says, among those that name the asset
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
   * What a file of an entry says became of its asset, if it says it changed: it came back, as the scan's returns list its file
   * with how it was told (`ExternalReturns.CAME_BACK`); it was removed, as a scan's removal lists every file it took and an
   * Admin's those it took with no reason; or it was purged. A file that brought no asset back, that a removal kept, whose change
   * was accepted or that a Restore left recoverable says it did not, and so does one of a reason that the code no longer knows.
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

  // What became of a file whose asset no later entry changed, from where the asset stands now: none is left of one that is gone
  private def fateOf(standing: Option[Standing], window: RecoveryWindow, now: java.time.LocalDateTime): ExternalHistoryFate =
    standing match
      case None | Some(Standing.Purging) => Fate.Purged
      case Some(Standing.Live) => Fate.InLibrary
      case Some(Standing.Recoverable(removedAt)) =>
        val until = window.endOf(removedAt)
        if until.isAfter(now) then Fate.Recoverable(until) else Fate.HeldOpen(until, heldBy = None)
