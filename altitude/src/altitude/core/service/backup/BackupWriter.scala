package altitude.core.service.backup

import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.UncheckedIOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.sql.SQLException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.io.FileUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.Const
import altitude.core.dao.AssetDao
import altitude.core.models.BackupFormat
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.filestore.FileSystemStoreService
import altitude.core.util.JsonCodec
import altitude.core.util.RelPath
import altitude.core.util.Sha256

object BackupWriter:
  /**
   * What an Admin chose for a Backup. With `leavesOutPreviews`, it holds a Preview only if its writer did not store the asset's
   * original as it was imported, as the Preview could then not be made again. With `includesJsonCopy`, it also holds the database
   * as a [[JsonCopy]].
   */
  final case class Options(format: BackupFormat, leavesOutPreviews: Boolean = false, includesJsonCopy: Boolean = false)

  /** The originals by the IDs of their Library and their asset. Every Library on This server is in it, and no other. */
  type Originals = collection.Map[String, mutable.Map[String, AssetDao.Original]]

  /** `missingFiles` counts the originals that were not found whole on the disk, those that the Backup has from before too */
  final case class Written(backup: Backup, manifest: Backup.Manifest, missingFiles: Int)

  // What a Library's directory in the store has. In each, a file is in the directory that its ID starts with. The originals come
  // before the Previews: what was stored of them decides which Previews are left out.
  private val STORE_DIRECTORIES =
    List(Const.DataStore.FILES, Const.DataStore.PREVIEW, Const.DataStore.DISPLAY, Const.DataStore.FACES)
  private val START_OF_ID = "[0-9a-f]{2}".r

  /** A file in the Libraries' store, as the walk met it */
  final private case class Found(path: Path, relPath: String, size: Long, modifiedAt: Instant)

  /** What the latest Incremental backup lists of a file. The hash is in bytes, as the whole list is held in memory. */
  final private case class Listed(size: Long, modifiedAt: Instant, sha256: Array[Byte])

  final private case class Content(size: Long, sha256: String)

  /** Tells a file that cannot be read from a Backup that cannot be written */
  final private class Unreadable(cause: IOException) extends Exception(cause)

/**
 * Writes one Backup into `destination`, which must exist: a new writer for each. The caller holds the purge queue meanwhile
 * (`PurgePipelineService.holding`) and sees to it that no other backup writes there. `onActivity` is called often while the
 * backup reads and writes.
 */
