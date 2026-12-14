package altitude.core.service

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters._
import scala.util.Failure
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FieldConst
import altitude.core.FileChangedException
import altitude.core.IllegalOperationException
import altitude.core.ImageException
import altitude.core.ImporterUnavailableException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.SceneEmbedderClosedException
import altitude.core.UnreadableFileException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.ValidationException
import altitude.core.VideoException
import altitude.core.dao.ExternalFileDao
import altitude.core.dao.ExternalFolderDao
import altitude.core.dao.ScannedDirectoryDao.Placed
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ImportOrigin
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.User
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.scan.Availability
import altitude.core.service.scan.DirectoryWalk
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.OwnerRules
import altitude.core.service.scan.PathRules
import altitude.core.service.scan.RealPaths
import altitude.core.service.scan.ScanResult
import altitude.core.service.scan.ScanRounds
import altitude.core.service.scan.ScanRun
import altitude.core.service.scan.ScanRun.Taken
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object ExternalFolderService:
  // How a path that overlaps an External folder's is refused, its reason a Watch folder's: see `directoriesInUse` for ours
  private val OVERLAP_WORDS = PathRules.OverlapWords(
    same = Const.Msg.Err.EXTERNAL_PATH_SAME,
    inside = Const.Msg.Err.EXTERNAL_PATH_INSIDE,
    contains = Const.Msg.Err.EXTERNAL_PATH_CONTAINS,
    reason = Const.ExternalFolder.PATH_OVERLAPS
  )

  // How long a file must stay unchanged (size and modified time) between two scans before it is read. Far shorter than the
  // scan interval, so two scheduled scans always span it, and manual scans in quick succession cannot shorten it
  private val REST = java.time.Duration.ofSeconds(Const.ExternalFolder.REST_SECONDS)

  /** Why a scan of an External folder removed before or during it scans nothing */
  val REMOVED = "the External folder was removed"

  /** Why a scan of an External folder whose path an edit changed during it remembers nothing */
  val PATH_CHANGED = "the External folder's path was changed"

  // An External folder as a scan read it, with the name of its top folder
  private case class Read(externalFolder: ExternalFolder, name: String, owner: User, others: List[PathRules.InUse])

  // A path as the log has it: a name on the disk may hold control characters, so none of them starts a log line
  private def logged(relPath: String): String = Util.printable(relPath, Const.ExternalFolder.MAX_PATH_BYTES)

  // A scan past its walk: the External folder as read, and the files to read in path order
  private class Run(val externalFolder: ExternalFolder, val files: List[Found], val scan: ScanRun)

/**
 * External folders (`CONTEXT.md`): directories on the server that a Library shows as they are, each as a folder at its top level.
 * Nothing here writes to such a directory.
 *
 * An External folder is its configuration (`external_folder`), its folders (the top one, which has its name, and those that
 * mirror the directory below it) and its memory of the directory's files (`external_file`), each with the asset whose original it
 * is. `FolderService` writes the folders, and this service the rest. Each write of the configuration is an Admin's, which the
 * route that calls it is to check, as a Watch folder's do.
 *
 * A scan walks the directory without following symbolic links and remembers each file by path, size and modified time. A file
 * that a scan found the same `REST` before is read where it is and offered to the import queue as a file of the scan's Import.
 * The completion makes it its asset's original ([[linkOriginal]]), and the pipeline's last stage tells what became of any other
 * ([[settled]]).
 */
