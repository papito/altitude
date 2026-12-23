package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.collection.mutable
import scala.jdk.CollectionConverters._
import scala.util.Try

import altitude.core.Const
import altitude.core.models.ScannedFile
import altitude.core.util.IgnoredFiles
import altitude.core.util.NameKey
import altitude.core.util.RelPath
import altitude.core.util.ServerPath
import altitude.core.util.Util

/** The walk of a directory on the server that the app scans: what it finds to read, and what it went past */
object DirectoryWalk:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * A file as a walk found it; `relPath` is under the directory walked. `volume` is the directory, by its path there, that a
   * volume is mounted on which has the file, and none for a file of the volume that the directory walked is on.
   */
  case class Found(relPath: String, path: Path, sizeBytes: Long, modifiedAt: FileTime, volume: Option[String] = None):
    /** The names of the folders the file is in under the directory walked, the outermost first */
    def folders: List[String] = relPath.split(RelPath.SEPARATOR).toList.init

    /** Whether it is as the file is remembered, by its size and modified time */
    def isAs(file: ScannedFile): Boolean = file.sizeBytes == sizeBytes && file.modifiedAt == modifiedAt.toMillis

    /** Whether the file is still the regular file that the walk found, not a symbolic link ([[isUnchanged]]) */
    def isAsFound: Boolean = isUnchanged(path, sizeBytes, modifiedAt)

    /** Its path under the directory, as the log has it */
    def logged: String = DirectoryWalk.logged(relPath)

  /**
   * A walk's result: files in path order; what it went past, each in path order, so the note it makes stays the same from scan to
   * scan: the unreadable directories, the paths of the files too long to remember (`Const.ScannedDirectory.MAX_PATH_BYTES`) and
   * those of the files whose names read as another's, by their bytes percent-encoded ([[onePerPath]]); and the app's own
   * directory it stopped at, if any, after which nothing found is to be read. `isEmpty` is whether the directory was listed and
   * had no entry of any kind, one that imports ignore included.
   *
   * Beside the files, `unsure` keeps what is needed to tell a file that is gone from one that the walk cannot tell about
   * ([[isGone]]), and `mounts` are the directories that are on another volume than the one above them, as one mounted there is.
   *
   * `closed` are the directories that the walk could not look into whole, by path, as one that the server may not list: a file
   * that is gone from its path may be there. Each has a look, which is another once something came into the directory since an
   * earlier walk: the last time it was modified or its entry changed, or where it was listed and entries of it could not be read,
   * their names. One whose path is too long to remember is not among them.
   */
  case class Walked(
      files: List[Found],
      unreadable: List[Path],
      tooLong: List[String],
      sameName: List[String],
      own: Option[Path],
      isEmpty: Boolean,
      unsure: Unsure,
      mounts: Set[String] = Set.empty,
      closed: Map[String, Long] = Map.empty):

    private lazy val paths: Set[String] = files.iterator.map(_.relPath).toSet

    /**
     * Whether the walk vouches that the directory has no file at the path any more. A path that is not among [[files]] is not
     * gone for that alone. It is gone only where the walk looked: each directory on the way to it was listed to the end, or was
     * not in the one above it, or is a file now; and nothing that could be the file was there.
     *
     * So false, beside a file that was found, for a path at or below an entry that the walk went past, whose file may be there
     * still: a directory that could not be listed, or not to its end; an entry whose attributes could not be read, or that went
     * as it was looked at; a symbolic link, which is not followed; an empty file, as one being rewritten is for a moment; what
     * imports ignore; and a path too long. It is false as well for a path that an entry whose name reads as no text may have
     * ([[Unsure]]), and for every path when the walk stopped at a directory of the app's own.
     *
     * A path that still opens may be gone. Where the file system ignores case or how an accent is spelled, as macOS' and Windows'
     * do, "Trips/a.png" opens the file that a rename made "trips/a.png". What the directories list decides, and they list the new
     * name alone: it is the path that is gone, not its file. So whoever removes what is gone asks [[foundLike]] first.
     */
    def isGone(relPath: String): Boolean = own.isEmpty && !paths.contains(relPath) && !unsure.mayHold(relPath)

    /**
     * Whether a symbolic link or an empty file stands at the path, or in the place of a directory on the way to it. What was
     * there is not gone by that ([[isGone]]), and stays so for as long as the link or the empty file does.
     */
    def isCovered(relPath: String): Boolean = unsure.covers.nonEmpty && Unsure.stepsTo(relPath).exists(unsure.covers.contains)

    private lazy val byLikeness: Map[String, List[Found]] = files.groupBy(file => NameKey.of(file.relPath))

    /**
     * The files found at paths that are `relPath` but for case and Unicode normalization (`NameKey`), itself among them if it was
     * found. One that is gone and has a file like it was most likely renamed so. But on a file system that tells such names apart
     * the file found may be another, so its content says whether it is the one.
     */
    def foundLike(relPath: String): List[Found] = byLikeness.getOrElse(NameKey.of(relPath), Nil)

    /** The volume that a file at the path would be on now, as [[Found.volume]] is: the innermost mounted above it, if any */
    def volumeOf(relPath: String): Option[String] = if mounts.isEmpty then None else mountedAbove(relPath, mounts)

    /** Whether the directory walked was itself listed to the end. If not, nothing is known of what it holds beyond [[files]] */
    def isListed: Boolean = !unsure.passedOver.contains(TOP)

    def problem: Option[String] = noteOn(unreadable)

    /** [[problem]], with each directory that was listed but whose entries could not all be read among the unreadable ones */
    def fullProblem: Option[String] = noteOn((unreadable ::: unsure.unread.map(_.getParent)).distinct.sorted)

    private def noteOn(unreadable: List[Path]): Option[String] =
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

  /**
   * Where a walk cannot say what there is. `passedOver` are the paths of the entries it met and took neither for a file nor for a
   * directory that it listed to the end, [[TOP]] for the directory walked itself: what is at or below each is not known. `unread`
   * are those of them whose attributes could not be read though they were there, and that are no directory as far as it can tell.
   *
   * `unreadNames` are the names that read as no text in the JVM's file name encoding, by the path of their directory, each as the
   * key that it shares with every name it may be ([[keyOf]]). Such an entry may be a file or a directory remembered under the
   * name as it reads in another encoding: a server started under the C locale reads "Café.png" so, after one started under UTF-8
   * remembered it.
   *
   * `covers` are those of `passedOver` that are a symbolic link or an empty file.
   */
  case class Unsure(
      passedOver: Set[String],
      unread: List[Path],
      unreadNames: Map[String, Set[String]],
      covers: Set[String] = Set.empty):
    /** Whether something the walk could not tell about may be the file at the path, or a directory on the way to it */
    def mayHold(relPath: String): Boolean =
      val steps = Unsure.stepsTo(relPath)
      steps.exists(passedOver.contains) ||
      (unreadNames.nonEmpty && steps.zip(relPath.split(RelPath.SEPARATOR)).exists {
        (directory, name) => unreadNames.get(directory).exists(_.contains(keyOf(name)))
      })

  object Unsure:
    /** The directory walked, then each directory on the way to the file, then the file */
    private[DirectoryWalk] def stepsTo(relPath: String): List[String] =
      val names = relPath.split(RelPath.SEPARATOR).toList
      TOP :: names.scanLeft(Vector.empty[String])(_ :+ _).tail.map(_.mkString(RelPath.SEPARATOR))

  /** The path of the directory walked, under itself */
  private val TOP = ""

  /** The path of the directory that an entry is in, both under the directory walked */
  def parentOf(relPath: String): String = relPath.take(relPath.lastIndexOf(RelPath.SEPARATOR).max(0))

  @tailrec private def mountedAbove(relPath: String, mounts: Set[String]): Option[String] =
    val directory = parentOf(relPath)
    if directory == TOP then None
    else if mounts.contains(directory) then Some(directory)
    else mountedAbove(directory, mounts)

  /**
   * What tells a volume from another: the device that a directory is on, or on Windows, which has none, the serial number of its
   * volume; none where the system does not say. The number is good for one walk alone, as a volume may have another the next time
   * it is mounted. Two directories of one device that are mounted one in the other are one volume by it. No test has run on
   * Windows.
   */
  private def deviceOf(directory: Path): Option[Long] =
    Try(Files.getAttribute(directory, "unix:dev", LinkOption.NOFOLLOW_LINKS).asInstanceOf[Long])
      .orElse(Try(Files.getFileStore(directory).getAttribute("volume:vsn").asInstanceOf[Int].toLong))
      .toOption

  /**
   * What tells that something came into a directory that cannot be listed: when it was last modified, or where the system says so
   * when its entry last changed, which a rename and other permissions do too; and nothing where neither can be read. In
   * nanoseconds, as a file can come in within the millisecond of a scan. Where the file system stamps times by a clock that moves
   * once every few milliseconds, as older Linux kernels do, one that comes in within that tick is not told.
   */
  private def lookOf(directory: Path): Long =
    def at(attribute: String): Option[Long] =
      Try(
        Files
          .getAttribute(directory, attribute, LinkOption.NOFOLLOW_LINKS)
          .asInstanceOf[FileTime]
          .to(TimeUnit.NANOSECONDS)).toOption
    (at("lastModifiedTime").toList ::: at("unix:ctime").toList).maxOption.getOrElse(0L)

  // What the JVM reads in the place of bytes of a name that are no text in its encoding
  private val UNREAD = '\uFFFD'

  /** Whether a name, or one in a path, is no text in the JVM's file name encoding, so that it finds nothing as it reads */
  def readsAsNoText(path: String): Boolean = path.contains(UNREAD)

  /**
   * What a name reads as in every encoding that has ASCII in it: its characters of ASCII, with each run of others as one
   * [[UNREAD]]. Two readings of one name have the same key, whatever each made of the bytes between. So have some names that are
   * two, as "Café" and "Cafè": then a file that is gone is not known to be.
   *
   * Names are looked up by it, never compared each with each: 10,000 that read as no text against 10,000 remembered ones took 20
   * s so, and take 20 ms.
   */
  def keyOf(name: String): String =
    val key = StringBuilder(name.length)
    name.foreach {
      character =>
        if character < 0x80 then key += character
        else if key.isEmpty || key.last != UNREAD then key += UNREAD
    }
    key.result()

  /**
   * A path, or a text that may name a file, as the log has it: a name on the disk may hold control characters, so none of them
   * starts a log line
   */
  def logged(text: String): String = Util.printable(text, Const.ScannedDirectory.MAX_PATH_BYTES)

  // A path cut to what the note shows, by whole characters
  def shortened(relPath: String): String =
    val shown = Const.ScannedDirectory.SHOWN_PATH_LENGTH
    if relPath.codePointCount(0, relPath.length) <= shown then relPath
    else relPath.substring(0, relPath.offsetByCodePoints(0, shown)) + "…"

  /**
   * The non-empty regular files under the directory, in path order, without symbolic links or names imports ignore. What cannot
   * be read is left for a later scan and the walk goes on; a directory that cannot be opened, or whose listing fails midway (a
   * stale network handle), is returned as unreadable, and a file whose path under the directory is too long to remember as too
   * long. Of files whose paths read as one, one is kept and the others returned ([[onePerPath]]). Every entry that is not among
   * the files, and is no directory that was listed to its end, is kept as one the walk cannot tell about ([[Unsure]]).
   *
   * The walk stops at one of the app's own directories, under whatever path it meets it, and the caller then reads nothing.
   *
   * `device` tells what volume a directory is on. It is asked once the directory is listed, since some volumes are mounted only
   * as someone looks into the directory.
   *
   * `onFile` is called on the caller's thread as each file is found, so that a scan can count them while it walks: once for each
   * file returned, and once for each left out because its path reads as another's. An exception it throws ends the walk.
   */
  def walk(root: Path, own: OwnDirectories, device: Path => Option[Long] = deviceOf, onFile: () => Unit = () => ()): Walked =
    val found = List.newBuilder[Found]
    val unreadable = List.newBuilder[Path]
    val tooLong = List.newBuilder[String]
    val passedOver = Set.newBuilder[String]
    val covers = Set.newBuilder[String]
    val unread = List.newBuilder[Path]
    val unreadNames = mutable.Map[String, Set[String]]()
    val devices = mutable.Map[String, Option[Long]]()
    var entries = 0
    var met: Option[Path] = None

    // Symbolic links are not followed, which is the walk's default: a link is visited as a file that is one
    Files.walkFileTree(
      root,
      new SimpleFileVisitor[Path]:
        override def preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult =
          entered(directory)
          if own.has(directory, attributes) then
            met = Some(directory)
            FileVisitResult.TERMINATE
          // The directory walked is the one an Admin named, whatever its name
          else if directory != root && IgnoredFiles.ignores(directory.getFileName.toString) then
            passedOver += relPathOf(root, directory)
            FileVisitResult.SKIP_SUBTREE
          else FileVisitResult.CONTINUE

        override def visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult =
          entered(file)
          val relPath = relPathOf(root, file)
          if attributes.isRegularFile && attributes.size > 0 && !IgnoredFiles.ignores(file.getFileName.toString) then
            if ServerPath.isTooLong(relPath) then
              tooLong += relPath
              passedOver += relPath
            else
              found += Found(relPath, file, attributes.size, attributes.lastModifiedTime)
              onFile()
          else
            passedOver += relPath
            if attributes.isSymbolicLink || attributes.isRegularFile && attributes.size == 0 then covers += relPath
          FileVisitResult.CONTINUE

        // A directory that cannot be opened comes here too, rather than to the two visits of a directory
        override def visitFileFailed(file: Path, failure: IOException): FileVisitResult =
          logger.debug(s"Cannot read ${logged(file.toString)} in a scanned directory: ${Util.printable(failure)}")
          entered(file)
          passedOver += relPathOf(root, file)
          if Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS) then unreadable += file
          // One that went since its directory was listed is nothing to note
          else if file != root && !failure.isInstanceOf[NoSuchFileException] then unread += file
          FileVisitResult.CONTINUE

        // `failure` ended the listing midway; the default rethrows it, which would end the walk, and the scan, at one bad
        // directory
        override def postVisitDirectory(directory: Path, failure: IOException): FileVisitResult =
          if failure != null then
            logger.debug(s"Cannot list all of ${logged(directory.toString)} in a scanned directory: ${Util.printable(failure)}")
            unreadable += directory
            passedOver += relPathOf(root, directory)
          devices(relPathOf(root, directory)) = device(directory)
          FileVisitResult.CONTINUE

        // Counts an entry of the directory walked, and the key of its name if that reads as no text
        private def entered(entry: Path): Unit =
          if entry != root then
            entries += 1
            val name = entry.getFileName.toString
            if readsAsNoText(name) then
              unreadNames.updateWith(relPathOf(root, entry.getParent))(
                keys => Some(keys.getOrElse(Set.empty) + keyOf(name))): Unit
    )

    val (files, sameName) = onePerPath(root, found.result())
    val unsure = Unsure(passedOver.result(), unread.result(), unreadNames.toMap, covers.result())
    // The names that could not be read are the look of a directory that could be listed: one more has come into it by a move
    def lookOfAll(entries: List[Path]) = entries.map(_.getFileName.toString).sorted.mkString("/").hashCode.toLong
    val closed = unsure.unread.groupBy(_.getParent).map((directory, entries) => directory -> lookOfAll(entries)) ++
      unreadable.result().map(directory => directory -> lookOf(directory))
    val mounts = devices.collect {
      case (directory, Some(at)) if directory != TOP && devices.get(parentOf(directory)).flatten.exists(_ != at) => directory
    }.toSet
    Walked(
      if mounts.isEmpty then files else files.map(file => file.copy(volume = mountedAbove(file.relPath, mounts))),
      unreadable.result().sorted,
      tooLong.result().sorted,
      sameName,
      met,
      isEmpty = entries == 0 && !unsure.passedOver.contains(TOP),
      unsure,
      mounts,
      closed.map((directory, look) => relPathOf(root, directory) -> look).filterNot((relPath, _) => ServerPath.isTooLong(relPath))
    )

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
  private[scan] def relPathOf(root: Path, file: Path): String =
    root.relativize(file).iterator.asScala.map(_.toString).mkString(RelPath.SEPARATOR)

  /**
   * Whether the file is under the directory `root`, a real path, and there by no symbolic link: where a walk of the directory
   * finds one. What the file itself is, a link or nothing at all, is not asked.
   */
  def isWithin(root: Path, file: Path): Boolean =
    file != root && file.startsWith(root) && file.getParent.toRealPath() == file.getParent

  /** Whether the path is still a regular file, not a symbolic link, of the size and modified time a walk found */
  def isUnchanged(path: Path, sizeBytes: Long, modifiedAt: FileTime): Boolean =
    try
      val now = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      now.isRegularFile && now.size == sizeBytes && now.lastModifiedTime == modifiedAt
    catch case _: IOException => false

  /** Whether the path is a regular file, not a symbolic link, that is as the file is remembered, by its size and modified time */
  def isAs(path: Path, file: ScannedFile): Boolean =
    try
      val now = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      now.isRegularFile && now.size == file.sizeBytes && now.lastModifiedTime.toMillis == file.modifiedAt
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
