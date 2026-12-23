package altitude.core.service.scan

import java.io.IOException
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FieldConst
import altitude.core.FileChangedException
import altitude.core.ImageException
import altitude.core.ImporterUnavailableException
import altitude.core.SceneEmbedderClosedException
import altitude.core.UnreadableFileException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.VideoException
import altitude.core.models.Asset
import altitude.core.models.AssetRefresh
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFile
import altitude.core.models.ImportOrigin
import altitude.core.models.TaskScope
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ExternalOriginals.sourceOf
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.util.Query
import altitude.core.util.Util

object ExternalRefreshes:
  /**
   * Whether a file of an External folder was dropped for no fault of its own: the External folder was paused, removed or led to
   * another directory, its owner can import no more, the file changed or went, or the server is stopping
   */
  def isNoFaultOfFile(cause: Throwable): Boolean = cause match
    case _: ExternalFolderClosedException | _: ImporterUnavailableException | _: FileChangedException |
        _: SceneEmbedderClosedException =>
      true
    case _ => false

/**
 * Hands the assets of External folders whose originals were rewritten to the refresh queue, and records what came of each. One
 * that is refreshed is recorded by its completion (`LibraryService.completeRefresh`), so what is left to count are the failures.
 */
class ExternalRefreshes(app: Altitude, inFlight: FilesInFlight):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Offers the originals to the refresh queue, one after another, each once there is room in it, which is waited for with no
   * thread held. They are in no Import. It ends at the first that the queue refuses, as it is closed or down then.
   *
   * They all join the External folder's refresh, a Background task, before the first is offered (**A refresh**,
   * `docs/progress.md`). One that is passed over counts as done. If the queue refuses one or this fails, that one and those after
   * it are taken off the task.
   */
  def offerAll(run: ExternalRun, files: List[ExternalFile])(using ExecutionContext): Future[Unit] =
    if files.nonEmpty then logger.info(s"Refreshing ${files.size} assets of ${run.read.named}, whose files were rewritten")
    val tally = app.service.refreshPipeline.tally
    val library = TaskScope.Library(run.scan.repository.persistedId)
    tally.taken(run.read.id, library, Some(run.read.name), files.size)

    def next(remaining: List[ExternalFile]): Future[Unit] =
      remaining match
        case Nil => Future.unit
        case file :: rest =>
          Future(run.scan.asOwner(toRefresh(run, file))).transformWith {
            case Success(None) =>
              tally.settled(run.read.id)
              next(rest)
            case Success(Some(dataAsset)) =>
              app.service.refreshPipeline.addToQueue((dataAsset, run.scan.context)).transformWith {
                case Success(_) => next(rest)
                case Failure(_) =>
                  inFlight.remove(dataAsset.asset.persistedId): Unit
                  tally.lost(run.read.id, remaining.size)
                  Future.unit
              }
            case Failure(failure) =>
              tally.lost(run.read.id, remaining.size)
              Future.failed(failure)
          }
    next(files)

  /**
   * The asset of an original that was rewritten as the refresh queue takes it, with the file as it was read: nothing of the asset
   * that is read off a file, and all the rest. None for one that has been changed or removed meanwhile, or that is in the queue
   * from an earlier scan. The Faces are kept where the file has the same picture, but for a Video's.
   */
  private def toRefresh(run: ExternalRun, file: ExternalFile): Option[AssetWithData] =
    val assetId = file.assetId.get
    val isOurs = !inFlight.containsKey(assetId) && run.goesOn
    for
      found <- run.foundAt.get(file.relPath) if isOurs && found.isAsFound
      described <- readFor(run, file, found)
      asset <- app.service.asset.query(new Query().add(FieldConst.ID -> assetId)).records.headOption
    yield
      val source = sourceOf(run.externalFolder, found, described.path)
      val keepsFaces = file.isSamePicture.contains(true) && asset.isStillImage
      val refresh = AssetRefresh(source, Option.when(keepsFaces)(app.service.person.getAllAssetFaces(assetId)))
      // Nothing after this fails before the queue has it, or it would count as there for good
      inFlight.put(assetId, source): Unit
      described.copy(
        asset = described.asset.copy(
          id = asset.id,
          ownerUserId = asset.ownerUserId,
          originalOwner = asset.originalOwner,
          fileName = asset.fileName,
          folderId = asset.folderId,
          externalFolderId = asset.externalFolderId,
          isTriaged = asset.isTriaged,
          isPipelineProcessed = asset.isPipelineProcessed
        ),
        refresh = Some(refresh)
      )

  // The file described, as this scan has read it or else anew; none where it cannot be read, or reads as another content
  private def readFor(run: ExternalRun, file: ExternalFile, found: Found): Option[AssetWithData] =
    try
      val described = run.take(found)
      if !file.newChecksum.contains(described.asset.checksum) then
        throw UnreadableFileException(IOException("The file reads as another one than it did before"))
      Some(described)
    catch
      case NonFatal(failure) =>
        if found.isAsFound then failed(sourceOf(run.externalFolder, found, found.path), file.assetId.get, failure)
        None

  /**
   * Records what came of the refresh of an asset, called by the last stage of the refresh queue once it has committed or was
   * dropped (`cause` is why). A complete one has nothing left to record (`ExternalOriginals.setRefreshed`).
   */
  def ended(file: ImportOrigin.Source.External, asset: Asset, cause: Option[Throwable]): Unit =
    // The file is in the queue until all of this is done
    try
      cause match
        case None =>
          logger.debug(
            s"Asset [${asset.persistedId}] is refreshed from ${DirectoryWalk.logged(file.relPath)} of External folder " +
              s"[${file.externalFolderId}]")
        case Some(failure) => failed(file, asset.persistedId, failure)
    finally inFlight.remove(asset.persistedId): Unit

  /**
   * Counts a failed attempt to read an asset's original again, which changed. The asset is as it was, and stays so. What is no
   * image and no video is not read again until it changes, and neither is one that failed `Const.ExternalFolder.MAX_ATTEMPTS`
   * times ([[ExternalFile.isGivenUp]]); the next scan's note says which. What is no fault of the file's counts for nothing, as in
   * [[ExternalScan.settled]], nor does a content that another asset has come to have: the next scan judges that ([[Losses]]). And
   * where the app's own store or database fails (`PipelineUtils.isStoreFailing`), each scan tries again: a full disk is not to
   * have the assets given up. A write that the database refuses for what the file has counts as an attempt.
   */
  def failed(file: ImportOrigin.Source.External, assetId: String, cause: Throwable): Unit =
    val named = s"${DirectoryWalk.logged(file.relPath)} of External folder [${file.externalFolderId}]"
    val why = Util.printable(cause)
    def count(attempts: Int): Unit =
      app.txManager.withTransaction {
        app.DAO.externalFile
          .refreshFailed(file.externalFolderId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis, attempts): Unit
      }

    cause match
      case _ if ExternalRefreshes.isNoFaultOfFile(cause) || cause.isInstanceOf[DuplicateException] =>
        logger.debug(s"Asset [$assetId] is left for a later scan to refresh from $named: $why")
      case _: UnsupportedMediaTypeException | _: ImageException | _: VideoException =>
        logger.warn(s"Asset [$assetId] stays as it was: its file, $named, is no image or video any more ($why)")
        count(Const.ExternalFolder.MAX_ATTEMPTS)
      case _ if PipelineUtils.isStoreFailing(cause) =>
        logger.warn(s"Asset [$assetId] stays as it was for now: what $named has cannot be stored: $why")
      case _ =>
        logger.warn(s"Asset [$assetId] stays as it was for now: its file, $named, cannot be read: $why")
        count(1)
