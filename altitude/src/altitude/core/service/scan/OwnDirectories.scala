package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

import scala.jdk.CollectionConverters._
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const

/**
 * The directories the app stores into (`paths`, real paths). No scan may read them, and no scanned directory's files are deleted
 * from them. A directory matches by path or by file key (`Files.isSameFile` where there is none), which also catches a second
 * path no symbolic link explains, such as a volume mounted twice.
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
   */
  def of(app: Altitude): OwnDirectories =
    val data = Path.of(app.dataPath)
    val store = data.resolve(Const.DataStore.REPOSITORIES)
    val libraries = directoriesIn(store)
    val parts = app.service.staging.dir :: store :: libraries ::: libraries.flatMap(directoriesIn) ::: app.sqliteDir.toList

    OwnDirectories((PathRules.realOrWritten(data) :: parts.filter(Files.isDirectory(_)).map(PathRules.realOrWritten)).distinct)

  // The directories in a directory, a symbolic link to one included; none for a directory that cannot be listed
  private def directoriesIn(directory: Path): List[Path] =
    try Using.resource(Files.newDirectoryStream(directory))(_.asScala.filter(Files.isDirectory(_)).toList)
    catch case _: IOException => Nil
