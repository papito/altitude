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

class Listing(files: Map[Long, List[Entry]], lost: Map[Long, List[Entry]], lostContents: Set[String], closed: Set[String]):

  def mayHave(file: Found): Boolean = Listing.isAmong(files, file)

  def doubtOn(file: Found, checksum: Option[String]): Option[String] =
    if Listing.isAmong(lost, file) || checksum.exists(lostContents.contains) then Some(Const.ExternalFolder.FILE_LOST)
    else Option.when(closed.contains(Listing.keyOf(file)))(Const.ExternalFolder.ENTRY_CLOSED)

object Listing:
  case class Entry(name: String, modifiedAt: Long, foundAt: Long = NEVER)

  private val NEVER = Long.MaxValue

  // FAT keeps modified times to 2 seconds.
  private val ROUNDING_MILLIS = 2000

  private val TRIES = 2

  private val isWindows = System.getProperty("os.name", "").startsWith("Windows")

  private def keyOf(file: Found): String = NameKey.of(file.path.getFileName.toString)

  private def isSameTime(one: Long, other: Long): Boolean = (one - other).abs <= ROUNDING_MILLIS

  // The same file can have another name (SMB short names) or a time hours off (FAT keeps local time) by another path, so either
  // is enough. To require both could get an External folder's original deleted as a mere copy.
  private def isAmong(files: Map[Long, List[Entry]], file: Found): Boolean =
    lazy val key = keyOf(file)
    files.getOrElse(file.sizeBytes, Nil).exists {
      one => isSameTime(one.modifiedAt, file.modifiedAt.toMillis) || NameKey.of(one.name) == key
    }

  def of(directory: Path, remembered: => Iterable[ExternalFile] = Nil, looking: Path => Unit = _ => ()): Either[String, Listing] =
    lazy val memory = remembered
    Iterator
      .continually(walked(directory, memory, looking))
      .take(TRIES)
      .collectFirst { case Some(listing) => listing }
      .getOrElse(Left(Const.ExternalFolder.CHANGES_MEANWHILE))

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

  private[core] class Walk(val root: Path, remembered: Iterable[ExternalFile], looking: Path => Unit = _ => ())
    extends SimpleFileVisitor[Path]:
    private val lost = mutable.Map.from(remembered.groupBy(_.relPath))

    private val files = mutable.Map[Long, List[Entry]]()
    private var hasFiles = false

    private val closed = mutable.Set[String]()
    private val noFiles = mutable.Set[String]()

    private val firstFound = mutable.Map[String, Long]()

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
      // On Windows the walk passes attributes cached from the listing, also for a file that has gone since.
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

  private def isWithin(relPath: String, others: collection.Set[String]): Boolean =
    Iterator.iterate(relPath)(parentOf).takeWhile(_.nonEmpty).exists(others.contains)

  private def isDenied(failure: IOException): Boolean = failure match
    case _: AccessDeniedException => true
    // macOS answers so where the app was not given access, and Java has no exception type for it.
    case failed: FileSystemException => failed.getReason == "Operation not permitted"
    case _ => false
