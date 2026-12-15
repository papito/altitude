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
  // A file that a scan finds changed sooner than this after the first that found it may be a new one that was still being copied
  private val REWRITTEN_AFTER = java.time.Duration.ofMinutes(10)

  /** Why a scan of an External folder removed before or during it scans nothing */
  val REMOVED = "the External folder was removed"

  /** Why a scan of an External folder whose path an edit changed during it remembers nothing */
  val PATH_CHANGED = "the External folder's path was changed"

  /** Why a scan remembers nothing when the clock is set back while the memory is made one of now, which happens once a scan */
  val CLOCK_SET_BACK = "the clock was set back"

  /**
   * What a walk comes to once it is remembered: the files to read for an import, in path order, and the originals that changed
   * and are to be read again, each with its asset's ID. `unrested` are the files of either kind whose time has not come, with the
   * ID of the asset that one is the original of, and `parked` those that are out of attempts and of which it is not known what
   * they have, with the same. `vacated` is the size and the modified time of each original that is gone or that this scan found
   * changed, as it was before. `again` are the paths of the files to read that are no new ones: they changed long after a scan
   * first found them ([[REWRITTEN_AFTER]]). `isQuiet` is whether every original is there as it was, or was given up and stays so,
   * and no file is gone. Then there is nothing to follow, to refresh or to remove, nor to say of a Removal hold or of a path that
   * is not proven.
   */
  case class Remembered(
      due: List[Found],
      changed: List[(Found, String)],
      unrested: List[(Found, Option[String])],
      parked: List[(Found, Option[String])],
      vacated: Set[(Long, Long)],
      again: Set[String],
      isQuiet: Boolean)

/**
 * What the External folders remember of their directories (`external_file`, `external_closed_directory`): what a walk found is
 * written here ([[remember]]), and what the judgment of it asks of the assets is read here, of as many as a directory has files,
 * and so never whole.
 *
 * Measured once on a local SSD, on either engine: a scan of 10,000 unchanged files takes 0.1 s, 40 ms of it the walk, and writes
 * one row, and 10,000 new files are remembered in 0.15 to 0.35 s. The first scan that finds 100,000 originals changed takes 7 s.
 * With 3.5 KB of metadata on each of their assets, the scans, a Removal hold and a removal used at most 630 MB of a heap of 1 GB.
 */
