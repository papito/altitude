package altitude.core.service.scan

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.dao.ExternalFileDao
import altitude.core.dao.ExternalFolderDao
import altitude.core.models.ClosedDirectory
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalHistoryCause.HoldDecided
import altitude.core.models.ExternalHistoryCause.Missed
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.HoldInDetail
import altitude.core.models.HoldReason
import altitude.core.models.KeptFile
import altitude.core.models.RemovalHold
import altitude.core.models.Removals
import altitude.core.models.RemovedGone
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.service.scan.ExternalHistory.Listed
import altitude.core.service.scan.ExternalHistory.why
import altitude.core.transactions.TransactionManager
import altitude.core.util.Sha256
import altitude.core.util.Util

object ExternalRemovals:
  private case class HeldAs(bound: String, limit: Int, path: String, isPathUnproven: Boolean)

class ExternalRemovals(
    app: Altitude,
    rounds: ScanRounds,
    runs: ExternalRuns,
    memory: ExternalMemory,
    moves: ExternalMoves,
    history: ExternalHistory):
  import ExternalRemovals.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  private val E = Const.Msg.Err
  private val judged = ConcurrentHashMap[String, (HeldAs, List[HoldReason])]()

  private def lossesOf(read: FolderRead, walked: Walked, walkStarted: Instant): Option[Losses] =
    txManager.asReadOnly {
      dao.find(read.id).filter(read.isAs).map {
        externalFolder =>
          val files = memory.of(read.id)
          Losses(
            files,
            walked,
            externalFolder,
            memory.contentSizes(files),
            memory.takenAmong(files),
            ClosedDirectory.foundBy(walked.closed, dao.closedDirectories(read.id), Util.utcNow.toLocalDateTime),
            removedLately(read.id),
            Util.utcClockOf(walkStarted),
            app.settings.server.externalFolderRemovalLimit
          )
      }
    }

  private def removedLately(id: String): Removals = dao.removalsSince(id, aDayAgo)
  private def aDayAgo: OffsetDateTime = Util.utcNow.minusHours(Const.ExternalFolder.REMOVALS_COUNT_HOURS)

  def conclude(run: ExternalRun): List[ExternalFile] =
    val read = run.read
    if run.found.isQuiet || !run.goesOnReading then Nil
    else
      lossesOf(read, run.walked, run.walkStarted).fold(Nil) {
        losses =>
          if losses.externalFolder.isPathUnproven && losses.isWhole then pathIsProven(read)
          if losses.movedFiles.nonEmpty then txManager.withTransaction(forget(losses.movedFiles))
          losses.decision match
            case Losses.Decision.Hold(upTo) =>
              hold(read, losses, upTo)
              keepReasons(losses, upTo)
            case Losses.Decision.Remove(_) =>
              release(read, losses.externalFolder)
              removeLost(run)
            case Losses.Decision.Wait => release(read, losses.externalFolder)
          val copies = losses.toAccept
          if copies.nonEmpty then
            txManager.withTransaction(fileDao.accept(copies.map(_.persistedId).toSet)): Unit
            logger.info(
              s"${copies.size} assets of ${read.named} stay as they were: their files are copies of other assets' now, and a " +
                "content has one asset")
          losses.toRefresh
      }

  private def pathIsProven(read: FolderRead): Unit =
    val isProven = txManager.withTransaction {
      val updated = dao.setPathProven(read.id, read.externalFolder.path) > 0
      if updated then history.record(read.id, ExternalHistoryKind.PathProven, None): Unit
      updated
    }
    if isProven then wasProven(read)

  private def wasProven(read: FolderRead): Unit =
    logger.info(s"${read.named} is at ${read.externalFolder.path} from here on: an edit led there, which has proved right")

  private def hold(read: FolderRead, losses: Losses, upTo: LocalDateTime): Unit =
    val heldBefore = losses.externalFolder.heldUpTo
    val at = upTo.atOffset(ZoneOffset.UTC)
    if !heldBefore.contains(upTo) then
      val isHeld = txManager.withTransaction {
        val locked = dao.lock(read.id).filter(read.isAs)
        locked.foreach {
          externalFolder =>
            dao.setHeld(read.id, Some(at)): Unit
            fileDao.hold(read.id, at): Unit
            if externalFolder.heldUpTo.isEmpty then
              val reasons = losses.reasonsToHold(upTo)
              val reason = ExternalHistoryReason.ofAll(if reasons.isEmpty then List(HoldReason.Unknown) else reasons)
              history.record(read.id, ExternalHistoryKind.HoldBegun, None, reason): Unit
        }
        locked.isDefined
      }
      if isHeld && heldBefore.isEmpty then
        val (originals, others) = losses.heldBy(losses.externalFolder.copy(heldUpTo = Some(upTo))).partition(_.isOriginal)
        logger.warn(
          s"${read.named} at ${read.externalFolder.path} is on a Removal hold: the files of ${originals.size} assets and " +
            s"${others.size} others are gone, and the files of ${losses.rewritten.size} assets have another picture. Nothing is " +
            "removed until an Admin has decided or the files are back")

  private def keepReasons(losses: Losses, upTo: LocalDateTime): Unit =
    val externalFolder = losses.externalFolder.copy(heldUpTo = Some(upTo))
    judged.put(
      externalFolder.persistedId,
      heldAs(externalFolder, holdOf(externalFolder, losses.memory), losses.limit) -> losses.reasonsToHold(upTo)): Unit

  private def heldAs(externalFolder: ExternalFolder, hold: RemovalHold, limit: Int): HeldAs =
    HeldAs(hold.bound, limit, externalFolder.path, externalFolder.isPathUnproven)

  def forgetReasons(id: String): Unit = judged.remove(id): Unit

  private def release(read: FolderRead, externalFolder: ExternalFolder): Unit =
    forgetReasons(read.id)
    if externalFolder.heldUpTo.isDefined then
      val isReleased = txManager.withTransaction {
        val updated = dao.setHeld(read.id, None) > 0
        if updated then history.record(read.id, ExternalHistoryKind.HoldEnded, None): Unit
        updated
      }
      if isReleased then wasReleased(read)

  private def wasReleased(read: FolderRead): Unit = logger.info(s"${read.named} is no longer on a Removal hold")

  private def isOver(losses: Losses): Boolean = losses.held.isEmpty && !losses.isToAskOfRewritten

  private def releaseIfOver(read: FolderRead, walked: Walked, walkStarted: Instant): Unit =
    lossesOf(read, walked, walkStarted).foreach {
      losses =>
        if isOver(losses) then release(read, losses.externalFolder)
        else losses.externalFolder.heldUpTo.foreach(keepReasons(losses, _))
    }

  private def removeLost(run: ExternalRun): Unit =
    val read = run.read
    runs.walk(read) match
      case Left(reason) => logger.info(s"Nothing is removed from ${read.named}, as ${DirectoryWalk.logged(reason)}")
      case Right(again) =>
        var lost = List.empty[ExternalFile]
        var removal = Removals()
        val at = Util.utcNow
        val removed = app.service.externalAsset.removeExternalAssets(read.id, at) {
          val losses = lossesOf(read, again, run.walkStarted).filterNot(_ => rounds.isStopping)
          lost = losses.map(_.decision) match
            case Some(Losses.Decision.Remove(files)) => files
            case _ => Nil
          removal = losses.map(_.removalOf(lost)).getOrElse(Removals())
          lost.flatMap(_.assetId).toSet
        } {
          _ =>
            if lost.nonEmpty then
              dao.addRemoval(read.id, removal, at, forgottenBy = aDayAgo)
              forget(lost)
              val files =
                lost.map(file => Listed(file.relPath, file.assetId, file.missedSince.flatMap(since => why(Missed(since)))))
              history.record(read.id, ExternalHistoryKind.Removed, None, files = files): Unit
        }
        if lost.nonEmpty then wereRemoved(read, removed, lost)

  private def forget(files: List[ExternalFile]): Unit = fileDao.forget(files.map(_.persistedId).toSet): Unit

  private def wereRemoved(read: FolderRead, removed: Int, files: List[ExternalFile]): Unit =
    moves.forget(files.flatMap(_.assetId))
    logger.info(s"Removed $removed assets whose files are gone from ${read.named}; ${files.size} files are forgotten")
    files.foreach {
      file => logger.debug(s"${DirectoryWalk.logged(file.relPath)} is gone, asset [${file.assetId.getOrElse("none")}] with it")
    }

  def removalHold(id: String): Option[RemovalHold] =
    txManager.asReadOnly {
      Some(dao.getById(id)).filter(_.heldUpTo.isDefined).map(holdOf(_, memory.of(id)))
    }

  def holdInDetail(id: String): Option[HoldInDetail] =
    txManager.asReadOnly {
      Some(dao.getById(id)).filter(_.heldUpTo.isDefined).map {
        externalFolder =>
          val files = memory.of(id)
          val changed = files.filter(_.isInQuestion).toList
          val limit = app.settings.server.externalFolderRemovalLimit
          def workOn(originals: List[ExternalFile]) = app.DAO.asset.getWork(originals.flatMap(_.assetId).toSet)
          val hold = holdOf(externalFolder, files)
          HoldInDetail(
            hold,
            reasonsOf(externalFolder, hold, files, limit),
            limit,
            changedWork = workOn(toRefresh(changed, memory.takenAmong(changed)))
          )
      }
    }

  private def reasonsOf(
      externalFolder: ExternalFolder,
      hold: RemovalHold,
      files: Iterable[ExternalFile],
      limit: Int): List[HoldReason] =
    val id = externalFolder.persistedId
    def remembered = Losses(
      files,
      Losses.asRemembered(files),
      externalFolder,
      memory.contentSizes(files.filter(externalFolder.holds)),
      taken = Set.empty,
      dao.closedDirectories(id),
      removedLately(id),
      Util.utcNow.toLocalDateTime,
      limit
    ).reasonsToHold(externalFolder.heldUpTo.get)

    val (reasons, whereNone) = Option(judged.get(id)) match
      case Some((of, reasons)) if of == heldAs(externalFolder, hold, limit) => (reasons, HoldReason.Undecided)
      case _ => (remembered, HoldReason.Unknown)
    if reasons.isEmpty then List(whereNone) else reasons

  private def toRefresh(changed: List[ExternalFile], taken: Set[String]): List[ExternalFile] =
    changed.filterNot(_.newChecksum.exists(taken.contains)).sortBy(_.relPath).distinctBy(_.newChecksum)

  private def holdOf(externalFolder: ExternalFolder, files: Iterable[ExternalFile]): RemovalHold =
    val gone = files.filter(externalFolder.holds).toList.sortBy(_.relPath)
    val (originals, others) = gone.partition(_.isOriginal)
    val changed = files.filter(_.isInQuestion).toList
    val taken = memory.takenAmong(changed)
    val (copies, rewritten) = changed.partition(_.newChecksum.exists(taken.contains))
    def boundOf(files: List[ExternalFile], named: String) =
      files.map(file => s"$named ${file.assetId.get} ${file.newChecksum.get}")
    val bound = originals.map(file => s"asset ${file.assetId.get}") ::: others.map(file => s"file ${file.relPath}") :::
      boundOf(rewritten, "changed") ::: boundOf(copies, "copy")
    RemovalHold(
      assets = originals.size,
      otherFiles = others.size,
      changed = changed.size,
      copies = changed.size - toRefresh(changed, taken).size,
      firstGone = gone.take(Const.ExternalFolder.SHOWN_GONE).map(_.relPath),
      firstChanged = changed.map(_.relPath).sorted.take(Const.ExternalFolder.SHOWN_GONE),
      bound = Sha256.hex(bound.sorted.mkString("\n").getBytes(StandardCharsets.UTF_8))
    )

  def removeGone(id: String, shown: String): RemovedGone =
    def isAnother = IllegalOperationException(E.EXTERNAL_HOLD_CHANGED)
    inPlaceOfScan(id) {
      read =>
        val walkStarted = Instant.now()
        val walked = runs.walk(read).fold(reason => throw unavailable(reason), identity)
        val found = memory.remember(read, walked, walkStarted).fold(_ => throw isAnother, identity)
        moves.followKnown(runs.of(read, walked, walkStarted, found, app.service.importPipeline))
        releaseIfOver(read, walked, walkStarted)

        var gone = List.empty[ExternalFile]
        var kept = List.empty[(ExternalFile, Losses.Kept)]
        var isLastQuestion = false
        var isPathUnproven = false
        var left = Option.empty[Losses]
        var decided: HoldDecided = undecided
        val removed = app.service.externalAsset.removeExternalAssets(id) {
          val losses = lossesOf(read, walked, walkStarted).getOrElse(throw isAnother)
          requireShown(losses.externalFolder, losses.memory, shown)
          val held = losses.held.sortBy(_.relPath)
          if held.isEmpty then throw isAnother
          kept = held.flatMap(file => losses.whyKept(file).map(file -> _))
          val staying = kept.map(_._1.relPath).toSet
          gone = held.filterNot(file => staying.contains(file.relPath))
          val going = gone.map(_.persistedId).toSet
          isLastQuestion = !losses.memory.exists(file => file.isUndecided && !going.contains(file.persistedId))
          isPathUnproven = losses.externalFolder.isPathUnproven
          gone.flatMap(_.assetId).toSet
        } {
          _ =>
            txManager.withTransaction {
              dao.lock(id): Unit
              forget(gone)
              left = lossesOf(read, walked, walkStarted)
              decided = settle(read, endsHold = left.exists(isOver), provesPath = isLastQuestion && isPathUnproven)
              val files = gone.map(file => Listed(file.relPath, file.assetId)) :::
                kept.map((file, keeps) => Listed(file.relPath, file.assetId, why(keeps)))
              history.record(id, ExternalHistoryKind.RemovedGone, history.admin, why(decided), files = files): Unit
            }
        }
        if gone.nonEmpty then wereRemoved(read, removed, gone)
        val keptFiles = kept.map((file, keeps) => KeptFile(file.relPath, keeps.message))
        if kept.nonEmpty then
          logger.info(
            s"${kept.size} files stay on the Removal hold of ${read.named}, the first as " +
              DirectoryWalk.logged(keptFiles.head.reason))
        if decided.endedHold then
          forgetReasons(id)
          wasReleased(read)
        else left.foreach(losses => losses.externalFolder.heldUpTo.foreach(keepReasons(losses, _)))
        if decided.provedPath then wasProven(read)
        RemovedGone(removed, kept.size, keptFiles.take(Const.ExternalFolder.SHOWN_GONE))
    }

  private val undecided: HoldDecided = HoldDecided(endedHold = false, provedPath = false)

  private def settle(read: FolderRead, endsHold: Boolean, provesPath: Boolean): HoldDecided =
    val path = read.externalFolder.path
    val written =
      // One write for both: a second write of the row in a transaction makes PostgreSQL share-lock the owner's account.
      if endsHold && provesPath then dao.settled(read.id, path)
      else if endsHold then dao.setHeld(read.id, None)
      else if provesPath then dao.setPathProven(read.id, path)
      else 0
    HoldDecided(endedHold = endsHold && written > 0, provedPath = provesPath && written > 0)

  def acceptChanges(id: String, shown: String): Unit =
    inPlaceOfScan(id) {
      read =>
        txManager.withTransaction {
          val externalFolder = dao.lock(id).getOrElse(throw dao.notFound(id))
          val files = memory.of(id)
          requireShown(externalFolder, files, shown)
          val inQuestion = files.filter(_.isInQuestion).toList.sortBy(_.relPath)
          val accepted = fileDao.accept(inQuestion.map(_.persistedId).toSet)
          logger.info(s"The $accepted originals of ${read.named} that were shown to have changed are taken as they are")
          val decided =
            if memory.of(id).exists(_.isUndecided) then undecided
            else
              forgetReasons(id)
              val isProven = externalFolder.isPathUnproven && externalFolder.path == read.externalFolder.path
              settle(read, endsHold = externalFolder.heldUpTo.isDefined, provesPath = isProven)
          if decided.endedHold then wasReleased(read)
          if decided.provedPath then wasProven(read)
          val listed = inQuestion.map(file => Listed(file.relPath, file.assetId))
          history.record(id, ExternalHistoryKind.ChangesAccepted, history.admin, why(decided), files = listed): Unit
        }
    }

  private def requireShown(externalFolder: ExternalFolder, files: Iterable[ExternalFile], shown: String): Unit =
    if externalFolder.heldUpTo.isEmpty || holdOf(externalFolder, files).bound != shown then
      throw IllegalOperationException(E.EXTERNAL_HOLD_CHANGED)

  private def unavailable(reason: String) = IllegalOperationException(E.EXTERNAL_FOLDER_UNAVAILABLE.format(reason))

  private def inPlaceOfScan[A](id: String)(work: FolderRead => A): A =
    if txManager.asReadOnly(dao.getById(id)).isPaused || !app.isImportEnabled then
      throw IllegalOperationException(E.EXTERNAL_FOLDER_PAUSED)
    rounds
      .inPlaceOfScan(id)(work(runs.readOf(id).getOrElse(throw dao.notFound(id))))
      .getOrElse(throw IllegalOperationException(E.EXTERNAL_FOLDER_SCANNING))
