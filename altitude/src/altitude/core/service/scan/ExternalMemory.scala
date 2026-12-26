package altitude.core.service.scan

import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.dao.AssetDao.ContentHolder
import altitude.core.dao.ExternalFileDao
import altitude.core.dao.ExternalFolderDao
import altitude.core.models.ClosedDirectory
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.transactions.TransactionManager
import altitude.core.util.NameKey
import altitude.core.util.Util

object ExternalMemory:
  private val REWRITTEN_AFTER = java.time.Duration.ofMinutes(10)

  val REMOVED = "the External folder was removed"

  val PATH_CHANGED = "the External folder's path was changed"

  val CLOCK_SET_BACK = "the clock was set back"

  case class Remembered(
      due: List[Found],
      changed: List[(Found, String)],
      unrested: List[(Found, Option[String])],
      parked: List[(Found, Option[String])],
      vacated: Set[(Long, Long)],
      again: Set[String],
      isQuiet: Boolean)

class ExternalMemory(app: Altitude, availability: Availability, inFlight: FilesInFlight):
  import ExternalMemory.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val fileDao: ExternalFileDao = app.DAO.externalFile

  private val gaps = ConcurrentHashMap[String, Long]()
  private val gapsAtLastWalk = ConcurrentHashMap[String, Long]()

  def countAnew(externalFolderId: String): Unit = gaps.merge(externalFolderId, 1L, _ + _): Unit

  def gapsOf(externalFolderId: String): Long = gaps.getOrDefault(externalFolderId, 0L)

  def isWalkedSinceGap(externalFolderId: String): Boolean =
    gapsAtLastWalk.getOrDefault(externalFolderId, -1L) >= gapsOf(externalFolderId)

  def of(externalFolderId: String): Iterable[ExternalFile] = txManager.asReadOnly(fileDao.memoryOf(externalFolderId).values)

  def remember(read: FolderRead, walked: Walked, walkStarted: Instant): Either[String, Remembered] =
    val gone = txManager.asReadOnly(fileDao.pathsOf(read.id)).filter(walked.isGone)
    def once = txManager.withTransaction(written(read, walked, gone, walkStarted))
    once match
      case Left(CLOCK_SET_BACK) =>
        logger.info(s"The clock was set back since the last scan of ${read.named}, which is remembered as one of now")
        once
      case remembered => remembered

  private def written(read: FolderRead, walked: Walked, gone: Set[String], walkStarted: Instant): Either[String, Remembered] =
    val id = read.id
    val now = Util.utcNow
    val locked = dao.lock(id) match
      case None => return Left(REMOVED)
      case Some(row) if row.path != read.externalFolder.path => return Left(PATH_CHANGED)
      case Some(row) => row

    val flying = inFlight.pathsIn(id)
    fileDao.rereadFreed(id): Unit
    val remembered = fileDao.memoryOf(id)
    if remembered.values.exists(_.isOfLater(now.toLocalDateTime)) then
      fileDao.clockWasSetBack(id, now): Unit
      // The rest needs a new transaction: when one writes a row twice, PostgreSQL share-locks the rows its foreign keys name,
      // which can deadlock with whoever holds those.
      return Left(CLOCK_SET_BACK)

    val files = Compared.of(walked.files, remembered)
    val fresh = files.fresh.map {
      file =>
        ExternalFile(
          externalFolderId = id,
          relPath = file.relPath,
          sizeBytes = file.sizeBytes,
          modifiedAt = file.modifiedAt.toMillis,
          volume = file.volume)
    }
    val changed = files.changed.map {
      (file, known) => known.copy(sizeBytes = file.sizeBytes, modifiedAt = file.modifiedAt.toMillis, volume = file.volume)
    }
    val before = files.changed.map(_._2)

    val restedBy = walkStarted.minus(Const.ExternalFolder.REST)
    def hasRested(known: ExternalFile) = known.foundAt.map(Util.instantOf).forall(!_.isAfter(restedBy))
    val landed = files.same.filterNot((file, _) => flying.contains(file.relPath))
    val toRetry = landed.filter(_._2.state == ExternalFileState.Retry)
    val (rested, resting) = landed.filter(_._2.state == ExternalFileState.Seen).partition((_, known) => hasRested(known))
    val (toReadAgain, restingAgain) = landed
      .filter((_, known) => known.state == ExternalFileState.Changed && known.isSamePicture.isEmpty && !known.isGivenUp)
      .partition((_, known) => hasRested(known))
    val parked =
      landed.filter((_, known) => (known.isGivenUp || known.state == ExternalFileState.Parked) && known.content.isEmpty)
    def withAssets(some: List[(Found, ExternalFile)]) = some.map((file, known) => file -> known.assetId)
    val unrested = files.fresh.map(_ -> None) ::: withAssets(files.changed ::: resting ::: restingAgain)

    val isBack = files.same.filter(_._2.goneAt.isDefined).map(_._1.relPath).toSet
    val onOtherVolume = files.same
      .filterNot((_, known) => known.isOriginal && known.state == ExternalFileState.Changed)
      .filter((file, known) => known.volume != file.volume)

    val goneNow = gone.toList.flatMap(remembered.get).filter(_.goneAt.isEmpty)
    val goneBefore = remembered.values.filter(file => file.goneAt.isDefined && gone.contains(file.relPath))
    val missing = goneBefore.filter(_.isOriginal).toList
    val closedBefore = dao.closedDirectories(id)
    val closed = closedBefore.map(one => one.copy(foundAt = List(one.foundAt, now.toLocalDateTime).min))
    val opened = closed.filterNot(directory => walked.closed.contains(directory.relPath))
    val mayHaveBeenClosedIn = ClosedDirectory.mayHave(opened, goneBefore)
    val isAfterGap = gapsAtLastWalk.getOrDefault(id, -1L) < gapsOf(id)
    txManager.afterCommit(gapsAtLastWalk.merge(id, read.gaps, math.max): Unit)
    def missedAnew = remembered.values.filter(_.goneAt.isDefined).map(_.relPath).toSet -- isBack --
      files.changed.map(_._1.relPath)
    val maybeSeen = maybeSeenUntilNow(missing, goneNow ::: before) ++ missing.filter(mayHaveBeenClosedIn).map(_.relPath) ++
      (if isAfterGap then missedAnew else Set.empty)

    fileDao.addAll(fresh, now)
    fileDao.changed(id, changed, now)
    fileDao.foundAgain(id, isBack, onOtherVolume.map((file, _) => file.relPath -> file.volume).toMap, now): Unit
    fileDao.wentAway(id, gone, now): Unit
    fileDao.maybeSeen(id, maybeSeen, now): Unit
    val closedNow = ClosedDirectory.foundBy(walked.closed, closed, now.toLocalDateTime)
    if closedNow.toSet != closedBefore.toSet then dao.setClosedDirectories(id, closedNow)
    val note = noted(read, locked, noteOn(walked, remembered.values.filter(_.isOriginal)))
    dao.scanned(id, now, availability.afterScan(locked, read.name, problem = None), note): Unit

    val due = (toRetry ::: rested).map(_._1).sortBy(_.relPath)
    val areAllThere = remembered.values.forall(_.goneAt.isEmpty) && gone.isEmpty
    val (givenUp, toSettle) = remembered.values.filter(_.state == ExternalFileState.Changed).partition(_.isGivenUp)
    lazy val contentsLost = givenUp.flatMap(_.checksum).toSet
    def mayGoElsewhere = due.nonEmpty || unrested.nonEmpty ||
      remembered.values.exists(file => !file.isOriginal && file.content.exists(contentsLost.contains))
    val isUnchanged = !before.exists(_.isOriginal) && toSettle.isEmpty && (givenUp.isEmpty || !mayGoElsewhere)
    val isAsked = read.externalFolder.heldUpTo.isDefined || read.externalFolder.isPathUnproven
    val vacated = (missing ::: goneNow ::: before.filter(_.state != ExternalFileState.Changed))
      .filter(_.isOriginal)
      .map(file => (file.sizeBytes, file.modifiedAt))
      .toSet
    Right(
      Remembered(
        due,
        changed = toReadAgain.map((file, known) => file -> known.assetId.get),
        unrested,
        parked = withAssets(parked),
        vacated,
        again = (rested ::: toReadAgain)
          .filter((_, known) => known.createdAt.map(_.plus(REWRITTEN_AFTER)).zip(known.foundAt).exists(_.isBefore(_)))
          .map(_._1.relPath)
          .toSet,
        isQuiet = areAllThere && isUnchanged && !isAsked
      ))

  private def maybeSeenUntilNow(missing: List[ExternalFile], others: List[ExternalFile]): Set[String] =
    if missing.isEmpty || others.isEmpty then return Set.empty

    val (read, unread) = others.partition(_.content.isDefined)
    val contents = read.flatMap(_.content).toSet
    val sizes = unread.map(_.sizeBytes).toSet
    val paths = unread.map(file => NameKey.of(file.relPath)).toSet
    val sizeOf = contentSizes(missing)
    missing
      .filter {
        file =>
          (file.checksum ++ file.newChecksum).exists(contents.contains) || sizes.contains(sizeOf(file)) ||
          sizes.contains(file.sizeBytes) || paths.contains(NameKey.of(file.relPath))
      }
      .map(_.relPath)
      .toSet

  private def noteOn(walked: Walked, originals: Iterable[ExternalFile]): Option[String] =
    val others = originals.filter(file => file.isGivenUp || file.isRewritten).map(file => file.relPath -> file).toMap
    val taken = takenAmong(others.values)
    val (givenUp, read) =
      (if others.isEmpty then Nil else walked.files.filter(file => others.get(file.relPath).exists(file.isAs)))
        .map(file => others(file.relPath))
        .partition(_.isGivenUp)
    def saying(files: List[ExternalFile], one: String, several: String): Option[String] = files.map(_.relPath) match
      case Nil => None
      case List(relPath) => Some(one.format(DirectoryWalk.shortened(relPath)))
      case relPaths => Some(several.format(relPaths.size, DirectoryWalk.shortened(relPaths.head)))

    val R = Const.ExternalFolder
    val problems = walked.fullProblem.toList :::
      saying(givenUp, R.ORIGINAL_GIVEN_UP, R.ORIGINALS_GIVEN_UP).toList :::
      saying(read.filter(_.newChecksum.exists(taken.contains)), R.ORIGINAL_COPIED, R.ORIGINALS_COPIED).toList :::
      saying(
        originals.filter(file => walked.isCovered(file.relPath)).toList.sortBy(_.relPath),
        R.ORIGINAL_COVERED,
        R.ORIGINALS_COVERED).toList
    Option(problems.mkString("; ")).filter(_.nonEmpty)

  private def noted(read: FolderRead, locked: ExternalFolder, note: Option[String]): Option[String] =
    if locked.scanNote != note then
      val one = s"${read.named} at ${read.externalFolder.path}"
      txManager.afterCommit {
        note match
          case Some(text) => logger.warn(s"$one is not scanned whole: ${Util.printable(text, text.length * 6)}")
          case None => logger.info(s"$one is scanned whole again")
      }
    note

  def wasRead(externalFolderId: String, file: Found, checksum: String, isSamePicture: Boolean = false): Unit =
    txManager.withTransaction {
      fileDao.setRead(externalFolderId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis, checksum, isSamePicture): Unit
    }

  def contentSizes(files: Iterable[ExternalFile]): ExternalFile => Long =
    val changed = files.filter(_.state == ExternalFileState.Changed).flatMap(_.assetId).toSet
    val sizes = txManager.asReadOnly(app.DAO.asset.getSizes(changed))
    file => file.assetId.flatMap(sizes.get).getOrElse(file.sizeBytes)

  def takenAmong(files: Iterable[ExternalFile]): Set[String] = holdersAmong(files).map(_.checksum).toSet

  def surelyTakenAmong(files: Iterable[ExternalFile]): Set[String] =
    val (external, kept) = holdersAmong(files).filter(_.isPipelineProcessed).partition(_.isExternal)
    val settled = txManager.asReadOnly(fileDao.asTheyWere(external.map(_.assetId).toSet))
    (kept ::: external.filter(holder => settled.contains(holder.assetId))).map(_.checksum).toSet

  private def holdersAmong(files: Iterable[ExternalFile]): List[ContentHolder] =
    app.service.asset.liveWithContent(files.filter(_.isRewritten).flatMap(_.newChecksum).toSet)