class ExternalMemory(app: Altitude, availability: Availability, inFlight: FilesInFlight):
  import ExternalMemory.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val fileDao: ExternalFileDao = app.DAO.externalFile

  // For each External folder, by ID: how many gaps its scans have had while this server runs, and how many it had when the last
  // walk of it that was remembered began. A start begins with none of either, so its first walk of each comes after a gap
  private val gaps = ConcurrentHashMap[String, Long]()
  private val gapsAtLastWalk = ConcurrentHashMap[String, Long]()

  /**
   * The scans of the External folder have a gap here: they stopped, or could not look at the directory. So they count anew for
   * every file that is gone, from the first walk after it on ([[written]]), as what they missed before says nothing of the time
   * the gap lasted, when the file may have been there. A walk that began before the gap and is remembered after it counts anew,
   * and so does the next.
   */
  def countAnew(externalFolderId: String): Unit = gaps.merge(externalFolderId, 1L, _ + _): Unit

  /** How many gaps the scans of the External folder have had so far, as a walk that begins now is to be remembered with */
  def gapsOf(externalFolderId: String): Long = gaps.getOrDefault(externalFolderId, 0L)

  /**
   * Whether a walk of the External folder that began after the last gap of its scans has been remembered: so what is remembered
   * is as a walk of this server found it, with no time since then when the scans did not look. None has, from a start until the
   * first walk of each.
   */
  def isWalkedSinceGap(externalFolderId: String): Boolean =
    gapsAtLastWalk.getOrDefault(externalFolderId, -1L) >= gapsOf(externalFolderId)

  /** All that is remembered of the External folder's files */
  def of(externalFolderId: String): Iterable[ExternalFile] = txManager.asReadOnly(fileDao.memoryOf(externalFolderId).values)

  /**
   * Remembers what a walk found, or says why it is not: the External folder was removed meanwhile, or an edit moved it to another
   * directory. Which files are gone is worked out before the transaction, which on SQLite has the one write connection. Only a
   * scan adds a path, and this is the one scan of the directory, so the memory has none meanwhile that was not looked at here.
   */
  def remember(read: FolderRead, walked: Walked, walkStarted: Instant): Either[String, Remembered] =
    val gone = txManager.asReadOnly(fileDao.pathsOf(read.id)).filter(walked.isGone)
    def once = txManager.withTransaction(written(read, walked, gone, walkStarted))
    // Then the memory is one of now, and it is written in a transaction of its own
    once match
      case Left(CLOCK_SET_BACK) =>
        logger.info(s"The clock was set back since the last scan of ${read.named}, which is remembered as one of now")
        once
      case remembered => remembered

  /**
   * Records what a walk found, in the caller's transaction, and returns the files to read. A file of another size or modified
   * time than was remembered is a new one, unless it is an asset's original, which is then one that changed. One that the walk
   * vouches is gone (`Walked.isGone`, whose paths are `gone`) is stamped with when the first scan found it so, and one that is
   * there again no longer is. Where the walk cannot tell, it stays as it was. Nothing is forgotten here, and no asset is touched.
   * One that went before is stamped too where it may have been another file until now ([[maybeSeenUntilNow]]), or in a directory
   * that was closed until now, and every one that is gone where the scans had a gap since the last walk that was remembered began
   * ([[countAnew]]). The directories that the walk could not look into are remembered with since when ([[ClosedDirectory]]).
   *
   * A file is read when it is to be retried, or when it is not read yet and has rested: found as it is at least
   * `Const.ExternalFolder.REST` before `walkStarted`, so the two looks are that far apart however long the walks took. A
   * duplicate whose content no asset out of the Trash has any more is one not read yet again. A file still in the pipeline is not
   * read again.
   *
   * The External folder's row is locked first, as an edit writes it first, so the two take turns instead of each holding rows the
   * other waits on, and is written once, last, only while its path is the one walked. Otherwise nothing is remembered, and the
   * reason is returned. Each file is written once too: a second write of a row in one transaction share-locks every row its
   * foreign keys name, an asset that a removal or a purge holds among them, or the owner's account that a write of it holds
   * (**Lock order**). So a memory of a time to come, as where the clock was set back, is made one of now in a transaction of its
   * own, which then returns [[CLOCK_SET_BACK]] to have it all done again.
   */
  private def written(read: FolderRead, walked: Walked, gone: Set[String], walkStarted: Instant): Either[String, Remembered] =
    val id = read.id
    val now = Util.utcNow
    val locked = dao.lock(id) match
      case None => return Left(REMOVED)
      case Some(row) if row.path != read.externalFolder.path => return Left(PATH_CHANGED)
      case Some(row) => row

    val flying = inFlight.pathsIn(id)
    // Duplicates alone, of no asset: a later write of one of them here share-locks no row but the External folder's and the
    // Library's, which nothing else holds for a write of a key
    fileDao.rereadFreed(id): Unit
    val remembered = fileDao.memoryOf(id)
    if remembered.values.exists(_.isOfLater(now.toLocalDateTime)) then
      fileDao.clockWasSetBack(id, now): Unit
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
    // As they are now, on the volume they are on now, and as they were remembered
    val changed = files.changed.map {
      (file, known) => known.copy(sizeBytes = file.sizeBytes, modifiedAt = file.modifiedAt.toMillis, volume = file.volume)
    }
    val before = files.changed.map(_._2)

    val restedBy = walkStarted.minus(Const.ExternalFolder.REST)
    def hasRested(known: ExternalFile) = known.foundAt.map(Util.instantOf).forall(!_.isAfter(restedBy))
    val landed = files.same.filterNot((file, _) => flying.contains(file.relPath))
    val toRetry = landed.filter(_._2.state == ExternalFileState.Retry)
    val (rested, resting) = landed.filter(_._2.state == ExternalFileState.Seen).partition((_, known) => hasRested(known))
    // Until it is known what it has, and whether that is the picture its asset was made from
    val (toReadAgain, restingAgain) = landed
      .filter((_, known) => known.state == ExternalFileState.Changed && known.isSamePicture.isEmpty && !known.isGivenUp)
      .partition((_, known) => hasRested(known))
    val parked =
      landed.filter((_, known) => (known.isGivenUp || known.state == ExternalFileState.Parked) && known.content.isEmpty)
    def withAssets(some: List[(Found, ExternalFile)]) = some.map((file, known) => file -> known.assetId)
    val unrested = files.fresh.map(_ -> None) ::: withAssets(files.changed ::: resting ::: restingAgain)

    val isBack = files.same.filter(_._2.goneAt.isDefined).map(_._1.relPath).toSet
    // An original that is another file now may be so because another volume is there: it keeps the one its asset was made on
    // (`ExternalFileDao.changed` decides of one found changed)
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
    // Whether this is the first walk after a gap: a gap began after the last walk that was remembered began, or the server started
    // since. Then every file that is gone still, whether or not this walk can tell of it, counts as missed from now on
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
    // An original that was given up is left as it is. All that may come of it is that its asset goes to a file which has what it
    // had: one that is remembered to, or that is to be read yet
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

  /**
   * The paths of the originals `missing` that may have been another file until this scan: one of `others`, those that it found
   * gone now or other than they were, each as it was, which had the content, or was not read and had the size, or the path but
   * for case and accents. What the scans missed before that counts for nothing: the file may have been moved there, and have been
   * rewritten or be out of the directory for a moment since. Which of them are in doubt still is for [[Losses]].
   */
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

  // What a scan went past: what the walk did, and the originals that are not what their assets were made from and leave these as
  // they were, as they cannot be read ([[ExternalFile.isGivenUp]]), are copies of other assets' or are covered by something else
  // (`Walked.isCovered`)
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

  // What a scan went past in a directory that it could otherwise read, for the scan to write with the rest of the row, which it
  // has locked (`locked`): a change is logged once it is committed. No status reason: the External folder is available
  private def noted(read: FolderRead, locked: ExternalFolder, note: Option[String]): Option[String] =
    if locked.scanNote != note then
      val one = s"${read.named} at ${read.externalFolder.path}"
      txManager.afterCommit {
        note match
          case Some(text) => logger.warn(s"$one is not scanned whole: ${Util.printable(text, text.length * 6)}")
          case None => logger.info(s"$one is scanned whole again")
      }
    note

  /**
   * Remembers the checksum that the file was read to have, and of an asset's original that changed whether it is the picture of
   * the asset still (`ExternalFileDao.setRead`)
   */
  def wasRead(externalFolderId: String, file: Found, checksum: String, isSamePicture: Boolean = false): Unit =
    txManager.withTransaction {
      fileDao.setRead(externalFolderId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis, checksum, isSamePicture): Unit
    }

  /** The size of the content that each original's asset was made from: its file's, but for one that has changed */
  def contentSizes(files: Iterable[ExternalFile]): ExternalFile => Long =
    val changed = files.filter(_.state == ExternalFileState.Changed).flatMap(_.assetId).toSet
    val sizes = txManager.asReadOnly(app.DAO.asset.getSizes(changed))
    file => file.assetId.flatMap(sizes.get).getOrElse(file.sizeBytes)

  /** Which contents among those that rewritten originals have now are other assets' */
  def takenAmong(files: Iterable[ExternalFile]): Set[String] = holdersAmong(files).map(_.checksum).toSet

  /**
   * Those of them that the other asset is sure to go on having: its original is the store's, or a file that is there as the asset
   * was made from it. Any other may be given up by the asset before long, as where that file was rewritten too
   */
  def surelyTakenAmong(files: Iterable[ExternalFile]): Set[String] =
    val (external, kept) = holdersAmong(files).filter(_.isPipelineProcessed).partition(_.isExternal)
    val settled = txManager.asReadOnly(fileDao.asTheyWere(external.map(_.assetId).toSet))
    (kept ::: external.filter(holder => settled.contains(holder.assetId))).map(_.checksum).toSet

  // The assets of the Library that have a content which a rewritten original has now
  private def holdersAmong(files: Iterable[ExternalFile]): List[ContentHolder] =
    app.service.asset.liveWithContent(files.filter(_.isRewritten).flatMap(_.newChecksum).toSet)
