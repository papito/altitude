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

  def at(path: Path): Option[Path] =
    Iterator.iterate(path)(_.getParent).takeWhile(_ != null).find(step => attributesOf(step).exists(has(step, _)))

  def overlaps(place: Place): Boolean =
    val real = place.real
    destination.exists(theirs => place.isIn(theirs) || theirs.isIn(place)) ||
    paths.exists(path => real.startsWith(path) || path.startsWith(real)) || at(real).isDefined || {
      val candidate = OwnDirectories(List(real))
      paths.exists(candidate.at(_).isDefined)
    }

object OwnDirectories:
  def of(app: Altitude): OwnDirectories =
    val destination = app.service.backup.destination
    OwnDirectories(pathsOf(app), destination.map(path => app.realPaths.of(List(path))(path)))

  def withoutDestination(app: Altitude): OwnDirectories = OwnDirectories(pathsOf(app))

  private def pathsOf(app: Altitude): List[Path] =
    val data = Path.of(app.dataPath)
    val store = data.resolve(Const.DataStore.REPOSITORIES)
    val libraries = directoriesIn(store)
    val parts = app.service.staging.dir :: store :: libraries ::: libraries.flatMap(directoriesIn) ::: app.sqliteDir.toList
    val outside = TempFolder.ownFolder.toList ::: FaceDetectionService.debugDir(app.config).toList ::: app.models.root ::
      NativeLibraries.inUse.flatMap(folder => Option(folder.getParent)).toList

    (PathRules.realOrWritten(data) :: (parts ::: outside).filter(Files.isDirectory(_)).map(PathRules.realOrWritten)).distinct

  private def directoriesIn(directory: Path): List[Path] =
    try Using.resource(Files.newDirectoryStream(directory))(_.asScala.filter(Files.isDirectory(_)).toList)
    catch case _: IOException => Nil
