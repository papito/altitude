package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.UnreadableFileException
import altitude.core.dao.AssetDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.OriginalFile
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

class PreviewService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    assetService: AssetService,
    versionService: VersionService,
    editRenderService: EditRenderService,
    progressService: ProgressService,
    repositoryService: RepositoryService,
    fileStores: FileStores,
    renderPool: RenderPool):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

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

  def shutdown(): Unit = queue.stop()

  private[core] def make(assetId: String): Unit =
    if versionService.inTurn(assetId)(makeInTurn(assetId)).isEmpty then
      logger.debug(s"The versions of asset [$assetId] are being changed: its Previews are made at the next start")

  private def makeInTurn(assetId: String): Unit =
    try
      val asset = assetService.getById(assetId)
      val files = assetService.versionsOf(assetId).distinctBy(_.fileKey)
      val failures = files.flatMap(file => Try(makeMissing(asset, file)).failed.toOption.map(file.fileKey -> _)).toMap

      if (asset.editRev > 0 || asset.isRaw) && !failures.contains(asset.fileKey) then editRenderService.render(assetId): Unit
      failures.values.headOption.foreach(throw _)

      val isThere = txManager.withTransaction(assetDao.clearNeedsPreview(assetId)) > 0
      if !isThere then
        val store = fileStores.of(RequestContext.getRepository)
        FileStoreService.deleteOrLog(
          FileStoreService.deleteEach(files.flatMap(file => AssetImage.uneditedAt(file.fileKey)))(store.deleteImage(assetId, _)))
    catch
      case _: NotFoundException => logger.debug(s"Asset [$assetId] is gone: its Preview is not made")
      case NonFatal(failure) =>
        logger.warn(s"The Preview of asset [$assetId] could not be made; it is tried again at the next start", failure)

  private def makeMissing(asset: Asset, file: OriginalFile): Unit =
    val assetId = asset.persistedId
    val images = AssetImage.madeOf(file.fileKey, file.assetType)
    val stored = images.map(_.kind).flatMap(fileStores.disk.namesOf(assetId, _)).toSet
    if !images.forall(image => stored(assetId + image.suffix)) then
      val ofFile = asset.copy(fileKey = file.fileKey, assetType = file.assetType, durationMs = None)
      val original = AssetWithData(ofFile, fileStores.disk.pathOf(file))
      try assetService.addPreview(original)
      catch
        case failure @ (_: UnreadableFileException | _: StorageException) => throw failure
        case NonFatal(failure) =>
          // FFmpeg does not tell an unreadable file from an undecodable one: this read throws if the file is unreadable
          Sha256.hex(original.path): Unit
          logger.warn(s"The original ${original.path} of asset [$assetId] cannot be decoded, so it has no Preview", failure)
