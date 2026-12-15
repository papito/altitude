package altitude.core.service.scan

import java.time.LocalDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.dao.ExternalFileDao.RemovedFile
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.Removals
import altitude.core.models.ToPurgeNow
import altitude.core.models.WindowOpen
import altitude.core.service.scan.ExternalHistory.Listed
import altitude.core.transactions.TransactionManager
import altitude.core.util.Sha256
import altitude.core.util.Util

/**
 * The end of the Recovery windows of Recoverable assets, which purges them: once a window has ended by the clock
 * ([[RecoveryWindow]]) and nothing holds it up ([[WindowOpen]]), as the file may still be in the directory unseen. Asked of what
 * the scans know: the External folder's row, whether its scans have walked the directory since the window ended with no gap since
 * the walk (`ExternalMemory.isWalkedSinceGap`), and what that walk left remembered, with which of the contents of the files there
 * live assets have ([[Losses.whyOpen]]). The windows of a removed External folder, which no scan looks at any more, end by the
 * clock alone.
 *
 * The assets of one External folder whose windows end are purged in one transaction, as many as they are: their rows are locked
 * as Recoverable assets in ID order (**Lock order**), and then the External folder's row is read again, which is to be as it was
 * read, or nothing ends until the next time. They are no Recoverable assets once that commits, and the purge queue takes them
 * then, as any asset marked for purging (`LibraryService.purgeRecoverable`). A return locks the asset only while it is a
 * Recoverable asset, so an asset either comes back or is purged, never both: the one that comes second finds the other's done,
 * and a file that a scan read for an asset purged meanwhile is offered to the import.
 *
 * The end of the windows takes no tree's turn: the assets are in the Trash already and stay where they are. Nor does it lock the
 * row of an External folder that is in the Library, so a scan that walks the directory meanwhile does not wait. The decision is
 * on what was remembered when it was read; a file that comes back after that is a new asset's. The row of a deleted one is
 * locked, after the assets: a Restore writes it after the assets it brings back, so the one that comes second finds the other's
 * done. A Restore brings back no asset whose window has ended, as it asks again once it holds the row, so beside one the end
 * purges only what scans removed before the deletion.
 *
 * An Admin ends the windows sooner with Purge now ([[purgeNow]]), of some Recoverable assets of an External folder, of what an
 * entry of its history keeps recoverable, or of a deleted one with all of its, whatever holds them open. It purges them as the
 * end does, in one transaction under the same locks.
 *
 * Each purge is an entry of the External folder history, in its transaction, with the file of each asset as its removal kept it:
 * one for each External folder that the end of the windows purged anything of, by no one, and one for each Purge now, by the
 * Admin, which says the kind of its target.
 */
