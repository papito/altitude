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
import altitude.core.models.OriginalFile
import altitude.core.service.filestore.FileStoreService.deleteOrLog

object FileSystemStoreService:
  private val TEMPORARY = ".tmp"

  def isTemporary(file: Path): Boolean = file.getFileName.toString.endsWith(TEMPORARY)

  def storeWhole(destination: Path, data: Array[Byte]): Unit =
    val temporary = destination.resolveSibling(s"${destination.getFileName}$TEMPORARY")
    try
      Files.createDirectories(destination.getParent)
      Using.resource(
        FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
        channel =>
          val buffer = ByteBuffer.wrap(data)
          while buffer.hasRemaining do channel.write(buffer): Unit
          // The rename can reach the disk before the content does, so a crash could leave a truncated image under its name
          channel.force(true)
      }
      Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING): Unit
    catch
      case ex: IOException =>
        deleteOrLog(deleteFile(temporary))
        throw StorageException(s"Error storing $destination: $ex")

  private def deleteFile(file: Path): Unit =
    try Files.deleteIfExists(file): Unit
    catch case ex: IOException => throw StorageException(s"Could not delete $file: $ex")

class FileSystemStoreService(app: Altitude) extends FileStoreService:
  import FileSystemStoreService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def prepare(libraryId: String): Unit =
    val directory = pathOf(libraryId)
    try Files.createDirectories(directory): Unit
    catch case ex: IOException => throw StorageException(s"Error creating the directory $directory: $ex")

  def discard(libraryId: String): Unit =
    val directory = pathOf(libraryId)
    try Files.deleteIfExists(directory): Unit
    catch case ex: IOException => logger.warn(s"Could not delete the Library directory $directory: $ex")

  def deleteAll(libraryId: String): Unit =
    outsideTransaction {
      val directory = pathOf(libraryId)
      try if Files.isDirectory(directory) then FileUtils.cleanDirectory(directory.toFile)
      catch case ex: IOException => throw StorageException(s"Could not delete all of $directory: $ex")
    }

  def pathOf(original: OriginalFile): Path = pathOf(nameOf(original))

  override def openOriginal(original: OriginalFile): OpenOriginal =
    val file = pathOf(original)
    try LocalOriginal(FileChannel.open(file, StandardOpenOption.READ))
    catch
      case _: NoSuchFileException => throw NotFoundException(s"Cannot find file $file")
      case ex: IOException => throw StorageException(s"Error opening $file: $ex")

  override def isOriginal(original: OriginalFile, file: Path): Boolean =
    val stored = pathOf(original)
    try !Files.notExists(stored) && Files.isSameFile(file, stored)
    catch case ex: IOException => throw StorageException(s"Cannot tell $file from $stored: $ex")

  override protected def storeOriginal(name: String, dataAsset: AssetWithData): Unit =
    app.service.staging.requireStaged(dataAsset.path)
    val destFile = pathOf(name)
    try
      Files.createDirectories(destFile.getParent)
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
    logger.trace(s"Storing $destination")
    storeWhole(destination, data)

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

  private def pathOf(name: String): Path = Path.of(app.dataPath, C.DataStore.REPOSITORIES, name)
