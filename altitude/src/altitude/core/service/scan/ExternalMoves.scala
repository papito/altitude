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
  private val MOVES_AT_ONCE = 500

  private case class MayBeOriginals(
      ahead: List[(Found, Option[String])],
      atOnce: List[(Found, Option[String])],
      contents: Set[String])

class ExternalMoves(app: Altitude, memory: ExternalMemory, inFlight: FilesInFlight, refreshes: ExternalRefreshes):
  import ExternalMoves.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val fileDao: ExternalFileDao = app.DAO.externalFile

  private val notFollowed = ConcurrentHashMap[String, String]()

  def forget(assetIds: Iterable[String]): Unit = assetIds.foreach(notFollowed.remove(_))

  def follow(run: ExternalRun)(using ExecutionContext): Future[List[Found]] =
    if run.found.isQuiet then Future.successful(run.found.due)
    else
      val library = TaskScope.Library(run.scan.repository.persistedId)
      val checking = TaskOf(TaskClass.ExternalFolder, TaskPhase.Checking, library, Some(run.read.name))
      app.service.progress.trackAsync(checking) {
        task =>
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
            moves <- Future(run.scan.asOwner(if run.goesOnReading then movesOf(run) else Nil))
            _ <- run.scan.oneByOne(moves)(write(run, _))
            left <- Future(run.scan.asOwner(leftToImport(run)))
          yield left
      }

  def followKnown(run: ExternalRun): Unit = run.scan.asOwner(movesOf(run).foreach(write(run, _)))

  private def mayBeOriginals(run: ExternalRun): MayBeOriginals = txManager.asReadOnly {
    val files = memory.of(run.read.id)
    val vacant = files.filter(file => file.isOriginal && (file.goneAt.isDefined || file.state == ExternalFileState.Changed))
    val gone = vacant.filter(_.goneAt.isDefined)
    val sizeOf = memory.contentSizes(vacant)
    def sizesOf(files: Iterable[ExternalFile]) = files.flatMap(file => Set(sizeOf(file), file.sizeBytes)).toSet
    val (sizes, sizesOfGone) = (sizesOf(vacant), sizesOf(gone))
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

  private def leftToImport(run: ExternalRun): List[Found] =
    val (originals, taken) = txManager.asReadOnly {
      val originals = memory.of(run.read.id).filter(_.isOriginal)
      (originals, memory.takenAmong(originals))
    }
    val places = originals.map(_.relPath).toSet
    run.awaited = originals.filter(file => file.isRewritten && !file.isGivenUp).flatMap(_.newChecksum).toSet -- taken
    val left = run.found.due.filterNot(file => places.contains(file.relPath))
    run.expectedFiles.set(left.size)
    left

  private def readAhead(run: ExternalRun, file: Found, assetId: Option[String]): Unit =
    read(run, file)(described => assetId.exists(isSamePictureAs(_, described)))(notReadAhead(run, file, _))

  private def notReadAhead(run: ExternalRun, file: Found, failure: Throwable): Unit =
    logger.debug(s"${file.logged} of External folder [${run.read.id}] cannot be read: ${Util.printable(failure)}")

  private def readAtOnce(run: ExternalRun, file: Found, assetId: Option[String], contents: Set[String]): Unit =
    read(run, file, isWanted = described => contents.contains(described.asset.checksum))(
      described => assetId.exists(isSamePictureAs(_, described)))(notReadAhead(run, file, _))

  private def readAgain(run: ExternalRun, file: Found, assetId: String): Unit =
    read(run, file)(isSamePictureAs(assetId, _)) {
      failure => refreshes.failed(sourceOf(run.externalFolder, file, file.path), assetId, DropCause.of(failure))
    }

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

  private def movesOf(run: ExternalRun): List[List[Relocation]] =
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

  private def write(run: ExternalRun, relocations: List[Relocation]): Unit =
    val mirrored = run.mirrored
    def written(some: List[Relocation]): Unit =
      val moves = some.flatMap(_.moves)
      val isWritten = txManager.withTransaction {
        app.service.folder.lockTree()
        val isStillOurs = run.goesOn
        if isStillOurs then
          app.service.externalAsset
            .placeExternalAssets(run.externalFolder, moves.map(move => move.assetId -> move.to).toMap, mirrored)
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
        for move <- relocations.flatMap(_.moves) if notFollowed.put(move.assetId, move.to) != move.to do
          logger.warn(
            s"Asset [${move.assetId}] cannot go with its file in External folder [${run.read.id}] from " +
              s"${DirectoryWalk.logged(move.from)} to ${DirectoryWalk.logged(move.to)}: ${Util.printable(failure)}")
