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
  case class Listed(relPath: String, assetId: Option[String] = None, reason: Option[ExternalHistoryReason] = None)

  def why(cause: Product): Option[ExternalHistoryReason] = Some(ExternalHistoryReason.of(cause))

  type WhyHeldOpen = (String, Set[String]) => Map[String, Option[WindowOpen]]

class ExternalHistory(app: Altitude):
  import ExternalHistory.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val dao: ExternalHistoryDao = app.DAO.externalHistory
  private val Kind = ExternalHistoryKind
  private val Fate = ExternalHistoryFate

  def admin: Option[AccountSnapshot] = Some(AccountSnapshot.of(RequestContext.getAccount))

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

  def addTo(entryId: String, files: Seq[Listed]): Unit =
    if files.nonEmpty then
      txManager.withTransaction {
        dao.addFiles(
          files.map(
            file => ExternalHistoryFile(entryId = entryId, relPath = file.relPath, assetId = file.assetId, reason = file.reason)))
      }

  def pausedFor(owner: User, statusReason: String, by: User): Int =
    txManager.withTransaction {
      val reason = ExternalHistoryReason.of(ExternalHistoryCause.pausedFor(statusReason, AccountSnapshot.of(owner)))
      dao.addPausedFor(owner.persistedId, statusReason, Some(AccountSnapshot.of(by)), reason)
    }

  def prune(): Unit =
    try
      val days = app.settings.server.externalFolderHistoryDays
      if days == 0 then logger.debug("The External folder history is kept forever: nothing to prune")
      else
        val before = Util.utcNow.minusDays(days)
        app.service.repository.forEachRepository {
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

  def entries(
      filter: ExternalHistoryFilter,
      before: Option[ExternalHistoryPage.Before],
      limit: Int = Const.ExternalHistory.ENTRIES_PAGE): ExternalHistoryPage =
    txManager.asReadOnly {
      val read = dao.page(filter, before, limit + 1)
      val listed = read.take(limit)
      shownOf(listed, next = Option.when(read.size > limit)(cursorAfter(listed.last)))
    }

  def through(filter: ExternalHistoryFilter, entryId: String): ExternalHistoryPage =
    txManager.asReadOnly {
      val listed = dao.through(filter, entryId)
      val after = cursorAfter(listed.lastOption.getOrElse(dao.getById(entryId)))
      shownOf(listed, next = Option.when(dao.page(filter, Some(after), 1).nonEmpty)(after))
    }

  private def shownOf(listed: List[ExternalHistoryEntry], next: Option[ExternalHistoryPage.Before]): ExternalHistoryPage =
    val counts = dao.countsOf(listed.map(_.persistedId).toSet)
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

  def purgeTargetOf(externalFolderId: String, entryId: String): PurgeNowTarget.Resolved =
    txManager.asReadOnly {
      val entry = entryOf(externalFolderId, entryId)
      if entry.kind == Kind.Deleted then
        val isUndone =
          app.DAO.externalFolder.findRemoved(externalFolderId).isDefined && !deletionsOf(List(entry)).contains(entry.persistedId)
        if isUndone then throw IllegalOperationException(Const.Msg.Err.EXTERNAL_FOLDER_RESTORED)
        new PurgeNowTarget.Deleted(externalFolderId)
      else
        val files = dao.recoverableFilesOf(entryId)
        val fates = fatesOf(entry, files, heldOpen = (_, _) => Map.empty)
        val recoverable = files.zip(fates).collect { case (file, fate) if fate.isRecoverable => file.assetId.get }
        new PurgeNowTarget.Assets(externalFolderId, recoverable.toSet)
    }

  def noRowOf(externalFolderId: String): Exception =
    txManager.asReadOnly {
      if dao.lastOf(externalFolderId, Kind.Deleted).isDefined then IllegalOperationException(Const.Msg.Err.EXTERNAL_FOLDER_PURGED)
      else app.DAO.externalFolder.notFound(externalFolderId)
    }

  def entryOf(externalFolderId: String, entryId: String): ExternalHistoryEntry =
    txManager.asReadOnly {
      val entry = dao.getById(entryId)
      if entry.externalFolderId != externalFolderId then throw BaseDao.notFound(dao.tableName, entryId)
      entry
    }

  private def deletionsOf(deletions: List[ExternalHistoryEntry]): Map[String, ExternalDeletion] =
    if deletions.isEmpty then return Map.empty

    val deleted = app.DAO.externalFolder.removed().map(folder => folder.persistedId -> folder).toMap
    val asked = deletions.map(_.persistedId).toSet
    val window = RecoveryWindow.of(app.settings.server)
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

  private def fatesOf(
      entry: ExternalHistoryEntry,
      files: List[ExternalHistoryFile],
      heldOpen: WhyHeldOpen): List[ExternalHistoryFate] =
    val assetIds = files.flatMap(_.assetId).toSet
    val standing = app.DAO.asset.standingOf(assetIds)
    val naming = dao.naming(assetIds, besides = entry.persistedId).groupBy(_._1.assetId.get)
    val window = RecoveryWindow.of(app.settings.server)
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
