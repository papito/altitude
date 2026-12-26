package altitude.core

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.Properties
import java.util.jar.JarEntry
import java.util.jar.JarFile
import org.apache.commons.io.FileUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters._
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.transactions.TransactionManager
import altitude.core.util.LockFile
import altitude.core.util.UserCache

// Left to themselves, ONNX Runtime and sqlite-jdbc unpack about 30 MB into the temp folder at every start. A killed run leaves
// it there, and so does any run on Windows, which cannot delete a loaded library.
object NativeLibraries:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val BUILD = "Altitude-Build"
  val PLATFORM = "Altitude-Platform"

  val ONNX_RUNTIME_DIR = "onnxruntime.native.path"
  val SQLITE_JDBC_DIR = "org.sqlite.lib.path"
  val SQLITE_JDBC_NAME = "org.sqlite.lib.name"
  val JNA_DIR = "jna.boot.library.path"
  val JNA_NO_UNPACK = "jna.nounpack"

  val UNUSED_FOR: Duration = Duration.ofDays(30)

  val TOUCH_EVERY: FiniteDuration = 1.day

  val LOCK_FILE = ".lock"

  private val PART = ".part"

  private val Safe = "[0-9A-Za-z_-]+".r

  private enum Library(val folder: String, val property: String):
    case OnnxRuntime extends Library("ai/onnxruntime/native/", ONNX_RUNTIME_DIR)
    case SqliteJdbc extends Library("org/sqlite/native/", SQLITE_JDBC_DIR)
    case SqliteVector extends Library("sqlite-vector/", TransactionManager.NATIVE_DIR_PROPERTY)
    case Jna extends Library("com/sun/jna/darwin-aarch64/", JNA_DIR)

  @volatile private[core] var inUse: Option[Path] = None

  def prepare(): Unit = inUse = prepare(ownJar, userNatives, System.getProperties, Instant.now())

  private def userNatives: Path =
    val home = System.getProperty("user.home")
    val cache = UserCache.folder(sys.env.get, home).getOrElse {
      throw IllegalStateException(
        "The native libraries' folder is unknown: XDG_CACHE_HOME is not an absolute path, and the home directory " +
          s"(user.home: $home) is not one either. Set XDG_CACHE_HOME to a folder to keep them in.")
    }
    cache.resolve("natives")

  def prepare(jar: Option[Path], natives: => Path, properties: Properties, now: Instant): Option[Path] =
    def isUnset(property: String) = Option(properties.getProperty(property)).forall(_.isEmpty)

    jar.flatMap(platformJarOf).flatMap {
      case (file, build, platform) =>
        Using.resource(file) {
          file =>
            val entries = Library.values.toSeq.map(library => library -> entriesOf(file, library)).toMap
            val unset = Library.values.filter(library => entries(library).nonEmpty && isUnset(library.property))
            if unset.isEmpty then
              logger.debug("Each native library's folder is named by its property: nothing is unpacked")
              None
            else
              val root = natives
              val folder = root.resolve(s"$build-$platform")
              try
                Files.createDirectories(root)
                LockFile.locked(root.resolve(LOCK_FILE), "unpacking the native libraries") {
                  Files.createDirectories(folder)
                  unpack(file, entries.values.flatten.toSeq, folder)
                  Files.setLastModifiedTime(folder, FileTime.from(now))
                  prune(root, folder, now)
                }
              catch
                case e: IOException =>
                  throw IllegalStateException(
                    s"The native libraries could not be unpacked into $folder: ${e.getClass.getSimpleName}: ${e.getMessage}",
                    e)

              unset.foreach {
                library =>
                  properties.setProperty(library.property, folder.toString)
                  library match
                    case Library.SqliteJdbc if isUnset(SQLITE_JDBC_NAME) =>
                      properties.setProperty(SQLITE_JDBC_NAME, fileName(entries(library).head))
                    // Even with its path set, JNA would create an unpack folder in the home folder.
                    case Library.Jna => properties.setProperty(JNA_NO_UNPACK, "true")
                    case _ =>
              }
              logger.info(s"Native libraries: $folder")
              Some(folder)
        }
    }

  def touchInUse(): Unit =
    inUse.foreach {
      folder =>
        try Files.setLastModifiedTime(folder, FileTime.from(Instant.now()))
        // Pekko's scheduler never runs a task again once it has thrown.
        catch case NonFatal(e) => logger.warn(s"Could not touch the native libraries' folder $folder: $e")
    }

  def ownJar: Option[Path] = Environment.codeLocation.filter(Files.isRegularFile(_))

  private def platformJarOf(jar: Path): Option[(JarFile, String, String)] =
    val file = JarFile(jar.toFile)
    val attributes = Option(file.getManifest).map(_.getMainAttributes)
    (attributes.flatMap(a => Option(a.getValue(BUILD))), attributes.flatMap(a => Option(a.getValue(PLATFORM)))) match
      case (Some(build @ Safe()), Some(platform @ Safe())) => Some((file, build, platform))
      case (Some(build), Some(platform)) =>
        file.close()
        throw IllegalStateException(
          s"$jar names a build or a platform that is no folder name: $BUILD $build, $PLATFORM $platform")
      case _ =>
        file.close()
        logger.debug(s"$jar is no platform jar ($BUILD and $PLATFORM are not both in its manifest): nothing is unpacked")
        None

  private def entriesOf(jar: JarFile, library: Library): Seq[JarEntry] =
    jar.entries().asScala.filter(entry => !entry.isDirectory && entry.getName.startsWith(library.folder)).toSeq.sortBy(_.getName)

  private def fileName(entry: JarEntry): String = entry.getName.split('/').last

  private def unpack(jar: JarFile, entries: Seq[JarEntry], folder: Path): Unit =
    val names = entries.map(fileName)
    if names.distinct.size != names.size then
      throw IllegalStateException(
        s"Two native libraries of one name in ${jar.getName}: ${names.diff(names.distinct).mkString(", ")}")

    Using.resource(Files.newDirectoryStream(folder, s"*$PART"))(_.asScala.toList).foreach(Files.delete)

    val written = entries.filterNot(entry => inPlace(entry, folder.resolve(fileName(entry))))
    written.foreach {
      entry =>
        val name = fileName(entry)
        val part = Files.createTempFile(folder, s"$name.", PART)
        try
          Using.resource(jar.getInputStream(entry))(in => Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING))
          // A file system may persist the rename before the content, so a crash could leave a damaged library in place.
          Using.resource(FileChannel.open(part, StandardOpenOption.WRITE))(_.force(true))
          Files.move(part, folder.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        finally Files.deleteIfExists(part): Unit
    }
    if written.isEmpty then logger.debug(s"The native libraries are in place in $folder")
    else logger.info(s"Unpacked ${written.map(fileName).mkString(", ")} into $folder")

  private def inPlace(entry: JarEntry, file: Path): Boolean =
    Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && entry.getSize >= 0 && Files.size(file) == entry.getSize

  private def prune(natives: Path, own: Path, now: Instant): Unit =
    val before = now.minus(UNUSED_FOR)
    val folders = Using
      .resource(Files.list(natives))(_.iterator().asScala.toList)
      .filter(path => path.getFileName != own.getFileName && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
    folders.filter(Files.getLastModifiedTime(_, LinkOption.NOFOLLOW_LINKS).toInstant.isBefore(before)).foreach {
      folder =>
        try
          FileUtils.deleteDirectory(folder.toFile)
          logger.info(s"Removed $folder, native libraries no start has used for ${UNUSED_FOR.toDays} days")
        catch case NonFatal(e) => logger.warn(s"Could not remove $folder, native libraries unused for long: $e")
    }
