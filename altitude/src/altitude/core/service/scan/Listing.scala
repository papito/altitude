package altitude.core.service.scan

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

import scala.collection.mutable

import altitude.core.Const
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWalk.parentOf
import altitude.core.service.scan.Listing.Entry
import altitude.core.util.IgnoredFiles
import altitude.core.util.NameKey
import altitude.core.util.RelPath
import altitude.core.util.Util

/**
 * What an External folder's directory has, at any depth below it, kept to tell whether a file found by another path may be one of
 * its files. `files` are those that it has, and `lost` those that are remembered of it and are not where they were, or not as
 * they were, both by size; `lostContents` are the checksums of the latter. `closed` are the names ([[NameKey]]) of the entries
 * that are there and cannot be looked into.
 */
class Listing(files: Map[Long, List[Entry]], lost: Map[Long, List[Entry]], lostContents: Set[String], closed: Set[String]):

  /** Whether the file may be one that the directory has */
  def mayHave(file: Found): Boolean = Listing.isAmong(files, file)

  /**
   * Why it cannot be told whether the file is one of the directory's, though none that was listed is like it, or none if it can.
   * A file like it, or of its content (`checksum`), was there and is not found there now: the volume it is on may be away, and be
   * what the file was found on. Or an entry has its name that is no file to the server, and may be shown as one by another path,
   * as a server that shares the directory may follow a symbolic link: to delete the file would delete the link.
   */
  def doubtOn(file: Found, checksum: Option[String]): Option[String] =
    if Listing.isAmong(lost, file) || checksum.exists(lostContents.contains) then Some(Const.ExternalFolder.FILE_LOST)
    else Option.when(closed.contains(Listing.keyOf(file)))(Const.ExternalFolder.ENTRY_CLOSED)

