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
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FileChangedException
import altitude.core.ImageException
import altitude.core.RequestContext
import altitude.core.UnsupportedMediaTypeException
import altitude.core.VideoException
import altitude.core.dao.ExternalFileDao
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFileState
import altitude.core.models.ImportOrigin
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ExternalOriginals
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ScanRun.Taken
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

/**
 * The scan of an External folder, from its walk to the last file handed over. It imports what is new itself: a file that a scan
 * found the same a rest before is read where it is and offered to the import queue as a file of the scan's Import, unless a
 * Recoverable asset comes back with it ([[ExternalReturns]]). The completion makes it its asset's original, and the pipeline's
 * last stage tells what became of any other ([[settled]]). What became of the files that the External folder had is for the
 * others it is made of, each in its turn ([[scan]]). It runs on `threads`.
 */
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
   * Scans an External folder of the context repository, one scan of it at a time. The future completes once the last file is
   * handed to the import queue; the scan's Import, which the first file it hands over opens, closes when the last of them
   * settles.
   *
   * One that is paused, whose owner is no active Admin (which pauses it), or whose directory is unavailable is not scanned, and
   * what is remembered of its files is untouched, and so are its assets; why it is unavailable is stored as its status reason.
   *
   * An asset whose original was moved is put where that is now before any file is handed over ([[ExternalMoves.follow]]), and the
   * Edits that wait for an original are rendered where it is there. A Recoverable asset comes back with a file as that is read,
   * before it would be handed over. What is gone is judged once the last file is handed over ([[ExternalRemovals.conclude]]), so
   * after every file was read that could be it. The assets whose originals were rewritten are handed to the refresh queue last,
   * as the judgment says which ([[ExternalRefreshes.offerAll]]).
   *
   * Its directory is watched for changes from the walk on ([[ExternalWatchers]]), and no more where the scan could not walk it.
   *
   * Where a scan of it runs already, this one does not start, and `whereOneRuns` is done.
   */
  def scan(
      id: String,
      pipeline: ImportPipelineService = app.service.importPipeline,
      whereOneRuns: => Unit = ()): Future[ScanResult] =
    val repository = RequestContext.getRepository
    val started = rounds.scan(id) {
      Future(runs.begin(repository, id, pipeline)).flatMap {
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
   * Describes one file where it is, as the External folder's owner, and adds it to the scan's Import, unless it is the file of a
   * Recoverable asset of the External folder, which then comes back with it ([[ExternalReturns]]). The scan ends if the server is
   * stopping or the External folder changed since the scan read it. A file that is gone or changed since the walk, or while it
   * was read, is left for a later scan: so every file is when the directory goes away under the scan. One that is there and
   * cannot be read, or decoded for the picture that a Recoverable asset may have, fails in the Import and counts as an attempt,
   * also where it is not found for a moment, as on a share that reconnects. One that is not found as its name is no text fails
   * for good, since nothing would find it by that later either.
   */
  private def take(run: ExternalRun, file: Found): Taken =
    if !run.goesOn then Taken.Stop
    else if !file.isAsFound then Taken.Skipped
    else
      val described =
        try Right(run.reading(file)(run.take(file)))
        catch case NonFatal(failure) => Left(failure)

      described.flatMap(whoseFile(run, file, _)) match
        case _ if !file.isAsFound =>
          logger.debug(s"${file.logged} changed or went while it was read: left for a later scan")
          Taken.Skipped
        // An asset is about to be refreshed to this content. Were it imported first, that asset would be a copy of a new one, and
        // stay as it was for good
        case Right((dataAsset, _)) if run.awaited.contains(dataAsset.asset.checksum) =>
          run.expectedFiles.decrementAndGet(): Unit
          Taken.Skipped
        case Right((dataAsset, Some(found))) => returnedOrOffered(run, file, dataAsset, found)
        case Right((dataAsset, None)) => offered(run, file, dataAsset)
        case Left(_: NoSuchFileException) if DirectoryWalk.readsAsNoText(file.relPath) =>
          unread(run, file, Const.ExternalFolder.UNREADABLE_NAME)(
            fileDao.setState(_, _, _, _, ExternalFileState.Final, checksum = None))
        case Left(failure) =>
          logger.warn(s"Cannot read ${file.logged} of External folder [${run.read.id}]: ${Util.printable(failure)}")
          unread(run, file, Const.ExternalFolder.UNREADABLE_FILE)(fileDao.failed(_, _, _, _, Const.ExternalFolder.MAX_ATTEMPTS))

  // The described file, with the Recoverable asset whose file it is, if any: none where an asset is to be refreshed to its content,
  // which no other can take. A file that cannot be decoded for the picture is one that cannot be read, and that alone: a failure of
  // the database is no fault of the file's
  private def whoseFile(
      run: ExternalRun,
      file: Found,
      dataAsset: AssetWithData): Either[Throwable, (AssetWithData, Option[ExternalReturns.Match])] =
    if run.awaited.contains(dataAsset.asset.checksum) then Right(dataAsset -> None)
    else
      try Right(dataAsset -> run.reading(file)(run.recoverable.find(dataAsset)))
      catch case unreadable: IOException => Left(unreadable)

  /**
   * Has the Recoverable asset that the file may be the file of come back with it, and offers the file to the import where none
   * does. Where the return fails otherwise, nothing is imported in its place, which would take the asset's content for good: the
   * next scan reads the file again.
   */
  private def returnedOrOffered(run: ExternalRun, file: Found, described: AssetWithData, found: ExternalReturns.Match): Taken =
    val outcome =
      try Right(returns.take(run, file, described, found))
      catch case NonFatal(failure) => Left(failure)

    outcome match
      case Right(ExternalReturns.Outcome.Returned(_, _)) =>
        run.expectedFiles.decrementAndGet(): Unit
        Taken.Skipped
      case Right(ExternalReturns.Outcome.NotReturned(_)) => offered(run, file, described)
      // It was paused or removed, or led to another directory, since the scan read it
      case Left(_: ExternalFolderClosedException) => Taken.Stop
      case Left(_: FileChangedException) =>
        logger.debug(s"${file.logged} changed or went while it was read: left for a later scan")
        Taken.Skipped
      case Left(failure) =>
        logger.warn(
          s"No Recoverable asset of External folder [${run.read.id}] comes back with ${file.logged} for now: " +
            Util.printable(failure))
        Taken.Skipped

  // Adds a described file to the scan's Import, for the pipeline. Its checksum is remembered at once, so that a file that is gone
  // need not wait for the pipeline to tell that this one is another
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
    // It was paused or removed since it was last asked, so its Import is not opened
    catch case _: ExternalFolderClosedException => Taken.Stop

  // Records a file that never gets to the pipeline as failed in the scan's Import, and what the memory keeps of it: `remember`
  // takes the External folder's ID, the file's path, size and modified time, as the writes of `ExternalFileDao` do. The file is
  // written before the Import, as the completion of another writes them (**Lock order** in `docs/concurrency.md`)
  private def unread(run: ExternalRun, file: Found, reason: String)(remember: (String, String, Long, Long) => Int): Taken =
    try
      run.scan.importOfScan: Unit
      txManager.withTransaction {
        remember(run.read.id, file.relPath, file.sizeBytes, file.modifiedAt.toMillis): Unit
        run.scan.failUnread(file, reason)
      }
      Taken.Skipped
    catch case _: ExternalFolderClosedException => Taken.Stop

  /**
   * Records what became of a file of an External folder, called by the pipeline's last working stage once its import or drop has
   * committed (`cause` is why it was dropped). An imported one is its asset's original already
   * (`ExternalOriginals.linkOriginal`). A duplicate of a completed asset is one until no asset has its content; a file that can
   * never import is final until it changes; any other failure is an attempt, parked at `Const.ExternalFolder.MAX_ATTEMPTS`. What
   * is no fault of the file's ([[ExternalRefreshes.isNoFaultOfFile]]), or is the app's own store's or database's
   * (`PipelineUtils.isStoreFailing`), leaves it as it was, for a later scan to read with no attempt counted.
   */
  def settled(origin: ImportOrigin, asset: Asset, cause: Option[Throwable]): Unit =
    // The file is in the pipeline until all of this is done
    try
      for
        file <- origin.external
        failure <- cause
      do settle(file, asset, failure)
    finally inFlight.remove(origin.importFileId): Unit

  private def settle(file: ImportOrigin.Source.External, asset: Asset, cause: Throwable): Unit =
    def read(state: ExternalFileState): Unit =
      fileDao.setState(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        state,
        Some(asset.checksum)): Unit

    txManager.withTransaction {
      cause match
        // Only a copy whose own import is complete stands for the file: one still in the pipeline may yet fail
        case _: DuplicateException =>
          if app.service.asset.getByChecksum(asset.checksum).exists(_.isPipelineProcessed) then read(ExternalFileState.Duplicate)
        case _: UnsupportedMediaTypeException | _: ImageException | _: VideoException => read(ExternalFileState.Final)
        case _ if ExternalRefreshes.isNoFaultOfFile(cause) || PipelineUtils.isStoreFailing(cause) =>
          logger.debug(
            s"${DirectoryWalk.logged(file.relPath)} of External folder [${file.externalFolderId}] is left for a later scan: " +
              Util.printable(cause))
        case _ =>
          fileDao.failed(
            file.externalFolderId,
            file.relPath,
            file.sizeBytes,
            file.modifiedAt.toMillis,
            Const.ExternalFolder.MAX_ATTEMPTS): Unit
    }
