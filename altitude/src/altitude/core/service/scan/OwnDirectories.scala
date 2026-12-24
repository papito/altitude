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
 * Directories reserved for the app, identified by real path or filesystem identity. File keys also catch aliases such as bind
 * mounts when the filesystem reports the same key at both paths.
 *
 * `destination` is where the Backups go. Its drive may hang, so it is compared by its [[Place]] alone and never asked here.
 */
class OwnDirectories(paths: List[Path], destination: Option[Place] = None):
  private val keys: Set[AnyRef] =
    (paths.flatMap(path => attributesOf(path).flatMap(read => Option(read.fileKey))) ::: destination.flatMap(_.key).toList).toSet

  private def attributesOf(path: Path): Option[BasicFileAttributes] =
    try Some(Files.readAttributes(path, classOf[BasicFileAttributes]))
    catch case _: IOException => None

  def has(directory: Path, attributes: BasicFileAttributes): Boolean =
    destination.exists(_.real == directory) || {
      Option(attributes.fileKey) match
        case Some(key) => keys.contains(key)
        case None =>
          paths.exists {
            path =>
              try Files.isSameFile(directory, path)
              catch case _: IOException => false
          }
    }

  /** The nearest reserved ancestor, including the path itself. */
  def at(path: Path): Option[Path] =
    Iterator.iterate(path)(_.getParent).takeWhile(_ != null).find(step => attributesOf(step).exists(has(step, _)))

  /** Checks both containment directions, including aliases that resolve to different paths. */
  def overlaps(place: Place): Boolean =
    val real = place.real
    destination.exists(theirs => place.isIn(theirs) || theirs.isIn(place)) ||
    paths.exists(path => real.startsWith(path) || path.startsWith(real)) || at(real).isDefined || {
      val candidate = OwnDirectories(List(real))
      paths.exists(candidate.at(_).isDefined)
    }

object OwnDirectories:
  /**
   * Resolve each store independently because a symlink can place it outside the Data directory. Include every directory the app
   * writes to or empties so a Watch folder cannot import and delete the app's own files.
   *
   * In a transaction, ask for the Backups' destination ahead (`RealPaths.askAhead`), as its drive may take a while to answer.
   */
  def of(app: Altitude): OwnDirectories =
    val destination = app.service.backup.destination
    OwnDirectories(pathsOf(app), destination.map(path => app.realPaths.of(List(path))(path)))

  /** For the check of a destination, which may be the present one */
  def withoutDestination(app: Altitude): OwnDirectories = OwnDirectories(pathsOf(app))

  private def pathsOf(app: Altitude): List[Path] =
    val data = Path.of(app.dataPath)
    val store = data.resolve(Const.DataStore.REPOSITORIES)
    val libraries = directoriesIn(store)
    val parts = app.service.staging.dir :: store :: libraries ::: libraries.flatMap(directoriesIn) ::: app.sqliteDir.toList
    val outside = TempFolder.ownFolder.toList ::: FaceDetectionService.debugDir(app.config).toList ::: app.models.root ::
      NativeLibraries.inUse.flatMap(folder => Option(folder.getParent)).toList

    (PathRules.realOrWritten(data) :: (parts ::: outside).filter(Files.isDirectory(_)).map(PathRules.realOrWritten)).distinct

  // Follow directory symlinks here to reserve their targets as stores too.
  private def directoriesIn(directory: Path): List[Path] =
    try Using.resource(Files.newDirectoryStream(directory))(_.asScala.filter(Files.isDirectory(_)).toList)
    catch case _: IOException => Nil
