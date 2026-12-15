package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.UnreadableFileException
import altitude.core.models.AssetType
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFolder
import altitude.core.models.Repository
import altitude.core.models.User
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ImportPipelineService
import altitude.core.service.LibraryService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.transactions.TransactionManager

/**
 * An External folder as a scan read it, with the name of its top folder and its owner, and how many gaps its scans had had by
 * then (`ExternalMemory.gapsOf`), which its walk is remembered with
 */
case class FolderRead(externalFolder: ExternalFolder, name: String, owner: User, gaps: Long):
  def id: String = externalFolder.persistedId

  /** What the log calls it */
  def named: String = s"External folder [$id] \"$name\""

  /** Whether the External folder is still to be scanned as it was read */
  def isAs(now: ExternalFolder): Boolean =
    !now.isPaused && now.path == externalFolder.path && now.accountId == externalFolder.accountId

object ExternalRun:
  /** What a file was read to have, and where */
  private case class Content(path: Path, checksum: String, assetType: AssetType, sizeBytes: Long)

/**
 * A scan of an External folder past its walk, which began at `walkStarted`: what it has found, and what it has read since.
 * `expectedFiles` is how many files it is about to hand over, and `describe` reads one. It is made once what the walk found is
 * remembered, which has taken it `lookedFor`. `now` is a time that only passes, whatever the clock is set to.
 */
class ExternalRun(
    app: Altitude,
    rounds: ScanRounds,
    describe: (ExternalFolder, Found) => AssetWithData,
    val read: FolderRead,
    val walked: Walked,
    val walkStarted: Instant,
    val found: ExternalMemory.Remembered,
    val scan: ScanRun,
    val expectedFiles: AtomicInteger,
    lookedFor: FiniteDuration,
    now: () => Deadline):

  // What the files were read to have, for an import or a refresh that takes one after all. There may be as many as the directory
  // has files, so nothing else of them is kept
  private val contents = mutable.Map[String, ExternalRun.Content]()

  /** The contents that originals have now whose assets are not refreshed yet: each comes before a new asset of the content */
  var awaited: Set[String] = Set.empty

  /** The Recoverable assets of the External folder, which a file that the scan reads may be the file of */
  val recoverable: ExternalReturns.Recoverables = ExternalReturns.Recoverables(app, read.id)

  /** How many of them came back with the files that the scan read ([[ExternalReturns.take]]) */
  val returned: AtomicInteger = AtomicInteger(0)

  /** With how many files that the scan read, which may be theirs, some of them did not come back and stay as they are */
  val notReturned: AtomicInteger = AtomicInteger(0)

  /**
   * The entry of the External folder history that the returns of the scan go into, once the first of them, or the first file that
   * brought none back, has committed it ([[ExternalReturns.take]])
   */
  val returnsEntry: AtomicReference[Option[String]] = AtomicReference(None)

  lazy val foundAt: Map[String, Found] = walked.files.map(file => file.relPath -> file).toMap

  /** The folders that mirror the directories which have files */
  lazy val mirrored: Set[List[String]] = LibraryService.mirrored(walked.files.map(_.folders).toSet)

  private val readAgainFor = AtomicLong(0)

  /**
   * How long the scan has taken so far for what any scan of the directory as it is would: to walk it and to remember what is
   * there, and to read what changed since an earlier scan found it, as a file that is written to all the time is read again and
   * again. Not for what is new, which is read and imported once, however long that takes.
   */
  def cost: FiniteDuration = lookedFor + readAgainFor.get.nanos

  /** Does the work, which reads the file, and has it count to the [[cost]] where the file is not a new one */
  def reading[A](file: Found)(work: => A): A =
    val began = now()
    try work
    finally if found.again.contains(file.relPath) then readAgainFor.addAndGet((now() - began).toNanos): Unit

  def externalFolder: ExternalFolder = read.externalFolder

  /** Whether the scan is to go on: the server is not stopping, and the External folder is as the scan read it */
  def goesOn: Boolean =
    !rounds.isStopping && app.txManager.asReadOnly(app.DAO.externalFolder.find(read.id).exists(read.isAs))

  /** Keeps what the file was read to have for whoever is to [[take]] it, so that it is not read once more for that */
  def keep(file: Found, described: AssetWithData): Unit =
    // The path is the one that the walk has too, but where a link above it was led elsewhere
    val path = if described.path == file.path then file.path else described.path
    contents(file.relPath) =
      ExternalRun.Content(path, described.asset.checksum, described.asset.assetType, described.asset.sizeBytes)

  /** The file described, as it was read before ([[keep]]), or read now */
  def take(file: Found): AssetWithData =
    contents.remove(file.relPath) match
      case Some(content) =>
        import content.*
        app.service.library.assetOf(path.getFileName.toString, path, checksum, assetType, sizeBytes)
      case None => readSurely(file)

  /**
   * Reads a file, and once more where no import takes one of its type. That would be the last word on it, since no scan reads it
   * again until it changes, and a disk or a share that gives it wrong for a moment has a good one look so. It stands only where
   * the file is of the same bytes and the same type again, as the verdict of a decoder does (`PipelineUtils.guarded`). Otherwise
   * the file cannot be read.
   */
  def readSurely(file: Found): AssetWithData =
    val described = describe(externalFolder, file)
    def looks(dataAsset: AssetWithData) = (dataAsset.asset.checksum, dataAsset.asset.assetType)
    if !app.service.library.isSupported(described.asset) && looks(describe(externalFolder, file)) != looks(described) then
      throw UnreadableFileException(IOException("The file reads as another one the second time"))
    described

