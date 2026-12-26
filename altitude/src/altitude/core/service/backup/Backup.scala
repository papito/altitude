package altitude.core.service.backup

import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.FileSystemException
import java.nio.file.FileSystems
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._
import scala.util.Try
import scala.util.Using
import scala.util.matching.Regex

import altitude.core.BackupException
import altitude.core.Const
import altitude.core.models.BackupFormat
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given
import altitude.core.util.RelPath
import altitude.core.util.Util

final case class Backup(path: Path, format: BackupFormat):
  def name: String = path.getFileName.toString

  private[backup] def nameTime: Instant = Backup.timeIn(name).get

object Backup:
  final private val logger: Logger = LoggerFactory.getLogger(getClass)

  val FORMAT_VERSION = 1

  val DATABASE = "database.zip"

  val JSON_COPY = "database-json.zip"

  val FILE_LIST = "files.gz"

  val MANIFEST = "backup.json"

  val SHARED = "files"

  val PARTIAL = ".partial"

  val INCREMENTAL_NAME: Regex = """altitude-\d{8}T\d{6}Z""".r
  val ARCHIVE_NAME: Regex = (INCREMENTAL_NAME.regex + Regex.quote(".zip")).r
  val UNFINISHED_ARCHIVE_NAME: Regex = (ARCHIVE_NAME.regex + Regex.quote(PARTIAL)).r

  private val NAME =
    DateTimeFormatter
      .ofPattern("'altitude-'uuuuMMdd'T'HHmmss'Z'")
      .withZone(ZoneOffset.UTC)
      .withResolverStyle(ResolverStyle.STRICT)

  private val BUFFER_BYTES = 64 * 1024

  private val RESERVE_BYTES = 1024L * 1024 * 1024

  private given JsonCodec.ReadWriter[Instant] = JsonCodec.readwriter[String].bimap(_.toString, Instant.parse(_))

  final case class Manifest(
      formatVersion: Int,
      engine: String,
      schemaVersion: Int,
      createdAt: Instant,
      files: Int,
      bytes: Long,
      lackedOriginals: Int,
      leftOutPreviews: Int,
      databaseSha256: String,
      jsonCopySha256: Option[String],
      fileListSha256: String)

  object Manifest:
    given JsonCodec.ReadWriter[Manifest] = JsonCodec.macroRW

  final case class StoredFile(path: String, size: Long, modifiedAt: Instant, sha256: String, storedAt: String)

  object StoredFile:
    given JsonCodec.ReadWriter[StoredFile] = JsonCodec.macroRW

  final class Contents private[Backup] (root: Path):
    val database: Path = root.resolve(DATABASE)
    val jsonCopy: Path = root.resolve(JSON_COPY)
    val fileList: Path = root.resolve(FILE_LIST)

    def manifest: Manifest = JsonCodec.read[Manifest](Files.readString(root.resolve(MANIFEST)))

    def files[A](f: Iterator[StoredFile] => A): A =
      Using.resource(BufferedReader(InputStreamReader(GZIPInputStream(Files.newInputStream(fileList)), UTF_8))) {
        lines => f(Iterator.continually(lines.readLine()).takeWhile(_ != null).map(JsonCodec.read[StoredFile](_)))
      }

    def at(file: StoredFile): Path = root.resolve(file.storedAt).normalize

  def read[A](path: Path)(f: Contents => A): A =
    if Files.isDirectory(path) then f(Contents(path))
    else Using.resource(FileSystems.newFileSystem(path))(zip => f(Contents(zip.getPath("/"))))

  private[backup] def nameAt(time: Instant): String = NAME.format(time)

  private def timeIn(name: String): Option[Instant] = Try(NAME.parse(name.stripSuffix(".zip"), Instant.from(_))).toOption

  def allIn(destination: Path): List[Backup] =
    namesIn(destination)
      .collect {
        case name @ ARCHIVE_NAME() => Backup(destination.resolve(name), BackupFormat.Archive)
        case name @ INCREMENTAL_NAME() if isComplete(destination.resolve(name)) =>
          Backup(destination.resolve(name), BackupFormat.Incremental)
      }
      .filter(backup => timeIn(backup.name).isDefined)
      .sortBy(_.name)
      .reverse

  private[backup] def isComplete(directory: Path): Boolean =
    // Files.isRegularFile is false on an I/O error too: a Backup whose drive did not respond would be deleted as unfinished
    try Files.readAttributes(directory.resolve(MANIFEST), classOf[BasicFileAttributes]).isRegularFile
    catch case _: NoSuchFileException => false

  private[service] def namesIn(directory: Path): List[String] =
    Using.resource(Files.list(directory))(_.iterator.asScala.map(_.getFileName.toString).toList)

  private[service] def flushDirectory(directory: Path): Unit =
    try Using.resource(FileChannel.open(directory, StandardOpenOption.READ))(_.force(true))
    // Windows cannot open a directory as a file, so this always fails there
    catch case e: IOException => logger.trace(s"Cannot flush the directory $directory", e)

  private[backup] def writing[A](file: Path)(write: OutputStream => A): A =
    Using.resource(
      FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
      channel =>
        val out = BufferedOutputStream(Channels.newOutputStream(channel), BUFFER_BYTES)
        val result = write(out)
        out.flush()
        channel.force(true)
        result
    }

  private[backup] def placing[A](file: Path)(write: OutputStream => A): A =
    val partial = file.resolveSibling(file.getFileName.toString + PARTIAL)
    val result = writing(partial)(write)
    Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE)
    flushDirectory(file.getParent)
    result

  private[backup] def entriesOf(zip: ZipInputStream): Iterator[String] =
    Iterator.continually(zip.getNextEntry).takeWhile(_ != null).map(_.getName)

  private[backup] def failingAs(in: InputStream, failed: IOException => Exception): InputStream =
    new FilterInputStream(in):
      override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
        try super.read(bytes, offset, length)
        catch case e: IOException => throw failed(e)

  private[backup] def failure(what: String, e: IOException): BackupException =
    val reason = e match
      case _: AccessDeniedException => Some("access is denied")
      case _: NoSuchFileException => Some("a file or folder is gone, or its drive is no longer connected")
      case e: FileSystemException => Option(e.getReason)
      case e => Option(e.getMessage)
    BackupException(s"$what${reason.fold("")(": " + _)}.", Some(e))

  private[backup] def hasSpace(needed: Long, directory: Path): Boolean = needed + RESERVE_BYTES <= freeSpace(directory)

  private[backup] def requireSpace(needed: Long, directory: Path, place: String, work: String = "The backup"): Unit =
    if !hasSpace(needed, directory) then
      throw BackupException(
        s"Available space in $place is ${Util.humanReadableByteCount(freeSpace(directory))}. " +
          s"$work needs ${Util.humanReadableByteCount(needed + RESERVE_BYTES)} of free space, " +
          s"including a ${Util.humanReadableByteCount(RESERVE_BYTES)} reserve.")

  private def freeSpace(directory: Path): Long = Files.getFileStore(directory).getUsableSpace

  private[backup] def sharedPath(sha256: String): String = s"${sha256.take(2)}/$sha256"

  private[backup] def storedShared(sha256: String): String = s"../$SHARED/${sharedPath(sha256)}"

  private[backup] def storedInArchive(path: String): String = Const.DataStore.REPOSITORIES + RelPath.SEPARATOR + path
