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
import altitude.core.StorageException
import altitude.core.models.AssetWithData
import altitude.core.service.filestore.FileStoreService.deleteOrLog

object FileSystemStoreService:
  private val TEMPORARY = ".tmp"

  /** Whether the file of the store is one that an image is written to before it gets its name, which a crash may have left */
  def isTemporary(file: Path): Boolean = file.getFileName.toString.endsWith(TEMPORARY)

/** The store on the server's own disk */
class FileSystemStoreService(app: Altitude) extends FileStoreService:
  import FileSystemStoreService.TEMPORARY

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Makes the directory of a Library that is being created, so that a store with no file yet can be told from one whose disk is
   * away
   */
  def prepare(libraryId: String): Unit =
    val directory = pathOf(libraryId)
    try Files.createDirectories(directory): Unit
    catch case ex: IOException => throw StorageException(s"Error creating the directory $directory: $ex")

  /** Deletes the directory that [[prepare]] made */
  def discard(libraryId: String): Unit =
    val directory = pathOf(libraryId)
    try Files.deleteIfExists(directory): Unit
    catch case ex: IOException => logger.warn(s"Could not delete the directory $directory of a Library that was not created: $ex")

  /** Where the asset's original is, for a decoder that opens the file itself. It may not be there. */
  def pathOfOriginal(assetId: String): Path = pathOf(originalOf(assetId))

  override def openOriginal(assetId: String): OpenOriginal =
    val file = pathOfOriginal(assetId)
    try LocalOriginal(FileChannel.open(file, StandardOpenOption.READ))
    catch
      case _: NoSuchFileException => throw NotFoundException(s"Cannot find file $file")
      case ex: IOException => throw StorageException(s"Error opening $file: $ex")

  override def isOriginal(assetId: String, file: Path): Boolean =
    val original = pathOfOriginal(assetId)
    try !Files.notExists(original) && Files.isSameFile(file, original)
    catch case ex: IOException => throw StorageException(s"Cannot tell $file from $original: $ex")

  override protected def storeOriginal(name: String, dataAsset: AssetWithData): Unit =
    app.service.staging.requireStaged(dataAsset.path)
    val destFile = pathOf(name)
    try
      Files.createDirectories(destFile.getParent)
      // Staging is on this filesystem, so this is a rename
      Files.move(dataAsset.path, destFile, StandardCopyOption.REPLACE_EXISTING)
      logger.trace(s"Stored ${dataAsset.path} as $destFile")
    catch
      case ex: IOException =>
        throw StorageException(s"Error storing ${dataAsset.path} as $destFile: $ex")

  override protected def storeFaceImages(images: List[(String, Array[Byte])]): Unit =
    for (name, data) <- images do
      val file = pathOf(name)
      logger.trace(s"Storing $file")
      try FileUtils.writeByteArrayToFile(file.toFile, data)
      catch case ex: IOException => throw StorageException(s"Error writing $file: $ex")

  override protected def storeImage(name: String, data: Array[Byte]): Unit =
    val destination = pathOf(name)
    // Its name begins with the asset's ID too, so that a purge finds one that a crash left
    val temporary = destination.resolveSibling(s"${destination.getFileName}$TEMPORARY")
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

  override def namesOf(assetId: String, kind: String): List[String] =
    val directory = pathOf(nameOf(kind, assetId)).getParent
    try
      Using.resource(Files.newDirectoryStream(directory, (file: Path) => file.getFileName.toString.startsWith(assetId))) {
        files => files.asScala.map(_.getFileName.toString).toList
      }
    catch
      case _: NoSuchFileException => Nil
      case ex @ (_: IOException | _: DirectoryIteratorException) =>
        throw StorageException(s"Error listing the files of asset [$assetId] in $directory: $ex")

  override protected def read(name: String): Array[Byte] =
    val file = pathOf(name)
    try Files.readAllBytes(file)
    catch
      case _: NoSuchFileException => throw NotFoundException(s"Cannot find file $file")
      case ex: IOException => throw StorageException(s"Error reading $file: $ex")

  override protected def delete(name: String): Unit = deleteFile(pathOf(name))

  private def deleteFile(file: Path): Unit =
    try Files.deleteIfExists(file): Unit
    catch case ex: IOException => throw StorageException(s"Could not delete $file: $ex")

  private def pathOf(name: String): Path = Path.of(app.dataPath, C.DataStore.REPOSITORIES, name)