/**
 * Begins the scans of External folders: reads one, walks its directory, and has what it finds remembered ([[ExternalMemory]]).
 * `problemOf` says what keeps the path of one from being scanned, if anything, and `describe` reads a file for a run. `now` is
 * the time by which it is told how long a scan takes.
 */
class ExternalRuns(
    app: Altitude,
    rounds: ScanRounds,
    availability: Availability,
    memory: ExternalMemory,
    problemOf: (ExternalFolder, OwnDirectories) => Option[String],
    describe: (ExternalFolder, Found) => AssetWithData,
    now: () => Deadline):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager

  /** A scan up to its walk's end: why the External folder is not scanned, or the scan with the files to read */
  def begin(repository: Repository, id: String, pipeline: ImportPipelineService): Either[ScanResult, ExternalRun] =
    // The repository alone: the work is nobody's until the files are read
    PipelineUtils.withContext(PipelineContext(repository, account = None)) {
      for
        read <- readOf(id).toRight(ScanResult.Blocked(ExternalMemory.REMOVED))
        _ <- availability.heldBack(read.externalFolder, read.name, read.owner).toLeft(())
        // Before the walk: no file of it is looked at earlier than this
        (walkStarted, began) = (Instant.now(), now())
        walked <- walk(read).left.map {
          reason =>
            availability.store(read.externalFolder, read.name, Some(reason))
            ScanResult.Blocked(reason)
        }
        found <- memory.remember(read, walked, walkStarted).left.map {
          reason =>
            logger.info(s"${read.named} is not scanned, as during its walk $reason")
            ScanResult.Blocked(reason)
        }
      yield
        logger.debug(s"${read.named}: ${walked.files.size} files found, ${found.due.size} to read")
        of(read, walked, walkStarted, found, pipeline, lookedFor = now() - began)
    }

  /** The run of what a walk has found, in the context repository. What it costs is asked of a scan alone, which says `lookedFor` */
  def of(
      read: FolderRead,
      walked: Walked,
      walkStarted: Instant,
      found: ExternalMemory.Remembered,
      pipeline: ImportPipelineService,
      lookedFor: FiniteDuration = Duration.Zero): ExternalRun =
    val expectedFiles = AtomicInteger(found.due.size)
    val scan = ScanRun(app, RequestContext.getRepository, read.owner, pipeline, s"External folder [${read.id}]") {
      app.service.imports.openExternal(read.id, expectedFiles = Some(expectedFiles.get))
    }
    ExternalRun(app, rounds, describe, read, walked, walkStarted, found, scan, expectedFiles, lookedFor, now)

  /**
   * The External folder as a scan reads it, unless it was removed. Its gaps are read before anything else, so that one that
   * begins from then on counts as one after its walk began
   */
  def readOf(id: String): Option[FolderRead] =
    val gaps = memory.gapsOf(id)
    txManager.asReadOnly {
      app.DAO.externalFolder.find(id).map {
        externalFolder =>
          FolderRead(
            externalFolder,
            app.service.folder.getById(externalFolder.folderId).name,
            app.DAO.user.getById(externalFolder.accountId),
            gaps)
      }
    }

  /**
   * The walk of the directory, or why the directory is unavailable: it breaks a rule of its path, the walk met a directory of the
   * app's own in it, it could not be listed to its end, or it has nothing in it at all though files of it are assets' originals,
   * or were of Recoverable assets (`ExternalFileDao.hasOriginals`). The last is what the folder a volume is mounted on looks like
   * while the volume is away. Where it is unavailable the scans have a gap, until a walk can look at it again
   * (`ExternalMemory.countAnew`).
   */
  def walk(read: FolderRead): Either[String, Walked] =
    val own = OwnDirectories.of(app)

    val walked = problemOf(read.externalFolder, own).toLeft(Path.of(read.externalFolder.path).toRealPath()).flatMap {
      root =>
        val R = Const.ExternalFolder
        val walked = DirectoryWalk.walk(root, own)
        if walked.own.isDefined then Left(R.PATH_HOLDS_DATA.format(walked.own.get))
        else if !walked.isListed then Left(R.PATH_UNREADABLE)
        else if walked.isEmpty && txManager.asReadOnly(app.DAO.externalFile.hasOriginals(read.id)) then Left(R.DIRECTORY_EMPTIED)
        else Right(walked)
    }
    if walked.isLeft then memory.countAnew(read.id)
    walked
