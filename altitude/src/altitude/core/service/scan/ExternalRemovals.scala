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
import altitude.core.models.HoldInDetail
import altitude.core.models.HoldReason
import altitude.core.models.KeptFile
import altitude.core.models.RemovalHold
import altitude.core.models.Removals
import altitude.core.models.RemovedGone
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.transactions.TransactionManager
import altitude.core.util.Sha256
import altitude.core.util.Util

object ExternalRemovals:
  /** What a hold was judged of: what it held (`RemovalHold.bound`), the removal limit, the path and whether that was unproven */
  private case class HeldAs(bound: String, limit: Int, path: String, isPathUnproven: Boolean)

/**
 * What becomes of the assets of an External folder whose files are gone from its directory, or have another picture: [[Losses]]
 * judges them, and this does what it says, once a scan has read every file it could ([[conclude]]), or as an Admin decides on a
 * Removal hold ([[removeGone]], [[acceptChanges]]). Both decisions are for an Admin, whom the route that calls it is to check.
 */
class ExternalRemovals(app: Altitude, rounds: ScanRounds, runs: ExternalRuns, memory: ExternalMemory, moves: ExternalMoves):
  import ExternalRemovals.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  private val E = Const.Msg.Err
  // Why each External folder that is on a Removal hold is, as the last walk of it was judged, and of what
  private val judged = ConcurrentHashMap[String, (HeldAs, List[HoldReason])]()

  // What is lost of the directory as it was walked, by the External folder and the memory as they are now; none once it is not as
  // the scan read it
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
            app.settings.current.externalFolderRemovalLimit
          )
      }
    }

  // What the scans of the last day removed unasked. In a transaction
  private def removedLately(id: String): Removals = dao.removalsSince(id, aDayAgo)
  private def aDayAgo: OffsetDateTime = Util.utcNow.minusHours(Const.ExternalFolder.REMOVALS_COUNT_HOURS)

  /**
   * Judges the files that are gone, once the scan has read every file it could ([[Losses.decision]]): their assets are removed,
   * or the External folder is put or kept on a Removal hold, or they wait for the next scan. A hold of which nothing is gone any
   * more ends. Answers the originals whose assets are to be refreshed, which are held by the same rules. Those that cannot be, as
   * their files are copies of other assets' now, are taken as they are, each with its asset as it was.
   *
   * Where an edit has led to the directory, it is told first whether it has proved to be the right one ([[Losses.isWhole]]).
   */
  def conclude(run: ExternalRun): List[ExternalFile] =
    val read = run.read
    if run.found.isQuiet || rounds.isStopping then Nil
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

  // The directory is the one the External folder is to show: from here on the files that go are judged as in any other
  private def pathIsProven(read: FolderRead): Unit =
    txManager.withTransaction {
      if dao.setPathProven(read.id, read.externalFolder.path) > 0 then wasProven(read)
    }

  private def wasProven(read: FolderRead): Unit =
    logger.info(s"${read.named} is at ${read.externalFolder.path} from here on: an edit led there, which has proved right")

  // Puts the External folder on a Removal hold of what was gone by `upTo`, or has the one it is on hold that too. Not once it was
  // removed or led to another directory meanwhile, in which other files are gone
  private def hold(read: FolderRead, losses: Losses, upTo: LocalDateTime): Unit =
    val heldBefore = losses.externalFolder.heldUpTo
    val at = upTo.atOffset(ZoneOffset.UTC)
    if !heldBefore.contains(upTo) then
      val isHeld = txManager.withTransaction {
        val isOurs = dao.lock(read.id).exists(read.isAs)
        if isOurs then
          dao.setHeld(read.id, Some(at)): Unit
          fileDao.hold(read.id, at): Unit
        isOurs
      }
      if isHeld && heldBefore.isEmpty then
        val (originals, others) = losses.heldBy(losses.externalFolder.copy(heldUpTo = Some(upTo))).partition(_.isOriginal)
        logger.warn(
          s"${read.named} at ${read.externalFolder.path} is on a Removal hold: the files of ${originals.size} assets and " +
            s"${others.size} others are gone, and the files of ${losses.rewritten.size} assets have another picture. Nothing is " +
            "removed until an Admin has decided or the files are back")

  // Keeps why a hold of what was gone by `upTo` is so, for the Admin ([[reasonsOf]])
  private def keepReasons(losses: Losses, upTo: LocalDateTime): Unit =
    val externalFolder = losses.externalFolder.copy(heldUpTo = Some(upTo))
    judged.put(
      externalFolder.persistedId,
      heldAs(externalFolder, holdOf(externalFolder, losses.memory), losses.limit) -> losses.reasonsToHold(upTo)): Unit

  private def heldAs(externalFolder: ExternalFolder, hold: RemovalHold, limit: Int): HeldAs =
    HeldAs(hold.bound, limit, externalFolder.path, externalFolder.isPathUnproven)

  /** Lets go of what is kept of an External folder that was removed */
  def forgetReasons(id: String): Unit = judged.remove(id): Unit

  // Ends the Removal hold, if the External folder is on one
  private def release(read: FolderRead, externalFolder: ExternalFolder): Unit =
    forgetReasons(read.id)
    if externalFolder.heldUpTo.isDefined && txManager.withTransaction(dao.setHeld(read.id, None)) > 0 then wasReleased(read)

  private def wasReleased(read: FolderRead): Unit = logger.info(s"${read.named} is no longer on a Removal hold")

  // Ends the Removal hold if nothing is held by it any more
  private def releaseIfOver(read: FolderRead, walked: Walked, walkStarted: Instant): Unit =
    lossesOf(read, walked, walkStarted).foreach {
      losses =>
        if losses.held.isEmpty && !losses.isToAskOfRewritten then release(read, losses.externalFolder)
        else losses.externalFolder.heldUpTo.foreach(keepReasons(losses, _))
    }

  /**
   * Removes the assets of the files that are gone, as Recoverable assets that keep where the files were
   * (`LibraryService.removeExternalAssets`), and forgets the files. A scan may have handed files over for hours since its walk,
   * and a file may have been moved while the walk passed. So the directory is walked again first, and all is judged anew by that
   * walk, under the tree's turn: nothing is removed unless the decision is still to remove, and only what it then names.
   */
  private def removeLost(run: ExternalRun): Unit =
    val read = run.read
    runs.walk(read) match
      case Left(reason) => logger.info(s"Nothing is removed from ${read.named}, as ${DirectoryWalk.logged(reason)}")
      case Right(again) =>
        var lost = List.empty[ExternalFile]
        var removal = Removals()
        val removed = app.service.library.removeExternalAssets(read.id) {
          val losses = lossesOf(read, again, run.walkStarted).filterNot(_ => rounds.isStopping)
          lost = losses.map(_.decision) match
            case Some(Losses.Decision.Remove(files)) => files
            case _ => Nil
          removal = losses.map(_.removalOf(lost)).getOrElse(Removals())
          lost.flatMap(_.assetId).toSet
        } {
          if lost.nonEmpty then
            dao.addRemoval(read.id, removal, Util.utcNow, forgottenBy = aDayAgo)
            forget(lost)
        }
        if lost.nonEmpty then wereRemoved(read, removed, lost)

  // Takes the files out of what is remembered of the directory, in the caller's transaction
  private def forget(files: List[ExternalFile]): Unit = fileDao.forget(files.map(_.persistedId).toSet): Unit

  private def wereRemoved(read: FolderRead, removed: Int, files: List[ExternalFile]): Unit =
    moves.forget(files.flatMap(_.assetId))
    logger.info(s"Removed $removed assets whose files are gone from ${read.named}; ${files.size} files are forgotten")
    files.foreach {
      file => logger.debug(s"${DirectoryWalk.logged(file.relPath)} is gone, asset [${file.assetId.getOrElse("none")}] with it")
    }

  /** What the External folder's Removal hold holds, for an Admin to decide on, or none while it is on none */
  def removalHold(id: String): Option[RemovalHold] =
    txManager.asReadOnly {
      Some(dao.getById(id)).filter(_.heldUpTo.isDefined).map(holdOf(_, memory.of(id)))
    }

  /** [[removalHold]] with all that an Admin has to know of it before they decide */
  def holdInDetail(id: String): Option[HoldInDetail] =
    txManager.asReadOnly {
      Some(dao.getById(id)).filter(_.heldUpTo.isDefined).map {
        externalFolder =>
          val files = memory.of(id)
          val gone = files.filter(externalFolder.holds).toList
          val changed = files.filter(_.isInQuestion).toList
          val limit = app.settings.current.externalFolderRemovalLimit
          def workOn(originals: List[ExternalFile]) = app.DAO.asset.getWork(originals.flatMap(_.assetId).toSet)
          val hold = holdOf(externalFolder, files)
          HoldInDetail(
            hold,
            reasonsOf(externalFolder, hold, files, limit),
            limit,
            goneWork = workOn(gone),
            changedWork = workOn(toRefresh(changed, memory.takenAmong(changed)))
          )
      }
    }

  /**
   * Why the hold is, for an Admin: as the scan judged it that walked the directory last, where what is on hold is as it was then.
   * Otherwise, as once a part of it was decided on or the server was started anew, as far as what is remembered tells by the same
   * rules. That knows of no drive without a file, so where it has no reason there may be one.
   */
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

  // Those of the originals that have another picture whose assets are made anew once that is accepted: none whose content is among
  // those `taken` by other assets, and of several that have one content the first by its path (`Losses.toRefresh`)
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

  /**
   * Removes the assets of the files that an External folder's Removal hold holds, as an Admin decided who was shown them
   * ([[removalHold]], whose `bound` this is), forgets the files, and ends the hold. The assets are Recoverable assets, as a
   * scan's removal leaves them (`LibraryService.removeExternalAssets`). Those whose originals are there with another content are
   * not removed: the hold stays for them, if they are many ([[acceptChanges]]).
   *
   * The directory is walked first, and what that walk finds is remembered, so a file that is back is not removed: at its path, or
   * where its content is known, at any other. Whatever is not as it was shown is refused (`IllegalOperationException`), and so is
   * one that is paused, removed, unavailable or being scanned. What went since is not held, and is for the next scans to judge.
   *
   * It removes what is surely gone. A file of which that cannot be told stays on hold, and the answer says why
   * (`Losses.whyKept`), so that one of them does not keep the rest. No file is read for it, as that may take hours: one that may
   * be a file of the hold and was not read yet is for the next scans to read.
   */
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
        var kept = List.empty[KeptFile]
        var isLastQuestion = false
        val removed = app.service.library.removeExternalAssets(id) {
          val losses = lossesOf(read, walked, walkStarted).getOrElse(throw isAnother)
          requireShown(losses.externalFolder, losses.memory, shown)
          val held = losses.held.sortBy(_.relPath)
          if held.isEmpty then throw isAnother
          kept = held.flatMap(file => losses.whyKept(file).map(KeptFile(file.relPath, _)))
          val staying = kept.map(_.relPath).toSet
          gone = held.filterNot(file => staying.contains(file.relPath))
          val going = gone.map(_.persistedId).toSet
          isLastQuestion = !losses.memory.exists(file => file.isUndecided && !going.contains(file.persistedId))
          gone.flatMap(_.assetId).toSet
        } {
          // The Admin has looked at what the directory lacks, so it is the right one, unless another file leaves that open
          if isLastQuestion then pathIsProven(read)
          forget(gone)
        }
        if gone.nonEmpty then wereRemoved(read, removed, gone)
        if kept.nonEmpty then
          logger.info(
            s"${kept.size} files stay on the Removal hold of ${read.named}, the first as " +
              DirectoryWalk.logged(kept.head.reason))
        releaseIfOver(read, walked, walkStarted)
        RemovedGone(removed, kept.size, kept.take(Const.ExternalFolder.SHOWN_GONE))
    }

  /**
   * Has the originals that are there with another picture taken as they are, as an Admin decided who was shown how many a Removal
   * hold holds back ([[removalHold]], whose `bound` this is). Each stays its asset's original, and the next scan has the asset
   * refreshed from it; but where its content is another asset's, or goes to another one of them, the asset stays as it was
   * ([[Losses.toRefresh]]). What is accepted is the content that was shown, by its checksum: a file that has changed since,
   * whether or not a scan has found that, is for the next scans to judge. The hold ends, unless a file is left to decide on.
   */
  def acceptChanges(id: String, shown: String): Unit =
    inPlaceOfScan(id) {
      read =>
        txManager.withTransaction {
          val externalFolder = dao.lock(id).getOrElse(throw dao.notFound(id))
          val files = memory.of(id)
          requireShown(externalFolder, files, shown)
          val accepted = fileDao.accept(files.filter(_.isInQuestion).map(_.persistedId).toSet)
          logger.info(s"The $accepted originals of ${read.named} that were shown to have changed are taken as they are")
          // The hold ends and the path is proven in one write of the row, which a second would make share-lock its owner, whom a
          // write of that account may hold (**Lock order**)
          if !memory.of(id).exists(_.isUndecided) then
            forgetReasons(id)
            val isReleased = externalFolder.heldUpTo.isDefined
            val isProven = externalFolder.isPathUnproven && externalFolder.path == read.externalFolder.path
            if (isReleased || isProven) && dao.settled(id, read.externalFolder.path) > 0 then
              if isReleased then wasReleased(read)
              if isProven then wasProven(read)
        }
    }

  private def requireShown(externalFolder: ExternalFolder, files: Iterable[ExternalFile], shown: String): Unit =
    if externalFolder.heldUpTo.isEmpty || holdOf(externalFolder, files).bound != shown then
      throw IllegalOperationException(E.EXTERNAL_HOLD_CHANGED)

  private def unavailable(reason: String) = IllegalOperationException(E.EXTERNAL_FOLDER_UNAVAILABLE.format(reason))

  // Does an Admin's work on an External folder that can be scanned, while no scan of it runs; refused otherwise
  private def inPlaceOfScan[A](id: String)(work: FolderRead => A): A =
    if txManager.asReadOnly(dao.getById(id)).isPaused then throw IllegalOperationException(E.EXTERNAL_FOLDER_PAUSED)
    rounds
      .inPlaceOfScan(id)(work(runs.readOf(id).getOrElse(throw dao.notFound(id))))
      .getOrElse(throw IllegalOperationException(E.EXTERNAL_FOLDER_SCANNING))
