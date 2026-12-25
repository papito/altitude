package altitude.core

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigParseOptions
import com.typesafe.config.ConfigResolveOptions
import com.typesafe.config.ConfigUtil
import com.typesafe.config.ConfigValueFactory
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import org.apache.commons.io.FilenameUtils
import org.apache.commons.io.FileUtils
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.DispatcherSelector
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContextExecutor
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

import altitude.core.actors.ImportStatusWsActor
import altitude.core.actors.ProgressWsActor
import altitude.core.dao.jdbc.PersonDao
import altitude.core.dao.jdbc.SystemMetadataDao
import altitude.core.models.Feature
import altitude.core.models.Report
import altitude.core.models.Repository
import altitude.core.service.AccountVersions
import altitude.core.service.AlbumService
import altitude.core.service.AssetEditService
import altitude.core.service.AssetService
import altitude.core.service.AuditService
import altitude.core.service.ContentSigner
import altitude.core.service.CurationService
import altitude.core.service.EditRenderService
import altitude.core.service.ExportService
import altitude.core.service.ExternalFolderService
import altitude.core.service.FaceDetectionService
import altitude.core.service.FaceRecognitionService
import altitude.core.service.FaceScanService
import altitude.core.service.FolderService
import altitude.core.service.GeocoderService
import altitude.core.service.ImportPipelineService
import altitude.core.service.ImportService
import altitude.core.service.LibraryService
import altitude.core.service.LocationService
import altitude.core.service.MetadataExtractionService
import altitude.core.service.MigrationService
import altitude.core.service.PasetoService
import altitude.core.service.PersonService
import altitude.core.service.ProgressService
import altitude.core.service.PurgePipelineService
import altitude.core.service.RefreshPipelineService
import altitude.core.service.RepositoryService
import altitude.core.service.SearchService
import altitude.core.service.SequenceService
import altitude.core.service.SettingsService
import altitude.core.service.ShortcutService
import altitude.core.service.StagingService
import altitude.core.service.StatsService
import altitude.core.service.SystemService
import altitude.core.service.UndoSigner
import altitude.core.service.UrlService
import altitude.core.service.UserMetadataService
import altitude.core.service.UserService
import altitude.core.service.VideoService
import altitude.core.service.WatchFolderService
import altitude.core.service.backup.BackupService
import altitude.core.service.filestore.FileStores
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.filestore.StorageState
import altitude.core.service.scan.RealPaths
import altitude.core.transactions.SqlExplainer
import altitude.core.transactions.TransactionManager
import altitude.core.util.DescribeEmbedder
import altitude.core.util.ImportParallelism
import altitude.core.util.ModelFiles
import altitude.core.util.OnnxDescribeEmbedder
import altitude.core.util.OnnxSceneEmbedder
import altitude.core.util.SceneEmbedder

/**
 * The embedder factories build the ONNX Runtime embedders by default; tests pass ones they can switch off, Object stores that no
 * config file has, and file stores that they can cut off from those. A test config accepts only `ALTITUDE_MODELS_DIR` and
 * `CONFIG_FORCE_` from the environment.
 */
