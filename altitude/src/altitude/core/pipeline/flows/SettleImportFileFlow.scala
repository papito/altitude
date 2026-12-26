package altitude.core.pipeline.flows

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Flow
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.models.Asset
import altitude.core.models.ImportOrigin
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.PipelineTypes.InvalidAsset
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils.debugInfo
import altitude.core.pipeline.PipelineUtils.withContext

object SettleImportFileFlow:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def apply(app: Altitude): Flow[TDataAssetOrInvalidWithContext, TDataAssetOrInvalidWithContext, NotUsed] =
    given ExecutionContext = app.importDispatcher
    Flow[TDataAssetOrInvalidWithContext].mapAsync(1) {
      case dropped @ (Right(InvalidAsset(asset, cause, _, Some(origin), _)), ctx) =>
        Future {
          withContext(ctx) {
            debugInfo(s"\tSettling the Import file of dropped asset ${asset.fileName}")
            try app.service.imports.settleDropped(origin.importFileId, asset, cause)
            catch
              case NonFatal(e) => logger.error(s"Settling the Import file of the dropped ${asset.fileName} failed", e)
            tellSource(app, origin, asset, Some(cause))
          }
          dropped
        }
      case imported @ (Left(dataAsset), ctx) if dataAsset.origin.exists(isScanned) =>
        Future {
          withContext(ctx)(tellSource(app, dataAsset.origin.get, dataAsset.asset, cause = None))
          imported
        }
      case other => Future.successful(other)
    }

  private def isScanned(origin: ImportOrigin): Boolean = origin.source != ImportOrigin.Source.Staged

  private def tellSource(app: Altitude, origin: ImportOrigin, asset: Asset, cause: Option[DropCause]): Unit =
    try
      origin.source match
        case ImportOrigin.Source.Staged => ()
        case _: ImportOrigin.Source.Watched => app.service.watchFolder.settled(origin, asset, cause)
        case _: ImportOrigin.Source.External => app.service.externalFolder.settled(origin, asset, cause)
    catch case NonFatal(e) => logger.error(s"Recording what became of the scanned file ${asset.fileName} failed", e)
