package altitude.core.service

import java.nio.file.Files
import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec

import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.ImportDestinationException
import altitude.core.ImportDestinationException.Why
import altitude.core.RequestContext
import altitude.core.UnsupportedMediaTypeException
import altitude.core.ValidationException
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetVersionDao
import altitude.core.models._
import altitude.core.transactions.TransactionManager
import altitude.core.util.Sha256

object IntakeService:
  private val SUPPORTED_MEDIA_TYPES: Set[String] = Set(
    "image",
    "video",
    "x-none"
  )

  private[service] val COMPLETION_ATTEMPTS = 3

class IntakeService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    assetVersionDao: AssetVersionDao,
    metadataExtractor: MetadataExtractionService,
    userService: UserService,
    assetService: AssetService,
    searchService: SearchService,
    folderService: FolderService,
    sequenceService: SequenceService,
    statsService: StatsService,
    importService: ImportService,
    externalFolderService: ExternalFolderService,
    faceScanService: FaceScanService,
    nearDuplicateCheckService: NearDuplicateCheckService,
    triageService: TriageService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def checkMediaType(asset: Asset): Unit = if !isSupported(asset) then throw UnsupportedMediaTypeException(asset)

  def isSupported(asset: Asset): Boolean = IntakeService.SUPPORTED_MEDIA_TYPES.contains(asset.assetType.mediaType)

  def fileToAsset(fileName: String, file: Path): AssetWithData =
    assetOf(
      fileName,
      file,
      checksum = Sha256.hex(file),
      assetType = metadataExtractor.detectAssetType(file),
      sizeBytes = Files.size(file))

  def assetOf(fileName: String, file: Path, checksum: String, assetType: AssetType, sizeBytes: Long): AssetWithData =
    val importer = RequestContext.getAccount
    val asset = Asset(
      ownerUserId = importer.persistedId,
      originalOwner = AccountSnapshot.of(importer),
      fileName = fileName,
      checksum = checksum,
      assetType = assetType,
      sizeBytes = sizeBytes,
      isTriaged = true,
      folderId = ""
    )
    AssetWithData(asset, file)

  def persistAndIndex(asset: Asset, origin: Option[ImportOrigin] = None): Asset =
    txManager.withTransaction {
      val importer = userService.lockImporter(asset.ownerUserId)
      assetDao.lockInAnyState(assetVersionDao.getAssetsOnceWith(asset.checksum))
      val persisted = assetService.add(asset.copy(originalOwner = AccountSnapshot.of(importer)))
      assetService.requireOwnContent(persisted)
      if origin.flatMap(_.external).isEmpty then
        assetVersionDao.add(AssetVersion.of(persisted, VersionSource.Import, importer.id)): Unit
      searchService.indexAsset(persisted.persistedId)
      logger.trace(s"Persisted and indexed asset [${persisted.persistedId}]")
      persisted
    }

  def completeImport(asset: Asset, origin: Option[ImportOrigin] = None): Asset =
    val external = origin.flatMap(_.external)
    external.foreach(externalFolderService.requireAsRead)
    txManager.withTransactionRetryingDeadlocks(
      s"The completion of asset [${asset.persistedId}]",
      IntakeService.COMPLETION_ATTEMPTS) {
      userService.shareLock(asset.ownerUserId)
      @tailrec def lockedOwner(locked: String): String =
        val owner = assetDao.getOwner(asset.persistedId).getOrElse(locked)
        if owner == locked then owner
        else
          userService.shareLock(owner)
          lockedOwner(owner)
      val completed = assetService.markAsCompleted(asset.copy(ownerUserId = lockedOwner(asset.ownerUserId)))
      external.foreach(externalFolderService.requireOpenFor)
      val destination = origin.flatMap(o => importService.destinationOf(o.importFileId).map((_, o.folderPath)))
      val placed = destination match
        case Some((folder, folderPath)) => sortInto(completed, folder, folderPath, external.map(_.externalFolderId))
        case None if completed.isTriaged && !triageService.hasTriage =>
          folderService.lockTree()
          val rootFolder: Folder = folderService.getById(RequestContext.getRepository.rootFolderId)
          sortInto(completed, rootFolder, folderPath = Nil, externalFolderId = None)
        case None => sequenceService.assign(completed)
      statsService.addAsset(placed)
      external.foreach(externalFolderService.linkOriginal(_, placed))
      origin.foreach(o => importService.settle(o.importFileId, ImportOutcome.Imported, assetId = asset.id))
      logger.trace(s"Import of asset [${asset.persistedId}] complete")
      txManager.afterCommit(faceScanService.startFor(asset))
      txManager.afterCommit(nearDuplicateCheckService.startFor(asset))
      if placed.isTriaged then triageService.endTriageIfOffAfterCommit()
      placed
    }

  private def sortInto(asset: Asset, destination: Folder, folderPath: Seq[String], externalFolderId: Option[String]): Asset =
    if externalFolderId.isEmpty then
      importService
        .externalInTheWay(destination.id, folderPath)
        .foreach(reason => throw ImportDestinationException(Why.ExternalInTheWay, reason))

    val names = FolderService.mirroredNames(folderPath)
    val folder =
      try folderService.ensurePath(destination.persistedId, names, externalFolderId)
      catch
        case refused: ValidationException => throw uncreatable(refused.message)
        case taken: DuplicateException =>
          throw uncreatable(taken.message.getOrElse(Const.Msg.Err.FOLDER_NAME_TAKEN))

    val place = Map[String, Any](FieldConst.Asset.FOLDER_ID -> folder.persistedId, FieldConst.Asset.IS_TRIAGED -> false)
    val external = externalFolderId.map(FieldConst.Asset.EXTERNAL_FOLDER_ID -> _)
    assetService.updateById(asset.persistedId, place ++ external): Unit
    logger.debug(s"Sorted asset [${asset.persistedId}] into folder [${folder.persistedId}]")
    asset.copy(folderId = folder.persistedId, externalFolderId = externalFolderId, isTriaged = false)

  private def uncreatable(reason: String) =
    ImportDestinationException(Why.Uncreatable, Const.Msg.Err.DESTINATION_FOLDER_NAME.format(reason))