class Altitude(
    loadedConfig: Config = if Environment.CURRENT == Environment.Name.TEST then Altitude.testConfig() else Altitude.loadConfig(),
    newSceneEmbedder: ModelFiles => SceneEmbedder = OnnxSceneEmbedder(_),
    newDescribeEmbedder: ModelFiles => DescribeEmbedder = OnnxDescribeEmbedder(_),
    objectStoresOf: Config => Map[String, ObjectStore] = ObjectStore.allOf,
    newFileStores: Altitude => FileStores = FileStores(_)):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  logger.debug(s"Environment is: ${Environment.CURRENT}")

  final val app: Altitude = this

  final val id: Int = scala.util.Random.nextInt(java.lang.Integer.MAX_VALUE)
  logger.debug(s"Initializing Altitude Server application. Instance ID [$id]")

  final val objectStores: Map[String, ObjectStore] = objectStoresOf(loadedConfig)
  objectStores.values.foreach {
    store =>
      val service = store.endpoint.getOrElse("AWS")
      logger.info(s"Object store [${store.name}]: bucket [${store.bucket}] at $service, region ${store.region}")
  }

  final def dataPath: String = Altitude.dataPathOf(app.config)

  // Without the Object stores' keys: the actor system is given the config, and logs it all under `pekko.log-config-on-start`
  final val config: Config = Altitude.withSqliteUrl(loadedConfig.withoutPath(Const.Conf.OBJECT_STORES))

  /**
   * Whether the first admin user exists: read from the system metadata at the start ([[setIsInitializedState]]), and set by Setup
   * once it commits. Volatile, since request threads read it.
   */
  @volatile var isInitialized = false

  final val schemaVersion: Int = Altitude.SCHEMA_VERSION

  final val dataSourceType: String = config.getString(Const.Conf.DB_ENGINE)
  logger.debug(s"Datasource type: $dataSourceType")

  // Before anything connects: an empty password is a start that was never given one, not one to try the database with
  Altitude.requirePostgresPassword(config)

  final val serverHost: String = Altitude.serverHostOf(config)
  final val serverPort: Int = Altitude.serverPortOf(config)

  /** Whether the session cookie is `Secure` (`server.secure_cookies`); off only for plain HTTP on a LAN or VPN address */
  final val secureCookies: Boolean = config.getBoolean(Const.Conf.SERVER_SECURE_COOKIES)

  private val sqlExplainer: Option[SqlExplainer] =
    Option.when(Environment.devSwitch(config, Const.Conf.DEV_SQL_EXPLAIN)) {
      val file = new File(Environment.ROOT_PATH, SqlExplainer.FILE_NAME)
      logger.info(s"The SQL explain log is on: each new query is explained once, into $file")
      new SqlExplainer(dataSourceType, file)
    }

  // Dev only. Read before the services, which start their queues as they are wired up.
  final val isPipelineRestartEnabled: Boolean = Environment.devSwitch(config, Const.Conf.DEV_RESTART_PIPELINE)
  if isPipelineRestartEnabled then logger.info("A pipeline queue whose stream fails restarts it after a backoff")

  // The transaction manager needs the Settings service before the database is migrated. It applies no Settings until the service
  // loads them after migration.
  final val settings: SettingsService = SettingsService(app)

  final val txManager: TransactionManager = TransactionManager(app.config, sqlExplainer, () => settings.serverIfLoaded)

  final val sqliteDir: Option[Path] = Option.when(dataSourceType == Const.DbEngineName.SQLITE) {
    Altitude.sqliteFileOf(config).getParent
  }

  // Ensured before the first transaction, which the migration below opens
  sqliteDir.foreach {
    dir =>
      logger.debug(s"Ensuring the SQLite database folder: $dir")
      FileUtils.forceMkdir(dir.toFile)

      // The check only warns, so a file system that will not tell its type does not fail the start
      try Altitude.sqliteDiskWarning(dir, Files.getFileStore(dir).`type`()).foreach(logger.warn(_))
      catch case NonFatal(e) => logger.debug(s"The file system of the SQLite database folder $dir is unknown", e)
  }

  object DAO {
    val systemMetadata: SystemMetadataDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.SystemMetadataDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.SystemMetadataDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val backup: dao.BackupDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.BackupDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.BackupDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val user: dao.UserDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.UserDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.UserDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val repository: dao.RepositoryDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.postgres.RepositoryDao(app.config)
      case Const.DbEngineName.SQLITE => new dao.jdbc.RepositoryDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val repositoryGrant: dao.RepositoryGrantDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.RepositoryGrantDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.RepositoryGrantDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val auditEvent: dao.AuditEventDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.AuditEventDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.AuditEventDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val asset: dao.AssetDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.postgres.AssetDao(app.config)
      case Const.DbEngineName.SQLITE => new dao.jdbc.AssetDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val assetEdit: dao.AssetEditDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.postgres.AssetEditDao(app.config)
      case Const.DbEngineName.SQLITE => new dao.sqlite.AssetEditDao(app.config)
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val folder: dao.FolderDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.FolderDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.FolderDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val album: dao.AlbumDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.AlbumDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.AlbumDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val location: dao.LocationDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.LocationDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.LocationDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val metadataField: dao.UserMetadataFieldDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.MetadataFieldDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.MetadataFieldDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val search: dao.SearchDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.postgres.SearchDao(app.config)
      case Const.DbEngineName.SQLITE => new dao.sqlite.SearchDao(app.config)
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val person: dao.PersonDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new PersonDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new PersonDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val face: dao.FaceDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.postgres.FaceDao(app.config)
      case Const.DbEngineName.SQLITE => new dao.sqlite.FaceDao(app.config)
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val stats: dao.StatDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.StatDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.StatDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val imports: dao.ImportDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.ImportDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.ImportDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val importFile: dao.ImportFileDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.ImportFileDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.ImportFileDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val watchFolder: dao.WatchFolderDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.WatchFolderDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.WatchFolderDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val watchFolderFile: dao.WatchFolderFileDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.WatchFolderFileDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.WatchFolderFileDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val externalFolder: dao.ExternalFolderDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.ExternalFolderDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.ExternalFolderDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val externalFile: dao.ExternalFileDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.ExternalFileDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.ExternalFileDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val externalHistory: dao.ExternalHistoryDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.ExternalHistoryDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.ExternalHistoryDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val setting: dao.SettingDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.SettingDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.SettingDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }

    val settingOverride: dao.SettingOverrideDao = dataSourceType match {
      case Const.DbEngineName.POSTGRES => new dao.jdbc.SettingOverrideDao(app.config) with dao.postgres.PostgresOverrides
      case Const.DbEngineName.SQLITE => new dao.jdbc.SettingOverrideDao(app.config) with dao.sqlite.SqliteOverrides
      case _ => throw IllegalArgumentException(s"Unknown datasource [$dataSourceType]")
    }
  }

  final val migrationService: MigrationService =
    MigrationService(app, app.txManager, currentVersion = schemaVersion, migrationsDir = s"/migrations/$dataSourceType")

  migrationService.migrate()

  settings.load()

  /**
   * The import's thread count and its reason: the Setting as saved at startup, or at 0 what the machine affords, within the
   * config's cap. Each thread holds its own YuNet detector; they share one ArcFace net.
   */
  final val importParallelismResolution: ImportParallelism.Resolution = ImportParallelism.resolve(
    settings.atStartup.server.importParallelism,
    Runtime.getRuntime.availableProcessors,
    // The machine's memory, or the container's limit in a container
    ManagementFactory.getOperatingSystemMXBean.asInstanceOf[com.sun.management.OperatingSystemMXBean].getTotalMemorySize,
    ImportParallelism.configuredCap(config)
  )
  final val importParallelism: Int = importParallelismResolution.value
  logger.info(s"Import parallelism: ${importParallelismResolution.summary}")

  final val models: ModelFiles = ModelFiles.ensure(config)

  // A render decodes a whole original in floats, so Edit renders get their own, smaller pool
  final val editRenderParallelism: Int = Math.max(1, Runtime.getRuntime.availableProcessors / 4)

  val actorSystem: ActorSystem[AltitudeActorSystem.Command] =
    // Overlay the shutdown phase timeouts here because the order of Altitude's and Pekko's `reference.conf` files is undefined.
    val overlay = ConfigFactory.parseString(s"""
      altitude.import-dispatcher {
        type = Dispatcher
        executor = "thread-pool-executor"
        thread-pool-executor.fixed-pool-size = $importParallelism
      }
      altitude.edit-render-dispatcher {
        type = Dispatcher
        executor = "thread-pool-executor"
        thread-pool-executor.fixed-pool-size = $editRenderParallelism
      }
      pekko.coordinated-shutdown.phases {
        service-requests-done.timeout = ${ServerShutdown.REQUESTS_PHASE_TIMEOUT.toSeconds} s
        service-stop.timeout = ${ServerShutdown.STOP_PHASE_TIMEOUT.toSeconds} s
      }
    """)
    ActorSystem[AltitudeActorSystem.Command](AltitudeActorSystem(), "altitude-actor-system", overlay.withFallback(config))

  /** Runs the import's stage work, so the stream actors on the shared default dispatcher only route */
  final val importDispatcher: ExecutionContextExecutor =
    actorSystem.dispatchers.lookup(DispatcherSelector.fromConfig("altitude.import-dispatcher"))

  final val editRenderDispatcher: ExecutionContextExecutor =
    actorSystem.dispatchers.lookup(DispatcherSelector.fromConfig("altitude.edit-render-dispatcher"))

  /** Share resolutions across scan features so a stalled path uses a single in-flight call. */
  final val realPaths: RealPaths = RealPaths()

  // SQLite planner statistics, refreshed hourly and at cleanup
  private val sqliteOptimizing: Option[Cancellable] = Option.when(dataSourceType == Const.DbEngineName.SQLITE) {
    actorSystem.scheduler.scheduleAtFixedRate(1.hour, 1.hour)(() => txManager.optimize())(actorSystem.executionContext)
  }

  private val dailyTasks: Cancellable =
    actorSystem.scheduler.scheduleAtFixedRate(1.day, 1.day)(() => runDailyTasks())(actorSystem.executionContext)

  // The folder a native jar's start unpacked its libraries into, touched daily so another build's start never prunes it while
  // this instance runs, on either engine (`NativeLibraries`). None where the start unpacked nothing.
  private val nativeLibrariesTouching: Option[Cancellable] = NativeLibraries.inUse.map {
    _ =>
      actorSystem.scheduler.scheduleAtFixedRate(NativeLibraries.TOUCH_EVERY, NativeLibraries.TOUCH_EVERY)(
        () => NativeLibraries.touchInUse())(actorSystem.executionContext)
  }

  final val sceneEmbedder: SceneEmbedder = newSceneEmbedder(models)
  // Before the services, so that a Scene model that does not open fails the start and never an import
  sceneEmbedder.open()

  /** The first description opens the text tower, so an import never loads it */
  final val describeEmbedder: DescribeEmbedder = newDescribeEmbedder(models)

  object service {
    val system: SystemService = SystemService(app)
    private val signingKey = system.loadOrCreateSigningKey()
    val contentSigner: ContentSigner = ContentSigner(signingKey)
    val undoSigner: UndoSigner = UndoSigner(signingKey)
    val paseto: PasetoService = PasetoService(app)
    val accountVersions: AccountVersions = AccountVersions.processWide
    val user: UserService = UserService(app)
    val shortcuts: ShortcutService = ShortcutService(app)
    val repository: RepositoryService = RepositoryService(app)
    val audit: AuditService = AuditService(app)
    val metadataExtractor: MetadataExtractionService = MetadataExtractionService()
    val staging: StagingService = StagingService(app)
    val metadata: UserMetadataService = UserMetadataService(app)
    val library: LibraryService = LibraryService(app)
    val search: SearchService = SearchService(app)
    val asset: AssetService = AssetService(app)
    val assetEdit: AssetEditService = AssetEditService(app)
    val editRender: EditRenderService = EditRenderService(app)
    val folder: FolderService = FolderService(app)
    val album: AlbumService = AlbumService(app)
    val location: LocationService = LocationService(app)
    val stats: StatsService = StatsService(app)
    val sequence: SequenceService = SequenceService(app, Const.Sequence.UNDATED_CANDIDATES)
    val curation: CurationService = CurationService(app)
    val person: PersonService = PersonService(app)
    val faceDetection: FaceDetectionService = FaceDetectionService(app)
    val faceRecognition: FaceRecognitionService = FaceRecognitionService(app)
    val progress: ProgressService = ProgressService(actorSystem)
    val faceScan: FaceScanService = FaceScanService(app)
    val imports: ImportService = ImportService(app)
    val watchFolder: WatchFolderService = WatchFolderService(app)
    val externalFolder: ExternalFolderService = ExternalFolderService(app)
    val exports: ExportService = ExportService(app)
    val importPipeline: ImportPipelineService = ImportPipelineService(app)
    val refreshPipeline: RefreshPipelineService = RefreshPipelineService(app)
    val purgePipeline: PurgePipelineService = PurgePipelineService(app)
    val backup: BackupService = BackupService(app)
    val urlService: UrlService = UrlService()
    val geocoder: GeocoderService = GeocoderService(() => settings.server)
    val video: VideoService = VideoService(() => settings.library)

    val fileStores: FileStores = newFileStores(app)

    /** The store of the context's Library; a `StorageException` when its Storage names none */
    def fileStore: FileStoreService = fileStores.of(RequestContext.getRepository)
  }

  // Sizes the queue buffers and the purge's concurrent deletes, not an import's concurrency (`importParallelism`). Must be set
  // before the first use of `service`, whose pipelines read it.
  val parallelism: Int = Runtime.getRuntime.availableProcessors()

  // An account's import status and progress sockets close when its versions change, so its feeds end when it is deactivated,
  // deleted or revoked
  service.accountVersions.onChange {
    (accountId, change) =>
      actorSystem ! ImportStatusWsActor.CloseAllFor(accountId, change)
      actorSystem ! ProgressWsActor.CloseAllFor(accountId, change)
  }

  // Opening or closing an Import invalidates its Watch folder's counts.
  service.imports.onChange {
    (repositoryId, anImport) =>
      actorSystem ! ImportStatusWsActor.ImportChanged(repositoryId, anImport)
      actorSystem ! ProgressWsActor.Reported(Report.of(repositoryId, anImport))
      if anImport.watchFolderId.isDefined && (anImport.total == 0 || !anImport.isInProgress) then
        actorSystem ! ImportStatusWsActor.WatchFoldersChanged(repositoryId)
  }
  service.watchFolder.onChange(repositoryId => actorSystem ! ImportStatusWsActor.WatchFoldersChanged(repositoryId))
  service.progress.onReport(report => actorSystem ! ProgressWsActor.Reported(report))

  // A listener for each, as one that fails keeps none of the others from running
  List[String => Unit](
    service.library.requeuePurgePending(_),
    service.editRender.requeuePendingRenders(_),
    service.watchFolder.scanLibrary(_),
    service.externalFolder.scanLibrary(_),
    service.faceScan.start(_)
  ).foreach {
    resume => service.fileStores.onChange((libraryId, state) => if state == StorageState.Reachable then resume(libraryId))
  }
  service.fileStores.onChange((libraryId, state) => actorSystem ! ProgressWsActor.FilesChanged(libraryId, state))

  settings.onFeatures((libraryId, changed) => if changed.contains(Feature.People) then service.faceScan.start(libraryId))
  // On the thread of the save, so that its answer comes once Triage is empty
  settings.onFeatures {
    (libraryId, changed) =>
      if changed.contains(Feature.Triage) then service.library.inRepository(libraryId)(_ => service.library.endTriage(): Unit)
  }

  service.staging.clear()

  def setIsInitializedState(): Unit =
    this.isInitialized = service.system.readMetadata.isInitialized

  /**
   * What the scheduler runs once a day. The Import history is pruned before the sweep of spent folders, which keeps paths only in
   * the Imports that are left. Each task logs its failures: one thrown would keep the next from running and end the schedule.
   */
  def runDailyTasks(): Unit =
    service.imports.pruneOrLog()
    service.externalFolder.pruneHistory()
    service.library.deleteSpentFolders()
    service.externalFolder.endRecoveryWindows()
    service.library.requeuePurgePending()
    service.library.endTriageWhereOff()
    service.faceScan.startAll()

  def cleanup(): Unit =
    logger.info("Cleaning up: draining the queues, then closing the embedders and the database")
    // First, so that no drain waits for an Object store to come back, and none that does fills a queue again
    service.fileStores.stopChecks()
    // Before the purge queue drains, as a running backup holds it
    service.backup.stop()
    service.externalFolder.stop()
    service.watchFolder.stop()
    val others = List(() => service.refreshPipeline.shutdown(), () => service.faceScan.shutdown())
      .map(shutdown => Thread.ofVirtual().start(() => shutdown()))
    service.importPipeline.shutdown()
    others.foreach(_.join())
    service.purgePipeline.shutdown()
    // A render cut off, or not yet queued, is queued again at the next startup
    service.editRender.shutdown()
    service.fileStores.close()
    // A timed-out drain may leave an embedding under way. Closing waits for it and rejects subsequent work.
    sceneEmbedder.close()
    // Waits for a description being embedded; one that arrives later is refused
    describeEmbedder.close()

    sqliteOptimizing.foreach(_.cancel())
    nativeLibrariesTouching.foreach(_.cancel())
    dailyTasks.cancel(): Unit
    txManager.optimize()
    txManager.shutdown()
    sqlExplainer.foreach(_.close())
    logger.info("Cleaned up")

  /**
   * Every Library `RepositoryService.getById` has found. The running server drops none, as nothing changes a Library once it is
   * created: a change that edits or deletes one must drop it here.
   */
  var repositoriesById: Map[String, Repository] = Map[String, Repository]()

  def clearState(): Unit =
    repositoriesById = Map.empty

  logger.debug("Altitude Server instance initialized")

