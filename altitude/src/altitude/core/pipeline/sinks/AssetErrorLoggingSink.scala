package altitude.core.pipeline.sinks

import org.apache.pekko.Done
import org.apache.pekko.stream.scaladsl.Sink
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Future

import altitude.core.pipeline.PipelineTypes.TAssetOrInvalidWithContext

object AssetErrorLoggingSink:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(): Sink[TAssetOrInvalidWithContext, Future[Done]] = Sink.foreach[TAssetOrInvalidWithContext] {
    case (Right(invalid), ctx) =>
      if invalid.cause.isExpected then
        logger.info(s"Dropped ${invalid.payload.fileName} [repo: ${ctx.repository.persistedId}]: ${invalid.cause.failure}")
    case (Left(_), _) =>
  }
