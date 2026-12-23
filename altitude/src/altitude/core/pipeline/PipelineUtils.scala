package altitude.core.pipeline

import java.io.IOException
import java.sql.SQLException
import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal

import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FileChangedException
import altitude.core.ImageException
import altitude.core.ImportDestinationException
import altitude.core.ImporterUnavailableException
import altitude.core.QueryTimeoutException
import altitude.core.QueueRefusedException
import altitude.core.RequestContext
import altitude.core.SamePersonDetectedTwiceException
import altitude.core.SceneEmbedderClosedException
import altitude.core.StorageException
import altitude.core.UnreadableFileException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.VideoException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountType
import altitude.core.models.AssetWithData
import altitude.core.models.Permissions
import altitude.core.pipeline.PipelineConstants.DEBUG
import altitude.core.pipeline.PipelineTypes.InvalidAsset
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalid
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.service.ImportService
import altitude.core.service.scan.DirectoryWalk
import altitude.core.util.Sha256

object PipelineUtils:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Runs the work under the context's repository, account, Permissions and grants, scoped to the work alone, and puts the
   * thread's own back after it. A pooled thread inherits no request's context (`RequestContext`), so work handed to one reads
   * only what this binds: the grants are the context's Library's Permissions, none for an Admin (who holds every one by type) or
   * for no account. The log context (the MDC's request ID and user) is the request thread's and is not bound here: a line the
   * work logs carries neither.
   */
  def withContext[A](ctx: PipelineContext)(work: => A): A =
    val permissions = if ctx.account.isEmpty then Permissions.none else ctx.permissions
    val grants =
      if ctx.account.forall(_.accountType == AccountType.Admin) then Map.empty
      else Map(ctx.repository.persistedId -> permissions)
    RequestContext.repository.withValue(Some(ctx.repository)) {
      RequestContext.account.withValue(ctx.account) {
        RequestContext.permissions.withValue(permissions)(RequestContext.grants.withValue(grants)(work))
      }
    }

  /** A drop cause the user is told and the log records in one line, without a stack trace */
  def isExpectedDrop(cause: Throwable): Boolean = cause match
    case _: UnsupportedMediaTypeException | _: ImageException | _: VideoException | _: DuplicateException |
        _: SamePersonDetectedTwiceException | _: ImporterUnavailableException | _: ImportDestinationException |
        _: SceneEmbedderClosedException | _: ExternalFolderClosedException | _: FileChangedException =>
      true
    case _ => false

  /**
   * Whether a file failed as the app's own store or database did, as on a full disk or with a read ended at its time limit: no
   * fault of the file's, which the next scan of its directory may well import. A file whose own data the database refuses is none
   * of these (`BaseDao.isRefusal`): it would be refused again by every scan.
   */
  def isStoreFailing(cause: Throwable): Boolean = cause match
    case _: StorageException | _: QueryTimeoutException => true
    case failure: SQLException => !BaseDao.isRefusal(failure)
    case _ => false

  /**
   * Why a file was dropped, fit to show and keep. A cause it does not name, or none, is an unknown error: its class and message
   * say nothing a person can act on, and may name the database or a path. Whoever caught it logged it.
   */
  def dropReason(cause: Option[Throwable]): String = cause match
    case Some(_: DuplicateException) => "Duplicate asset"
    case Some(_: SamePersonDetectedTwiceException) => Const.Msg.Err.SAME_PERSON_DETECTED_TWICE
    case Some(_: UnsupportedMediaTypeException) => "Unsupported media type"
    case Some(_: ImageException) => "Cannot decode image"
    case Some(_: VideoException) => "Cannot decode video"
    case Some(_: StorageException) => "Storage error"
    case Some(_: QueueRefusedException) => "Import queue unavailable"
    // A fixed text (Const.Msg.Err.IMPORTER_GONE or IMPORTER_DEACTIVATED)
    case Some(unavailable: ImporterUnavailableException) => unavailable.getMessage
    // A fixed text (Const.Msg.Err.DESTINATION_IN_TRASH), or DESTINATION_FOLDER_NAME around another (FOLDER_NAME_EXTERNAL) or
    // around the folder rule's, which names a length at most
    case Some(destination: ImportDestinationException) => destination.getMessage
    // Fixed texts (Const.Msg.Err.EXTERNAL_FOLDER_PAUSED, EXTERNAL_FOLDER_REMOVED or EXTERNAL_FOLDER_MOVED, and FILE_CHANGED)
    case Some(closed: ExternalFolderClosedException) => closed.getMessage
    case Some(changed: FileChangedException) => changed.getMessage
    // A fixed text (Const.ScannedDirectory.UNREADABLE_FILE)
    case Some(unreadable: UnreadableFileException) => unreadable.getMessage
    // The server stopped under the file: it reads as the files the stop left pending do after the next start
    case Some(_: SceneEmbedderClosedException) => ImportService.INTERRUPTED
    case _ => Const.Msg.Err.UNKNOWN_FAILURE

  /**
   * Why a stage failed. A file of an External folder can change or go while the stages read it, its directory with it, and what a
   * decoder then makes of it is no fault of the file's: the change is the cause.
   */
  private def causeOf(failure: Throwable, dataAsset: AssetWithData): Throwable =
    val isAsFound =
      dataAsset.external.forall(file => DirectoryWalk.isUnchanged(file.path, file.sizeBytes, file.modifiedAt))
    if isAsFound then failure else FileChangedException()

  /**
   * Runs the work, and once more where it finds a file of an External folder to be no image or no video. That would be the last
   * word on the file, since no scan reads it again until it changes, and a disk or a share that gives it wrong for a moment has a
   * good one look so. So it stands only where the file then reads whole, as the bytes it was described by, and the work finds the
   * same. Otherwise the file cannot be read, which counts as an attempt (`ExternalFolderService.settled`).
   */
  private def lookedAtTwice(dataAsset: AssetWithData)(work: => TDataAssetOrInvalid): TDataAssetOrInvalid =
    try work
    catch
      case _: ImageException | _: VideoException if dataAsset.external.isDefined =>
        requireReadsAsDescribed(dataAsset)
        work

  private def requireReadsAsDescribed(dataAsset: AssetWithData): Unit =
    val checksum =
      try Sha256.hex(dataAsset.path)
      catch case failure: IOException => throw UnreadableFileException(failure)
    if checksum != dataAsset.asset.checksum then
      throw UnreadableFileException(IOException("The file reads as other bytes than it was described by"))

  /** Runs a stage for one asset in its pipeline context; whatever it throws drops the asset with that cause ([[causeOf]]) */
  def guarded(stage: String, dataAsset: AssetWithData, ctx: PipelineContext)(
      work: => TDataAssetOrInvalid): TDataAssetOrInvalidWithContext =
    withContext(ctx) {
      val result =
        try lookedAtTwice(dataAsset)(work)
        catch
          case NonFatal(failure) =>
            val cause = causeOf(failure, dataAsset)
            val fileName = DirectoryWalk.logged(dataAsset.asset.fileName)
            // An expected cause is logged once, where the asset leaves the pipeline (AssetErrorLoggingSink)
            if !isExpectedDrop(cause) then logger.error(s"$stage failed for $fileName", cause)
            else if (cause ne failure) && !isExpectedDrop(failure) then
              logger.warn(s"$stage failed for $fileName, which changed meanwhile", failure)
            Right(InvalidAsset(dataAsset, cause))
      (result, ctx)
    }

  /** [[guarded]] on the import dispatcher, off the stream's actor, which only routes the elements */
  def guardedAsync(stage: String, dataAsset: AssetWithData, ctx: PipelineContext)(work: => TDataAssetOrInvalid)(using
      dispatcher: ExecutionContext): Future[TDataAssetOrInvalidWithContext] =
    Future(guarded(stage, dataAsset, ctx)(work))

  /**
   * Works on the assets still in the pipeline, `parallelism` at once, passing dropped ones on. The input order is kept, which the
   * matching of faces and the settling of a duplicate (`ImportService.settleDropped`) rely on.
   */
  def stage(name: String, parallelism: Int)(work: AssetWithData => TDataAssetOrInvalid)(using
      dispatcher: ExecutionContext): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    Flow[TDataAssetOrInvalidWithContext].mapAsync(parallelism) {
      case (Left(dataAsset), ctx) => guardedAsync(name, dataAsset, ctx)(work(dataAsset))
      case dropped => Future.successful(dropped)
    }

  def debugInfo(msg: String): Unit =
    if DEBUG then println(s"(${Thread.currentThread().getName}) $msg")