class ExternalPurges(app: Altitude, memory: ExternalMemory, history: ExternalHistory):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val E = Const.Msg.Err

  /**
   * Purges the Recoverable assets of the context Library whose windows have ended, and moves the covers off the Faces of those
   * that stay, where a failure or a crash left any ([[moveCoversOff]]). Answers how many it purged. A failure with one External
   * folder is logged, and the others are still looked at.
   */
  def endWindows(): Int =
    val window = RecoveryWindow.of(app.settings.current)
    val now = Util.utcNow.toLocalDateTime
    val purged = externalFolders().map {
      externalFolder =>
        try endWindowsOf(externalFolder, window, now)
        catch
          case NonFatal(e) =>
            logger.error(s"Ending the Recovery windows of External folder [${externalFolder.persistedId}] failed", e)
            0
    }.sum
    try moveCoversOff(): Unit
    catch case NonFatal(e) => logger.error("Moving the covers off the Faces of Recoverable assets failed", e)
    purged

  // Those whose rows are still there, removed or not
  private def externalFolders(): List[ExternalFolder] =
    txManager.asReadOnly(app.DAO.externalFolder.all() ::: app.DAO.externalFolder.removed())

  private def endWindowsOf(read: ExternalFolder, window: RecoveryWindow, now: LocalDateTime): Int =
    val id = read.persistedId
    val ended = txManager.asReadOnly {
      val dao = app.DAO.externalFile
      if dao.hasRecoverable(id) then dao.removedBy(id, window.latestEnded(now), among = None) else Nil
    }
    if ended.isEmpty then return 0

    val open = whyOpen(read, ended, window, now)
    val (toPurge, held) = ended.map(file => file -> open(file)).partition(_._2.isEmpty)
    if held.nonEmpty then
      val reasons = held.groupBy(_._2.get).toList.sortBy(_._1.ordinal).map((reason, files) => s"$reason: ${files.size}")
      logger.debug(
        s"${held.size} Recoverable assets of External folder [$id] stay so after their windows: ${reasons.mkString(", ")}")
    if toPurge.isEmpty then 0 else purge(read, toPurge.map(_._1))

  /**
   * Why the windows of those of the assets that are Recoverable assets of the External folder, and whose windows have ended by
   * the clock, have not ended, as the daily job would find it now ([[whyOpen]]), asked of these alone: by the ID of each, with
   * none where nothing holds it, so that the job's next run ends it. An External folder whose row is gone holds none. The
   * External folder history shows them so, for the assets of a page of it.
   */
  def heldOpen(externalFolderId: String, assetIds: Set[String]): Map[String, Option[WindowOpen]] =
    val window = RecoveryWindow.of(app.settings.current)
    val now = Util.utcNow.toLocalDateTime
    txManager.asReadOnly {
      val dao = app.DAO.externalFolder
      dao.find(externalFolderId).orElse(dao.findRemoved(externalFolderId)).fold(Map.empty) {
        read =>
          val ended = app.DAO.externalFile.removedBy(externalFolderId, window.latestEnded(now), Some(assetIds))
          val open = whyOpen(read, ended, window, now)
          ended.map(file => file.assetId -> open(file)).toMap
      }
    }

  /**
   * Why the window of each of the External folder's Recoverable assets whose windows have ended by the clock (`ended`) is not to
   * end, as its row was `read`. The folder's own state first; then whether a walk has looked since the window ended. What is
   * remembered is read only once some asset is past both, and then which of the contents that may bring the assets back live
   * assets have, those that the assets were made from and those of the files that the next scans read again
   * (`Losses.toReadAgain`).
   */
  private def whyOpen(
      read: ExternalFolder,
      ended: List[RemovedFile],
      window: RecoveryWindow,
      now: LocalDateTime): RemovedFile => Option[WindowOpen] =
    val id = read.persistedId
    def all(reason: WindowOpen): RemovedFile => Option[WindowOpen] = _ => Some(reason)

    if read.isRemoved then _ => None
    else if read.isPaused then all(WindowOpen.Paused)
    else if read.isUnavailable then all(WindowOpen.Unavailable)
    else if read.heldUpTo.isDefined then all(WindowOpen.OnHold)
    else if read.isPathUnproven then all(WindowOpen.PathUnproven)
    else if !memory.isWalkedSinceGap(id) then all(WindowOpen.NotWalkedSince)
    else
      lazy val losses =
        val remembered = memory.of(id)
        Losses(
          remembered,
          Losses.asRemembered(remembered),
          read,
          sizeOf = _.sizeBytes,
          taken = Set.empty,
          closed = txManager.asReadOnly(app.DAO.externalFolder.closedDirectories(id)),
          removedLately = Removals(),
          walkStarted = now,
          limit = Int.MaxValue
        )
      // In one statement: the content of each asset that a file there may bring back, and the contents of those files
      lazy val live =
        val asked = ended.flatMap {
          file =>
            val toReadAgain = losses.toReadAgain(lostOf(id, file), file.fileName)
            if toReadAgain.isEmpty then Nil else file.checksum :: toReadAgain.flatMap(_.content)
        }
        app.service.asset.liveChecksums(asked.toSet)
      file =>
        if !read.lastScanAt.exists(_.isAfter(window.endOf(file.removedAt))) then Some(WindowOpen.NotWalkedSince)
        else losses.whyOpen(lostOf(id, file), file.fileName, live)

  // The file of a Recoverable asset as an original that is gone since its removal, with the size of the asset's content
  private def lostOf(externalFolderId: String, file: RemovedFile): ExternalFile =
    ExternalFile(
      externalFolderId = externalFolderId,
      relPath = file.relPath,
      sizeBytes = file.contentSize,
      modifiedAt = 0L,
      goneAt = Some(file.removedAt),
      volume = file.volume,
      checksum = Some(file.checksum),
      state = ExternalFileState.Indexed,
      assetId = Some(file.assetId)
    )

  private def purge(read: ExternalFolder, files: List[RemovedFile]): Int =
    val id = read.persistedId
    val purged = txManager.withTransaction {
      val assets = app.service.asset.lockRecoverableAmong(files.map(_.assetId).toSet)
      // After the assets. One in the Library is not locked, so a scan that walks the directory meanwhile does not wait: whatever
      // changed it since it was read, as such a scan, the next time decides on it as it is then. A deleted one is to be the same
      // deletion still, which a Restore ends: it writes the row, and so is waited for or waits
      val isAsRead =
        if read.isRemoved then app.DAO.externalFolder.lockRemoved(id).exists(_.removedAt == read.removedAt)
        else app.DAO.externalFolder.find(id).contains(read)
      if !isAsRead then
        logger.debug(s"External folder [$id] changed as the Recovery windows of its Recoverable assets ended: none ends now")
        0
      else
        val purged = app.service.library.purgeRecoverable(assets)
        if purged > 0 then
          val ids = assets.map(_.persistedId).toSet
          val listed = files.filter(file => ids.contains(file.assetId)).map(file => Listed(file.relPath, Some(file.assetId)))
          history.record(id, ExternalHistoryKind.WindowEnded, None, files = listed): Unit
        purged
    }
    if purged > 0 then
      logger.info(s"Purging $purged Recoverable assets of External folder [$id], whose Recovery windows have ended")
    purged

  /**
   * What Purge now of the target would purge, as its confirmation shows it before an Admin confirms ([[purgeNow]]), read from one
   * snapshot: what people made of the Recoverable assets (`AssetDao.getWork`, which counts them in the albums and Locations that
   * their removal kept aside), until when the last of them can come back, and the bound that holds Purge now to them. Refused as
   * Purge now refuses the target.
   */
  def toPurgeNow(target: PurgeNowTarget): ToPurgeNow =
    txManager.asReadOnly {
      val removedAt = recoverableOf(resolved(target))
      val window = RecoveryWindow.of(app.settings.current)
      ToPurgeNow(
        work = app.DAO.asset.getWork(removedAt.keySet),
        until = removedAt.values.reduceOption((one, other) => if one.isAfter(other) then one else other).map(window.endOf),
        bound = Sha256.ofSet(removedAt.keys)
      )
    }

  /**
   * Purges at once the Recoverable assets of the target, as an Admin confirmed who was shown them ([[toPurgeNow]], whose `bound`
   * is `shown`), whatever holds their windows open and whatever the directory has: they are no Recoverable assets once that
   * commits, and the purge queue takes them then, as at the end of their windows (`LibraryService.purgeRecoverable`). A deleted
   * External folder is marked as purged now in that transaction, so that its row goes once its assets are, and nothing keeps it
   * until its own window ends. Answers the IDs of the assets.
   *
   * Refused (`IllegalOperationException`), with nothing purged: where none of the assets is a Recoverable asset any more, as they
   * came back or were purged; where the deleted External folder is not deleted any more, or was purged now already; and where the
   * assets are not the very ones that were shown, as one came back since, or one more is a Recoverable asset. An External folder
   * that the Library does not have is a `NotFoundException`, as is an entry of its history that it does not have. Purge now of an
   * entry is refused as that of what it stands for (`ExternalHistory.purgeTargetOf`), and the entry of a deletion that a Restore
   * undid as a restored External folder.
   *
   * The locks are those of the end of the windows: the assets as Recoverable assets in ID order, with the flag checked again
   * under the lock, then the External folder's row, which only a deleted one's Purge now writes (**Lock order**). That one is
   * decided on under the tree's turn, taken before any asset, which its deletion and its Restore take, so neither changes it or
   * its assets meanwhile. A return takes an asset only while it is a Recoverable asset, so an asset either comes back or is
   * purged, never both: the one that comes second finds the other's done.
   */
  def purgeNow(target: PurgeNowTarget, shown: String): Set[String] =
    val id = target.externalFolderId
    // Who purges what is logged, and an Admin's request has an account
    val by = s"Account [${RequestContext.getAccount.persistedId}]"
    // An entry is read before the transaction, as nothing writes it again. What it stands for is decided on under the locks, as
    // any target is: the deleted External folder under the tree's turn, the assets as Recoverable assets, held to `shown`
    val asked = resolved(target)
    val isDeleted = asked.isInstanceOf[PurgeNowTarget.Deleted]
    val purged = txManager.withTransaction {
      if isDeleted then
        app.service.folder.lockTree()
        // A Restore, and a deletion anew, may have come since: the entry of a deletion stands for it only while that deletion does
        if target.isInstanceOf[PurgeNowTarget.Entry] then resolved(target): Unit
      val assets = app.service.asset.lockRecoverableAmong(recoverableOf(asked).keySet)
      val assetIds = assets.map(_.persistedId).toSet
      if assetIds.isEmpty && !isDeleted then throw IllegalOperationException(E.RECOVERABLE_GONE)
      if Sha256.ofSet(assetIds) != shown then throw IllegalOperationException(E.PURGE_NOW_CHANGED)
      // Read before the purge forgets them
      val places = app.DAO.externalFile.placesOf(assetIds)
      app.service.library.purgeRecoverable(assets): Unit
      if isDeleted then app.DAO.externalFolder.setPurged(id): Unit
      val listed = places.toList.map((assetId, relPath) => Listed(relPath, Some(assetId)))
      history.record(id, ExternalHistoryKind.PurgedNow, history.admin, Some(reasonOf(target, asked)), files = listed): Unit
      assetIds
    }
    if isDeleted then
      logger.info(s"$by purged now deleted External folder [$id] with its Recoverable assets: ${Util.inBrief(purged)}")
    else logger.info(s"$by purged now Recoverable assets of External folder [$id]: ${Util.inBrief(purged)}")
    purged

  // The target as the assets or the deleted External folder that it stands for: an entry of the history, what it keeps
  // recoverable (`ExternalHistory.purgeTargetOf`)
  private def resolved(target: PurgeNowTarget): PurgeNowTarget.Resolved = target match
    case PurgeNowTarget.Entry(id, entryId) => history.purgeTargetOf(id, entryId)
    case assets: PurgeNowTarget.Assets => assets
    case deleted: PurgeNowTarget.Deleted => deleted

  // Why Purge now purged, in its entry of the history: the kind of what was asked for, and of an entry, which one, unless it stood
  // for the deleted External folder. The assets of a set are its files
  private def reasonOf(target: PurgeNowTarget, asked: PurgeNowTarget.Resolved): ExternalHistoryReason = (target, asked) match
    case (entry: PurgeNowTarget.Entry, _: PurgeNowTarget.Assets) =>
      ExternalHistoryReason(entry.productPrefix, ujson.Obj("entry_id" -> entry.entryId))
    case _ => ExternalHistoryReason(asked.productPrefix)

  // The Recoverable assets that Purge now of the target takes, each by its ID with when it was removed, or the refusal of the
  // target, which nothing about the assets alone tells: of an External folder that the Library does not have, of none of them any
  // more, or of a deleted External folder that is not deleted any more or was purged now already. In the caller's transaction, of
  // the assets or the deleted External folder that an entry stands for ([[resolved]])
  private def recoverableOf(target: PurgeNowTarget.Resolved): Map[String, LocalDateTime] =
    val dao = app.DAO.externalFolder
    val id = target.externalFolderId
    target match
      case PurgeNowTarget.Assets(_, assetIds) =>
        if dao.find(id).orElse(dao.findRemoved(id)).isEmpty then throw dao.notFound(id)
        val removedAt = app.DAO.externalFile.removedAt(id, Some(assetIds))
        if removedAt.isEmpty then throw IllegalOperationException(E.RECOVERABLE_GONE)
        removedAt
      case PurgeNowTarget.Deleted(_) =>
        val deleted = dao.findRemoved(id).getOrElse {
          throw if dao.find(id).isDefined then IllegalOperationException(E.EXTERNAL_FOLDER_RESTORED) else dao.notFound(id)
        }
        if deleted.isPurged then throw IllegalOperationException(E.EXTERNAL_FOLDER_PURGED)
        app.DAO.externalFile.removedAt(id, among = None)

  /**
   * Moves the covers off the Faces of the context Library's Recoverable assets, where a failure or a crash after their removal
   * had committed left any, each move kept as the removal keeps it (`PersonService.moveCoversOffRecoverable`). The assets are
   * locked first as Recoverable assets, so one that comes back meanwhile is left alone. Answers how many assets had any.
   */
  private def moveCoversOff(): Int =
    val covered = txManager.asReadOnly(app.DAO.person.coveredRecoverable())
    if covered.isEmpty then 0
    else
      val moved = txManager.withTransaction {
        val assetIds = app.service.asset.lockRecoverableAmong(covered).map(_.persistedId).toSet
        app.service.person.moveCoversOffRecoverable(assetIds)
        assetIds.size
      }
      logger.info(s"Moved the covers off the Faces of $moved Recoverable assets, which their removal had left there")
      moved
