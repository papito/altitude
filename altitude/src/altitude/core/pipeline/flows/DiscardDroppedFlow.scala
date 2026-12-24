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

/**
 * A dropped asset leaves nothing behind. Its staged file, if it has one, is deleted and whatever its import wrote is undone
 * (`LibraryService.discardImport`), so the same file can be imported again at once.
 */
object DiscardDroppedFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    Flow[TDataAssetOrInvalidWithContext].mapAsync(1) {
      // Not under the guard, which would report the discard's failure in place of the drop's cause
      case dropped @ (Right(invalid), ctx) =>
        Future {
          withContext(ctx) {
            debugInfo(s"\tDiscarding dropped asset ${invalid.payload.fileName}")
            try
              invalid.stagedFile.foreach(app.service.staging.discard)
              val hasFailedUpload = invalid.cause.failure.isInstanceOf[ObjectStoreException]
              app.service.library.discardImport(invalid.payload, mayStillArrive = hasFailedUpload)
            catch
              // The drop is still reported with its own cause, and the next startup's prune discards what is left
              case NonFatal(e) => logger.error(s"Discarding the dropped import of ${invalid.payload.fileName} failed", e)
          }
          dropped
        }
      case imported => Future.successful(imported)
    }
