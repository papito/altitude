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

/** A complete Backup in a destination: an Incremental backup is a directory, an Archive backup one file */
final case class Backup(path: Path, format: BackupFormat):
  def name: String = path.getFileName.toString

  /** The time in its name, which orders it among the others. The time that it was made at is in its manifest. */
  private[backup] def nameTime: Instant = Backup.timeIn(name).get

object Backup:
  final private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** The form of Backups that this build writes */
  val FORMAT_VERSION = 1

  val DATABASE = "database.zip"

  /** The database in a form that either engine can be loaded from ([[JsonCopy]]). Only there if an Admin included it. */
  val JSON_COPY = "database-json.zip"

  /** A line for each of the Libraries' files, as JSON ([[StoredFile]]) */
  val FILE_LIST = "files.gz"

  /** Written last, so an Incremental backup without it is not complete */
  val MANIFEST = "backup.json"

  /** The directory of a destination that holds the files of its Incremental backups, each named by its SHA-256 */
  val SHARED = "files"

  /** What the name of a file ends in until it is whole */
  val PARTIAL = ".partial"

  val INCREMENTAL_NAME: Regex = """altitude-\d{8}T\d{6}Z""".r
  val ARCHIVE_NAME: Regex = (INCREMENTAL_NAME.regex + Regex.quote(".zip")).r
  val UNFINISHED_ARCHIVE_NAME: Regex = (ARCHIVE_NAME.regex + Regex.quote(PARTIAL)).r

  // Strict, so that a name with no real time in it is not taken for a Backup's
  private val NAME =
    DateTimeFormatter
      .ofPattern("'altitude-'uuuuMMdd'T'HHmmss'Z'")
      .withZone(ZoneOffset.UTC)
      .withResolverStyle(ResolverStyle.STRICT)

  private val BUFFER_BYTES = 64 * 1024

  /** What a backup leaves free on every disk that it writes to, as the server may need it for its database and its imports */
  private val RESERVE_BYTES = 1024L * 1024 * 1024

  private given JsonCodec.ReadWriter[Instant] = JsonCodec.readwriter[String].bimap(_.toString, Instant.parse(_))

  /**
   * `files` and `bytes` count the Libraries' files that the Backup holds, and `lackedOriginals` the originals that it should hold
   * and does not hold whole. One that is missing on the disk is none of these if the Backup has it from an earlier one.
   * `leftOutPreviews` counts the Previews, edited ones included, that the Backup lacks because an Admin chose to leave them out.
   * `jsonCopySha256` is none if the Backup has no JSON copy.
   */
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

  /**
   * One of the Libraries' files. `path` is its place under the data directory's `repositories`, and `storedAt` where the Backup
   * has it, from the Backup's own root. Both have "/" between their names on every system.
   */
  final case class StoredFile(path: String, size: Long, modifiedAt: Instant, sha256: String, storedAt: String)

  object StoredFile:
    given JsonCodec.ReadWriter[StoredFile] = JsonCodec.macroRW

  /** What a Backup holds, read alike whatever its format */
  final class Contents private[Backup] (root: Path):
    val database: Path = root.resolve(DATABASE)
    val jsonCopy: Path = root.resolve(JSON_COPY)
    val fileList: Path = root.resolve(FILE_LIST)

    /** Read from the disk each time, which fails once the Backup is gone */
    def manifest: Manifest = JsonCodec.read[Manifest](Files.readString(root.resolve(MANIFEST)))

    /** Reads the file list as a stream, which ends with `f` */
    def files[A](f: Iterator[StoredFile] => A): A =
      Using.resource(BufferedReader(InputStreamReader(GZIPInputStream(Files.newInputStream(fileList)), UTF_8))) {
        lines => f(Iterator.continually(lines.readLine()).takeWhile(_ != null).map(JsonCodec.read[StoredFile](_)))
      }

    def at(file: StoredFile): Path = root.resolve(file.storedAt).normalize

  /** Lends `f` what the Backup at `path` holds. Its paths are of no use once `f` ends. */
  def read[A](path: Path)(f: Contents => A): A =
    if Files.isDirectory(path) then f(Contents(path))
    else Using.resource(FileSystems.newFileSystem(path))(zip => f(Contents(zip.getPath("/"))))

  /** The name that a Backup of the time has, less the `.zip` of an Archive backup */
  private[backup] def nameAt(time: Instant): String = NAME.format(time)

  private def timeIn(name: String): Option[Instant] = Try(NAME.parse(name.stripSuffix(".zip"), Instant.from(_))).toOption

  /** The complete Backups in a destination, the latest first. One that cannot be told complete or not is an `IOException`. */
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

  /**
   * Whether the directory of an Incremental backup has its manifest. A failure to tell is thrown: taken for incomplete, a Backup
   * would be deleted because its drive did not answer.
   */
  private[backup] def isComplete(directory: Path): Boolean =
    try Files.readAttributes(directory.resolve(MANIFEST), classOf[BasicFileAttributes]).isRegularFile
    catch case _: NoSuchFileException => false

  private[service] def namesIn(directory: Path): List[String] =
    Using.resource(Files.list(directory))(_.iterator.asScala.map(_.getFileName.toString).toList)

  /** Has the names in the directory on the disk as well, where the system can do that, which Windows cannot */
  private[service] def flushDirectory(directory: Path): Unit =
    try Using.resource(FileChannel.open(directory, StandardOpenOption.READ))(_.force(true))
    catch case e: IOException => logger.trace(s"Cannot flush the directory $directory", e)

  /** Lends `write` a stream to the file, whose content is on the disk once this ends */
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

  /** As [[writing]], but the file has its name only once it is whole */
  private[backup] def placing[A](file: Path)(write: OutputStream => A): A =
    val partial = file.resolveSibling(file.getFileName.toString + PARTIAL)
    val result = writing(partial)(write)
    Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE)
    flushDirectory(file.getParent)
    result

  /** The names of the entries that are left in the zip. Each has to be read before the next is asked for. */
  private[backup] def entriesOf(zip: ZipInputStream): Iterator[String] =
    Iterator.continually(zip.getNextEntry).takeWhile(_ != null).map(_.getName)

  /** `in`, but a failure to read it is thrown as `failed` makes it, so that it is not taken for one to write what was read */
  private[backup] def failingAs(in: InputStream, failed: IOException => Exception): InputStream =
    new FilterInputStream(in):
      override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
        try super.read(bytes, offset, length)
        catch case e: IOException => throw failed(e)

  /** What to say of a failure of the file system, without its path, which the message of a `FileSystemException` starts with */
  private[backup] def failure(what: String, e: IOException): BackupException =
    val reason = e match
      case _: AccessDeniedException => Some("access is denied")
      case _: NoSuchFileException => Some("a file or folder is gone, or its drive is no longer connected")
      case e: FileSystemException => Option(e.getReason)
      case e => Option(e.getMessage)
    BackupException(s"$what${reason.fold("")(": " + _)}.", Some(e))

  /** Whether the bytes fit on the directory's disk and leave the reserve free */
  private[backup] def hasSpace(needed: Long, directory: Path): Boolean = needed + RESERVE_BYTES <= freeSpace(directory)

  /** Fails unless the bytes fit ([[hasSpace]]); the message says that `work` needs them in `place`, which is the directory */
  private[backup] def requireSpace(needed: Long, directory: Path, place: String, work: String = "The backup"): Unit =
    if !hasSpace(needed, directory) then
      throw BackupException(
        s"Available space in $place is ${Util.humanReadableByteCount(freeSpace(directory))}. " +
          s"$work needs ${Util.humanReadableByteCount(needed + RESERVE_BYTES)} of free space, " +
          s"including a ${Util.humanReadableByteCount(RESERVE_BYTES)} reserve.")

  private def freeSpace(directory: Path): Long = Files.getFileStore(directory).getUsableSpace

  /** The place of a shared file, from its destination's [[SHARED]] directory */
  private[backup] def sharedPath(sha256: String): String = s"${sha256.take(2)}/$sha256"

  /** `StoredFile.storedAt` of a shared file, which an Incremental backup lists */
  private[backup] def storedShared(sha256: String): String = s"../$SHARED/${sharedPath(sha256)}"

  /** `StoredFile.storedAt` in an Archive backup */
  private[backup] def storedInArchive(path: String): String = Const.DataStore.REPOSITORIES + RelPath.SEPARATOR + path
