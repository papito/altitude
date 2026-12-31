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
import altitude.core.FieldConst
import altitude.core.UnreadableFileException
import altitude.core.models.Asset
import altitude.core.models.AssetRefresh
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFile
import altitude.core.models.ImportOrigin
import altitude.core.models.TaskScope
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.DropCause.Kind
import altitude.core.service.ExternalOriginals.sourceOf
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.util.Query
import altitude.core.util.Util

class ExternalRefreshes(app: Altitude, inFlight: FilesInFlight):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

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

  private def toRefresh(run: ExternalRun, file: ExternalFile): Option[AssetWithData] =
    val assetId = file.assetId.get
    val isOurs = !inFlight.containsKey(assetId) && run.goesOnReading
    for
      found <- run.foundAt.get(file.relPath) if isOurs && found.isAsFound
      described <- readFor(run, file, found)
      asset <- app.service.asset.query(new Query().add(FieldConst.ID -> assetId)).records.headOption
    yield
      val source = sourceOf(run.externalFolder, found, described.path)
      val keepsFaces = file.isSamePicture.contains(true) && asset.isStillImage
      val refresh = AssetRefresh.OfExternalFile(source, Option.when(keepsFaces)(app.service.person.getAllAssetFaces(assetId)))
      inFlight.put(assetId, source): Unit
      described.copy(
        asset = described.asset.keyedByContent.copy(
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

  private def readFor(run: ExternalRun, file: ExternalFile, found: Found): Option[AssetWithData] =
    try
      val described = run.take(found)
      if !file.newChecksum.contains(described.asset.checksum) then
        throw UnreadableFileException(IOException("The file reads as another one than it did before"))
      Some(described)
    catch
      case NonFatal(failure) =>
        if found.isAsFound then failed(sourceOf(run.externalFolder, found, found.path), file.assetId.get, DropCause.of(failure))
        None

  def ended(file: ImportOrigin.Source.External, asset: Asset, cause: Option[DropCause]): Unit =
    try
      cause match
        case None =>
          logger.debug(
            s"Asset [${asset.persistedId}] is refreshed from ${DirectoryWalk.logged(file.relPath)} of External folder " +
              s"[${file.externalFolderId}]")
        case Some(failure) => failed(file, asset.persistedId, failure)
    finally inFlight.remove(asset.persistedId): Unit

  def failed(file: ImportOrigin.Source.External, assetId: String, cause: DropCause): Unit =
    val named = s"${DirectoryWalk.logged(file.relPath)} of External folder [${file.externalFolderId}]"
    val why = Util.printable(cause.failure)
    def count(attempts: Int): Unit =
      app.txManager.withTransaction {
        app.DAO.externalFile
          .refreshFailed(file.externalFolderId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis, attempts): Unit
      }

    cause.kind match
      case Kind.Duplicate | Kind.NoFaultOfFile =>
        if cause.isExpected then logger.debug(s"Asset [$assetId] is left for a later scan to refresh from $named: $why")
        else logger.warn(s"Asset [$assetId] stays as it was for now: what $named has cannot be stored: $why")
      case Kind.Unsupported | Kind.Undecodable =>
        logger.warn(s"Asset [$assetId] stays as it was: its file, $named, is no image or video any more ($why)")
        count(Const.ExternalFolder.MAX_ATTEMPTS)
      case Kind.ExternalInTheWay | Kind.FaultOfFile =>
        logger.warn(s"Asset [$assetId] stays as it was for now: its file, $named, cannot be read: $why")
        count(1)
