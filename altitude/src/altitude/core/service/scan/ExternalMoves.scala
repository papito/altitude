package altitude.core.service.scan

import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.dao.ExternalFileDao
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.pipeline.DropCause
import altitude.core.service.ExternalOriginals.sourceOf
import altitude.core.service.TaskOf
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object ExternalMoves:
  // How many moves are written at once, so that those of a large tree do not hold the folder tree's turn until the last. To
  // follow 3,000 small files whose top directory was renamed, reading each, takes 1.5 s on SQLite and 5 s on PostgreSQL
  private val MOVES_AT_ONCE = 500

  // Which files may be an original that is gone or changed, each with the ID of the asset that it is the original of by now: those
  // to read before any is imported, and those to read though they have not rested, of which only one of the `contents` counts
  private case class MayBeOriginals(
      ahead: List[(Found, Option[String])],
      atOnce: List[(Found, Option[String])],
      contents: Set[String])

/**
 * Has the assets of an External folder go with their originals that were moved or renamed in the directory, as a scan finds them:
 * it reads the files that may be one, and `Relocation` tells which is. Nothing is derived anew, and the moves are in no Import.
 */
class ExternalMoves(app: Altitude, memory: ExternalMemory, inFlight: FilesInFlight, refreshes: ExternalRefreshes):
  import ExternalMoves.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val fileDao: ExternalFileDao = app.DAO.externalFile

  // Where assets could not go that have their file there ([[write]]), by the asset, as that was logged
  private val notFollowed = ConcurrentHashMap[String, String]()

  /** Forgets what was logged of assets that are removed */
  def forget(assetIds: Iterable[String]): Unit = assetIds.foreach(notFollowed.remove(_))

  /**
   * Has the assets follow their files, and answers the files that are left to import.
   *
   * A file that may be an original which is gone, since it has its size, is read for its checksum first, also where it is out of
   * attempts and was never read, be it another asset's original: the server may be let read it by now. So is each original that
   * changed, as it may have the content of another one now; one that still has its own content is as it was. Then `Relocation`
   * tells which file is which asset's, from all that is remembered of the directory, so that a file which an earlier scan took
   * for a copy counts too.
   *
   * A file that was not there at the last scan, or was another, has not rested, and what it has may be half of a file. But by the
   * next scan a program may have rewritten it, and then nothing tells any more that it was moved. So it is read at once where it
   * may be an original ([[readAtOnce]]): by the size and the modified time, which a move leaves, or for a new file by the size of
   * one that is gone, as a copy has.
   *
   * Unless the scan is quiet, the reads show as a Background task, whatever started the scan (**A scan**, `docs/progress.md`).
   */
  def follow(run: ExternalRun)(using ExecutionContext): Future[List[Found]] =
    if run.found.isQuiet then Future.successful(run.found.due)
    else
      val library = TaskScope.Library(run.scan.repository.persistedId)
      val checking = TaskOf(TaskClass.ExternalFolder, TaskPhase.Checking, library, Some(run.read.name))
      app.service.progress.trackAsync(checking) {
        task =>
          // Files that are unreadable or passed over count too, or the task would not reach its total
          def oneByOne[A](files: List[A])(read: A => Unit): Future[Unit] =
            run.scan.oneByOne(files) {
              file =>
                read(file)
                task.advance()
            }

          task.expect(run.found.changed.size)
          for
            _ <- oneByOne(run.found.changed)(readAgain(run, _, _))
            files <- Future(run.scan.asOwner(mayBeOriginals(run)))
            _ = task.expect(files.ahead.size + files.atOnce.size)
            _ <- oneByOne(files.ahead)(readAhead(run, _, _))
            _ <- oneByOne(files.atOnce)(readAtOnce(run, _, _, files.contents))
            // Not where the reads above were passed over: the next scan tells better
            moves <- Future(run.scan.asOwner(if run.goesOnReading then movesOf(run) else Nil))
            _ <- run.scan.oneByOne(moves)(write(run, _))
            left <- Future(run.scan.asOwner(leftToImport(run)))
          yield left
      }

  /** Has the assets follow the files whose content is known by now, on the caller's thread */
  def followKnown(run: ExternalRun): Unit = run.scan.asOwner(movesOf(run).foreach(write(run, _)))

  private def mayBeOriginals(run: ExternalRun): MayBeOriginals = txManager.asReadOnly {
    val files = memory.of(run.read.id)
    val vacant = files.filter(file => file.isOriginal && (file.goneAt.isDefined || file.state == ExternalFileState.Changed))
    val gone = vacant.filter(_.goneAt.isDefined)
    val sizeOf = memory.contentSizes(vacant)
    def sizesOf(files: Iterable[ExternalFile]) = files.flatMap(file => Set(sizeOf(file), file.sizeBytes)).toSet
    val (sizes, sizesOfGone) = (sizesOf(vacant), sizesOf(gone))
    // Not again what a scan that was stopped has read, since a tree that was renamed may take hours
    val read = files.filter(file => file.state == ExternalFileState.Seen && file.checksum.isDefined).map(_.relPath).toSet
    def isUnread(file: Found, assetId: Option[String]) = !read.contains(file.relPath)

    val ahead = run.found.due.filter(file => sizes.contains(file.sizeBytes)).map(_ -> None) :::
      run.found.parked.filter((file, _) => sizesOfGone.contains(file.sizeBytes))
    val atOnce = run.found.unrested.filter {
      (file, assetId) =>
        run.found.vacated.contains((file.sizeBytes, file.modifiedAt.toMillis)) ||
        assetId.isEmpty && sizesOfGone.contains(file.sizeBytes)
    }
    MayBeOriginals(
      ahead.filter(isUnread),
      atOnce.filter(isUnread),
      contents = (vacant.flatMap(_.checksum) ++ gone.flatMap(_.newChecksum)).toSet)
  }

  // The due files that are no asset's original, now that the assets have followed theirs
  private def leftToImport(run: ExternalRun): List[Found] =
    val (originals, taken) = txManager.asReadOnly {
      val originals = memory.of(run.read.id).filter(_.isOriginal)
      (originals, memory.takenAmong(originals))
    }
    val places = originals.map(_.relPath).toSet
    // One whose content is another asset's does not get it, so a new file of that content is a duplicate like any
    run.awaited = originals.filter(file => file.isRewritten && !file.isGivenUp).flatMap(_.newChecksum).toSet -- taken
    val left = run.found.due.filterNot(file => places.contains(file.relPath))
    run.expectedFiles.set(left.size)
    left

  /**
   * Reads a file before any is handed to the pipeline, a new one or the original of the asset `assetId` that changed, and
   * remembers its checksum. One that changed or went since the walk is left for a later scan, and so is one that cannot be read:
   * the scan says so in the Import of a file that is to be imported.
   */
  private def readAhead(run: ExternalRun, file: Found, assetId: Option[String]): Unit =
    read(run, file)(described => assetId.exists(isSamePictureAs(_, described)))(notReadAhead(run, file, _))

  private def notReadAhead(run: ExternalRun, file: Found, failure: Throwable): Unit =
    logger.debug(s"${file.logged} of External folder [${run.read.id}] cannot be read: ${Util.printable(failure)}")

  /**
   * [[readAhead]] of a file that has not rested, a new one or the original of the asset `assetId` that changed. Only where it has
   * one of the `contents` is that remembered, as the content is whole then. Otherwise it may be one that is being written, and is
   * read again once it has rested. So nothing is made of a failure either.
   */
  private def readAtOnce(run: ExternalRun, file: Found, assetId: Option[String], contents: Set[String]): Unit =
    read(run, file, isWanted = described => contents.contains(described.asset.checksum))(
      described => assetId.exists(isSamePictureAs(_, described)))(notReadAhead(run, file, _))

  /**
   * [[readAhead]] of an asset's original that changed: whether it has the picture that its asset was made from is remembered too,
   * for which the file is decoded once. A failure is an attempt, as there is no Import to tell it.
   *
   * A JPEG of 24 megapixels on a local SSD takes 5 ms to read and 0.15 s to decode, so 100,000 such photos that were tagged take
   * about four hours before the first of them is refreshed. The answer is remembered, and a stop loses only the file under way.
   */
  private def readAgain(run: ExternalRun, file: Found, assetId: String): Unit =
    read(run, file)(isSamePictureAs(assetId, _)) {
      failure => refreshes.failed(sourceOf(run.externalFolder, file, file.path), assetId, DropCause.of(failure))
    }

  // Whether the file has the picture that the asset was made from
  private def isSamePictureAs(assetId: String, described: AssetWithData): Boolean =
    val asset: Asset = app.service.asset.getById(assetId)
    asset.checksum == described.asset.checksum || app.service.asset.hasPictureOf(asset, described)

  private def read(run: ExternalRun, file: Found, isWanted: AssetWithData => Boolean = _ => true)(
      isSamePicture: AssetWithData => Boolean)(failed: Throwable => Unit): Unit =
    if run.goesOnReading && file.isAsFound then
      try
        run.reading(file) {
          val described = run.readSurely(file)
          if isWanted(described) then
            val isSame = isSamePicture(described)
            if file.isAsFound then
              memory.wasRead(run.read.id, file, described.asset.checksum, isSame)
              run.keep(file, described)
        }
      catch case NonFatal(failure) => if file.isAsFound then failed(failure)

  // The moves to write, each group of them in one transaction
  private def movesOf(run: ExternalRun): List[List[Relocation]] =
    // What the pipeline has is still to be settled: it is followed by the next scan
    val flying = inFlight.pathsIn(run.read.id)
    val goneBy = Util.utcClockOf(run.walkStarted.minusSeconds(Const.ExternalFolder.GONE_REST_SECONDS))
    txManager
      .asReadOnly {
        val files = memory.of(run.read.id)
        val taken = memory.surelyTakenAmong(files)
        Relocation.of(
          files,
          isGone = file => run.walked.isGone(file.relPath),
          isThere = file => run.foundAt.get(file.relPath).exists(_.isAs(file)) && !flying.contains(file.relPath),
          isSure = _.goneAt.exists(!_.isAfter(goneBy)),
          sizeOf = memory.contentSizes(files),
          now = Util.utcNow.toLocalDateTime,
          isCopy = _.newChecksum.exists(taken.contains)
        )
      }
      .grouped(MOVES_AT_ONCE)
      .toList

  /**
   * Writes the moves in one transaction, and each in one of its own where they fail, so that one which cannot be made, as where a
   * directory has a name that no folder can have, does not keep the others back. That asset stays where it was, and is not
   * removed while the file is there ([[Losses]]).
   */
  private def write(run: ExternalRun, relocations: List[Relocation]): Unit =
    // Worked out before the transaction, which holds the tree's turn
    val mirrored = run.mirrored
    def written(some: List[Relocation]): Unit =
      val moves = some.flatMap(_.moves)
      val isWritten = txManager.withTransaction {
        app.service.folder.lockTree()
        val isStillOurs = run.goesOn
        if isStillOurs then
          app.service.externalAsset
            .placeExternalAssets(run.externalFolder, moves.map(move => move.assetId -> move.to).toMap, mirrored)
          // An asset has one file at most, so the one that it no longer has goes first
          fileDao.forget(some.flatMap(_.forgotten).map(_.persistedId).toSet): Unit
          fileDao.relink(some.flatMap(_.files))
        isStillOurs
      }
      if isWritten then
        forget(moves.map(_.assetId))
        moves.foreach {
          move =>
            logger.debug(
              s"Asset [${move.assetId}] went with its file in External folder [${run.read.id}]: " +
                s"${DirectoryWalk.logged(move.from)} is ${DirectoryWalk.logged(move.to)} now")
        }

    try written(relocations)
    catch
      case NonFatal(failure) if relocations.size > 1 =>
        logger.debug(
          s"${relocations.size} relocations in External folder [${run.read.id}] failed together, so each is written alone: " +
            Util.printable(failure))
        relocations.foreach(one => write(run, List(one)))
      case NonFatal(failure) =>
        // Every scan tries again, and one line is enough for that
        for move <- relocations.flatMap(_.moves) if notFollowed.put(move.assetId, move.to) != move.to do
          logger.warn(
            s"Asset [${move.assetId}] cannot go with its file in External folder [${run.read.id}] from " +
              s"${DirectoryWalk.logged(move.from)} to ${DirectoryWalk.logged(move.to)}: ${Util.printable(failure)}")
