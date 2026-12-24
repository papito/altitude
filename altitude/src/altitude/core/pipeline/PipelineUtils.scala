package altitude.core.pipeline

import java.io.IOException
import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success
import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.FileChangedException
import altitude.core.RequestContext
import altitude.core.UnreadableFileException
import altitude.core.models.AccountType
import altitude.core.models.AssetWithData
import altitude.core.models.Permissions
import altitude.core.pipeline.PipelineConstants.DEBUG
import altitude.core.pipeline.PipelineTypes.InvalidAsset
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalid
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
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
   * same. Otherwise the file cannot be read, which is held against the file as one attempt.
   */
  private def lookedAtTwice(dataAsset: AssetWithData)(work: => TDataAssetOrInvalid): TDataAssetOrInvalid =
    try work
    catch
      case NonFatal(failure) if dataAsset.external.isDefined && DropCause.of(failure).kind == DropCause.Kind.Undecodable =>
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
    (withContext(ctx)(droppedOnFailure(stage, dataAsset)(Try(lookedAtTwice(dataAsset)(work)))), ctx)

  private def droppedOnFailure(stage: String, dataAsset: AssetWithData)(done: Try[TDataAssetOrInvalid]): TDataAssetOrInvalid =
    done match
      case Success(result) => result
      case Failure(failure) =>
        val dropped = InvalidAsset(dataAsset, causeOf(failure, dataAsset))
        val cause = dropped.cause
        val fileName = DirectoryWalk.logged(dataAsset.asset.fileName)
        // An expected cause is logged once, where the asset leaves the pipeline (AssetErrorLoggingSink)
        if !cause.isExpected then logger.error(s"$stage failed for $fileName", cause.failure)
        else if (cause.failure ne failure) && !DropCause.of(failure).isExpected then
          logger.warn(s"$stage failed for $fileName, which changed meanwhile", failure)
        Right(dropped)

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

  /**
   * [[stage]] for work that stores files. Where the Library's Object store fails it, the work is done again from its start for a
   * while (`FileStores.retrying`), and the dispatcher's threads are free for other files meanwhile. `discard` is called once for
   * an asset that the stage drops, after its last try, to delete what the tries have stored. It must not throw.
   */
  def storingStage(app: Altitude, name: String, parallelism: Int, discard: AssetWithData => Unit = _ => ())(
      work: AssetWithData => TDataAssetOrInvalid)(using
      dispatcher: ExecutionContext): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    Flow[TDataAssetOrInvalidWithContext].mapAsync(parallelism) {
      case (Left(dataAsset), ctx) =>
        app.service.fileStores
          .retrying(ctx.repository)(Future(withContext(ctx)(lookedAtTwice(dataAsset)(work(dataAsset)))))
          .transform {
            done =>
              val result = droppedOnFailure(name, dataAsset)(done)
              if result.isRight then withContext(ctx)(discard(dataAsset))
              Success((result, ctx))
          }
      case dropped => Future.successful(dropped)
    }

  def debugInfo(msg: String): Unit =
    if DEBUG then println(s"(${Thread.currentThread().getName}) $msg")
