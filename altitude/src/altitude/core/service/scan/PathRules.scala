package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

import scala.util.Using

import altitude.core.Const
import altitude.core.util.ServerPath

/**
 * The rules of the path of any directory on the server that the app scans: it is absolute and short enough to store ([[parsed]]),
 * it is a directory the server can list ([[unreadable]]), and it overlaps neither the app's own directories nor one already in
 * use ([[overlap]]). Which directories are in use, and any rule beyond these, is for the feature that scans it to say.
 */
object PathRules:
  /** Why a path is refused, or not scanned: `error` for the path's field in a form, `reason` for the directory's status */
  case class PathProblem(error: String, reason: String)

  /**
   * How a refusal names a kind of directory the path overlaps. `same`, `inside` and `contains` are the errors of a path that is
   * it, is inside it or holds it: they take its name, then its path (not `same`), then its Library's words or nothing. `reason`
   * takes its name.
   */
  case class OverlapWords(same: String, inside: String, contains: String, reason: String)

  /** A directory no other path may overlap, its path as stored. `library` names its Library, where that is not the context's. */
  case class InUse(path: String, name: String, library: Option[String], words: OverlapWords)

  /** The path as typed: absolute, with no "." or ".." left in it, and within the bytes its unique index takes; or the error */
  def parsed(text: String): Either[String, Path] =
    if text.trim.isEmpty then Left(Const.Msg.Err.VALUE_REQUIRED)
    else
      try
        val path = Path.of(text.trim)
        if !path.isAbsolute then Left(Const.Msg.Err.WATCH_PATH_RELATIVE)
        else if ServerPath.isTooLong(path.normalize().toString) then
          Left(Const.Msg.Err.WATCH_PATH_TOO_LONG.format(Const.ScannedDirectory.MAX_PATH_BYTES))
        else Right(path.normalize())
      catch case _: InvalidPathException => Left(Const.Msg.Err.WATCH_PATH_INVALID)

  /** What keeps the path from being read as a directory, if anything: it is missing, no directory, or cannot be listed */
  def unreadable(path: Path): Option[PathProblem] =
    val E = Const.Msg.Err
    val R = Const.ScannedDirectory

    if !Files.exists(path) then Some(PathProblem(E.WATCH_PATH_MISSING, R.PATH_MISSING))
    else if !Files.isDirectory(path) then Some(PathProblem(E.WATCH_PATH_NOT_DIRECTORY, R.PATH_NOT_DIRECTORY))
    else if !isListable(realOrWritten(path)) then Some(PathProblem(E.WATCH_PATH_UNREADABLE, R.PATH_UNREADABLE))
    else None

  /** Which of the app's own directories or of those in use the path overlaps, if any, each compared by real path */
  def overlap(path: Path, own: OwnDirectories, inUse: List[InUse]): Option[PathProblem] =
    val real = realOrWritten(path)

    if own.overlaps(real) then
      Some(PathProblem(Const.Msg.Err.WATCH_PATH_OVERLAPS_DATA, Const.ScannedDirectory.PATH_OVERLAPS_DATA))
    else
      inUse.iterator
        .flatMap {
          other =>
            val theirs = realOrWritten(Path.of(other.path))
            val library = other.library.fold("")(Const.Msg.Err.WATCH_PATH_OTHER_LIBRARY.format(_))
            val error =
              if real == theirs then Some(other.words.same.format(other.name, library))
              else if real.startsWith(theirs) then Some(other.words.inside.format(other.name, other.path, library))
              else if theirs.startsWith(real) then Some(other.words.contains.format(other.name, other.path, library))
              else None
            error.map(PathProblem(_, other.words.reason.format(other.name)))
        }
        .nextOption()

  /** A path with its symbolic links resolved, or as it is written where it does not exist */
  private[scan] def realOrWritten(path: Path): Path =
    try path.toRealPath()
    catch case _: IOException => path.toAbsolutePath.normalize()

  // Whether the server can list the directory, which takes more than its permission bits say on some file systems
  private def isListable(directory: Path): Boolean =
    Files.isReadable(directory) && Files.isExecutable(directory) &&
      (try Using.resource(Files.newDirectoryStream(directory))(_ => true)
      catch case _: IOException => false)