object Altitude:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** The version of the schema that `all.sql` creates */
  val SCHEMA_VERSION = 2

  private val SQLITE_URL_PREFIX = "jdbc:sqlite:"

  private val MUST_EXIST = ConfigParseOptions.defaults.setAllowMissing(false)

  /**
   * An explicitly configured file must exist. When no file was selected explicitly, a missing default file leaves the defaults in
   * effect.
   */
  def configFile(environment: String, variables: Map[String, String], rootPath: String): Option[File] =
    def inRoot(name: String): File = Path.of(rootPath).resolve(name).toFile

    environment match {
      case Environment.Name.DEV => Some(inRoot("application-dev.conf")).filter(_.isFile)
      case Environment.Name.PROD =>
        variables.get(Environment.Variable.CONFIG).filter(_.nonEmpty) match {
          case Some(named) =>
            val file = inRoot(named)
            if !file.isFile then
              throw IllegalStateException(s"${Environment.Variable.CONFIG} names a config file that does not exist: $file")
            Some(file)
          case None => Some(inRoot("application.conf")).filter(_.isFile)
        }
      case other => throw IllegalArgumentException(s"The $other environment reads no config file")
    }

  /**
   * Resolve substitutions against the layered config and the supplied variables. An explicitly empty variable still overrides the
   * file, and `clearDb` supplies no variables so it clears the directory from the dev config.
   */
  def loadConfig(
      environment: String = Environment.CURRENT,
      variables: Map[String, String] = Environment.variables,
      rootPath: String = Environment.ROOT_PATH): Config =
    val file = configFile(environment, variables, rootPath)
    file match {
      case Some(found) => logger.info(s"Config file: $found")
      case None => logger.info(s"No config file in $rootPath: the defaults and the environment variables apply")
    }

    val ofVariablesAlone = ConfigResolveOptions.defaults.setUseSystemEnvironment(false)
    // Keys of the root, not paths: a variable's name is taken as it is
    val variablesConfig = ConfigValueFactory.fromMap(variables.asJava, "the ALTITUDE_ environment variables").toConfig

    // Only the keys whose variable is set. Layered unresolved, a key with no variable would still put an empty object on its
    // path, and so hide a leftover number at `import.parallelism` in the file from `ImportParallelism.configuredCap`.
    val fromVariables = ConfigFactory
      .parseResources(classOf[Altitude].getClassLoader, "environment.conf", MUST_EXIST)
      .resolveWith(variablesConfig, ofVariablesAlone)
      .entrySet
      .asScala
      .foldLeft(ConfigFactory.empty)((config, entry) => config.withValue(entry.getKey, entry.getValue))

    val layered = fromVariables
      .withFallback(file.fold(ConfigFactory.empty)(parseConfigFile))
      .withFallback(ConfigFactory.defaultReference())

    // The variables are the last fallback while the file's substitutions resolve, then leave the config: they are no keys of it
    val withVariables = layered.withFallback(variablesConfig)
    // An unset variable of an Object store is left for `ObjectStore.allOf` to refuse, which names the key. `clearDb` reads none.
    val lenient = withVariables.resolve(ofVariablesAlone.setAllowUnresolved(true))
    val resolved =
      if lenient.withoutPath(Const.Conf.OBJECT_STORES).isResolved then lenient else withVariables.resolve(ofVariablesAlone)
    variables.keys.foldLeft(resolved)((config, name) => config.withoutPath(ConfigUtil.joinPath(name)))

  /** The library's own error can quote the text around it, such as a secret key whose `=` was forgotten: only the line is told. */
  private def parseConfigFile(file: File): Config =
    try ConfigFactory.parseFile(file, MUST_EXIST)
    catch
      case e: ConfigException.Parse =>
        throw ConfigException.Parse(
          e.origin,
          "The config file has a mistake at or just before this line. Check for a missing =, a bracket or quote that is not closed, " +
            "and a value with special characters that is not in double quotes"
        )

  /** Reject a blank path because resolving it would make the working directory itself the Data directory, including for `clearDb`. */
  def dataPathOf(config: Config, rootPath: String = Environment.ROOT_PATH): String =
    val dir = config.getString(Const.Conf.FS_DATA_DIR)
    if dir.isBlank then
      throw IllegalStateException(
        s"${Const.Conf.FS_DATA_DIR} is empty: set the ALTITUDE_DATA_DIR environment variable, or ${Const.Conf.FS_DATA_DIR} in " +
          "the config file, to the folder that holds the data, or leave it unset for the default")
    FilenameUtils.concat(rootPath, dir)

  /** The config with the URL of the SQLite file, which is under the test directory in tests, else under the Data directory */
  def withSqliteUrl(config: Config): Config =
    val dir =
      if Environment.CURRENT == Environment.Name.TEST then config.getString(Const.Conf.TEST_DIR) else dataPathOf(config)
    withSqliteFile(config, Path.of(dir, config.getString(Const.Conf.REL_SQLITE_DB_PATH)))

  def withSqliteFile(config: Config, file: Path): Config =
    config.withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(s"$SQLITE_URL_PREFIX$file"))

  /** The SQLite file of a config that has its URL ([[withSqliteUrl]]) */
  def sqliteFileOf(config: Config): Path =
    Path.of(config.getString(Const.Conf.SQLITE_URL).stripPrefix(SQLITE_URL_PREFIX)).toAbsolutePath

  /** Report the config key and environment variable because the PostgreSQL driver names neither. */
  def requirePostgresPassword(config: Config): Unit =
    val onPostgres = config.getString(Const.Conf.DB_ENGINE) == Const.DbEngineName.POSTGRES
    if onPostgres && config.getString(Const.Conf.POSTGRES_PASSWORD).isEmpty then
      throw IllegalStateException(
        s"${Const.Conf.DB_ENGINE} is ${Const.DbEngineName.POSTGRES} and the database password is empty: set the " +
          s"ALTITUDE_DB_POSTGRES_PASSWORD environment variable, or ${Const.Conf.POSTGRES_PASSWORD} in the config file")

  /**
   * Reject a blank host because the JDK treats it as loopback. A container could then pass its own health check while refusing
   * external connections.
   */
  def serverHostOf(config: Config): String =
    val host = config.getString(Const.Conf.SERVER_HOST)
    if host.isBlank then
      throw IllegalStateException(
        s"${Const.Conf.SERVER_HOST} is empty: set the ALTITUDE_HOST environment variable, or ${Const.Conf.SERVER_HOST} in the " +
          "config file, to the address to listen on (0.0.0.0 for every network interface), or leave it unset for localhost")
    host

  /** Require a port from 0 to 65535 before opening any resources; 0 binds any free port. */
  def serverPortOf(config: Config): Int =
    // As text, so a fraction is refused, where `getInt` would drop what follows the point
    val value = config.getString(Const.Conf.SERVER_PORT)
    value.toIntOption.filter(port => port >= 0 && port <= 65535).getOrElse {
      throw IllegalStateException(
        s"""${Const.Conf.SERVER_PORT} is "$value", which is no port number: set """ +
          s"the ALTITUDE_PORT environment variable, or ${Const.Conf.SERVER_PORT} in the config file, to a whole number from 0 " +
          "(any free port) to 65535")
    }

  // Include `fakeowner` for possible Docker Desktop VirtioFS host mounts. Match FUSE file system types by prefix so variants are
  // covered too.
  private val NON_LOCAL_FILE_STORES = Set("nfs", "nfs4", "cifs", "smb3", "9p", "virtiofs", "fakeowner")

  /** Warn on shared and FUSE mounts because SQLite WAL relies on local shared-memory and locking semantics. */
  def sqliteDiskWarning(dir: Path, fileStoreType: String): Option[String] =
    // The root locale: under a Turkish one, CIFS would not lowercase to cifs
    val kind = fileStoreType.toLowerCase(Locale.ROOT)
    Option.when(NON_LOCAL_FILE_STORES.contains(kind) || kind.startsWith("fuse")) {
      s"The SQLite database folder $dir is on a file system of type $fileStoreType, which is not a local disk's own: a " +
        "network share, a host folder shared into a container, or a mount through FUSE. SQLite's write-ahead log needs a " +
        "local disk's own file system, and the database can be corrupted there. Keep the folder on a local disk or in a " +
        "named volume, or use PostgreSQL."
    }

  def testConfig(dbEngineOverride: Option[String] = None): Config =
    val relativeTestDir = ConfigFactory.defaultReference().getString(Const.Conf.TEST_DIR)
    val fsDataDirName = ConfigFactory.defaultReference().getString(Const.Conf.FS_DATA_DIR)
    val relativeFsDataDir = FilenameUtils.concat(relativeTestDir, fsDataDirName)

    val config = ConfigFactory
      .systemEnvironmentOverrides()
      .withFallback(ConfigFactory.defaultReference())
      .withValue(Const.Conf.FS_DATA_DIR, ConfigValueFactory.fromAnyRef(relativeFsDataDir))
      .withValue(Const.Conf.POSTGRES_URL, ConfigValueFactory.fromAnyRef("jdbc:postgresql://localhost:5433/altitude-test"))
      .withValue(Const.Conf.POSTGRES_USER, ConfigValueFactory.fromAnyRef("altitude-test"))
      .withValue(Const.Conf.POSTGRES_PASSWORD, ConfigValueFactory.fromAnyRef("testdba"))
    dbEngineOverride.fold(config)(engine => config.withValue(Const.Conf.DB_ENGINE, ConfigValueFactory.fromAnyRef(engine)))
