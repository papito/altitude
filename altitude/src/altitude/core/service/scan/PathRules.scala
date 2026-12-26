package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

import scala.util.Using

import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.ScannedDirectoryDao.Placed
import altitude.core.util.ServerPath
import altitude.core.util.Util

object PathRules:
  case class PathProblem(error: String, reason: String)

  case class OverlapWords(same: String, inside: String, contains: String, reason: String)

  case class InUse(path: String, name: String, library: Option[String], words: OverlapWords):
    def directory: Path = Path.of(path)

  object InUse:
    def of(placed: Placed, words: OverlapWords): InUse =
      val isOfContext = RequestContext.repository.value.exists(_.persistedId == placed.repositoryId)
      InUse(placed.path, placed.name, Option.unless(isOfContext)(placed.repositoryName), words)

  def accepted(text: String)(problem: Path => Option[PathProblem]): Either[String, String] =
    parsed(text).flatMap(path => problem(path).map(_.error).toLeft(path.toString))

  def parsed(text: String): Either[String, Path] =
    if text.trim.isEmpty then Left(Const.Msg.Err.VALUE_REQUIRED)
    else if text.trim.codePoints.anyMatch(endsLine(_)) then Left(Const.Msg.Err.CONTROL_CHARACTERS)
    else
      try
        val path = Path.of(text.trim)
        if !path.isAbsolute then Left(Const.Msg.Err.SERVER_PATH_RELATIVE)
        else if ServerPath.isTooLong(path.normalize().toString) then
          Left(Const.Msg.Err.SERVER_PATH_TOO_LONG.format(Util.count(Const.ScannedDirectory.MAX_PATH_BYTES)))
        else Right(path.normalize())
      catch case _: InvalidPathException => Left(Const.Msg.Err.SERVER_PATH_INVALID)

  private def endsLine(codePoint: Int): Boolean =
    Character.isISOControl(codePoint) || Util.isLineSeparator(codePoint)

  def unreadable(path: Path): Option[PathProblem] =
    val E = Const.Msg.Err
    val R = Const.ScannedDirectory

    if !Files.exists(path) then Some(PathProblem(E.SERVER_PATH_MISSING, R.PATH_MISSING))
    else if !Files.isDirectory(path) then Some(PathProblem(E.SERVER_PATH_NOT_DIRECTORY, R.PATH_NOT_DIRECTORY))
    else if !isListable(realOrWritten(path)) then Some(PathProblem(E.SERVER_PATH_UNREADABLE, R.PATH_UNREADABLE))
    else None

  def overlap(path: Path, own: OwnDirectories, inUse: List[InUse], realPaths: RealPaths): Option[PathProblem] =
    val here =
      try Place.of(path)
      catch case _: IOException => Place(written(path))

    if own.overlaps(here) then
      Some(PathProblem(Const.Msg.Err.SERVER_PATH_OVERLAPS_DATA, Const.ScannedDirectory.PATH_OVERLAPS_DATA))
    else
      val places = realPaths.of(inUse.map(_.directory))
      inUse.iterator
        .flatMap {
          other =>
            val theirs = places(other.directory)
            val library = other.library.fold("")(Const.Msg.Err.SERVER_PATH_OTHER_LIBRARY.format(_))
            val error =
              if here.isSameAs(theirs) then Some(other.words.same.format(other.name, library))
              else if here.isIn(theirs) then Some(other.words.inside.format(other.name, other.path, library))
              else if theirs.isIn(here) then Some(other.words.contains.format(other.name, other.path, library))
              else None
            error.map(PathProblem(_, other.words.reason))
        }
        .nextOption()

  private[scan] def realOrWritten(path: Path): Path =
    try path.toRealPath()
    catch case _: IOException => written(path)

  private[scan] def written(path: Path): Path = path.toAbsolutePath.normalize()

  private def isListable(directory: Path): Boolean =
    Files.isReadable(directory) && Files.isExecutable(directory) &&
      // Some file systems refuse to list a directory whose permission bits allow it.
      (try Using.resource(Files.newDirectoryStream(directory))(_ => true)
      catch case _: IOException => false)
