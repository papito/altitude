package altitude.core.service.scan

import java.io.IOException
import java.nio.file.NoSuchFileException
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ExternalFolderClosedException
import altitude.core.FileChangedException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.dao.ExternalFileDao
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFileState
import altitude.core.models.ImportOrigin
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.DropCause.Kind
import altitude.core.service.ExternalOriginals
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ScanRun.Taken
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

class ExternalScan(
    app: Altitude,
    rounds: ScanRounds,
    runs: ExternalRuns,
    memory: ExternalMemory,
    moves: ExternalMoves,
    removals: ExternalRemovals,
    refreshes: ExternalRefreshes,
    returns: ExternalReturns,
    inFlight: FilesInFlight,
    watchers: ExternalWatchers,
    threads: => ExecutionContext):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  private given ExecutionContext = threads

  /**
   * Scans an External folder in the context Library. The future covers the scan through refresh queue handoff. Imports and
   * refreshes settle independently in their queues. `whereOneRuns` runs when the scan cannot start. The walk of a scan that
   * somebody asked for (`isAskedFor`), never a round's, shows as a Background task (**A scan**, `docs/progress.md`).
   */
  def scan(
      id: String,
      pipeline: ImportPipelineService = app.service.importPipeline,
      whereOneRuns: => Unit = (),
      isAskedFor: Boolean = false): Future[ScanResult] =
    val repository = RequestContext.getRepository
    val started = rounds.scan(id) {
      Future(runs.begin(repository, id, pipeline, isAskedFor)).flatMap {
        case Left(result) =>
          result match
            case _: ScanResult.Blocked => watchers.drop(id)
            case _ =>
          Future.successful(result)
        case Right(run) =>
          watchers.follow(run)
          for
            files <- moves.follow(run)
            _ <- Future(run.scan.asOwner(app.service.editRender.enqueueWaiting(id)))
            result <- run.scan.offerAll(files)(take(run, _))(refused = importFileId => inFlight.remove(importFileId): Unit)
            _ = returns.tell(run)
            rewritten <- Future(run.scan.asOwner(removals.conclude(run)))
            _ <- refreshes.offerAll(run, rewritten)
          yield
            watchers.costs(run)
            result
      }
    }

    started match
      case Some(result) => result.andThen { case Failure(e) => logger.error(s"The scan of External folder [$id] failed", e) }
      case None =>
        whereOneRuns
        Future.successful(ScanResult.NotStarted)

  /**
   * A file that changed since the walk waits for another scan, and so does one that cannot be compared with a stored Preview. An
   * unreadable file that still matches the walk uses an attempt. A name that cannot be represented as text is final because a
   * retry will resolve the same unusable path.
   */
  private def take(run: ExternalRun, file: Found): Taken =
    if !run.goesOnReading then Taken.Stop
    else if !file.isAsFound then Taken.Skipped
    else
      val described =
        try Right(run.reading(file)(run.take(file)))
        catch case NonFatal(failure) => Left(failure)

      described.flatMap(whoseFile(run, file, _)) match
        case _ if !file.isAsFound =>
          logger.debug(s"${file.logged} changed or went while it was read: left for a later scan")
          Taken.Skipped
        // Importing first would claim the content and prevent the existing asset from refreshing to it.
        case Right((dataAsset, _)) if run.awaited.contains(dataAsset.asset.checksum) =>
          run.expectedFiles.decrementAndGet(): Unit
          Taken.Skipped
        case Right((dataAsset, Some(found))) => returnedOrOffered(run, file, dataAsset, found)
        case Right((dataAsset, None)) => offered(run, file, dataAsset)
        case Left(_: NoSuchFileException) if DirectoryWalk.readsAsNoText(file.relPath) =>
          unread(run, file, Const.ExternalFolder.UNREADABLE_NAME)(
            fileDao.setState(_, _, _, _, ExternalFileState.Final, checksum = None))
        // The store's fault. An import would claim the content of an asset that may be the file's
        case Left(failure: StorageException) =>
          logger.warn(
            s"${file.logged} of External folder [${run.read.id}] is left for a later scan, as it cannot be compared with a " +
              s"Recoverable asset: ${Util.printable(failure)}")
          Taken.Skipped
        case Left(failure) =>
          logger.warn(s"Cannot read ${file.logged} of External folder [${run.read.id}]: ${Util.printable(failure)}")
          unread(run, file, Const.ExternalFolder.UNREADABLE_FILE)(fileDao.failed(_, _, _, _, Const.ExternalFolder.MAX_ATTEMPTS))

  // A decoding failure counts as a file failure. Database errors propagate without using a file attempt.
  private def whoseFile(
      run: ExternalRun,
      file: Found,
      dataAsset: AssetWithData): Either[Throwable, (AssetWithData, Option[ExternalReturns.Match])] =
    if run.awaited.contains(dataAsset.asset.checksum) then Right(dataAsset -> None)
    else
      try Right(dataAsset -> run.reading(file)(run.recoverable.find(dataAsset)))
      catch case unreadable @ (_: IOException | _: StorageException) => Left(unreadable)

  /** If a return fails, leave the file for a later scan. Importing it now would claim the Recoverable asset's content. */
  private def returnedOrOffered(run: ExternalRun, file: Found, described: AssetWithData, found: ExternalReturns.Match): Taken =
    val outcome =
      try Right(returns.take(run, file, described, found))
      catch case NonFatal(failure) => Left(failure)

    outcome match
      case Right(ExternalReturns.Outcome.Returned(_, _)) =>
        run.expectedFiles.decrementAndGet(): Unit
        Taken.Skipped
      case Right(ExternalReturns.Outcome.NotReturned(_)) => offered(run, file, described)
      case Left(_: ExternalFolderClosedException) => Taken.Stop
      case Left(_: FileChangedException) =>
        logger.debug(s"${file.logged} changed or went while it was read: left for a later scan")
        Taken.Skipped
      case Left(failure) =>
        logger.warn(
          s"No Recoverable asset of External folder [${run.read.id}] comes back with ${file.logged} for now: " +
            Util.printable(failure))
        Taken.Skipped

  // Remember the checksum before queueing so the same scan can distinguish this file from a missing original.
  private def offered(run: ExternalRun, file: Found, described: AssetWithData): Taken =
    try
      val anImport = run.scan.importOfScan
      val importFile = txManager.withTransaction {
        memory.wasRead(run.read.id, file, described.asset.checksum)
        app.service.imports.addFile(anImport.persistedId, file.relPath, file.sizeBytes)
      }
      val dataAsset = ExternalOriginals.toImport(run.externalFolder, file, described, importFile.persistedId)
      dataAsset.external.foreach(inFlight.put(importFile.persistedId, _))
      Taken.Described(dataAsset, importFile.persistedId)
    catch case _: ExternalFolderClosedException => Taken.Stop

  // Write the External file before the Import to match import completion (**Lock order** in `docs/concurrency.md`).
  private def unread(run: ExternalRun, file: Found, reason: String)(remember: (String, String, Long, Long) => Int): Taken =
    try
      run.scan.importOfScan: Unit
      txManager.withTransaction {
        remember(run.read.id, file.relPath, file.sizeBytes, file.modifiedAt.toMillis): Unit
        run.scan.failUnread(file, reason)
      }
      Taken.Skipped
    catch case _: ExternalFolderClosedException => Taken.Stop

  /** The pipeline calls this after the import or drop has committed. A successful import already linked the original. */
  def settled(origin: ImportOrigin, asset: Asset, cause: Option[DropCause]): Unit =
    // Keep the file in flight until its outcome is recorded so another scan cannot offer it twice.
    try
      for
        file <- origin.external
        failure <- cause
      do settle(file, asset, failure)
    finally inFlight.remove(origin.importFileId): Unit

  private def settle(file: ImportOrigin.Source.External, asset: Asset, cause: DropCause): Unit =
    def read(state: ExternalFileState): Unit =
      fileDao.setState(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        state,
        Some(asset.checksum)): Unit

    txManager.withTransaction {
      cause.kind match
        // An unfinished duplicate may still fail, so only a completed import can stand in for the file.
        case Kind.Duplicate =>
          if app.service.asset.getByChecksum(asset.checksum).exists(_.isPipelineProcessed) then read(ExternalFileState.Duplicate)
        case Kind.Unsupported | Kind.Undecodable => read(ExternalFileState.Final)
        case Kind.NoFaultOfFile =>
          logger.debug(
            s"${DirectoryWalk.logged(file.relPath)} of External folder [${file.externalFolderId}] is left for a later scan: " +
              Util.printable(cause.failure))
        case Kind.ExternalInTheWay | Kind.FaultOfFile =>
          fileDao.failed(
            file.externalFolderId,
            file.relPath,
            file.sizeBytes,
            file.modifiedAt.toMillis,
            Const.ExternalFolder.MAX_ATTEMPTS): Unit
    }
