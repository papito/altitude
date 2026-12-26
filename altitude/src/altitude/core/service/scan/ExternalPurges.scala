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

class ExternalPurges(app: Altitude, memory: ExternalMemory, history: ExternalHistory):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val E = Const.Msg.Err

  def endWindows(): Int =
    val window = RecoveryWindow.of(app.settings.server)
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

  def heldOpen(externalFolderId: String, assetIds: Set[String]): Map[String, Option[WindowOpen]] =
    val window = RecoveryWindow.of(app.settings.server)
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
      val isAsRead =
        if read.isRemoved then app.DAO.externalFolder.lockRemoved(id).exists(_.removedAt == read.removedAt)
        else app.DAO.externalFolder.find(id).contains(read)
      if !isAsRead then
        logger.debug(s"External folder [$id] changed as the Recovery windows of its Recoverable assets ended: none ends now")
        0
      else
        val purged = app.service.purge.purgeRecoverable(assets)
        if purged > 0 then
          val ids = assets.map(_.persistedId).toSet
          val listed = files.filter(file => ids.contains(file.assetId)).map(file => Listed(file.relPath, Some(file.assetId)))
          history.record(id, ExternalHistoryKind.WindowEnded, None, files = listed): Unit
        purged
    }
    if purged > 0 then
      logger.info(s"Purging $purged Recoverable assets of External folder [$id], whose Recovery windows have ended")
    purged

  def toPurgeNow(target: PurgeNowTarget): ToPurgeNow =
    txManager.asReadOnly {
      val removedAt = recoverableOf(resolved(target))
      val window = RecoveryWindow.of(app.settings.server)
      ToPurgeNow(
        work = app.DAO.asset.getWork(removedAt.keySet),
        until = removedAt.values.reduceOption((one, other) => if one.isAfter(other) then one else other).map(window.endOf),
        bound = Sha256.ofSet(removedAt.keys)
      )
    }

  def purgeNow(target: PurgeNowTarget, shown: String): Set[String] =
    val id = target.externalFolderId
    val by = s"Account [${RequestContext.getAccount.persistedId}]"
    val asked = resolved(target)
    val isDeleted = asked.isInstanceOf[PurgeNowTarget.Deleted]
    val purged = txManager.withTransaction {
      if isDeleted then
        app.service.folder.lockTree()
        if target.isInstanceOf[PurgeNowTarget.Entry] then resolved(target): Unit
      val assets = app.service.asset.lockRecoverableAmong(recoverableOf(asked).keySet)
      val assetIds = assets.map(_.persistedId).toSet
      if assetIds.isEmpty && !isDeleted then throw IllegalOperationException(E.RECOVERABLE_GONE)
      if Sha256.ofSet(assetIds) != shown then throw IllegalOperationException(E.PURGE_NOW_CHANGED)
      val places = app.DAO.externalFile.placesOf(assetIds)
      app.service.purge.purgeRecoverable(assets): Unit
      if isDeleted then app.DAO.externalFolder.setPurged(id): Unit
      val listed = places.toList.map((assetId, relPath) => Listed(relPath, Some(assetId)))
      history.record(id, ExternalHistoryKind.PurgedNow, history.admin, Some(reasonOf(target, asked)), files = listed): Unit
      assetIds
    }
    if isDeleted then
      logger.info(s"$by purged now deleted External folder [$id] with its Recoverable assets: ${Util.inBrief(purged)}")
    else logger.info(s"$by purged now Recoverable assets of External folder [$id]: ${Util.inBrief(purged)}")
    purged

  private def resolved(target: PurgeNowTarget): PurgeNowTarget.Resolved = target match
    case PurgeNowTarget.Entry(id, entryId) => history.purgeTargetOf(id, entryId)
    case assets: PurgeNowTarget.Assets => assets
    case deleted: PurgeNowTarget.Deleted => deleted

  private def reasonOf(target: PurgeNowTarget, asked: PurgeNowTarget.Resolved): ExternalHistoryReason = (target, asked) match
    case (entry: PurgeNowTarget.Entry, _: PurgeNowTarget.Assets) =>
      ExternalHistoryReason(entry.productPrefix, ujson.Obj("entry_id" -> entry.entryId))
    case _ => ExternalHistoryReason(asked.productPrefix)

  private def recoverableOf(target: PurgeNowTarget.Resolved): Map[String, LocalDateTime] =
    val dao = app.DAO.externalFolder
    val id = target.externalFolderId
    target match
      case PurgeNowTarget.Assets(_, assetIds) =>
        if dao.find(id).orElse(dao.findRemoved(id)).isEmpty then throw history.noRowOf(id)
        val removedAt = app.DAO.externalFile.removedAt(id, Some(assetIds))
        if removedAt.isEmpty then throw IllegalOperationException(E.RECOVERABLE_GONE)
        removedAt
      case PurgeNowTarget.Deleted(_) =>
        val deleted = dao.findRemoved(id).getOrElse {
          throw if dao.find(id).isDefined then IllegalOperationException(E.EXTERNAL_FOLDER_RESTORED) else history.noRowOf(id)
        }
        if deleted.isPurged then throw IllegalOperationException(E.EXTERNAL_FOLDER_PURGED)
        app.DAO.externalFile.removedAt(id, among = None)

  private def moveCoversOff(): Int =
    val covered = txManager.asReadOnly(app.DAO.person.coveredRecoverable())
    if covered.isEmpty then 0
    else
      val moved = app.service.person.moveCoversOffRecoverable(covered)
      logger.info(s"Moved the covers off the Faces of $moved Recoverable assets, which their removal had left there")
      moved
