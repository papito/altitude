package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.util.control.NonFatal

import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.UnreadableFileException
import altitude.core.dao.AssetDao
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.QueueTally
import altitude.core.pipeline.RenderPool
import altitude.core.pipeline.RenderQueue
import altitude.core.service.filestore.FileStores
import altitude.core.service.filestore.FileStoreService
import altitude.core.transactions.TransactionManager
import altitude.core.util.Sha256

/**
 * Makes the Previews that a Server restore did not have, each from the asset's original as an import makes it. The restore marks
 * the assets (`asset.needs_preview`). A mark stays until the asset has the Preview that it shows, the edited one if it has an
 * Edit, so a stop only puts the rest off to the next start. Only an asset whose original belongs in the store on This server is
 * marked: never an External one, whose refresh could store another Preview meanwhile.
 */
class PreviewService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    assetService: AssetService,
    editRenderService: EditRenderService,
    progressService: ProgressService,
    repositoryService: RepositoryService,
    fileStores: FileStores,
    renderPool: RenderPool):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // Keyed by Library ID
  private val tally = QueueTally(progressService, TaskClass.Preview, TaskPhase.RestoringPreviews)

  private val queue = RenderQueue(
    renderPool,
    "preview",
    describe = assetId => s"the Preview of asset [$assetId]",
    work = assetId =>
      try make(assetId)
      finally tally.settled(RequestContext.getRepository.persistedId),
    whenFailed = () => tally.failAll()
  )

  /** Queues the marked assets of every repository, as `EditRenderService.requeuePendingRenders` queues the Edits */
  def queueMissing(): Unit = repositoryService.forEachRepository {
    repository =>
      val assetIds = txManager.asReadOnly(assetDao.getNeedingPreview)
      if assetIds.nonEmpty then
        logger.info(s"Queueing ${assetIds.size} Previews to make again. Repo: ${repository.name}")
        val libraryId = repository.persistedId
        val context = PipelineContext(repository, account = None)
        tally.taken(libraryId, TaskScope.Library(libraryId), label = Some(repository.name), items = assetIds.size)
        queue
          .offerAll(
            assetIds.map((_, context)),
            left = s"their Previews are not made until the next start. Repo: ${repository.name}")
          .foreach(tally.lost(libraryId, _))(using ExecutionContext.parasitic)
  }

  /** Drops the queued Previews and waits up to the shutdown timeout for those that are being made */
  def shutdown(): Unit = queue.stop()

  /**
   * Makes the asset's Preview, renders its Edit if that is still to be rendered, and clears its mark. If the original cannot be
   * read, or an image cannot be stored, the mark stays for the next start. An original that cannot be decoded is given up on.
   */
  private[core] def make(assetId: String): Unit =
    try
      val original = AssetWithData(assetService.getById(assetId), fileStores.disk.pathOfOriginal(assetId))
      try assetService.addPreview(original)
      catch
        case failure @ (_: UnreadableFileException | _: StorageException) => throw failure
        case NonFatal(failure) =>
          // Throws if the file cannot be read, which FFmpeg does not tell from one that makes no sense
          Sha256.hex(original.path): Unit
          logger.warn(s"The original of asset [$assetId] cannot be decoded, so the asset has no Preview", failure)

      // Its Edit is in the queue of the Edits too, and whichever comes second finds it rendered
      if original.asset.editRev > 0 then editRenderService.render(assetId): Unit

      val isThere = txManager.withTransaction(assetDao.clearNeedsPreview(assetId)) > 0
      // Not by `AssetService.discardImages`, which would leave it to the purge: that may have deleted the asset's files already
      if !isThere then
        FileStoreService.deleteOrLog(
          fileStores.of(RequestContext.getRepository).deleteImage(assetId, AssetImage.Preview(contentKey = None)))
    catch
      case _: NotFoundException => logger.debug(s"Asset [$assetId] is gone: its Preview is not made")
      case NonFatal(failure) =>
        logger.warn(s"The Preview of asset [$assetId] could not be made; it is tried again at the next start", failure)
