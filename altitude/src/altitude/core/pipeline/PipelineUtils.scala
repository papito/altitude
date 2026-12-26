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

  private def causeOf(failure: Throwable, dataAsset: AssetWithData): Throwable =
    val isAsFound =
      dataAsset.external.forall(file => DirectoryWalk.isUnchanged(file.path, file.sizeBytes, file.modifiedAt))
    if isAsFound then failure else FileChangedException()

  private def lookedAtTwice(dataAsset: AssetWithData)(work: => TDataAssetOrInvalid): TDataAssetOrInvalid =
    try work
    catch
      // A flaky disk or network share can make a good file look undecodable once, and no scan reads an undecodable file again
      case NonFatal(failure) if dataAsset.external.isDefined && DropCause.of(failure).kind == DropCause.Kind.Undecodable =>
        requireReadsAsDescribed(dataAsset)
        work

  private def requireReadsAsDescribed(dataAsset: AssetWithData): Unit =
    val checksum =
      try Sha256.hex(dataAsset.path)
      catch case failure: IOException => throw UnreadableFileException(failure)
    if checksum != dataAsset.asset.checksum then
      throw UnreadableFileException(IOException("The file reads as other bytes than it was described by"))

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
        if !cause.isExpected then logger.error(s"$stage failed for $fileName", cause.failure)
        else if (cause.failure ne failure) && !DropCause.of(failure).isExpected then
          logger.warn(s"$stage failed for $fileName, which changed meanwhile", failure)
        Right(dropped)

  def guardedAsync(stage: String, dataAsset: AssetWithData, ctx: PipelineContext)(work: => TDataAssetOrInvalid)(using
      dispatcher: ExecutionContext): Future[TDataAssetOrInvalidWithContext] =
    Future(guarded(stage, dataAsset, ctx)(work))

  def stage(name: String, parallelism: Int)(work: AssetWithData => TDataAssetOrInvalid)(using
      dispatcher: ExecutionContext): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    Flow[TDataAssetOrInvalidWithContext].mapAsync(parallelism) {
      case (Left(dataAsset), ctx) => guardedAsync(name, dataAsset, ctx)(work(dataAsset))
      case dropped => Future.successful(dropped)
    }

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
