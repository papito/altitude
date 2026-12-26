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

object DirectoryWalk:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  case class Found(relPath: String, path: Path, sizeBytes: Long, modifiedAt: FileTime, volume: Option[String] = None):
    def folders: List[String] = relPath.split(RelPath.SEPARATOR).toList.init

    def isAs(file: ScannedFile): Boolean = file.sizeBytes == sizeBytes && file.modifiedAt == modifiedAt.toMillis

    def isAsFound: Boolean = isUnchanged(path, sizeBytes, modifiedAt)

    def logged: String = DirectoryWalk.logged(relPath)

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
     * False also where the walk could not tell, so false does not mean that the file is there. On a file system that ignores
     * case, a file renamed only by case is gone from its old path, which still opens it: check [[foundLike]] before a removal.
     */
    def isGone(relPath: String): Boolean = own.isEmpty && !paths.contains(relPath) && !unsure.mayHold(relPath)

    def isCovered(relPath: String): Boolean = unsure.covers.nonEmpty && Unsure.stepsTo(relPath).exists(unsure.covers.contains)

    private lazy val byLikeness: Map[String, List[Found]] = files.groupBy(file => NameKey.of(file.relPath))

    def foundLike(relPath: String): List[Found] = byLikeness.getOrElse(NameKey.of(relPath), Nil)

    def volumeOf(relPath: String): Option[String] = if mounts.isEmpty then None else mountedAbove(relPath, mounts)

    def isListed: Boolean = !unsure.passedOver.contains(TOP)

    def problem: Option[String] = noteOn(unreadable)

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

  case class Unsure(
      passedOver: Set[String],
      unread: List[Path],
      unreadNames: Map[String, Set[String]],
      covers: Set[String] = Set.empty):
    def mayHold(relPath: String): Boolean =
      val steps = Unsure.stepsTo(relPath)
      steps.exists(passedOver.contains) ||
      (unreadNames.nonEmpty && steps.zip(relPath.split(RelPath.SEPARATOR)).exists {
        (directory, name) => unreadNames.get(directory).exists(_.contains(keyOf(name)))
      })

  object Unsure:
    private[DirectoryWalk] def stepsTo(relPath: String): List[String] =
      val names = relPath.split(RelPath.SEPARATOR).toList
      TOP :: names.scanLeft(Vector.empty[String])(_ :+ _).tail.map(_.mkString(RelPath.SEPARATOR))

  private val TOP = ""

  def parentOf(relPath: String): String = relPath.take(relPath.lastIndexOf(RelPath.SEPARATOR).max(0))

  @tailrec private def mountedAbove(relPath: String, mounts: Set[String]): Option[String] =
    val directory = parentOf(relPath)
    if directory == TOP then None
    else if mounts.contains(directory) then Some(directory)
    else mountedAbove(directory, mounts)

  def deviceOf(directory: Path): Option[Long] =
    Try(Files.getAttribute(directory, "unix:dev", LinkOption.NOFOLLOW_LINKS).asInstanceOf[Long])
      .orElse(Try(Files.getFileStore(directory).getAttribute("volume:vsn").asInstanceOf[Int].toLong))
      .toOption

  private def lookOf(directory: Path): Long =
    def at(attribute: String): Option[Long] =
      Try(
        Files
          .getAttribute(directory, attribute, LinkOption.NOFOLLOW_LINKS)
          .asInstanceOf[FileTime]
          .to(TimeUnit.NANOSECONDS)).toOption
    (at("lastModifiedTime").toList ::: at("unix:ctime").toList).maxOption.getOrElse(0L)

  private val UNREAD = '\uFFFD'

  def readsAsNoText(path: String): Boolean = path.contains(UNREAD)

  // The JVM reads the same non-ASCII bytes of a name differently under another locale, so only where they are is compared.
  def keyOf(name: String): String =
    val key = StringBuilder(name.length)
    name.foreach {
      character =>
        if character < 0x80 then key += character
        else if key.isEmpty || key.last != UNREAD then key += UNREAD
    }
    key.result()

  def logged(text: String): String = Util.printable(text, Const.ScannedDirectory.MAX_PATH_BYTES)

  def shortened(relPath: String): String =
    val shown = Const.ScannedDirectory.SHOWN_PATH_LENGTH
    if relPath.codePointCount(0, relPath.length) <= shown then relPath
    else relPath.substring(0, relPath.offsetByCodePoints(0, shown)) + "…"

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

    Files.walkFileTree(
      root,
      new SimpleFileVisitor[Path]:
        override def preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult =
          entered(directory)
          if own.has(directory, attributes) then
            met = Some(directory)
            FileVisitResult.TERMINATE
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

        override def visitFileFailed(file: Path, failure: IOException): FileVisitResult =
          logger.debug(s"Cannot read ${logged(file.toString)} in a scanned directory: ${Util.printable(failure)}")
          entered(file)
          passedOver += relPathOf(root, file)
          // Java reports a directory that it cannot open here, not in postVisitDirectory.
          if Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS) then unreadable += file
          else if file != root && !failure.isInstanceOf[NoSuchFileException] then unread += file
          FileVisitResult.CONTINUE

        override def postVisitDirectory(directory: Path, failure: IOException): FileVisitResult =
          if failure != null then
            logger.debug(s"Cannot list all of ${logged(directory.toString)} in a scanned directory: ${Util.printable(failure)}")
            unreadable += directory
            passedOver += relPathOf(root, directory)
          // Only after the listing: an automounted volume is mounted once something reads its directory.
          devices(relPathOf(root, directory)) = device(directory)
          FileVisitResult.CONTINUE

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

  // The JVM replaces name bytes that it cannot decode with U+FFFD, so two files of one directory can have the same path here.
  private def onePerPath(root: Path, found: List[Found]): (List[Found], List[String]) =
    val sorted = found.sortBy(file => (file.relPath, file.path))
    val kept = sorted.distinctBy(_.relPath)
    val left = sorted.diff(kept).map(file => root.toUri.relativize(file.path.toUri).getRawPath)
    (kept, left.sorted)

  private[scan] def relPathOf(root: Path, file: Path): String =
    root.relativize(file).iterator.asScala.map(_.toString).mkString(RelPath.SEPARATOR)

  def isWithin(root: Path, file: Path): Boolean =
    file != root && file.startsWith(root) && file.getParent.toRealPath() == file.getParent

  def isUnchanged(path: Path, sizeBytes: Long, modifiedAt: FileTime): Boolean =
    try
      val now = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      now.isRegularFile && now.size == sizeBytes && now.lastModifiedTime == modifiedAt
    catch case _: IOException => false

  def isAs(path: Path, file: ScannedFile): Boolean =
    try
      val now = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      now.isRegularFile && now.size == file.sizeBytes && now.lastModifiedTime.toMillis == file.modifiedAt
    catch case _: IOException => false

  def warnOfFileNameEncoding(): Unit =
    val encoding = System.getProperty("sun.jnu.encoding", "")
    val isUtf8 = encoding.equalsIgnoreCase("UTF-8") || encoding.equalsIgnoreCase("UTF8")
    // Windows reads file names as UTF-16, whatever the property says.
    if !isUtf8 && !System.getProperty("os.name", "").startsWith("Windows") then
      logger.warn(
        s"The JVM reads file names as $encoding, not UTF-8: files of a scanned directory whose names differ only in characters " +
          s"$encoding cannot read are taken for one file, and all but one skipped. Start the server under a UTF-8 locale " +
          "(LANG=C.UTF-8, or another UTF-8 one).")
