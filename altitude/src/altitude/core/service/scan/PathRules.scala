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

/**
 * The rules of the path of any directory on the server that the app scans: it is absolute and short enough to store ([[parsed]]),
 * it is a directory the server can list ([[unreadable]]), and it overlaps neither the app's own directories nor one already in
 * use ([[overlap]]). Which directories are in use, and any rule beyond these, is for the feature that scans it to say.
 */
object PathRules:
  /** Why a path is refused, or not scanned: `error` for the path's field in a form, `reason` for the directory's status */
  case class PathProblem(error: String, reason: String)

  /**
   * How a refusal words an overlap with a kind of directory. `same`, `inside` and `contains` are the errors of a path that is it,
   * is inside it or holds it: they take its name, then its path (not `same`), then its Library's words or nothing. `reason` names
   * nothing, since a status is shown to more than the Admin who may set the path, whom the error tells which one it is.
   */
  case class OverlapWords(same: String, inside: String, contains: String, reason: String)

  /** A directory no other path may overlap, its path as stored. `library` names its Library, where that is not the context's. */
  case class InUse(path: String, name: String, library: Option[String], words: OverlapWords):
    def directory: Path = Path.of(path)

  object InUse:
    /** A stored directory as the context's Library is told of it, or with none in the context the whole server */
    def of(placed: Placed, words: OverlapWords): InUse =
      val isOfContext = RequestContext.repository.value.exists(_.persistedId == placed.repositoryId)
      InUse(placed.path, placed.name, Option.unless(isOfContext)(placed.repositoryName), words)

  /**
   * The path an Admin typed for a directory to scan, as stored, or the error its field shows: one [[parsed]] refuses, or in which
   * `problem`, the rules of the feature that scans it, finds one
   */
  def accepted(text: String)(problem: Path => Option[PathProblem]): Either[String, String] =
    parsed(text).flatMap(path => problem(path).map(_.error).toLeft(path.toString))

  /**
   * The path as typed: absolute, with no "." or ".." left in it, within the bytes its unique index takes, and with nothing in it
   * that ends a line, or another control character, as the log names a directory by its path; or the error. The invisible
   * characters that a name of the app's own may not have are let be: a directory on the disk may
   */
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
    val kind = Character.getType(codePoint)
    Character.isISOControl(codePoint) || kind == Character.LINE_SEPARATOR || kind == Character.PARAGRAPH_SEPARATOR

  /** What keeps the path from being read as a directory, if anything: it is missing, no directory, or cannot be listed */
  def unreadable(path: Path): Option[PathProblem] =
    val E = Const.Msg.Err
    val R = Const.ScannedDirectory

    if !Files.exists(path) then Some(PathProblem(E.SERVER_PATH_MISSING, R.PATH_MISSING))
    else if !Files.isDirectory(path) then Some(PathProblem(E.SERVER_PATH_NOT_DIRECTORY, R.PATH_NOT_DIRECTORY))
    else if !isListable(realOrWritten(path)) then Some(PathProblem(E.SERVER_PATH_UNREADABLE, R.PATH_UNREADABLE))
    else None

  /**
   * Which of the app's own directories or of those in use the path overlaps, if any. Those in use are compared by real path and
   * by what the file system knows a directory and each one above it by ([[Place]]), so a second path to one, as a macOS firmlink
   * gives, is an overlap too. They are asked through `realPaths`, which waits for none for long.
   *
   * It is an early refusal, for an Admin to see what they are about to do, and no safeguard of a file: a second path that neither
   * tells is taken. Whatever deletes a file asks the External folders for that file itself ([[ShownFiles]]). A list of mounts, a
   * remembered key and a stored real path were each tried here and led astray, and a false overlap makes an unrelated Watch
   * folder unavailable.
   */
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

  /** A path with its symbolic links resolved, or as it is written where it does not exist */
  private[scan] def realOrWritten(path: Path): Path =
    try path.toRealPath()
    catch case _: IOException => written(path)

  /** A path as it is written, made absolute, with nothing of the file system read */
  private[scan] def written(path: Path): Path = path.toAbsolutePath.normalize()

  // Whether the server can list the directory, which takes more than its permission bits say on some file systems
  private def isListable(directory: Path): Boolean =
    Files.isReadable(directory) && Files.isExecutable(directory) &&
      (try Using.resource(Files.newDirectoryStream(directory))(_ => true)
      catch case _: IOException => false)
