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
import altitude.core.models._
import altitude.core.transactions.TransactionManager
import altitude.core.util.Sha256

object IntakeService:
  private val SUPPORTED_MEDIA_TYPES: Set[String] = Set(
    "image",
    "video",
    "x-none" // used by tests to force empty preview data
  )

  // How many times a completion runs in all while PostgreSQL ends it as a deadlock's victim: a failed completion discards the
  // asset and fails its file, so a deadlock a lock-order bug lets through is run again rather than cost the import
  private[service] val COMPLETION_ATTEMPTS = 3

/**
 * What an import makes of a file: the asset it describes, then inserts, then completes, each a stage of the import pipeline
 * (`ImportPipelineService`). `PurgeService.discardImport` undoes it for a file that is dropped on the way.
 */
class IntakeService(
    txManager: TransactionManager,
    assetDao: AssetDao,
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
    triageService: TriageService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def checkMediaType(asset: Asset): Unit = if !isSupported(asset) then throw UnsupportedMediaTypeException(asset)

  /** Whether an import takes a file of the asset's type */
  def isSupported(asset: Asset): Boolean = IntakeService.SUPPORTED_MEDIA_TYPES.contains(asset.assetType.mediaType)

  /**
   * The asset of a file, staged or an External folder's where it is: its media type by content, its SHA-256 checksum, its size,
   * and the context account as owner. The file is only read; a staged one is the pipeline's from here.
   */
  def fileToAsset(fileName: String, file: Path): AssetWithData =
    assetOf(
      fileName,
      file,
      checksum = Sha256.hex(file),
      assetType = metadataExtractor.detectAssetType(file),
      sizeBytes = Files.size(file))

  /** [[fileToAsset]] of a file that was read before, by what it had then */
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

  /**
   * The index stage: persists the asset and writes its Search document, together. The importer record is rebuilt from the account
   * as stored now (`UserService.lockImporter`), not at upload, so an account change made while the file waited is in it, and one
   * made meanwhile waits and rewrites it; an account gone or deactivated by then fails the file.
   */
  def persistAndIndex(asset: Asset): Asset =
    txManager.withTransaction {
      val importer = userService.lockImporter(asset.ownerUserId)
      val persisted = assetService.add(asset.copy(originalOwner = AccountSnapshot.of(importer)))
      searchService.indexAsset(persisted.persistedId)
      logger.trace(s"Persisted and indexed asset [${persisted.persistedId}]")
      persisted
    }

  /**
   * The completion stage, in one transaction: marks the asset complete (with its Image quality and perceptual hash), places it,
   * counts it and settles its Import file as imported, so the record says imported exactly when the asset is complete. Without a
   * destination the asset stays in Triage, in its burst's Sequence if any, or is sorted into the root folder where the Library
   * has Triage off; with one it is sorted on arrival ([[sortInto]]). A lost destination or an uncreatable folder fails it with
   * `ImportDestinationException`, a drop that creates nothing and is never a duplicate. An asset that never gets here is
   * discarded at startup, so it is never counted. A completion PostgreSQL ends as a deadlock's victim runs again in a transaction
   * of its own (`TransactionManager.withTransactionRetryingDeadlocks`).
   *
   * A file of an External folder is sorted into the folder that mirrors its directory, which its asset and the folder then say
   * they are in, and is remembered as the asset's original. It fails when it changed while it was read (`FileChangedException`),
   * which is asked before the transaction, so that none waits for a slow directory; and when the External folder was paused,
   * removed or led to another directory meanwhile (`ExternalFolderClosedException`).
   */
  def completeImport(asset: Asset, origin: Option[ImportOrigin] = None): Asset =
    val external = origin.flatMap(_.external)
    external.foreach(externalFolderService.requireAsRead)
    txManager.withTransactionRetryingDeadlocks(
      s"The completion of asset [${asset.persistedId}]",
      IntakeService.COMPLETION_ATTEMPTS) {
      // The asset's owner, its importer too, before its row: a rename or a delete of the account locks the account and then
      // rewrites its assets in ID order, this one among them, while the completion locks its burst's frames after its own row
      userService.shareLock(asset.ownerUserId)
      // The owner as stored once that turn is taken: an account deleted while the file went through the pipeline has handed its
      // assets, this one among them, to the Admin who deleted it, and the Sequence pairs frames of the owner the row holds. That
      // one is share-locked too, before the row: the placement writes the row a second time, which share-locks the owner it
      // names, and a delete of that Admin holds them while it waits for the row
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
      if placed.isTriaged then triageService.endTriageIfOffAfterCommit()
      placed
    }

  /**
   * Sorts a just-completed asset into the folder `folderPath` names under `destination` (`FolderService.ensurePath`, which takes
   * the folder and every folder above it into Browse), out of Triage and so in no Sequence. A directory's name may hold control
   * characters, which the folder rule refuses: each is replaced by U+FFFD (`Util.withControlCharactersReplaced`, as an Import's
   * shown name is), so the file lands in a folder of the cleaned name rather than fail for its directory's. It does fail under a
   * name that an External folder has there, which takes no file of an import: the reason says so. Such a file is refused before
   * it is read (`ImportService.externalInTheWay`), so one that fails here had the name taken while it was imported. That is asked
   * again here, before any folder is made: the completion holds the tree's turn, which an External folder's add and rename take
   * too, so `ensurePath` then meets no such name.
   */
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
        // A name that was taken meanwhile past the turn-taking, or that the root holds. Never left a DuplicateException, which
        // would settle the file as a duplicate of content in the Library
        case taken: DuplicateException =>
          throw uncreatable(taken.message.getOrElse(Const.Msg.Err.FOLDER_NAME_TAKEN))

    val place = Map[String, Any](FieldConst.Asset.FOLDER_ID -> folder.persistedId, FieldConst.Asset.IS_TRIAGED -> false)
    val external = externalFolderId.map(FieldConst.Asset.EXTERNAL_FOLDER_ID -> _)
    assetService.updateById(asset.persistedId, place ++ external): Unit
    logger.debug(s"Sorted asset [${asset.persistedId}] into folder [${folder.persistedId}]")
    asset.copy(folderId = folder.persistedId, externalFolderId = externalFolderId, isTriaged = false)

  /** The failure of a completion whose folder cannot be created, for the reason given */
  private def uncreatable(reason: String) =
    ImportDestinationException(Why.Uncreatable, Const.Msg.Err.DESTINATION_FOLDER_NAME.format(reason))
