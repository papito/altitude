package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.ObjectStoreException
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.withContext

object DiscardDroppedFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    Flow[TDataAssetOrInvalidWithContext].mapAsync(1) {
      case dropped @ (Right(invalid), ctx) =>
        Future {
          withContext(ctx) {
            debugInfo(s"\tDiscarding dropped asset ${invalid.payload.fileName}")
            try
              invalid.stagedFile.foreach(app.service.staging.discard)
              val hasFailedUpload = invalid.cause.failure.isInstanceOf[ObjectStoreException]
              app.service.purge.discardImport(invalid.payload, mayStillArrive = hasFailedUpload)
            catch
              case NonFatal(e) => logger.error(s"Discarding the dropped import of ${invalid.payload.fileName} failed", e)
          }
          dropped
        }
      case imported => Future.successful(imported)
    }
