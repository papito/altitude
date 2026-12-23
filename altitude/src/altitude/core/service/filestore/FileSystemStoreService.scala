package altitude.core.service.filestore

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import org.apache.commons.io.FileUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._
import scala.util.Using

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.models.FaceImages
import altitude.core.models.MimedFaceData
import altitude.core.models.MimedPreviewData
import altitude.core.service.filestore.FileStoreService.deleteEach
import altitude.core.service.filestore.FileStoreService.deleteOrLog

class FileSystemStoreService(app: Altitude) extends FileStoreService:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  override def openOriginal(assetId: String): OpenOriginal =
    val file = originalPath(assetId)
    try LocalOriginal(FileChannel.open(file, StandardOpenOption.READ))
    catch
      case _: NoSuchFileException => throw NotFoundException(s"Cannot find file $file")
      case ex: IOException => throw StorageException(s"Error opening $file: $ex")

  override def isOriginal(assetId: String, file: Path): Boolean =
    val original = originalPath(assetId)
    try !Files.notExists(original) && Files.isSameFile(file, original)
    catch case ex: IOException => throw StorageException(s"Cannot tell $file from $original: $ex")

  override protected def storeAsset(dataAsset: AssetWithData): Unit =
    // A move takes the file from where it is, so it is asked of no file but the app's own
    if !app.service.staging.holds(dataAsset.path) then
      throw StorageException(s"Not a staged file, so not moved into the store: ${dataAsset.path}")
    val destFile = originalPath(dataAsset.asset.persistedId)
    try
      Files.createDirectories(destFile.getParent)
      // Staging is on this filesystem, so this is a rename
      Files.move(dataAsset.path, destFile, StandardCopyOption.REPLACE_EXISTING)
      logger.trace(s"Stored ${dataAsset.path} as $destFile")
    catch
      case ex: IOException =>
        throw StorageException(s"Error storing ${dataAsset.path} as $destFile: $ex")

  override protected def storeFace(face: Face, faceImages: FaceImages): Unit =
    val faceId = face.persistedId
    logger.trace(s"Creating face [$faceId] on file system")
    putBinaryData(displayFacePath(faceId), faceImages.displayImage)
    putBinaryData(detectedFacePath(faceId), faceImages.image)
    putBinaryData(alignedFacePath(faceId), faceImages.alignedImage)
    putBinaryData(alignedGreyscaleFacePath(faceId), faceImages.alignedImageGs)

  override protected def storeImage(assetId: String, image: AssetImage, data: Array[Byte]): Unit =
    val destination = pathOf(assetId, image)
    // Its name begins with the asset's ID too, so that a purge finds one that a crash left
    val temporary = destination.resolveSibling(s"${destination.getFileName}.tmp")
    logger.trace(s"Storing $destination")
    try
      Files.createDirectories(destination.getParent)
      Using.resource(
        FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
        channel =>
          val buffer = ByteBuffer.wrap(data)
          while buffer.hasRemaining do channel.write(buffer): Unit
          // On the disk before the rename, so that a crash never leaves a truncated image under its name
          channel.force(true)
      }
      Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING): Unit
    catch
      case ex: IOException =>
        deleteOrLog(deleteFile(temporary))
        throw StorageException(s"Error storing $destination: $ex")

  override def getImage(assetId: String, image: AssetImage): MimedPreviewData =
    MimedPreviewData(assetId = assetId, data = getBinaryData(pathOf(assetId, image)))

  override protected def removeImage(assetId: String, image: AssetImage): Unit =
    deleteFile(pathOf(assetId, image))

  override def namesOf(assetId: String, kind: String): List[String] =
    val directory = directoryOf(assetId, kind)
    try
      Using.resource(Files.newDirectoryStream(directory, (file: Path) => file.getFileName.toString.startsWith(assetId))) {
        files => files.asScala.map(_.getFileName.toString).toList
      }
    catch
      case _: NoSuchFileException => Nil
      case ex @ (_: IOException | _: DirectoryIteratorException) =>
        throw StorageException(s"Error listing the files of asset [$assetId] in $directory: $ex")

  private def pathOf(assetId: String, image: AssetImage): Path =
    directoryOf(assetId, image.kind).resolve(assetId + image.suffix)

  /** Where the context Library has the files of a kind (`Const.DataStore`) that are of the asset or the Face with the ID */
  private def directoryOf(id: String, kind: String): Path =
    Path.of(app.dataPath, C.DataStore.REPOSITORIES, RequestContext.getRepository.persistedId, kind, id.substring(0, 2))

  private def deleteFile(file: Path): Unit =
    try Files.deleteIfExists(file): Unit
    catch case ex: IOException => throw StorageException(s"Could not delete $file: $ex")

  private def originalPath(assetId: String): Path = directoryOf(assetId, C.DataStore.FILES).resolve(assetId)

  private def displayFacePath(faceId: String): Path = facePath(faceId, "display")
  private def detectedFacePath(faceId: String): Path = facePath(faceId, "detected")
  private def alignedFacePath(faceId: String): Path = facePath(faceId, "aligned")
  private def alignedGreyscaleFacePath(faceId: String): Path = facePath(faceId, "aligned-gs")

  private def facePath(faceId: String, image: String): Path =
    directoryOf(faceId, C.DataStore.FACES).resolve(s"$faceId-$image.png")

  override def getDisplayFaceById(faceId: String): MimedFaceData =
    MimedFaceData(getBinaryData(displayFacePath(faceId)))

  override def getAlignedGreyscaleFaceById(faceId: String): MimedFaceData =
    MimedFaceData(getBinaryData(alignedGreyscaleFacePath(faceId)))

  override def getDetectedFaceById(faceId: String): MimedFaceData =
    MimedFaceData(getBinaryData(detectedFacePath(faceId)))

  override def getAlignedFaceById(faceId: String): MimedFaceData =
    MimedFaceData(getBinaryData(alignedFacePath(faceId)))

  override protected def removeAsset(id: String): Unit =
    deleteEach(List(C.DataStore.FILES, C.DataStore.PREVIEW, C.DataStore.DISPLAY)) {
      kind => deleteEach(namesOf(id, kind))(name => deleteFile(directoryOf(id, kind).resolve(name)))
    }

  override protected def removeFace(id: String): Unit =
    deleteEach(List(detectedFacePath(id), displayFacePath(id), alignedFacePath(id), alignedGreyscaleFacePath(id)))(deleteFile)

  private def getBinaryData(file: Path): Array[Byte] =
    try Files.readAllBytes(file)
    catch
      case _: NoSuchFileException => throw NotFoundException(s"Cannot find file $file")
      case ex: IOException => throw StorageException(s"Error reading $file: $ex")

  private def putBinaryData(file: Path, data: Array[Byte]): Unit =
    try FileUtils.writeByteArrayToFile(file.toFile, data)
    catch case ex: IOException => throw StorageException(s"Error writing $file: $ex")
