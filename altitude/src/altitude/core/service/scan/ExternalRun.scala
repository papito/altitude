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
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.User
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ExternalAssetService
import altitude.core.service.ImportPipelineService
import altitude.core.service.TaskHandle
import altitude.core.service.TaskOf
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.transactions.TransactionManager

/** A scan snapshot with the gap count used when recording its walk. */
case class FolderRead(externalFolder: ExternalFolder, name: String, owner: User, gaps: Long):
  def id: String = externalFolder.persistedId

  def named: String = s"External folder [$id] \"$name\""

  def isAs(now: ExternalFolder): Boolean =
    !now.isPaused && now.path == externalFolder.path && now.accountId == externalFolder.accountId

object ExternalRun:
  private case class Content(path: Path, checksum: String, assetType: AssetType, sizeBytes: Long)

/** The scan measures elapsed time with the monotonic `now` clock. */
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

  // A large scan can cache every file, so retain only what is needed to reconstruct the import input.
  private val contents = mutable.Map[String, ExternalRun.Content]()

  /** The contents that originals have now whose assets are not refreshed yet: each comes before a new asset of the content */
  var awaited: Set[String] = Set.empty

  val recoverable: ExternalReturns.Recoverables = ExternalReturns.Recoverables(app, read.id)

  val returned: AtomicInteger = AtomicInteger(0)

  /** Counts files that could match a Recoverable asset but did not bring one back. */
  val notReturned: AtomicInteger = AtomicInteger(0)

  /** History entry shared by all return outcomes from this scan, set after the first outcome commits. */
  val returnsEntry: AtomicReference[Option[String]] = AtomicReference(None)

  lazy val foundAt: Map[String, Found] = walked.files.map(file => file.relPath -> file).toMap

  lazy val mirrored: Set[List[String]] = ExternalAssetService.mirrored(walked.files.map(_.folders).toSet)

  private val readAgainFor = AtomicLong(0)

  /** Exclude the initial read of new files from the recurring cost used for scheduling. */
  def cost: FiniteDuration = lookedFor + readAgainFor.get.nanos

  def reading[A](file: Found)(work: => A): A =
    val began = now()
    try work
    finally if found.again.contains(file.relPath) then readAgainFor.addAndGet((now() - began).toNanos): Unit

  def externalFolder: ExternalFolder = read.externalFolder

  def goesOn: Boolean =
    !rounds.isStopping && app.txManager.asReadOnly(app.DAO.externalFolder.find(read.id).exists(read.isAs))

  /** [[goesOn]], and the Library's files can still be reached, without which what is read of the directory comes to nothing */
  def goesOnReading: Boolean = app.service.fileStores.isReachable(scan.repository) && goesOn

  /** Saves a file description for [[take]] to reuse without another disk read. */
  def keep(file: Found, described: AssetWithData): Unit =
    // Reuse the walk's Path object unless resolution changed the path.
    val path = if described.path == file.path then file.path else described.path
    contents(file.relPath) =
      ExternalRun.Content(path, described.asset.checksum, described.asset.assetType, described.asset.sizeBytes)

  def take(file: Found): AssetWithData =
    contents.remove(file.relPath) match
      case Some(content) =>
        import content.*
        app.service.intake.assetOf(path.getFileName.toString, path, checksum, assetType, sizeBytes)
      case None => readSurely(file)

  /**
   * Confirm an unsupported type with a second read. The verdict keeps the file from being tried until it changes, so the bytes
   * and type must agree before treating the file as unsupported.
   */
  def readSurely(file: Found): AssetWithData =
    val described = describe(externalFolder, file)
    def looks(dataAsset: AssetWithData) = (dataAsset.asset.checksum, dataAsset.asset.assetType)
    if !app.service.intake.isSupported(described.asset) && looks(describe(externalFolder, file)) != looks(described) then
      throw UnreadableFileException(IOException("The file reads as another one the second time"))
    described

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

  /**
   * Runs a scan through its walk and remembers what it found. Answers why the External folder is not scanned, or the scan with
   * what it found. Where somebody asked for the scan (`isAskedFor`), the walk and the remembering show as a Background task (**A
   * scan**, `docs/progress.md`).
   */
  def begin(
      repository: Repository,
      id: String,
      pipeline: ImportPipelineService,
      isAskedFor: Boolean): Either[ScanResult, ExternalRun] =
    // The repository alone: the work is nobody's until the files are read
    PipelineUtils.withContext(PipelineContext(repository, account = None)) {
      def unavailable(read: FolderRead)(reason: String): ScanResult =
        availability.store(read.externalFolder, read.name, Some(reason))
        ScanResult.Blocked(reason)

      for
        read <- readOf(id).toRight(ScanResult.Blocked(ExternalMemory.REMOVED))
        _ <- availability.heldBack(read.externalFolder, read.name, read.owner).toLeft(()).left.map {
          result =>
            memory.countAnew(read.id)
            result
        }
        // This timestamp bounds the oldest observation in the walk.
        (walkStarted, began) = (Instant.now(), now())
        own = OwnDirectories.of(app)
        root <- rootOf(read, own).left.map(unavailable(read))
        library = TaskScope.Library(repository.persistedId)
        scanning = TaskOf(TaskClass.ExternalFolder, TaskPhase.Scanning, library, Some(read.name))
        run <- app.service.progress.track(scanning, isReported = isAskedFor) {
          task =>
            for
              walked <- walkFrom(read, own, root, task).left.map(unavailable(read))
              found <- memory.remember(read, walked, walkStarted).left.map {
                reason =>
                  logger.info(s"${read.named} is not scanned, as during its walk $reason")
                  ScanResult.Blocked(reason)
              }
            yield
              logger.debug(s"${read.named}: ${walked.files.size} files found, ${found.due.size} to read")
              of(read, walked, walkStarted, found, pipeline, lookedFor = now() - began)
        }
      yield run
    }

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

  /** Read gaps first so any gap that starts while loading the snapshot counts as a gap during this walk. */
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

  /** The walk of [[begin]] without a Background task, or why the directory is unavailable */
  def walk(read: FolderRead): Either[String, Walked] =
    val own = OwnDirectories.of(app)
    rootOf(read, own).flatMap(walkFrom(read, own, _, TaskHandle.none))

  private def rootOf(read: FolderRead, own: OwnDirectories): Either[String, Path] =
    orGap(read)(problemOf(read.externalFolder, own).toLeft(Path.of(read.externalFolder.path).toRealPath()))

  /**
   * An empty directory with remembered originals may be an unmounted volume. Treat it as unavailable and record a scan gap so the
   * empty walk cannot be used as evidence that the originals disappeared. `task` counts the files as they are found.
   */
  private def walkFrom(read: FolderRead, own: OwnDirectories, root: Path, task: TaskHandle): Either[String, Walked] =
    orGap(read) {
      val R = Const.ExternalFolder
      val walked = DirectoryWalk.walk(root, own, onFile = () => task.advance())
      if walked.own.isDefined then Left(R.PATH_HOLDS_DATA.format(walked.own.get))
      else if !walked.isListed then Left(R.PATH_UNREADABLE)
      else if walked.isEmpty && txManager.asReadOnly(app.DAO.externalFile.hasOriginals(read.id)) then Left(R.DIRECTORY_EMPTIED)
      else Right(walked)
    }

  private def orGap[A](read: FolderRead)(looked: Either[String, A]): Either[String, A] =
    if looked.isLeft then memory.countAnew(read.id)
    looked
