package altitude.core.service.filestore

import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.{ Const => C }
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.Validators
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.models.FaceImage
import altitude.core.models.FaceImages
import altitude.core.models.MimedFaceData
import altitude.core.models.MimedPreviewData
import altitude.core.service.filestore.FileStoreService.deleteEach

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
   * Whether the file can be one that the app stores, of any Library in any store, reached by a mount or a copy of it, as far as
   * its path tells: its name begins with an ID, whatever follows, in a directory named by the first two characters of that, as
   * `nameOf` has it
   */
  def looksStored(file: Path): Boolean =
    val name = file.getFileName.toString
    Validators.isUuid(name.take(ID_LENGTH)) && file.getParent.endsWith(name.take(2))

  private val ID_LENGTH = 36

/**
 * A store of a Library's files. A write or a delete while the thread has a transaction open, be it a read's, is an
 * `IllegalStateException`: a store may be slow, and the transaction would hold its locks meanwhile. An after-commit action
 * (`TransactionManager.afterCommit`) runs with none open.
 *
 * A delete of what is not there succeeds. One that fails is a `StorageException` that names what is left, and a delete of several
 * files tries them all first. Whoever is not a purge logs it and goes on (`FileStoreService.deleteOrLog`).
 *
 * A file has the same name in every kind of store ([[nameOf]]), so that copying them moves a Library. A store implements the
 * protected methods, which take that name and run after the check for a transaction.
 */
trait FileStoreService:
  /** Takes the asset's staged file into the store. Any other file is a `StorageException` and stays where it is. */
  final def addAsset(assetWithData: AssetWithData): Unit =
    outsideTransaction(storeOriginal(originalOf(assetWithData.asset.persistedId), assetWithData))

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
    outsideTransaction(storeImage(nameOf(image.kind, assetId, image.suffix), data))

  /** That version of the image; a `NotFoundException` when the store has none, and a `StorageException` when it cannot be read */
  final def getImage(assetId: String, image: AssetImage): MimedPreviewData =
    MimedPreviewData(assetId = assetId, data = read(nameOf(image.kind, assetId, image.suffix)))

  final def deleteImage(assetId: String, image: AssetImage): Unit =
    outsideTransaction(delete(nameOf(image.kind, assetId, image.suffix)))

  /**
   * The names of the asset's files in the directory `kind` (`Const.DataStore`): every one that begins with its ID, whatever comes
   * after that. As all IDs are of one length, none is another asset's.
   */
  def namesOf(assetId: String, kind: String): List[String]

  /** Deletes the asset's original and every version of its images, those that a crash or a failed delete left behind too */
  final def purgeAssetById(id: String): Unit =
    outsideTransaction {
      deleteEach(List(C.DataStore.FILES, C.DataStore.PREVIEW, C.DataStore.DISPLAY)) {
        kind => deleteEach(namesOf(id, kind))(name => delete(nameOf(kind, id, name.stripPrefix(id))))
      }
    }

  /** Stores the four images of each Face under its ID, some of them perhaps where that fails (`FaceRecognitionService.withImages`) */
  final def addFaces(faces: List[(Face, FaceImages)]): Unit =
    outsideTransaction {
      storeFaceImages(
        for (face, images) <- faces; kind <- FaceImage.values yield faceImageOf(face.persistedId, kind) -> images.of(kind))
    }

  final def getDisplayFaceById(faceId: String): MimedFaceData = faceImage(faceId, FaceImage.Display)
  final def getAlignedGreyscaleFaceById(faceId: String): MimedFaceData = faceImage(faceId, FaceImage.AlignedGreyscale)
  final def getDetectedFaceById(faceId: String): MimedFaceData = faceImage(faceId, FaceImage.Detected)
  final def getAlignedFaceById(faceId: String): MimedFaceData = faceImage(faceId, FaceImage.Aligned)

  final def purgeFaceById(id: String): Unit =
    outsideTransaction(deleteEach(FaceImage.values)(kind => delete(faceImageOf(id, kind))))

  protected def storeOriginal(name: String, assetWithData: AssetWithData): Unit
  protected def storeImage(name: String, data: Array[Byte]): Unit
  protected def storeFaceImages(images: List[(String, Array[Byte])]): Unit
  protected def read(name: String): Array[Byte]
  protected def delete(name: String): Unit

  final protected def originalOf(assetId: String): String = nameOf(C.DataStore.FILES, assetId)

  /** What the context Library's file of the asset or the Face with the ID is called, below the store's root */
  final protected def nameOf(kind: String, id: String, suffix: String = ""): String =
    s"${RequestContext.getRepository.persistedId}/$kind/${id.take(2)}/$id$suffix"

  private def faceImageOf(faceId: String, kind: FaceImage): String = nameOf(C.DataStore.FACES, faceId, kind.suffix)

  private def faceImage(faceId: String, kind: FaceImage): MimedFaceData = MimedFaceData(read(faceImageOf(faceId, kind)))

  final protected def outsideTransaction(change: => Unit): Unit =
    if RequestContext.conn.value.isDefined then
      throw IllegalStateException("A file is stored or deleted while a transaction is open")
    change