class BackupWriter(app: Altitude, destination: Path, onActivity: () => Unit = () => ()):
  import BackupWriter.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val store = Path.of(app.dataPath, Const.DataStore.REPOSITORIES)
  private val shared = destination.resolve(Backup.SHARED)
  // One name for every shared file under way, as they are written one at a time
  private val sharedPartial = shared.resolve(s"next${Backup.PARTIAL}")

  @volatile private var isStopped = false

  // Read once the database is copied, so that every Library in the copy is among them
  private lazy val libraryIds = app.service.repository.getAll.map(_.persistedId)

  // Files of the store that could not be read, each logged once however often the store is walked
  private val leftOut = mutable.Set[Path]()

  // The assets whose originals, among those that must exist, were stored with the very bytes that were imported
  private val storedAsImported = mutable.Set[String]()

  /** Ends the backup from another thread, wherever it is: `write` then throws. It has no effect once the Backup is complete. */
  def stop(): Unit =
    isStopped = true
    app.txManager.endSnapshots()

  /**
   * Writes the Backup. `originals` are those that must exist, read before this call. This takes out those that are whole on the
   * disk, so the missing ones are left. `onProgress` gets the files done and all there are, first with none done once the
   * database is copied. Files that come and go meanwhile can change the total.
   *
   * Whatever ends it early is a [[BackupException]], or an error that nobody expected. What it wrote is then deleted, but for the
   * complete shared files, which the next backup can use. After a stop, which cannot wait, the next backup deletes it.
   */
  def write(options: Options, originals: Originals, onProgress: (Int, Int) => Unit): Written =
    try
      // Creating a Library on This server makes it
      if originals.nonEmpty && !Files.isDirectory(store) then
        throw BackupException(s"The Data directory is missing its ${Const.DataStore.REPOSITORIES} folder. Check the Data disk.")
      removeLeftovers()
      val createdAt = Instant.now().truncatedTo(ChronoUnit.SECONDS)
      val name = freshName(createdAt)
      val (backup, manifest) = options.format match
        case BackupFormat.Incremental =>
          val directory = Files.createDirectory(destination.resolve(name))
          createIfMissing(shared)
          val target = Incremental(directory)
          val manifest = fill(target, createdAt, options, originals, onProgress)
          // The names of the shared files are on the disk before the manifest that vouches for them
          Backup.namesIn(shared).map(shared.resolve).filter(Files.isDirectory(_)).foreach(Backup.flushDirectory)
          Backup.flushDirectory(shared)
          writeManifest(target, manifest)
          Backup.flushDirectory(destination)
          (Backup(directory, options.format), manifest)

        case BackupFormat.Archive =>
          val archive = destination.resolve(s"$name.zip")
          val manifest = Backup.placing(archive) {
            out =>
              val zip = ZipOutputStream(out)
              // Images, videos and the copies of the database are compressed already
              zip.setLevel(Deflater.NO_COMPRESSION)
              val target = Archive(zip)
              val manifest = fill(target, createdAt, options, originals, onProgress)
              writeManifest(target, manifest)
              zip.finish()
              manifest
          }
          (Backup(archive, options.format), manifest)

      Written(backup, manifest, countOf(originals))
    catch
      case failure: Throwable =>
        if !isStopped then
          try removeLeftovers()
          catch case NonFatal(e) => logger.warn("Cannot delete the unfinished Backup. The next backup tries again", e)
        throw failure match
          case NonFatal(e) if isStopped => BackupException("The backup was stopped before it was complete.", Some(e))
          case e: SQLException => BackupException("The database could not be copied.", Some(e))
          case e: UncheckedIOException => notWritten(e.getCause)
          case e: IOException => notWritten(e)
          case e => e

  private def notWritten(e: IOException): BackupException =
    Backup.failure(s"The backup could not be written to $destination", e)

  /** Writes all of a Backup but its manifest, which it answers */
  private def fill(
      target: Target,
      createdAt: Instant,
      options: Options,
      originals: Originals,
      onProgress: (Int, Int) => Unit): Backup.Manifest =
    val (database, jsonCopy) = DatabaseCopy(app).staged(options.includesJsonCopy, () => carryOn()) {
      copies =>
        Backup.requireSpace(copies.size, destination, destination.toString)
        (target.put(Backup.DATABASE)(copies.writeDatabase), copies.writeJsonCopy.map(target.put(Backup.JSON_COPY)))
    }
    val total = checkSpace(target)
    onProgress(0, total)

    val expected = countOf(originals)
    var (done, files, bytes, lacked, leftOutPreviews) = (0, 0, 0L, 0, 0)
    // By path, those with other bytes than were imported. What to list of them is known once the store is walked.
    val damaged = mutable.Map[String, Backup.StoredFile]()
    // An archive takes one file at a time, so the list waits elsewhere for the last of them
    StagedFile.lend(app) {
      stagedList =>
        Using.resource(OutputStreamWriter(GZIPOutputStream(stagedList.newOutputStream()), UTF_8)) {
          list =>
            def add(line: Backup.StoredFile): Unit =
              list.write(JsonCodec.write(line) + "\n")
              files += 1
              bytes += line.size

            walk {
              found =>
                if options.leavesOutPreviews && canBeMadeAgain(found) then leftOutPreviews += 1
                else
                  target.store(found).foreach {
                    (content, storedAt) =>
                      // The size that was read, with the time from before the reading: a file that changed meanwhile does not
                      // match its line, so the next Backup reads it again
                      val line = Backup.StoredFile(found.relPath, content.size, found.modifiedAt, content.sha256, storedAt)
                      if takeOut(originals, line) then add(line) else damaged(line.path) = line
                  }
                done += 1
                onProgress(done, total.max(done))
            }

            if expected > 0 && countOf(originals) == expected then
              throw BackupException("No intact original files were found in the Data directory. Check the Data disk.")

            for
              (libraryId, missing) <- originals
              (assetId, original) <- missing
            do
              carryOn()
              val path = FileStoreService.nameIn(libraryId, Const.DataStore.FILES, assetId)
              val earlier = target.earlier(path)
              val isHeld = earlier.exists(_.size == original.sizeBytes)
              if !isHeld then lacked += 1
              (if isHeld then earlier else damaged.get(path).orElse(earlier)).foreach(add)
        }
        val list = target.put(Backup.FILE_LIST)(stagedList.copyTo)
        Backup.Manifest(
          formatVersion = Backup.FORMAT_VERSION,
          engine = app.dataSourceType,
          schemaVersion = app.schemaVersion,
          createdAt = createdAt,
          files = files,
          bytes = bytes,
          lackedOriginals = lacked,
          leftOutPreviews = leftOutPreviews,
          databaseSha256 = database.sha256,
          jsonCopySha256 = jsonCopy.map(_.sha256),
          fileListSha256 = list.sha256
        )
    }

  private def writeManifest(target: Target, manifest: Backup.Manifest): Unit =
    target.put(Backup.MANIFEST)(_.write(JsonCodec.write(manifest, indent = 2).getBytes(UTF_8))): Unit

  private def countOf(originals: Originals): Int = originals.values.map(_.size).sum

  /**
   * Takes the file out of the originals, if it is one of them, and notes whether it was stored as imported. False if it is one,
   * and has another size than was imported.
   */
  private def takeOut(originals: Originals, file: Backup.StoredFile): Boolean =
    file.path.split(RelPath.SEPARATOR) match
      case Array(libraryId, Const.DataStore.FILES, _, assetId) =>
        val ofLibrary = originals.getOrElse(libraryId, mutable.Map.empty)
        val original = ofLibrary.get(assetId)
        val isWhole = original.forall(_.sizeBytes == file.size)
        if isWhole then
          ofLibrary.remove(assetId)
          if original.exists(one => HexFormat.of().formatHex(one.sha256) == file.sha256) then storedAsImported += assetId
        isWhole
      case _ => true

  /** Whether the file is a Preview, edited or not, of an asset whose original was stored as it was imported */
  private def canBeMadeAgain(found: Found): Boolean =
    found.relPath.split(RelPath.SEPARATOR) match
      case Array(_, Const.DataStore.PREVIEW, _, name) => storedAsImported(FileStoreService.idIn(name))
      case _ => false

  /**
   * How many files there are, the Previews to leave out included, as those are not known yet. Fails if the files that `target`
   * has to copy do not fit in the destination.
   */
  private def checkSpace(target: Target): Int =
    var total = 0
    def needed(isThere: Found => Boolean): Long =
      total = 0
      var bytes = 0L
      walk {
        found =>
          total += 1
          if !isThere(found) then bytes += found.size
      }
      bytes

    if !Backup.hasSpace(needed(target.lists), destination) then
      Backup.requireSpace(needed(target.mayHold), destination, destination.toString)
    total

  /** Where a Backup's content goes, in one format or the other */
  private trait Target:
    /** Writes one of the Backup's own files */
    def put(name: String)(write: OutputStream => Unit): Content

    /** Has the Backup hold the file, and answers what of it and where (`StoredFile.storedAt`); None if it is gone or unreadable */
    def store(found: Found): Option[(Content, String)]

    /** Whether an earlier Backup lists the file as it is now, so that it need not be copied */
    def lists(found: Found): Boolean

    /** Whether the file, by its size, may need no copy. Slower to tell than [[lists]]. */
    def mayHold(found: Found): Boolean

    /** What an earlier Backup lists of the path, if this one can hold it with no copy */
    def earlier(relPath: String): Option[Backup.StoredFile]

  private class Archive(zip: ZipOutputStream) extends Target:
    override def put(name: String)(write: OutputStream => Unit): Content =
      zip.putNextEntry(ZipEntry(name))
      val content = measured(zip)(write)
      zip.closeEntry()
      content

    override def store(found: Found): Option[(Content, String)] =
      val storedAt = Backup.storedInArchive(found.relPath)
      // The entry of a file whose reading fails halfway cannot be taken back. No line lists it, so it counts for nothing.
      reading(found)(in => (put(storedAt)(in.transferTo(_): Unit), storedAt))

    override def lists(found: Found): Boolean = false
    override def mayHold(found: Found): Boolean = false
    override def earlier(relPath: String): Option[Backup.StoredFile] = None

  private class Incremental(directory: Path) extends Target:
    private val listed = latestList()

    // With the files that a failed run copied, which no Backup lists
    private lazy val sharedSizes: Set[Long] =
      Using.resource(Files.walk(shared))(_.filter(Files.isRegularFile(_)).mapToLong(Files.size(_)).toArray.toSet)

    override def put(name: String)(write: OutputStream => Unit): Content =
      Backup.placing(directory.resolve(name))(measured(_)(write))

    override def store(found: Found): Option[(Content, String)] =
      asListed(found)
        .filter(isShared)
        .orElse {
          // Read once to know its hash, and again only if its content is new
          reading(found)(in => measured(OutputStream.nullOutputStream)(in.transferTo(_): Unit)).flatMap {
            content => if isShared(content) then Some(content) else reading(found)(share)
          }
        }
        .map(content => (content, storedAt(content)))

    override def earlier(relPath: String): Option[Backup.StoredFile] =
      for
        line <- listed.get(relPath)
        content = contentOf(line)
        if isShared(content)
      yield Backup.StoredFile(relPath, content.size, line.modifiedAt, content.sha256, storedAt(content))

    override def lists(found: Found): Boolean = asListed(found).isDefined
    override def mayHold(found: Found): Boolean = lists(found) || sharedSizes.contains(found.size)

    private def asListed(found: Found): Option[Content] =
      listed
        .get(found.relPath)
        .filter(line => line.size == found.size && line.modifiedAt == found.modifiedAt)
        .map(contentOf)

    private def contentOf(line: Listed): Content = Content(line.size, HexFormat.of().formatHex(line.sha256))

    private def storedAt(content: Content): String = Backup.storedShared(content.sha256)

    private def placeOf(content: Content): Path = shared.resolve(Backup.sharedPath(content.sha256))

    // One of another size is damaged, and is written again
    private def isShared(content: Content): Boolean =
      try Files.size(placeOf(content)) == content.size
      catch case _: NoSuchFileException => false

    private def share(in: InputStream): Content =
      val content = Backup.writing(sharedPartial)(measured(_)(in.transferTo(_): Unit))
      val place = placeOf(content)
      createIfMissing(place.getParent)
      Files.move(sharedPartial, place, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      content

  /** The files of the latest Incremental backup, by path. None if its list cannot be read, so every file is read again. */
  private def latestList(): collection.Map[String, Listed] =
    Backup.allIn(destination).find(_.format == BackupFormat.Incremental).fold(Map.empty) {
      latest =>
        try
          Backup.read(latest.path)(_.files {
            lines =>
              mutable.HashMap.from(
                lines.map(line => line.path -> Listed(line.size, line.modifiedAt, HexFormat.of().parseHex(line.sha256))))
          })
        catch
          case NonFatal(e) =>
            logger.warn(s"The file list of the Backup ${latest.name} cannot be read, so every file is read again", e)
            Map.empty
    }

  /**
   * Hands over each file that the store has of the Libraries, a directory at a time once it is listed to its end: a Preview that
   * is replaced during a long listing could be missed. Passes over the store's temporary files, and whatever is not the store's.
   */
  private def walk(onFile: Found => Unit): Unit =
    for
      libraryId <- libraryIds
      kind <- STORE_DIRECTORIES
      case start @ START_OF_ID() <- namesIn(store.resolve(libraryId).resolve(kind))
      directory = store.resolve(libraryId).resolve(kind).resolve(start)
      found <- namesIn(directory).flatMap(name => foundAt(directory.resolve(name), s"$libraryId/$kind/$start/$name"))
    do
      carryOn()
      onFile(found)

  /** None if the directory is gone, or was never made. One that cannot be listed ends the backup, as it may have many files. */
  private def namesIn(directory: Path): List[String] =
    def unlistable(e: IOException) = BackupException(
      "A folder in the Data directory could not be read. See the server's log for its path.",
      Some(IOException(s"Cannot list $directory", e)))
    try Backup.namesIn(directory)
    catch
      case _: NoSuchFileException => Nil
      case e: IOException => throw unlistable(e)
      case e: UncheckedIOException => throw unlistable(e.getCause)

  private def foundAt(file: Path, relPath: String): Option[Found] =
    try
      val attributes = Files.readAttributes(file, classOf[BasicFileAttributes])
      Option.when(attributes.isRegularFile && !FileSystemStoreService.isTemporary(file))(
        Found(file, relPath, attributes.size, attributes.lastModifiedTime.toInstant))
    catch
      case _: NoSuchFileException => None
      case e: IOException => leaveOut(file, e)

  /** Lends `f` the file's content; None if the file is gone or cannot be read */
  private def reading[A](found: Found)(f: InputStream => A): Option[A] =
    val opened =
      try Some(Files.newInputStream(found.path))
      catch
        case _: NoSuchFileException => None
        case e: IOException => leaveOut(found.path, e)
    opened.flatMap {
      stream =>
        try Some(Using.resource(stream)(in => f(Backup.failingAs(in, Unreadable(_)))))
        catch case e: Unreadable => leaveOut(found.path, e.getCause)
    }

  private def leaveOut(file: Path, e: Throwable): None.type =
    if leftOut.add(file) then logger.warn(s"A backup leaves out a file that cannot be read: $file", e)
    None

  /** Called wherever the backup may have taken a while, and between any two reads or writes */
  private def carryOn(): Unit =
    onActivity()
    if isStopped then throw IOException("The backup was stopped")

  /** Lends `write` a stream to `out` that fails once a stop is asked for, and answers what went through it */
  private def measured(out: OutputStream)(write: OutputStream => Unit): Content =
    val digest = Sha256.Digest()
    var size = 0L
    write(new OutputStream:
      override def write(byte: Int): Unit = write(Array(byte.toByte), 0, 1)

      override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
        carryOn()
        out.write(bytes, offset, length)
        digest.update(bytes, offset, length)
        size += length)
    Content(size, digest.hex())

  // Not its parents: with the drive gone they would be made on another disk
  private def createIfMissing(directory: Path): Unit =
    if Files.notExists(directory) then Files.createDirectory(directory): Unit

  /**
   * The name for a Backup made now. It is after every other Backup's, so that names sort in the order the Backups were made even
   * if the clock is set back, or two are made within a second.
   */
  private def freshName(now: Instant): String =
    val next = Backup.allIn(destination).headOption.map(_.nameTime.plusSeconds(1))
    Backup.nameAt(next.filter(_.isAfter(now)).getOrElse(now))

  /** Deletes what is unfinished, but for the complete shared files, which the next backup can use */
  private def removeLeftovers(): Unit =
    Backup.namesIn(destination).foreach {
      name =>
        val path = destination.resolve(name)
        name match
          case Backup.INCREMENTAL_NAME() if !Backup.isComplete(path) =>
            logger.info(s"Deleting the unfinished Backup $name")
            FileUtils.deleteDirectory(path.toFile)
          case Backup.UNFINISHED_ARCHIVE_NAME() =>
            logger.info(s"Deleting the unfinished Backup $name")
            Files.delete(path)
          case _ => ()
    }
    Files.deleteIfExists(sharedPartial): Unit
