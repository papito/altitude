package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

import scala.jdk.CollectionConverters._
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.NativeLibraries
import altitude.core.TempFolder
import altitude.core.service.FaceDetectionService

/**
 * The directories the app stores into, or empties (`paths`, real paths). No scan may read them, and no scanned directory's files
 * are deleted from them. A directory matches by path or by file key (`Files.isSameFile` where there is none), which also catches
 * a second path no symbolic link explains, such as a volume mounted twice.
 */
class OwnDirectories(paths: List[Path]):
  private val keys: Set[AnyRef] = paths.flatMap(path => attributesOf(path).flatMap(read => Option(read.fileKey))).toSet

  private def attributesOf(path: Path): Option[BasicFileAttributes] =
    try Some(Files.readAttributes(path, classOf[BasicFileAttributes]))
    catch case _: IOException => None

  /** Whether the directory, read with these attributes, is one of them */
  def has(directory: Path, attributes: BasicFileAttributes): Boolean =
    Option(attributes.fileKey) match
      case Some(key) => keys.contains(key)
      case None =>
        paths.exists {
          path =>
            try Files.isSameFile(directory, path)
            catch case _: IOException => false
        }

  /** The first of them that is the path or a directory above it, if any */
  def at(path: Path): Option[Path] =
    Iterator.iterate(path)(_.getParent).takeWhile(_ != null).find(step => attributesOf(step).exists(has(step, _)))

  /** Whether the real path is, lies inside or holds one of them, by path and by the identity of every directory above either */
  def overlaps(real: Path): Boolean =
    paths.exists(path => real.startsWith(path) || path.startsWith(real)) || at(real).isDefined || {
      val candidate = OwnDirectories(List(real))
      paths.exists(candidate.at(_).isDefined)
    }

object OwnDirectories:
  /**
   * The directories the instance stores into, down to each Library's directory and the ones in it, as they are now. Each is
   * resolved on its own, since any may be a symbolic link out of the data directory (a store on another volume). Missing ones are
   * left out, except the data directory, which is then taken as written.
   *
   * Outside the data directory, those the instance empties or writes into: the JVM's temp folder where it is the server's own,
   * which a start empties (`TempFolder.ownFolder`), the face debug directory where face debug is on, which the service empties as
   * it starts, the model files' directory, and the folder of the native libraries it has unpacked, where it prunes those of other
   * builds. The logs go to the console, and uploads to the staging directory. Another directory that the app comes to store into
   * or empty joins these, or a Watch folder may import its files and delete them.
   */
  def of(app: Altitude): OwnDirectories =
    val data = Path.of(app.dataPath)
    val store = data.resolve(Const.DataStore.REPOSITORIES)
    val libraries = directoriesIn(store)
    val parts = app.service.staging.dir :: store :: libraries ::: libraries.flatMap(directoriesIn) ::: app.sqliteDir.toList
    val outside = TempFolder.ownFolder.toList ::: FaceDetectionService.debugDir(app.config).toList ::: app.models.root ::
      NativeLibraries.inUse.flatMap(folder => Option(folder.getParent)).toList

    OwnDirectories(
      (PathRules.realOrWritten(data) :: (parts ::: outside).filter(Files.isDirectory(_)).map(PathRules.realOrWritten)).distinct)

  // The directories in a directory, a symbolic link to one included; none for a directory that cannot be listed
  private def directoriesIn(directory: Path): List[Path] =
    try Using.resource(Files.newDirectoryStream(directory))(_.asScala.filter(Files.isDirectory(_)).toList)
    catch case _: IOException => Nil
