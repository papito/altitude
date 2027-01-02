package altitude.core.service.filestore

import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.{ Const => C }
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.Validators
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.models.MimedFaceData
import altitude.core.models.MimedPreviewData
import altitude.core.models.OriginalFile
import altitude.core.service.filestore.FileStoreService.FORMER_EDITED_IMAGES
import altitude.core.service.filestore.FileStoreService.deleteEach
import altitude.core.service.filestore.FileStoreService.fileKeyIn

object FileStoreService:
  private val logger: Logger = LoggerFactory.getLogger(classOf[FileStoreService])

  def deleteEach[A](items: Iterable[A])(delete: A => Unit): Unit =
    val failures = items.toList.flatMap {
      item =>
        try
          delete(item)
          None
        catch case failure: StorageException => Some(failure.msg)
    }
    if failures.nonEmpty then throw StorageException(failures.mkString("; "))

  def deleteOrLog(deletes: => Unit): Unit =
    try deletes
    catch case failure: StorageException => logger.error(s"Files are left in the store. ${failure.msg}")

  def looksStored(file: Path): Boolean =
    val name = file.getFileName.toString
    Validators.isUuid(idIn(name)) && file.getParent.endsWith(name.take(2))

  def nameIn(libraryId: String, kind: String, id: String, suffix: String = ""): String =
    s"$libraryId/$kind/${id.take(2)}/$id$suffix"

  def originalNameIn(libraryId: String, assetId: String, fileKey: String, assetType: AssetType): String =
    nameIn(libraryId, C.DataStore.FILES, assetId, s"${Asset.keySuffix(fileKey)}.${assetType.fileExtension}")

  def idIn(name: String): String = name.take(ID_LENGTH)

  def fileKeyIn(name: String): Option[String] = name.drop(ID_LENGTH) match
    case KEYED(fileKey) => Some(fileKey)
    case rest => Option.unless(rest.startsWith("-"))("")

  private val KEYED = """-c([0-9a-f]+)\..*""".r

  private val ID_LENGTH = 36

  // Holds images of saved Edits on servers upgraded from a schema version before 8, until each asset's cleanup
  private val FORMER_EDITED_IMAGES = "display"

trait FileStoreService:
  final def addAsset(assetWithData: AssetWithData): Unit =
    outsideTransaction(storeOriginal(nameOf(assetWithData.asset), assetWithData))

  def openOriginal(original: OriginalFile): OpenOriginal

  def isOriginal(original: OriginalFile, file: Path): Boolean

  final def addImage(assetId: String, image: AssetImage, data: Array[Byte]): Unit =
    outsideTransaction(storeImage(nameOf(image.kind, assetId, image.suffix), data))

  final def getImage(assetId: String, image: AssetImage): MimedPreviewData =
    MimedPreviewData(assetId, image.mimeType, read(nameOf(image.kind, assetId, image.suffix)))

  final def deleteImage(assetId: String, image: AssetImage): Unit =
    outsideTransaction(delete(nameOf(image.kind, assetId, image.suffix)))

  def namesOf(assetId: String, kind: String): List[String]

  final def purgeAssetById(id: String): Unit = deleteUnused(id, isUsed = Set.empty)

  final def deleteUnused(assetId: String, isUsed: String => Boolean): Unit =
    outsideTransaction {
      deleteEach(
        List(C.DataStore.FILES, C.DataStore.PREVIEW, C.DataStore.LARGE_PREVIEW, C.DataStore.CAMERA, FORMER_EDITED_IMAGES)) {
        kind =>
          deleteEach(namesOf(assetId, kind).filterNot(name => fileKeyIn(name).exists(isUsed))) {
            name => delete(nameOf(kind, assetId, name.stripPrefix(assetId)))
          }
      }
    }

  final def addFaces(faces: List[(Face, Array[Byte])]): Unit =
    outsideTransaction(storeFaceImages(faces.map((face, image) => faceImageOf(face.persistedId) -> image)))

  final def getDisplayFaceById(faceId: String): MimedFaceData = MimedFaceData(read(faceImageOf(faceId)))

  final def purgeFaceById(id: String): Unit = outsideTransaction(delete(faceImageOf(id)))

  protected def storeOriginal(name: String, assetWithData: AssetWithData): Unit
  protected def storeImage(name: String, data: Array[Byte]): Unit
  protected def storeFaceImages(images: List[(String, Array[Byte])]): Unit
  protected def read(name: String): Array[Byte]
  protected def delete(name: String): Unit

  final protected def nameOf(original: OriginalFile): String =
    import original.*
    FileStoreService.originalNameIn(RequestContext.getRepository.persistedId, assetId, fileKey, assetType)

  final protected def nameOf(kind: String, id: String, suffix: String = ""): String =
    FileStoreService.nameIn(RequestContext.getRepository.persistedId, kind, id, suffix)

  private def faceImageOf(faceId: String): String =
    nameOf(C.DataStore.FACES, faceId, s"-display.${MimedFaceData.FILE_EXTENSION}")

  final protected def outsideTransaction[A](change: => A): A =
    if RequestContext.conn.value.isDefined then
      throw IllegalStateException("A file is stored or deleted while a transaction is open")
    change
