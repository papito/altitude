package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._

import altitude.core.Const
import altitude.core.util.IgnoredFiles
import altitude.core.util.RelPath
import altitude.core.util.ServerPath

/** The walk of a directory on the server that the app scans: what it finds to read, and what it went past */
object DirectoryWalk:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** A file as a walk found it; `relPath` is under the directory walked */
  case class Found(relPath: String, path: Path, sizeBytes: Long, modifiedAt: FileTime)

  /**
   * A walk's result: files in path order; what it went past, each in path order, so the note it makes stays the same from scan to
   * scan: the unreadable directories, the paths of the files too long to remember (`Const.ScannedDirectory.MAX_PATH_BYTES`) and
   * those of the files whose names read as another's, by their bytes percent-encoded ([[onePerPath]]); and the app's own
   * directory it stopped at, if any, after which nothing found is to be read.
   */
  case class Walked(files: List[Found], unreadable: List[Path], tooLong: List[String], sameName: List[String], own: Option[Path]):
    /** The note on what the walk went past, if anything */
    def problem: Option[String] =
      val R = Const.ScannedDirectory
      val directories = unreadable match
        case Nil => None
        case List(directory) => Some(R.DIRECTORY_UNREADABLE.format(directory))
        case first :: _ => Some(R.DIRECTORIES_UNREADABLE.format(unreadable.size, first))
      val long = tooLong match
        case Nil => None
        case List(relPath) => Some(R.PATH_TOO_LONG.format(R.MAX_PATH_BYTES, shortened(relPath)))
        case first :: _ => Some(R.PATHS_TOO_LONG.format(tooLong.size, R.MAX_PATH_BYTES, shortened(first)))
      val named = sameName match
        case Nil => None
        case List(relPath) => Some(R.NAME_READS_AS_ANOTHER.format(shortened(relPath)))
        case first :: _ => Some(R.NAMES_READ_AS_OTHERS.format(sameName.size, shortened(first)))
      Option(List(directories, long, named).flatten.mkString("; ")).filter(_.nonEmpty)

  // A path cut to what the note shows, by whole characters
  private def shortened(relPath: String): String =
    val shown = Const.ScannedDirectory.SHOWN_PATH_LENGTH
    if relPath.codePointCount(0, relPath.length) <= shown then relPath
    else relPath.substring(0, relPath.offsetByCodePoints(0, shown)) + "…"

  /**
   * The non-empty regular files under the directory, in path order, without symbolic links or names imports ignore. What cannot
   * be read is left for a later scan and the walk goes on; a directory that cannot be opened, or whose listing fails midway (a
   * stale network handle), is returned as unreadable, and a file whose path under the directory is too long to remember as too
   * long. Of files whose paths read as one, one is kept and the others returned ([[onePerPath]]).
   *
   * The walk stops at one of the app's own directories, under whatever path it meets it, and the caller then reads nothing.
   */
  def walk(root: Path, own: OwnDirectories): Walked =
    val found = List.newBuilder[Found]
    val unreadable = List.newBuilder[Path]
    val tooLong = List.newBuilder[String]
    var met: Option[Path] = None

    // Symbolic links are not followed, which is the walk's default: a link is visited as a file that is one
    Files.walkFileTree(
      root,
      new SimpleFileVisitor[Path]:
        override def preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult =
          if own.has(directory, attributes) then
            met = Some(directory)
            FileVisitResult.TERMINATE
          // The directory walked is the one an Admin named, whatever its name
          else if directory != root && IgnoredFiles.ignores(directory.getFileName.toString) then FileVisitResult.SKIP_SUBTREE
          else FileVisitResult.CONTINUE

        override def visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult =
          if attributes.isRegularFile && attributes.size > 0 && !IgnoredFiles.ignores(file.getFileName.toString) then
            val relPath = relPathOf(root, file)
            if ServerPath.isTooLong(relPath) then tooLong += relPath
            else found += Found(relPath, file, attributes.size, attributes.lastModifiedTime)
          FileVisitResult.CONTINUE

        // A directory that cannot be opened comes here too, rather than to the two visits of a directory
        override def visitFileFailed(file: Path, failure: IOException): FileVisitResult =
          logger.debug(s"Cannot read $file in a scanned directory: $failure")
          if Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS) then unreadable += file
          FileVisitResult.CONTINUE

        // `failure` ended the listing midway; the default rethrows it, which would end the walk, and the scan, at one bad
        // directory
        override def postVisitDirectory(directory: Path, failure: IOException): FileVisitResult =
          if failure != null then
            logger.debug(s"Cannot list all of $directory in a scanned directory: $failure")
            unreadable += directory
          FileVisitResult.CONTINUE
    )

    val (files, sameName) = onePerPath(root, found.result())
    Walked(files, unreadable.result().sorted, tooLong.result().sorted, sameName, met)

  /**
   * The files in path order, one per path, and the paths of those left out. Two names whose bytes the JVM's file name encoding
   * cannot read (invalid UTF-8) both read with U+FFFD in their place, as one path, and a memory of the directory's files keeps
   * one file per path: the first by its name's bytes is kept, the same one every scan, and each other is left alone, its path
   * under the directory given by its bytes, percent-encoded as a file URI spells them, so the note tells it from the one kept.
   */
  private def onePerPath(root: Path, found: List[Found]): (List[Found], List[String]) =
    val sorted = found.sortBy(file => (file.relPath, file.path))
    val kept = sorted.distinctBy(_.relPath)
    val left = sorted.diff(kept).map(file => root.toUri.relativize(file.path.toUri).getRawPath)
    (kept, left.sorted)

  // A file's path under the directory, as an Import file's is written: its names separated by "/"
  private def relPathOf(root: Path, file: Path): String =
    root.relativize(file).iterator.asScala.map(_.toString).mkString(RelPath.SEPARATOR)

  /** Whether the path is still a regular file, not a symbolic link, of the size and modified time a walk found */
  def isUnchanged(path: Path, sizeBytes: Long, modifiedAt: FileTime): Boolean =
    try
      val now = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      now.isRegularFile && now.size == sizeBytes && now.lastModifiedTime == modifiedAt
    catch case _: IOException => false

  /**
   * Warns when the JVM reads file names in an encoding other than UTF-8 (`sun.jnu.encoding`, from the locale it starts under: a
   * start under the C or POSIX locale reads ASCII). Every name with a byte it cannot read then reads with U+FFFD in its place, so
   * names that differ only there read as one and a scan skips all but one of them ([[onePerPath]]). Windows reads file names as
   * UTF-16, whatever the property says.
   */
  def warnOfFileNameEncoding(): Unit =
    val encoding = System.getProperty("sun.jnu.encoding", "")
    val isUtf8 = encoding.equalsIgnoreCase("UTF-8") || encoding.equalsIgnoreCase("UTF8")
    if !isUtf8 && !System.getProperty("os.name", "").startsWith("Windows") then
      logger.warn(
        s"The JVM reads file names as $encoding, not UTF-8: files of a scanned directory whose names differ only in characters " +
          s"$encoding cannot read are taken for one file, and all but one skipped. Start the server under a UTF-8 locale " +
          "(LANG=C.UTF-8, or another UTF-8 one).")