object Listing:
  /** A file by what is compared of it, and when a scan first found it as it is, or never for one that no scan has found so */
  case class Entry(name: String, modifiedAt: Long, foundAt: Long = NEVER)

  // Times are in milliseconds since the epoch
  private val NEVER = Long.MaxValue

  // The coarsest modified times a file system keeps are FAT's
  private val ROUNDING_MILLIS = 2000

  // How many times in a row a directory is listed that changes meanwhile
  private val TRIES = 2

  private val isWindows = System.getProperty("os.name", "").startsWith("Windows")

  private def keyOf(file: Found): String = NameKey.of(file.path.getFileName.toString)

  private def isSameTime(one: Long, other: Long): Boolean = (one - other).abs <= ROUNDING_MILLIS

  /**
   * Whether a file found by another path may be one of these, by its name, size and modified time. It is a yes on purpose for
   * some that are not, since each protocol and file system tells of a file in its own way. The size is the same by all of them.
   * The name may differ in case, in how an accent is spelled, or altogether (the short names that SMB makes up); and the time by
   * its rounding, to 2 seconds on FAT, or by whole hours, where one keeps local time. So the size and either of the two are
   * enough.
   */
  private def isAmong(files: Map[Long, List[Entry]], file: Found): Boolean =
    lazy val key = keyOf(file)
    files.getOrElse(file.sizeBytes, Nil).exists {
      one => isSameTime(one.modifiedAt, file.modifiedAt.toMillis) || NameKey.of(one.name) == key
    }

  /**
   * Walks the directory, or answers why its files cannot be told, or fails as the file system does. `remembered` is what its
   * External folders remember of it, read once the directory is there and before it is walked, and `looking` is called with each
   * entry as the walk comes to it, so that whoever waits knows that it gets on.
   *
   * Every file counts, also what a scan passes over: one below an ignored directory, or whose path is too long. No symbolic link
   * is followed, so a file that only a link in the directory leads to is not one of it. Of what cannot be read:
   *
   *   - A directory or an entry that the server has no right to read, as `lost+found` on a volume, is passed over: it has none to
   *     read it by the Watch folder's path either, so a file found there is not in it. Its name counts ([[Listing.doubtOn]]), and
   *     what is remembered of it is lost ([[Walk]]).
   *   - Any other failure, as on a disk or a share that gives out, fails the listing: what is there is not known.
   *
   * And a path may show another directory than the one it is to, as the folder that a volume is mounted on does while the volume
   * is away, or where another volume is mounted in its place. What is listed then says nothing of the volume. So there is no
   * listing of a directory that has no file but empty ones and those that imports ignore, whatever is remembered of it, nor of
   * one that is not known to be what it was ([[Walk]]).
   *
   * An entry that went before it was looked at may be a file that someone deleted, or the first sign of a volume that is being
   * unmounted, or a directory that is now where the walk has been already. So what a walk found that met one is dropped, as it is
   * where the path leads to another directory by the end of the walk, and the directory is walked once more, at once. Where that
   * walk meets neither, it is a whole listing by itself, for which nothing of the first is needed. A volume that went is still
   * away then. A directory in which files come and go all the time has few that go in the moment between the two looks, so most
   * of its listings are whole.
   */
  def of(directory: Path, remembered: => Iterable[ExternalFile] = Nil, looking: Path => Unit = _ => ()): Either[String, Listing] =
    lazy val memory = remembered
    Iterator
      .continually(walked(directory, memory, looking))
      .take(TRIES)
      .collectFirst { case Some(listing) => listing }
      .getOrElse(Left(Const.ExternalFolder.CHANGES_MEANWHILE))

  // One walk of the directory, or none where it changed meanwhile so that the walk may have missed a file
  private def walked(
      directory: Path,
      remembered: => Iterable[ExternalFile],
      looking: Path => Unit): Option[Either[String, Listing]] =
    PathRules.unreadable(directory).map(_.reason) match
      case Some(reason) => Some(Left(reason))
      case None =>
        val place = Place.of(directory)
        val walk = Walk(place.real, remembered, looking)
        Files.walkFileTree(walk.root, walk)
        Option.unless(walk.hasMissed || Place.of(directory) != place)(walk.listing)

  /**
   * A walk of the directory, and what it makes of the files that are `remembered` of it. One is as it was where a file is at its
   * path with its size and modified time, and it is no original that a scan has found changed: such a one is remembered with the
   * size and the time of what was found there instead.
   *
   * The rest is lost: it was deleted or moved, or the volume it is on is away, the directory's own or one that is mounted in it.
   * Which of these cannot be asked. But where a volume is away, the directory it has the file in has none of its files: nothing
   * is there any more, or an empty mount point, or one that nobody may read, or what was written into it meanwhile, or another
   * volume. So the directory is known to be what it was only if each directory that a lost file was in still has a file, at any
   * depth, that was there along with it: one that is as it was, and was found no later than the lost one. A file that was found
   * later tells nothing. It may be one of the other volume, which a scan has looked at since.
   *
   * Not asked for are a lost file that another directory has come to have since, by its size and time, as it was moved there (one
   * that was there all along is a copy of it); and one that had its place, or that of a directory above it, taken by a link or by
   * an empty file, as no volume is mounted on either.
   */
  private[core] class Walk(val root: Path, remembered: Iterable[ExternalFile], looking: Path => Unit = _ => ())
    extends SimpleFileVisitor[Path]:
    // The files remembered, by path; each goes as the walk finds it to be as it was
    private val lost = mutable.Map.from(remembered.groupBy(_.relPath))

    private val files = mutable.Map[Long, List[Entry]]()
    private var hasFiles = false

    // The names of the entries that are there and cannot be looked into, what the server may not read and what is no file to it,
    // and the paths of the latter
    private val closed = mutable.Set[String]()
    private val noFiles = mutable.Set[String]()

    // When the first was found of the files that a directory has, at any depth, as they were, by the directory's path
    private val firstFound = mutable.Map[String, Long]()

    /** Whether an entry went before it was looked at, so there may be a file that the walk did not come to */
    var hasMissed = false

    def listing: Either[String, Listing] =
      val gone = lost.valuesIterator.flatten.toList
      if !hasFiles then Left(Const.ExternalFolder.NO_FILES)
      else if gone.exists(file => !wasThereWith(file) && !isElsewhere(file) && !isWithin(file.relPath, noFiles)) then
        Left(Const.ExternalFolder.FILES_LOST)
      else
        Right(
          Listing(
            files.toMap,
            lost = gone.groupMap(_.sizeBytes)(file => Entry(nameOf(file.relPath), file.modifiedAt)),
            lostContents = gone.flatMap(_.checksum).toSet,
            closed = closed.toSet
          ))

    // Whether the directory of the lost file has one that was there along with it. For one that changed it is one that was found
    // before the change, as what came with the change came later
    private def wasThereWith(file: ExternalFile): Boolean =
      val first = firstFound.getOrElse(parentOf(file.relPath), NEVER)
      if file.state == ExternalFileState.Changed then first < foundAt(file) else first <= foundAt(file)

    private def isElsewhere(file: ExternalFile): Boolean =
      file.state != ExternalFileState.Changed &&
        files.getOrElse(file.sizeBytes, Nil).exists {
          one => isSameTime(one.modifiedAt, file.modifiedAt) && one.foundAt > foundAt(file)
        }

    private def has(directory: String, found: Long): Unit =
      firstFound(directory) = firstFound.getOrElse(directory, NEVER).min(found)

    override def preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult =
      looking(directory)
      FileVisitResult.CONTINUE

    override def visitFile(file: Path, listed: BasicFileAttributes): FileVisitResult =
      looking(file)
      // Windows hands the walk what it read along with the names, which a file that went since still has
      val attributes =
        if !isWindows then Right(listed)
        else
          try Right(Files.readAttributes(file, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS))
          catch case failure: IOException => Left(failure)
      attributes.fold(failed(file, _), found(file, _))
      FileVisitResult.CONTINUE

    override def visitFileFailed(entry: Path, failure: IOException): FileVisitResult =
      looking(entry)
      failed(entry, failure)
      FileVisitResult.CONTINUE

    private def found(file: Path, attributes: BasicFileAttributes): Unit =
      val relPath = DirectoryWalk.relPathOf(root, file)
      // An empty file may be one that is being written, which another mount shows whole already
      if attributes.isRegularFile && attributes.size > 0 then
        val modifiedAt = attributes.lastModifiedTime.toMillis
        hasFiles ||= !relPath.split(RelPath.SEPARATOR).exists(IgnoredFiles.ignores)
        val (asTheyWere, others) = lost.remove(relPath).getOrElse(Nil).partition {
          one =>
            one.state != ExternalFileState.Changed && one.sizeBytes == attributes.size && isSameTime(one.modifiedAt, modifiedAt)
        }
        if others.nonEmpty then lost(relPath) = others
        val entry = Entry(nameOf(relPath), modifiedAt, asTheyWere.map(foundAt).minOption.getOrElse(NEVER))
        files(attributes.size) = entry :: files.getOrElse(attributes.size, Nil)
        has(parentOf(relPath), entry.foundAt)
      else
        closed += NameKey.of(nameOf(relPath))
        noFiles += relPath

    private def failed(entry: Path, failure: IOException): Unit =
      if isDenied(failure) then closed += NameKey.of(entry.getFileName.toString)
      else if entry != root && failure.isInstanceOf[NoSuchFileException] then hasMissed = true
      else throw failure

    override def postVisitDirectory(directory: Path, failure: IOException): FileVisitResult =
      if failure != null then throw failure
      val relPath = DirectoryWalk.relPathOf(root, directory)
      if directory != root then firstFound.get(relPath).foreach(has(parentOf(relPath), _))
      FileVisitResult.CONTINUE

  private def nameOf(relPath: String): String = relPath.drop(relPath.lastIndexOf(RelPath.SEPARATOR) + 1)

  private def foundAt(file: ExternalFile): Long = Util.instantOf(file.foundAt.get).toEpochMilli

  // Whether the path is one of `others` or below one
  private def isWithin(relPath: String, others: collection.Set[String]): Boolean =
    Iterator.iterate(relPath)(parentOf).takeWhile(_.nonEmpty).exists(others.contains)

  // Java has an exception of its own for one of the two errors that mean it. The other is what macOS answers where an app has not
  // been let in
  private def isDenied(failure: IOException): Boolean = failure match
    case _: AccessDeniedException => true
    case failed: FileSystemException => failed.getReason == "Operation not permitted"
    case _ => false
