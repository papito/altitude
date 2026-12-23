package altitude.core.service.filestore

import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.models.FaceImages
import altitude.core.models.MimedFaceData
import altitude.core.models.MimedPreviewData

object FileStoreService:
  private val logger: Logger = LoggerFactory.getLogger(classOf[FileStoreService])

  /** Runs `delete` for every item, also after one that fails; one `StorageException` then has the messages of all that failed */
  def deleteEach[A](items: Iterable[A])(delete: A => Unit): Unit =
    val failures = items.toList.flatMap {
      item =>
        try
          delete(item)
          None
        catch case failure: StorageException => Some(failure.msg)
    }
    if failures.nonEmpty then throw StorageException(failures.mkString("; "))

  /**
   * Runs deletes that nothing waits for, such as those of files whose row is gone: a `StorageException` is logged, and names the
   * files that are left
   */
  def deleteOrLog(deletes: => Unit): Unit =
    try deletes
    catch case failure: StorageException => logger.error(s"Files are left in the store. ${failure.msg}")

/**
 * A store of a Library's files. A write or a delete while the thread has a transaction open, be it a read's, is an
 * `IllegalStateException`: a store may be slow, and the transaction would hold its locks meanwhile. An after-commit action
 * (`TransactionManager.afterCommit`) runs with none open. A store implements the protected methods, which that check comes
 * before.
 *
 * A delete of what is not there succeeds. One that fails is a `StorageException` that names what is left, and a delete of several
 * files tries them all first. Whoever is not a purge logs it and goes on (`FileStoreService.deleteOrLog`).
 */
trait FileStoreService:
  /** Takes the asset's staged file into the store. Any other file is a `StorageException` and stays where it is. */
  final def addAsset(assetWithData: AssetWithData): Unit = outsideTransaction(storeAsset(assetWithData))

  /**
   * The asset's original, open to read, for the caller to close. A `NotFoundException` when the store has none, as of an External
   * asset, and a `StorageException` when it cannot be read. What reads an asset's original asks `AssetService.openOriginal`.
   */
  def openOriginal(assetId: String): OpenOriginal

  /**
   * Whether the file is the asset's stored original itself, under another path (a hard link, a second mount). False when the
   * store has no original of the asset, and a `StorageException` when it cannot be told.
   */
  def isOriginal(assetId: String, file: Path): Boolean

  /**
   * Stores one version of an image of the asset, whole or, whatever fails, not at all. The asset's other versions stay. Write one
   * before the transaction that makes it current, and delete the one it replaces once that has committed.
   */
  final def addImage(assetId: String, image: AssetImage, data: Array[Byte]): Unit =
    outsideTransaction(storeImage(assetId, image, data))

  /** That version of the image; a `NotFoundException` when the store has none, and a `StorageException` when it cannot be read */
  def getImage(assetId: String, image: AssetImage): MimedPreviewData

  final def deleteImage(assetId: String, image: AssetImage): Unit = outsideTransaction(removeImage(assetId, image))

  /**
   * The names of the asset's files in the directory `kind` (`Const.DataStore`): every one that begins with its ID, whatever comes
   * after that. As all IDs are of one length, none is another asset's.
   */
  def namesOf(assetId: String, kind: String): List[String]

  /** Deletes the asset's original and every version of its images, those that a crash or a failed delete left behind too */
  final def purgeAssetById(id: String): Unit = outsideTransaction(removeAsset(id))

  /** Stores the four images of a Face under its ID, some of them perhaps where that fails (`FaceRecognitionService.withImages`) */
  final def addFace(face: Face, faceImages: FaceImages): Unit = outsideTransaction(storeFace(face, faceImages))
  def getDisplayFaceById(faceId: String): MimedFaceData
  def getAlignedGreyscaleFaceById(faceId: String): MimedFaceData
  def getDetectedFaceById(faceId: String): MimedFaceData
  def getAlignedFaceById(faceId: String): MimedFaceData
  final def purgeFaceById(id: String): Unit = outsideTransaction(removeFace(id))

  protected def storeAsset(assetWithData: AssetWithData): Unit
  protected def storeImage(assetId: String, image: AssetImage, data: Array[Byte]): Unit
  protected def removeImage(assetId: String, image: AssetImage): Unit
  protected def removeAsset(id: String): Unit
  protected def storeFace(face: Face, faceImages: FaceImages): Unit
  protected def removeFace(id: String): Unit

  private def outsideTransaction(change: => Unit): Unit =
    if RequestContext.conn.value.isDefined then
      throw IllegalStateException("A file is stored or deleted while a transaction is open")
    change