class ExternalFolderService(val app: Altitude):
  import ExternalFolderService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  private val txManager: TransactionManager = app.txManager
  private val F = FieldConst.ExternalFolder

  /** Where the directories a path may not overlap really are */
  protected def realPaths: RealPaths = app.realPaths

  // Scan work runs on the import dispatcher, as the pipeline's stages do; nothing blocks there waiting for the queue
  private given ExecutionContext = app.importDispatcher

  // The rules of an External folder's owner, who owns the assets its scans add
  private val owners = OwnerRules(app, dao, "External folder")
  private val availability = Availability(app, dao, owners, "External folder")

  private val rounds = ScanRounds(
    "External folder",
    Settings.EXTERNAL_FOLDER_SCAN_INTERVAL,
    interval = () => app.settings.current.externalFolderScanInterval.minutes,
    scanAll = () => scanAll())

  // Files in the import pipeline that a scan offered, by Import file ID: no scan offers one again until [[settled]] has recorded
  // what became of it. In memory, as the pipeline is, so nothing is in flight at startup.
  private val inFlight = ConcurrentHashMap[String, ImportOrigin.Source.External]()

  /**
   * Adds an External folder to the context repository, owned by the context account, with its top folder: a new folder of Browse
   * at the top level. The path must be an absolute, readable directory that overlaps neither the app's own directories, nor a
   * Watch folder of any Library, nor another External folder of this one (`PathRules.overlap`). The name must be one that no live
   * folder at the top level holds, and a recycled holder moves aside (`FolderService.externalName`). A `ValidationException`
   * names every refused field. An account that is no active Admin by then is refused (`OwnerRules.lockEditor`), since an owner
   * must be one.
   */
  def add(spec: ExternalFolderSpec): ExternalFolder =
    // Not in the transaction, which would stay open while it waits for a directory that hangs
    realPaths.askAhead(directoriesInUse(self = None))
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val valid = validated(spec, self = None)
      owners.lockEditor()
      // The two rows refer to each other: this one goes in first, and its key to the top folder is checked at the commit
      val added =
        dao.add(ExternalFolder(folderId = BaseDao.genId, path = valid.path, accountId = RequestContext.getAccount.persistedId))
      app.service.folder.addExternal(added, valid.name): Unit
      logger.info(
        s"Added External folder [${added.persistedId}] \"${valid.name}\" at ${added.path}. " +
          s"Repo: ${RequestContext.getRepository.persistedId}")
      added
    }

  /**
   * Edits an External folder under the rules of [[add]]: its top folder takes the name, and the context account owns it from here
   * on. The status reason and the last scan's note are cleared for the next scan to find again; the edit writes no pause, so one
   * paused or resumed meanwhile stays as that left it.
   */
  def update(id: String, spec: ExternalFolderSpec): ExternalFolder =
    realPaths.askAhead(directoriesInUse(Some(id)))
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val stored = dao.getById(id)
      val valid = validated(spec, Some(stored))
      owners.lockEditor()
      app.service.folder.renameExternal(stored, valid.name): Unit
      val edited =
        stored.copy(path = valid.path, accountId = RequestContext.getAccount.persistedId, statusReason = None, scanNote = None)
      BaseService.requireFound(dao.tableName, id, dao.update(edited)): Unit

      val moved = if edited.path == stored.path then "" else s", moved from ${stored.path}"
      logger.info(s"Edited External folder [$id] \"${valid.name}\" at ${edited.path}$moved")
      edited
    }

  /** Pauses an External folder: no scan of it starts, and one that is running hands no more files to the pipeline */
  def pause(id: String): Unit =
    txManager.withTransaction {
      BaseService.requireFound(dao.tableName, id, dao.setPaused(id, isPaused = true, reason = None)): Unit
      logger.info(s"Paused External folder [$id]")
    }

  /**
   * Resumes a paused External folder. One whose owner is no longer an active Admin (which paused it) passes to the context
   * account, since its assets need an owner. It decides on the External folder as its row lock finds it, after the editor's share
   * lock (**Lock order** in `altitude/AGENTS.md`): an edit committed meanwhile made its editor, an active Admin, the owner, which
   * stands.
   */
  def resume(id: String): Unit =
    txManager.withTransaction {
      owners.lockEditor()
      val stored = dao.lock(id).getOrElse(throw NotFoundException(s"Cannot find record in '${dao.tableName}' with ID [$id]"))
      owners.takeOver(id, stored.accountId)
      dao.setPaused(id, isPaused = false, reason = None): Unit
      logger.info(s"Resumed External folder [$id]")
    }

  def getById(id: String): ExternalFolder =
    txManager.asReadOnly {
      dao.getById(id)
    }

  /** The context repository's External folders, by path */
  def all(): List[ExternalFolder] =
    txManager.asReadOnly {
      dao.all()
    }

  /** The status of each External folder of the context repository, by the ID of its top folder, in one read of the database */
  def statuses(): Map[String, ExternalFolderStatus] =
    all().map(externalFolder => externalFolder.folderId -> statusOf(externalFolder)).toMap

  /**
   * The one place that says what status an External folder has. A pause comes first, since a status reason is the pause's while
   * there is one, and otherwise why the last scan found the directory unavailable. A scan under way says nothing of either: it
   * clears the reason once it has walked the directory, and only then does it read files.
   */
  private def statusOf(externalFolder: ExternalFolder): ExternalFolderStatus =
    if externalFolder.isPaused then ExternalFolderStatus.Paused
    else if externalFolder.statusReason.isDefined then ExternalFolderStatus.Unavailable
    else if rounds.scanning.contains(externalFolder.persistedId) then ExternalFolderStatus.Scanning
    else ExternalFolderStatus.Available

  /** Pauses every External folder the account owns, in every Library, in the transaction that deactivates or demotes it */
  def pauseOwnedBy(accountId: String, reason: String): Unit =
    owners.pauseOwnedBy(accountId, reason)

  /** Gives every External folder of a deleted account, in every Library, to the Admin who deletes it, in that transaction */
  def passOn(fromAccountId: String, toAccountId: String): Unit =
    owners.passOn(fromAccountId, toAccountId)

  /** Every External folder of every Library, whatever its status: nothing may delete a file of its directory */
  def everywhere(): List[Placed] =
    txManager.asReadOnly {
      dao.everywhere()
    }

  /** The directories of [[everywhere]], which no Watch folder's may overlap */
  def directories(): List[PathRules.InUse] = inUse(_ => true)

  private def inUse(isAmong: Placed => Boolean): List[PathRules.InUse] =
    everywhere().filter(isAmong).map(PathRules.InUse.of(_, OVERLAP_WORDS))

  /** What an External folder, of any Library, remembers of the files of its directory */
  def remembered(externalFolder: Placed): Iterable[ExternalFile] =
    RequestContext.repository.withValue(Some(app.service.repository.getById(externalFolder.repositoryId))) {
      txManager.asReadOnly {
        fileDao.memoryOf(externalFolder.id).values
      }
    }

  // -- The files of the directory ----------------------------------------------------------------------------------------------

  /**
   * The External folder while it takes files, or an `ExternalFolderClosedException`: it was removed, or is paused, since the
   * caller read it. It takes the folder tree's turn first, held until the caller's transaction ends, so a removal or an edit
   * under way is seen done, or waits.
   */
  def requireOpen(id: String): ExternalFolder =
    txManager.withTransaction {
      app.service.folder.lockTree()
      val externalFolder = find(id).getOrElse(throw ExternalFolderClosedException(Const.Msg.Err.EXTERNAL_FOLDER_REMOVED))
      if externalFolder.isPaused then throw ExternalFolderClosedException(Const.Msg.Err.EXTERNAL_FOLDER_PAUSED)
      externalFolder
    }

  // The External folder, unless it was removed: its removal puts its top folder in the Trash first. In a transaction
  private def find(id: String): Option[ExternalFolder] =
    try Some(dao.getById(id)).filterNot(externalFolder => app.service.folder.getById(externalFolder.folderId).isRecycled)
    catch case _: NotFoundException => None

  /**
   * A file the walk of the directory found, described where it is as an asset of the context account, the External folder's
   * owner: its checksum, type and size. Nothing is copied. It is read by the path it is remembered under, which its original is
   * served by later ([[fileAt]]). One with no file there is a `NoSuchFileException`: it is gone, or its name on the disk is no
   * text, so that the path as written finds nothing.
   */
  def describe(externalFolder: ExternalFolder, file: Found): AssetWithData =
    val path = fileAt(externalFolder.path, file.relPath).getOrElse(throw NoSuchFileException(file.relPath))
    app.service.library.fileToAsset(path.getFileName.toString, path)

  /**
   * A described file as the import pipeline takes it, to be settled as the Import file `importFileId`. The pipeline reads it
   * where it is too.
   */
  def toImport(externalFolder: ExternalFolder, file: Found, described: AssetWithData, importFileId: String): AssetWithData =
    val source =
      ImportOrigin.Source.External(externalFolder.persistedId, file.relPath, described.path, file.sizeBytes, file.modifiedAt)
    described.copy(origin = Some(ImportOrigin(importFileId, file.folders, source)))

  /**
   * Fails with a `FileChangedException` unless the file is still of the size and the modified time it was found with, and so what
   * has been read of it since is of one content. It asks the disk, and so is called in no transaction.
   */
  def requireAsRead(file: ImportOrigin.Source.External): Unit =
    if !DirectoryWalk.isUnchanged(file.path, file.sizeBytes, file.modifiedAt) then throw FileChangedException()

  /**
   * Remembers the file as the original of the asset its import has made, in the transaction that completes the import. One that
   * the memory no longer has as it was read is a `FileChangedException`: a scan found it changed meanwhile, or gone, or it is
   * another asset's original.
   */
  def linkOriginal(file: ImportOrigin.Source.External, asset: Asset): Unit =
    txManager.withTransaction {
      val linked = fileDao.setIndexed(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        asset.checksum,
        asset.persistedId)
      if linked == 0 then throw FileChangedException()
    }

  /**
   * The file that is an External asset's original, or none while there is none: the one the External folder remembers, below its
   * directory as that is now ([[fileAt]]). An asset's ID finds it, so nothing of a request is ever in the path. Whatever reads it
   * asks for it opened ([[openOriginal]]).
   */
  def originalOf(assetId: String): Option[Path] = rememberedOf(assetId).flatMap(fileAt)

  // Its External folder's directory, and the file's path below it. The disk is asked once this read has ended
  private def rememberedOf(assetId: String): Option[(String, String)] =
    txManager.asReadOnly {
      fileDao.ofAsset(assetId).map(file => (dao.getById(file.externalFolderId).path, file.relPath))
    }

  /**
   * An External asset's original opened to read, for the caller to close, or none when there is none that the server may read.
   *
   * What is opened is the file that was found, though the directory may change meanwhile. A symbolic link put in the file's own
   * place is not followed. One put in the place of a directory above it is, so the file is looked for again once it is open, and
   * what was opened is read only if it is still found where it was. What is left is a directory that is swapped for a link after
   * the first look and swapped back before the second.
   */
  def openOriginal(assetId: String): Option[FileChannel] =
    rememberedOf(assetId).flatMap {
      (directory, relPath) =>
        fileAt(directory, relPath).flatMap {
          file =>
            AssetService.opened(open(file)).filter {
              channel =>
                val isStillThere = fileAt(directory, relPath).contains(file)
                if !isStillThere then channel.close()
                isStillThere
            }
        }
    }

  protected def open(file: Path): FileChannel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

  /**
   * The file at the path below the directory, or none when there is none there. It is a regular file under the directory's real
   * path, reached by no symbolic link, as a walk finds one: a link put in its place, or in that of a directory on the way, leads
   * nowhere.
   */
  private def fileAt(directory: String, relPath: String): Option[Path] =
    try
      val root = Path.of(directory).toRealPath()
      val file = root.resolve(relPath)
      Option.when(DirectoryWalk.isWithin(root, file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))(file)
    catch
      case unreadable @ (_: IOException | _: InvalidPathException) =>
        logger.debug(s"No file to read in an External folder's directory: $unreadable")
        None

  // -- Scanning --------------------------------------------------------------------------------------------------------------

  /**
   * Starts the scans: a startup round now, catching up on what changed while the server was down, then one every
   * `external_folder.scan_interval` minutes (a Live Setting, read as each round is scheduled). `schedule` defers a round; a
   * caller may drive the rounds itself.
   */
  def start(schedule: ScanRounds.Schedule = ScanRounds.onActorSystem(app.actorSystem)): Unit = rounds.start(schedule)

  /** No scan starts from here on, and a scan that is running hands no more files to the pipeline: the server is stopping */
  def stop(): Unit = rounds.stop()

  /** Scans every External folder of every Library that is not paused; the scans run on, each on its own */
  def scanAll(): Unit =
    app.service.library.forEachRepository {
      _ => all().filterNot(_.isPaused).foreach(externalFolder => scan(externalFolder.persistedId))
    }

  /** Starts a [[scan]] at once; one that is paused or removed is an `IllegalOperationException` */
  def scanNow(id: String): Future[ScanResult] =
    txManager.asReadOnly {
      // Another Library's, or none, is not found
      dao.getById(id): Unit
      val externalFolder = find(id).getOrElse(throw IllegalOperationException(Const.Msg.Err.EXTERNAL_FOLDER_REMOVED))
      if externalFolder.isPaused then throw IllegalOperationException(Const.Msg.Err.EXTERNAL_FOLDER_PAUSED)
    }
    scan(id)

  /**
   * Scans an External folder of the context repository, one scan of it at a time. The future completes once the last file is
   * handed to the import queue; the scan's Import, which the first file it hands over opens, closes when the last of them
   * settles.
   *
   * One that is paused, whose owner is no active Admin (which pauses it), or whose directory is unavailable is not scanned, and
   * what is remembered of its files is untouched; why it is unavailable is stored as its status reason. An asset's original that
   * is changed is remembered as such, and one that is gone is left as it is: the scan removes, moves and reads again no asset.
   */
  def scan(id: String, pipeline: ImportPipelineService = app.service.importPipeline): Future[ScanResult] =
    val repository = RequestContext.getRepository
    val started = rounds.scan(id) {
      Future(prepare(repository, id, pipeline)).flatMap {
        case Left(result) => Future.successful(result)
        case Right(run) => run.scan.offerAll(run.files)(take(run, _))(refused = inFlight.remove(_): Unit)
      }
    }

    started.fold(Future.successful(ScanResult.NotStarted)) {
      _.andThen { case Failure(e) => logger.error(s"The scan of External folder [$id] failed", e) }
    }

  // A scan up to its walk's end: why the External folder is not scanned, or the scan with the files to read
  private def prepare(repository: Repository, id: String, pipeline: ImportPipelineService): Either[ScanResult, Run] =
    // The repository alone: the work is nobody's until the files are read
    PipelineUtils.withContext(PipelineContext(repository, account = None)) {
      val found = txManager.asReadOnly {
        find(id).map {
          externalFolder =>
            Read(
              externalFolder,
              app.service.folder.getById(externalFolder.folderId).name,
              app.DAO.user.getById(externalFolder.accountId),
              directoriesInUse(Some(id)))
        }
      }

      for
        read <- found.toRight(ScanResult.Blocked(REMOVED))
        _ <- availability.heldBack(read.externalFolder, read.name, read.owner).toLeft(())
        // Before the walk: no file of it is looked at earlier than this
        walkStarted = Instant.now()
        walked <- walk(read).left.map {
          reason =>
            availability.store(read.externalFolder, read.name, Some(reason))
            ScanResult.Blocked(reason)
        }
        // Worked out before the transaction, which on SQLite has the one write connection. Only a scan adds a path, and this is
        // the one scan of the directory, so the memory has none meanwhile that was not looked at here
        gone = txManager.asReadOnly(fileDao.pathsOf(id)).filter(walked.isGone)
        files <- txManager.withTransaction(remember(read, walked, gone, walkStarted)).left.map {
          reason =>
            logger.info(s"External folder [$id] \"${read.name}\" is not scanned, as during its walk $reason")
            ScanResult.Blocked(reason)
        }
      yield
        logger.debug(s"External folder [$id] \"${read.name}\": ${walked.files.size} files found, ${files.size} to read")
        val scan = ScanRun(app, repository, read.owner, pipeline, s"External folder [$id]") {
          app.service.imports.openExternal(id, expectedFiles = Some(files.size))
        }
        Run(read.externalFolder, files, scan)
    }

  /**
   * The walk of the directory, or why the directory is unavailable: it breaks a rule of its path, the walk met a directory of the
   * app's own in it, it could not be listed to its end, or it has nothing in it at all though files of it are assets' originals.
   * The last is what the folder a volume is mounted on looks like while the volume is away.
   */
  private def walk(read: Read): Either[String, Walked] =
    val id = read.externalFolder.persistedId
    val path = Path.of(read.externalFolder.path)
    val own = OwnDirectories.of(app)

    pathProblem(path, own, read.others).map(_.reason).toLeft(path.toRealPath()).flatMap {
      root =>
        val R = Const.ExternalFolder
        val walked = DirectoryWalk.walk(root, own)
        if walked.own.isDefined then Left(R.PATH_HOLDS_DATA.format(walked.own.get))
        else if !walked.isListed then Left(R.PATH_UNREADABLE)
        else if walked.isEmpty && txManager.asReadOnly(fileDao.hasOriginals(id)) then Left(R.DIRECTORY_EMPTIED)
        else Right(walked)
    }

  /**
   * Records what a walk found, in the caller's transaction, and returns the files to read, in path order. A file of another size
   * or modified time than was remembered is a new one, unless it is an asset's original, which is then one that changed. A
   * remembered file that is no asset's original is forgotten once the walk vouches that it is gone (`Walked.isGone`, whose paths
   * are `gone`), unless so many are that their volume may be away ([[mayBeAway]]), and stays as it is where the walk cannot tell.
   * An asset's original stays as it is either way.
   *
   * A file is read when it is to be retried, or when it is not read yet and has rested: found as it is at least `REST` before
   * `walkStarted`, so the two looks are that far apart however long the walks took. A duplicate whose content no asset out of the
   * Trash has any more is one not read yet again. A file still in the pipeline is not read again.
   *
   * The External folder's row is written first, as an edit writes it first, so the two take turns instead of each holding rows
   * the other waits on, and only while its path is the one walked. Otherwise nothing is remembered, and the reason is returned:
   * the External folder was removed meanwhile, or an edit moved it to another directory.
   */
  private def remember(read: Read, walked: Walked, gone: Set[String], walkStarted: Instant): Either[String, List[Found]] =
    val id = read.externalFolder.persistedId
    val now = Util.utcNow
    if dao.scanned(id, now, read.externalFolder.path) == 0 then return Left(if find(id).isEmpty then REMOVED else PATH_CHANGED)

    val restedBy = walkStarted.minus(REST)
    // In-flight files are read before the rows: a file leaves the pipeline only after its row is written ([[settled]]), so one
    // settling in between still counts as in flight. The other order could offer it twice.
    val flying = inFlight.values.asScala.filter(_.externalFolderId == id).map(_.relPath).toSet
    fileDao.rereadFreed(id): Unit
    val remembered = fileDao.memoryOf(id)

    val fresh = mutable.ListBuffer[ExternalFile]()
    val changed = mutable.ListBuffer[ExternalFile]()
    val toRead = mutable.ListBuffer[Found]()

    walked.files.foreach {
      file =>
        val modifiedAt = file.modifiedAt.toMillis
        remembered.get(file.relPath) match
          case None =>
            fresh +=
              ExternalFile(externalFolderId = id, relPath = file.relPath, sizeBytes = file.sizeBytes, modifiedAt = modifiedAt)
          case Some(known) if known.sizeBytes != file.sizeBytes || known.modifiedAt != modifiedAt =>
            changed += known.copy(sizeBytes = file.sizeBytes, modifiedAt = modifiedAt)
          case Some(known) =>
            val isDue = known.state match
              case ExternalFileState.Retry => true
              case ExternalFileState.Seen => known.foundAt.map(Util.instantOf).forall(!_.isAfter(restedBy))
              case _ => false
            if isDue && !flying.contains(file.relPath) then toRead += file
    }
    val lost = gone.toList.flatMap(remembered.get)
    val (originals, others) = lost.partition(_.assetId.isDefined)

    fileDao.addAll(fresh.toList, now)
    fileDao.changed(id, changed.toList, now)
    if mayBeAway(remembered.values, lost) then
      logger.debug(s"External folder [$id] \"${read.name}\": ${lost.size} files are gone at once, and none is forgotten")
    else fileDao.forget(id, others.map(_.relPath)): Unit
    if originals.nonEmpty then
      logger.debug(s"External folder [$id] \"${read.name}\": the files of ${originals.size} assets are gone; the assets stay")
    availability.store(read.externalFolder, read.name, problem = None)
    note(read, walked.fullProblem)
    Right(toRead.toList)

  /**
   * Whether so many files are gone at once, assets' originals or not, that their volume may be away, the directory's own or one
   * mounted in it, and not they deleted: as many as `Const.ExternalFolder.GONE_LIMIT`, or most of those the directory had. What
   * is forgotten no longer keeps a Watch folder from deleting it (`ShownFiles`), so then nothing is.
   *
   * Most is of the files that were found no later than the last of those gone. The ones that were found later say nothing of the
   * volume that had these: they may be of another one that is at its path. So it stays most for as long as they are gone, however
   * many files a scan finds meanwhile.
   */
  private def mayBeAway(remembered: Iterable[ExternalFile], gone: List[ExternalFile]): Boolean =
    def foundAt(file: ExternalFile): Instant = Util.instantOf(file.foundAt.get)
    gone.size >= Const.ExternalFolder.GONE_LIMIT ||
    gone.map(foundAt).maxOption.exists(last => gone.size * 2 > remembered.count(file => !foundAt(file).isAfter(last)))

  // Stores and logs what a scan went past in a directory that it could otherwise read, once per change, in the caller's
  // transaction. No status reason: the External folder is available
  private def note(read: Read, note: Option[String]): Unit =
    val id = read.externalFolder.persistedId
    if read.externalFolder.scanNote != note && dao.setScanNote(id, note) > 0 then
      val one = s"External folder [$id] \"${read.name}\" at ${read.externalFolder.path}"
      note match
        case Some(text) => logger.warn(s"$one is not scanned whole: ${Util.printable(text, text.length * 6)}")
        case None => logger.info(s"$one is scanned whole again")

  /**
   * Describes one file where it is, as the External folder's owner, and adds it to the scan's Import. The scan ends if the server
   * is stopping or the External folder changed since the scan read it. A file that is gone or changed since the walk, or while it
   * was read, is left for a later scan: so every file is when the directory goes away under the scan. One that is there and
   * cannot be read fails in the Import and counts as an attempt; one that is not found by its path as that is written fails for
   * good, since nothing would find it later either.
   */
  private def take(run: Run, file: Found): Taken =
    if rounds.isStopping || !isAsScanned(run) then Taken.Stop
    else if !isAsFound(file) then Taken.Skipped
    else
      val described =
        try Right(describeSurely(run.externalFolder, file))
        catch case NonFatal(failure) => Left(failure)

      described match
        case _ if !isAsFound(file) =>
          logger.debug(s"${logged(file.relPath)} changed or went while it was read: left for a later scan")
          Taken.Skipped
        case Right(dataAsset) => offered(run, file, dataAsset)
        case Left(_: NoSuchFileException) =>
          unread(run, file, Const.ExternalFolder.UNREADABLE_NAME)(
            fileDao.setState(_, _, _, _, ExternalFileState.Final, checksum = None))
        case Left(failure) =>
          logger.warn(s"Cannot read ${logged(file.relPath)} of External folder [${run.externalFolder.persistedId}]", failure)
          unread(run, file, Const.ExternalFolder.UNREADABLE_FILE)(fileDao.failed(_, _, _, _, Const.ExternalFolder.MAX_ATTEMPTS))

  /**
   * Describes a file, and once more where no import takes one of its type. That would be the last word on it, since no scan reads
   * it again until it changes, and a disk or a share that gives it wrong for a moment has a good one look so. It stands only
   * where the file is of the same bytes and the same type again, as the verdict of a decoder does (`PipelineUtils.guarded`).
   * Otherwise the file cannot be read.
   */
  private def describeSurely(externalFolder: ExternalFolder, file: Found): AssetWithData =
    val described = describe(externalFolder, file)
    def looks(dataAsset: AssetWithData) = (dataAsset.asset.checksum, dataAsset.asset.assetType)
    if !app.service.library.isSupported(described.asset) && looks(describe(externalFolder, file)) != looks(described) then
      throw UnreadableFileException(IOException("The file reads as another one the second time"))
    described

  // Adds a described file to the scan's Import, for the pipeline
  private def offered(run: Run, file: Found, described: AssetWithData): Taken =
    try
      val importFile = app.service.imports.addFile(run.scan.importOfScan.persistedId, file.relPath, file.sizeBytes)
      val dataAsset = toImport(run.externalFolder, file, described, importFile.persistedId)
      dataAsset.origin.flatMap(_.external).foreach(inFlight.put(importFile.persistedId, _))
      Taken.Described(dataAsset, importFile.persistedId)
    // It was paused or removed since it was last asked, so its Import is not opened
    catch case _: ExternalFolderClosedException => Taken.Stop

  // Records a file that never gets to the pipeline as failed in the scan's Import, and what the memory keeps of it: `remember`
  // takes the External folder's ID, the file's path, size and modified time, as the writes of `ExternalFileDao` do. The file is
  // written before the Import, as the completion of another writes them (**Lock order** in `altitude/AGENTS.md`)
  private def unread(run: Run, file: Found, reason: String)(remember: (String, String, Long, Long) => Int): Taken =
    try
      run.scan.importOfScan: Unit
      txManager.withTransaction {
        remember(run.externalFolder.persistedId, file.relPath, file.sizeBytes, file.modifiedAt.toMillis): Unit
        run.scan.failUnread(file, reason)
      }
      Taken.Skipped
    catch case _: ExternalFolderClosedException => Taken.Stop

  // Whether the External folder is still to be scanned as the scan read it
  private def isAsScanned(run: Run): Boolean =
    txManager.asReadOnly {
      find(run.externalFolder.persistedId).exists {
        now => !now.isPaused && now.path == run.externalFolder.path && now.accountId == run.externalFolder.accountId
      }
    }

  // Whether the file is still the regular file the walk found, not a symbolic link
  private def isAsFound(file: Found): Boolean = DirectoryWalk.isUnchanged(file.path, file.sizeBytes, file.modifiedAt)

  /**
   * Records what became of a file of an External folder, called by the pipeline's last working stage once its import or drop has
   * committed (`cause` is why it was dropped). An imported one is its asset's original already ([[linkOriginal]]). A duplicate of
   * a completed asset is one until no asset has its content; a file that can never import is final until it changes; any other
   * failure is an attempt, parked at `Const.ExternalFolder.MAX_ATTEMPTS`. What is no fault of the file's leaves it as it was, for
   * a later scan to read with no attempt counted: the External folder was paused or removed, its owner can import no more, the
   * file changed or went, or the server is stopping.
   */
  def settled(origin: ImportOrigin, asset: Asset, cause: Option[Throwable]): Unit =
    // The file is in the pipeline until all of this is done
    try
      for
        file <- origin.external
        failure <- cause
      do settle(file, asset, failure)
    finally inFlight.remove(origin.importFileId): Unit

  private def settle(file: ImportOrigin.Source.External, asset: Asset, cause: Throwable): Unit =
    def read(state: ExternalFileState): Unit =
      fileDao.setState(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        state,
        Some(asset.checksum)): Unit

    txManager.withTransaction {
      cause match
        // Only a copy whose own import is complete stands for the file: one still in the pipeline may yet fail
        case _: DuplicateException =>
          if app.service.asset.getByChecksum(asset.checksum).exists(_.isPipelineProcessed) then read(ExternalFileState.Duplicate)
        case _: UnsupportedMediaTypeException | _: ImageException | _: VideoException => read(ExternalFileState.Final)
        case _: ExternalFolderClosedException | _: ImporterUnavailableException | _: FileChangedException |
            _: SceneEmbedderClosedException =>
          logger.debug(s"${logged(file.relPath)} of External folder [${file.externalFolderId}] is left for a later scan: $cause")
        case _ =>
          fileDao.failed(
            file.externalFolderId,
            file.relPath,
            file.sizeBytes,
            file.modifiedAt.toMillis,
            Const.ExternalFolder.MAX_ATTEMPTS): Unit
    }

  // -- The rules of a name and a path ------------------------------------------------------------------------------------------

  /**
   * The spec as stored, or a `ValidationException` naming every refused field. The name is read last, under the tree's turn and
   * its own (`FolderService.externalName`), which are held until the folder is written. So the caller holds no row yet (**Lock
   * order**), and the tree's turn, which imports and moves wait for, is not held while the directories are read.
   */
  private def validated(spec: ExternalFolderSpec, self: Option[ExternalFolder]): ExternalFolderSpec =
    val refused = ValidationException()

    val path = PathRules.accepted(spec.path)(pathProblem(_, OwnDirectories.of(app), directoriesInUse(self.flatMap(_.id))))
    path.left.foreach(error => refused.errors += F.PATH -> error)

    val name =
      if spec.name.trim.isEmpty then Left(Const.Msg.Err.VALUE_REQUIRED)
      else
        try Right(app.service.folder.externalName(spec.name, self.map(_.folderId)))
        catch
          case invalid: ValidationException => Left(invalid.message)
          case taken: DuplicateException => Left(taken.message.getOrElse(Const.Msg.Err.FOLDER_NAME_EXISTS))
    name.left.foreach(error => refused.errors += F.NAME -> error)

    refused.trigger()
    ExternalFolderSpec(name.toOption.get, path.toOption.get)

  /** What keeps the path from being an External folder's, if anything: the rules of any directory the app scans */
  private def pathProblem(path: Path, own: OwnDirectories, inUse: => List[PathRules.InUse]): Option[PathRules.PathProblem] =
    PathRules.unreadable(path).orElse(PathRules.overlap(path, own, inUse, realPaths))

  /**
   * The directories in use that an External folder's may not overlap: the Watch folders' of every Library, which may delete what
   * they import, and those of this one's External folders but `self`. Another Library may show the same directory. Each has the
   * reason an External folder is unavailable for when its directory comes to overlap it, where the kind's own is a Watch
   * folder's.
   */
  private def directoriesInUse(self: Option[String]): List[PathRules.InUse] =
    def forReason(reason: String)(inUse: PathRules.InUse) = inUse.copy(words = inUse.words.copy(reason = reason))

    val context = RequestContext.getRepository.persistedId
    app.service.watchFolder.directories().map(forReason(Const.ExternalFolder.PATH_OVERLAPS_WATCH_FOLDER)) :::
      inUse(placed => placed.repositoryId == context && !self.contains(placed.id))
        .map(forReason(Const.ExternalFolder.PATH_OVERLAPS_ANOTHER))
