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
import altitude.core.dao.Daos
import altitude.core.dao.SqlDebugDao
import altitude.core.models.Feature
import altitude.core.models.Report
import altitude.core.pipeline.RenderPool
import altitude.core.pipeline.flows.ChangeVersionFlow
import altitude.core.service.AccountChanges
import altitude.core.service.AlbumService
import altitude.core.service.AssetService
import altitude.core.service.AuditService
import altitude.core.service.ContentSigner
import altitude.core.service.CurationService
import altitude.core.service.CustomFieldService
import altitude.core.service.CustomFieldValueService
import altitude.core.service.EditFileService
import altitude.core.service.ExportService
import altitude.core.service.ExternalAssetService
import altitude.core.service.ExternalFolderService
import altitude.core.service.FaceDetectionService
import altitude.core.service.FaceRecognitionService
import altitude.core.service.FaceScanService
import altitude.core.service.FieldValueIndex
import altitude.core.service.FolderService
import altitude.core.service.GeocoderService
import altitude.core.service.ImportPipelineService
import altitude.core.service.ImportService
import altitude.core.service.IntakeService
import altitude.core.service.LibraryCache
import altitude.core.service.LibraryHistoryService
import altitude.core.service.LibraryRemovalService
import altitude.core.service.LibrarySearchService
import altitude.core.service.LibraryService
import altitude.core.service.LiveAssets
import altitude.core.service.LocationService
import altitude.core.service.MetadataExtractionService
import altitude.core.service.NearDuplicateCheckService
import altitude.core.service.NearDuplicateService
import altitude.core.service.PersonService
import altitude.core.service.PreviewService
import altitude.core.service.ProgressService
import altitude.core.service.PurgePipelineService
import altitude.core.service.PurgeService
import altitude.core.service.RefreshPipelineService
import altitude.core.service.RepositoryService
import altitude.core.service.SearchService
import altitude.core.service.SequenceService
import altitude.core.service.SettingsService
import altitude.core.service.ShortcutService
import altitude.core.service.SqlDebugService
import altitude.core.service.StackService
import altitude.core.service.StagingService
import altitude.core.service.StatsService
import altitude.core.service.SystemService
import altitude.core.service.TriageService
import altitude.core.service.UndoService
import altitude.core.service.UndoSigner
import altitude.core.service.UrlService
import altitude.core.service.UserService
import altitude.core.service.VersionPipelineService
import altitude.core.service.VersionService
import altitude.core.service.VideoService
import altitude.core.service.WatchFolderService
import altitude.core.service.backup.BackupService
import altitude.core.service.filestore.FileStores
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.filestore.StorageState
import altitude.core.service.migration.Migrations
import altitude.core.service.migration.MigrationService
import altitude.core.service.scan.RealPaths
import altitude.core.transactions.SqlExplainer
import altitude.core.transactions.TransactionManager
import altitude.core.util.DescribeEmbedder
import altitude.core.util.ImportParallelism
import altitude.core.util.ModelFiles
import altitude.core.util.NoSceneEmbedder
import altitude.core.util.OnnxDescribeEmbedder
import altitude.core.util.OnnxSceneEmbedder
import altitude.core.util.SceneEmbedder

class Altitude(
    final val config: Config,
    final val objectStores: Map[String, ObjectStore],
    newSceneEmbedder: ModelFiles => SceneEmbedder = OnnxSceneEmbedder(_),
    newDescribeEmbedder: ModelFiles => DescribeEmbedder = OnnxDescribeEmbedder(_),
    newFileStores: Altitude => FileStores = FileStores(_),
    newMigrationService: (Config, TransactionManager) => MigrationService = MigrationService(_, _)):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  logger.debug(s"Environment is: ${Environment.CURRENT}")

  final val app: Altitude = this

  final val id: Int = scala.util.Random.nextInt(java.lang.Integer.MAX_VALUE)
  logger.debug(s"Initializing Altitude Server application. Instance ID [$id]")

  objectStores.values.foreach {
    store =>
      val service = store.endpoint.getOrElse("AWS")
      logger.info(s"Object store [${store.name}]: bucket [${store.bucket}] at $service, region ${store.region}")
  }

  final def dataPath: String = Altitude.dataPathOf(app.config)

  @volatile var isInitialized = false

  final val schemaVersion: Int = Altitude.SCHEMA_VERSION

  final val dataSourceType: String = config.getString(Const.Conf.DB_ENGINE)
  logger.debug(s"Datasource type: $dataSourceType")

  final val secureCookies: Boolean = config.getBoolean(Const.Conf.SERVER_SECURE_COOKIES)

  @volatile var isImportEnabled: Boolean = config.getBoolean(Const.Conf.IMPORT_ENABLED)
  if !isImportEnabled then
    logger.info(s"Import is off (${Const.Conf.IMPORT_ENABLED}): there are no uploads, and no folder on this server is scanned")

  private val sqlExplainer: Option[SqlExplainer] =
    Option.when(Environment.devSwitch(config, Const.Conf.DEV_SQL_EXPLAIN)) {
      logger.info(
        s"The SQL explain log is on: each new query is explained once and its plan is saved in the table ${SqlDebugDao.TABLE}")
      SqlExplainer(dataSourceType)
    }

  final val isPipelineRestartEnabled: Boolean = Environment.devSwitch(config, Const.Conf.DEV_RESTART_PIPELINE)
  if isPipelineRestartEnabled then logger.info("A pipeline queue whose stream fails restarts it after a backoff")

  final val settings: SettingsService = SettingsService(app)

  final val txManager: TransactionManager = TransactionManager(app.config, sqlExplainer, () => settings.serverIfLoaded)

  final val sqliteDir: Option[Path] = Option.when(dataSourceType == Const.DbEngineName.SQLITE) {
    Altitude.sqliteFileOf(config).getParent
  }

  final val DAO: Daos = Daos(config)

  final val migrationService: MigrationService = newMigrationService(app.config, app.txManager)

  migrationService.ensureSchema()

  settings.load()

  final val importParallelismResolution: ImportParallelism.Resolution = ImportParallelism.resolve(
    settings.atStartup.server.importParallelism,
    Runtime.getRuntime.availableProcessors,
    ManagementFactory.getOperatingSystemMXBean.asInstanceOf[com.sun.management.OperatingSystemMXBean].getTotalMemorySize,
    ImportParallelism.configuredCap(config)
  )
  final val importParallelism: Int = importParallelismResolution.value
  logger.info(s"Import parallelism: ${importParallelismResolution.summary}")

  final val models: ModelFiles = ModelFiles.ensure(config)

  final val renderParallelism: Int = Math.max(1, Runtime.getRuntime.availableProcessors / 4)

  val actorSystem: ActorSystem[AltitudeActorSystem.Command] =
    val dispatchers = ConfigFactory.parseString(s"""
      altitude.import-dispatcher {
        type = Dispatcher
        executor = "thread-pool-executor"
        thread-pool-executor.fixed-pool-size = $importParallelism
      }
      altitude.render-dispatcher {
        type = Dispatcher
        executor = "thread-pool-executor"
        thread-pool-executor.fixed-pool-size = $renderParallelism
      }
    """)
    ActorSystem[AltitudeActorSystem.Command](
      AltitudeActorSystem(),
      "altitude-actor-system",
      dispatchers.withFallback(ServerShutdown.withPhaseTimeouts(config)))

  final val importDispatcher: ExecutionContextExecutor =
    actorSystem.dispatchers.lookup(DispatcherSelector.fromConfig("altitude.import-dispatcher"))

  final val renderPool: RenderPool = RenderPool(
    actorSystem,
    actorSystem.dispatchers.lookup(DispatcherSelector.fromConfig("altitude.render-dispatcher")),
    renderParallelism,
    shutdownTimeout = () => settings.server.pipelineShutdownTimeout.seconds,
    restartOnFailure = isPipelineRestartEnabled
  )

  final val realPaths: RealPaths = RealPaths()

  private val sqliteOptimizing: Option[Cancellable] = Option.when(dataSourceType == Const.DbEngineName.SQLITE) {
    actorSystem.scheduler.scheduleAtFixedRate(1.hour, 1.hour)(() => txManager.optimize())(actorSystem.executionContext)
  }

  private val dailyTasks: Cancellable =
    actorSystem.scheduler.scheduleAtFixedRate(1.day, 1.day)(() => runDailyTasks())(actorSystem.executionContext)

  private val nativeLibrariesTouching: Option[Cancellable] = NativeLibraries.inUse.map {
    _ =>
      actorSystem.scheduler.scheduleAtFixedRate(NativeLibraries.TOUCH_EVERY, NativeLibraries.TOUCH_EVERY)(
        () => NativeLibraries.touchInUse())(actorSystem.executionContext)
  }

  final val sceneEmbedder: SceneEmbedder = if isImportEnabled then newSceneEmbedder(models) else NoSceneEmbedder

  final val describeEmbedder: DescribeEmbedder = newDescribeEmbedder(models)

  object service {
    val system: SystemService = SystemService(app)
    private val signingKey = system.loadOrCreateSigningKey()
    val contentSigner: ContentSigner = ContentSigner(signingKey)
    val undoSigner: UndoSigner = UndoSigner(signingKey)
    val accountChanges: AccountChanges = AccountChanges.processWide
    val user: UserService = UserService(app)
    val shortcuts: ShortcutService = ShortcutService(app)
    val repository: RepositoryService = RepositoryService(app)
    val audit: AuditService = AuditService(app)
    val metadataExtractor: MetadataExtractionService = MetadataExtractionService()
    val staging: StagingService = StagingService(app)
    val search: SearchService = SearchService(app)
    val asset: AssetService = AssetService(app)
    val folder: FolderService = FolderService(app)
    val libraryHistory: LibraryHistoryService =
      LibraryHistoryService(
        txManager,
        settings,
        DAO.libraryHistory,
        DAO.externalHistory,
        DAO.asset,
        DAO.customField,
        repository,
        folder)
    val album: AlbumService = AlbumService(app)
    val location: LocationService = LocationService(app)
    val stats: StatsService = StatsService(app)
    val sequence: SequenceService = SequenceService(app, Const.Sequence.UNDATED_CANDIDATES)
    val stack: StackService = StackService(app)
    val curation: CurationService = CurationService(app)
    val person: PersonService = PersonService(app)
    val faceDetection: FaceDetectionService = FaceDetectionService(app)
    val faceRecognition: FaceRecognitionService = FaceRecognitionService(app)
    val progress: ProgressService = ProgressService(actorSystem)
    val faceScan: FaceScanService = FaceScanService(app)
    val imports: ImportService = ImportService(app)
    val watchFolder: WatchFolderService = WatchFolderService(app)
    val externalFolder: ExternalFolderService = ExternalFolderService(app)
    val editFile: EditFileService = EditFileService(asset, renderParallelism)
    val exports: ExportService = ExportService(app)
    val importPipeline: ImportPipelineService = ImportPipelineService(app)
    val refreshPipeline: RefreshPipelineService = RefreshPipelineService(app)
    val versionPipeline: VersionPipelineService = VersionPipelineService(ChangeVersionFlow(app))(using actorSystem)
    val purgePipeline: PurgePipelineService = PurgePipelineService(app)
    val backup: BackupService = BackupService(app)
    val urlService: UrlService = UrlService()
    val geocoder: GeocoderService = GeocoderService(() => settings.server)
    val video: VideoService = VideoService(() => settings.library)

    val fileStores: FileStores = newFileStores(app)

    val nearDuplicateCheck: NearDuplicateCheckService =
      NearDuplicateCheckService(
        txManager,
        settings,
        DAO.asset,
        DAO.nearDuplicate,
        repository,
        asset,
        fileStores,
        progress,
        () => isImportEnabled)

    val liveAssets: LiveAssets =
      LiveAssets(txManager, DAO.asset, DAO.assetVersion, DAO.externalFile, asset, stats, person, album, location)
    val fieldValueIndex: FieldValueIndex = FieldValueIndex(txManager, DAO.customFieldValue)
    val customField: CustomFieldService =
      CustomFieldService(txManager, DAO.asset, DAO.customField, DAO.customFieldValue, search, fieldValueIndex, libraryHistory)
    val librarySearch: LibrarySearchService = LibrarySearchService(txManager, dataSourceType, search, folder, asset, stack)
    val customFieldValue: CustomFieldValueService =
      CustomFieldValueService(
        txManager,
        DAO.asset,
        asset,
        customField,
        DAO.customField,
        DAO.customFieldValue,
        search,
        librarySearch,
        fieldValueIndex,
        libraryHistory)
    val library: LibraryService = LibraryService(txManager, DAO.asset, liveAssets, librarySearch, folder, asset, libraryHistory)
    val triage: TriageService =
      TriageService(
        txManager,
        settings,
        DAO.asset,
        search,
        librarySearch,
        asset,
        sequence,
        folder,
        location,
        stats,
        repository,
        libraryHistory)
    val nearDuplicate: NearDuplicateService =
      NearDuplicateService(
        txManager,
        settings,
        DAO.asset,
        DAO.nearDuplicate,
        asset,
        folder,
        stats,
        album,
        location,
        customFieldValue,
        library,
        sequence,
        triage,
        libraryHistory)
    val undo: UndoService =
      UndoService(library, folder, album, location, triage, customFieldValue, stack, curation, nearDuplicate, libraryHistory)
    val purge: PurgeService = PurgeService(
      txManager,
      DAO.asset,
      DAO.externalFile,
      librarySearch,
      asset,
      stats,
      person,
      purgePipeline,
      fileStores,
      backup,
      repository,
      libraryHistory)
    val externalAsset: ExternalAssetService = ExternalAssetService(
      txManager,
      DAO.asset,
      DAO.externalFile,
      liveAssets,
      externalFolder,
      folder,
      asset,
      search,
      stats,
      faceRecognition,
      faceScan)
    val intake: IntakeService = IntakeService(
      txManager,
      DAO.asset,
      DAO.assetVersion,
      metadataExtractor,
      user,
      asset,
      search,
      folder,
      sequence,
      stats,
      imports,
      externalFolder,
      faceScan,
      nearDuplicateCheck,
      triage
    )
    val version: VersionService = VersionService(
      txManager,
      settings,
      DAO.asset,
      DAO.assetVersion,
      repository,
      user,
      folder,
      asset,
      intake,
      staging,
      search,
      stats,
      person,
      faceRecognition,
      faceScan,
      nearDuplicateCheck,
      editFile,
      libraryHistory,
      fileStores,
      purgePipeline,
      versionPipeline
    )
    val libraryRemoval: LibraryRemovalService =
      LibraryRemovalService(txManager, DAO.repository, DAO.asset, DAO.watchFolder, fileStores, purgePipeline, actorSystem)
    val sqlDebug: SqlDebugService = SqlDebugService(txManager, DAO.sqlDebug, sqlExplainer)
    val preview: PreviewService =
      PreviewService(txManager, DAO.asset, asset, version, progress, repository, fileStores, renderPool)

    def fileStore: FileStoreService = fileStores.of(RequestContext.getRepository)
  }

  val parallelism: Int = Runtime.getRuntime.availableProcessors()

  service.accountChanges.onChange {
    (accountId, change) =>
      actorSystem ! ImportStatusWsActor.CloseAllFor(accountId, change)
      actorSystem ! ProgressWsActor.CloseAllFor(accountId, change)
  }

  service.imports.onChange {
    (repositoryId, anImport) =>
      actorSystem ! ImportStatusWsActor.ImportChanged(repositoryId, anImport)
      actorSystem ! ProgressWsActor.Reported(Report.of(repositoryId, anImport))
      if anImport.watchFolderId.isDefined && (anImport.total == 0 || !anImport.isInProgress) then
        actorSystem ! ImportStatusWsActor.WatchFoldersChanged(repositoryId)
  }
  service.watchFolder.onChange(repositoryId => actorSystem ! ImportStatusWsActor.WatchFoldersChanged(repositoryId))
  service.progress.onReport(report => actorSystem ! ProgressWsActor.Reported(report))

  List[String => Unit](
    service.purge.requeuePurgePending(_),
    service.version.startDeletingUnusedFiles(_),
    service.watchFolder.scanLibrary(_),
    service.externalFolder.scanLibrary(_),
    service.faceScan.start(_),
    service.nearDuplicateCheck.start(_)
  ).foreach {
    resume => service.fileStores.onChange((libraryId, state) => if state == StorageState.Reachable then resume(libraryId))
  }
  service.fileStores.onChange((libraryId, state) => actorSystem ! ProgressWsActor.FilesChanged(libraryId, state))

  settings.onFeatures((libraryId, changed) => if changed.contains(Feature.People) then service.faceScan.start(libraryId))
  settings.onFeatures {
    (libraryId, changed) =>
      if changed.contains(Feature.Triage) then
        service.nearDuplicateCheck.start(libraryId)
        service.repository.inRepository(libraryId)(_ => service.triage.endTriage(): Unit)
  }

  service.staging.clear()

  private val undoExpiring: Cancellable =
    actorSystem.scheduler.scheduleAtFixedRate(1.minute, 1.minute)(() => service.undo.dropExpired())(actorSystem.executionContext)

  if !isImportEnabled then
    service.watchFolder.stop()
    service.externalFolder.stop()

  def setIsInitializedState(): Unit =
    this.isInitialized = service.system.readMetadata.isInitialized

  def runDailyTasks(): Unit =
    service.imports.pruneOrLog()
    service.externalFolder.pruneHistory()
    service.libraryHistory.prune()
    service.folder.deleteSpentFolders()
    service.externalFolder.endRecoveryWindows()
    service.purge.requeuePurgePending()
    service.version.deleteUnusedFiles()
    service.triage.endTriageWhereOff()
    service.faceScan.startAll()
    service.nearDuplicateCheck.startAll()

  def cleanup(): Unit =
    logger.info("Cleaning up: draining the queues, then closing the embedders and the database")
    service.fileStores.stopChecks()
    service.backup.stop()
    service.libraryRemoval.shutdown()
    service.externalFolder.stop()
    service.watchFolder.stop()
    val others =
      List(
        () => service.refreshPipeline.shutdown(),
        () => service.version.shutdown(),
        () => service.faceScan.shutdown(),
        () => service.nearDuplicateCheck.shutdown())
        .map(shutdown => Thread.ofVirtual().start(() => shutdown()))
    service.importPipeline.shutdown()
    others.foreach(_.join())
    service.purgePipeline.shutdown()
    service.preview.shutdown()
    service.fileStores.close()
    sceneEmbedder.close()
    describeEmbedder.close()

    sqliteOptimizing.foreach(_.cancel())
    nativeLibrariesTouching.foreach(_.cancel())
    dailyTasks.cancel()
    undoExpiring.cancel(): Unit
    service.sqlDebug.stop()
    txManager.optimize()
    txManager.shutdown()
    logger.info("Cleaned up")

  val repositoriesById: LibraryCache = LibraryCache()

  def clearState(): Unit = repositoriesById.clear()

  logger.debug("Altitude Server instance initialized")

object Altitude:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val SCHEMA_VERSION: Int = Migrations.latestOf(Migrations.VERSIONS)

  private val SQLITE_URL_PREFIX = "jdbc:sqlite:"

  private val MUST_EXIST = ConfigParseOptions.defaults.setAllowMissing(false)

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
    val variablesConfig = ConfigValueFactory.fromMap(variables.asJava, "the ALTITUDE_ environment variables").toConfig

    // Only the variables that are set: in Typesafe Config an unresolved key still puts an object on its path, which would hide
    // the config file's value there.
    val fromVariables = ConfigFactory
      .parseResources(classOf[Altitude].getClassLoader, "environment.conf", MUST_EXIST)
      .resolveWith(variablesConfig, ofVariablesAlone)
      .entrySet
      .asScala
      .foldLeft(ConfigFactory.empty)((config, entry) => config.withValue(entry.getKey, entry.getValue))

    val layered = fromVariables
      .withFallback(file.fold(ConfigFactory.empty)(parseConfigFile))
      .withFallback(ConfigFactory.defaultReference())

    val withVariables = layered.withFallback(variablesConfig)
    val lenient = withVariables.resolve(ofVariablesAlone.setAllowUnresolved(true))
    val resolved =
      if lenient.withoutPath(Const.Conf.OBJECT_STORES).isResolved then lenient else withVariables.resolve(ofVariablesAlone)
    variables.keys.foldLeft(resolved)((config, name) => config.withoutPath(ConfigUtil.joinPath(name)))

  // The library's own message can quote the text around the mistake, such as a secret key.
  private def parseConfigFile(file: File): Config =
    try ConfigFactory.parseFile(file, MUST_EXIST)
    catch
      case e: ConfigException.Parse =>
        throw ConfigException.Parse(
          e.origin,
          "The config file has a mistake at or just before this line. Check for a missing =, a bracket or quote that is not closed, " +
            "and a value with special characters that is not in double quotes"
        )

  def dataPathOf(config: Config, rootPath: String = Environment.ROOT_PATH): String =
    val dir = config.getString(Const.Conf.FS_DATA_DIR)
    if dir.isBlank then
      throw IllegalStateException(
        s"${Const.Conf.FS_DATA_DIR} is empty: set the ALTITUDE_DATA_DIR environment variable, or ${Const.Conf.FS_DATA_DIR} in " +
          "the config file, to the folder that holds the data, or leave it unset for the default")
    FilenameUtils.concat(rootPath, dir)

  def prepareConfig(loadedConfig: Config): Config =
    // Pekko logs its whole config under `log-config-on-start`, which would put the Object stores' keys in the log.
    val config = withSqliteUrl(loadedConfig.withoutPath(Const.Conf.OBJECT_STORES))
    requirePostgresPassword(config)
    serverHostOf(config)
    serverPortOf(config)
    config.getBoolean(Const.Conf.SERVER_SECURE_COOKIES)
    config.getBoolean(Const.Conf.IMPORT_ENABLED)
    ImportParallelism.requireValidCap(config)
    lookOf(config)
    if config.getString(Const.Conf.DB_ENGINE) == Const.DbEngineName.SQLITE then ensureSqliteDir(sqliteFileOf(config).getParent)
    config

  private def ensureSqliteDir(dir: Path): Unit =
    logger.debug(s"Ensuring the SQLite database folder: $dir")
    FileUtils.forceMkdir(dir.toFile)

    try sqliteDiskWarning(dir, Files.getFileStore(dir).`type`()).foreach(logger.warn(_))
    catch case NonFatal(e) => logger.debug(s"The file system of the SQLite database folder $dir is unknown", e)

  def withSqliteUrl(config: Config): Config =
    val dir =
      if Environment.CURRENT == Environment.Name.TEST then config.getString(Const.Conf.TEST_DIR) else dataPathOf(config)
    withSqliteFile(config, Path.of(dir, config.getString(Const.Conf.REL_SQLITE_DB_PATH)))

  def withSqliteFile(config: Config, file: Path): Config =
    config.withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(s"$SQLITE_URL_PREFIX$file"))

  def sqliteFileOf(config: Config): Path =
    Path.of(config.getString(Const.Conf.SQLITE_URL).stripPrefix(SQLITE_URL_PREFIX)).toAbsolutePath

  def requirePostgresPassword(config: Config): Unit =
    val onPostgres = config.getString(Const.Conf.DB_ENGINE) == Const.DbEngineName.POSTGRES
    if onPostgres && config.getString(Const.Conf.POSTGRES_PASSWORD).isEmpty then
      throw IllegalStateException(
        s"${Const.Conf.DB_ENGINE} is ${Const.DbEngineName.POSTGRES} and the database password is empty: set the " +
          s"ALTITUDE_DB_POSTGRES_PASSWORD environment variable, or ${Const.Conf.POSTGRES_PASSWORD} in the config file")

  def serverHostOf(config: Config): String =
    val host = config.getString(Const.Conf.SERVER_HOST)
    // The JDK takes a blank host for loopback: a container would pass its own health check and refuse outside connections.
    if host.isBlank then
      throw IllegalStateException(
        s"${Const.Conf.SERVER_HOST} is empty: set the ALTITUDE_HOST environment variable, or ${Const.Conf.SERVER_HOST} in the " +
          "config file, to the address to listen on (0.0.0.0 for every network interface), or leave it unset for localhost")
    host

  def serverPortOf(config: Config): Int =
    // `getInt` would drop a fraction instead of refusing it.
    val value = config.getString(Const.Conf.SERVER_PORT)
    value.toIntOption.filter(port => port >= 0 && port <= 65535).getOrElse {
      throw IllegalStateException(
        s"""${Const.Conf.SERVER_PORT} is "$value", which is no port number: set """ +
          s"the ALTITUDE_PORT environment variable, or ${Const.Conf.SERVER_PORT} in the config file, to a whole number from 0 " +
          "(any free port) to 65535")
    }

  def lookOf(config: Config): Look =
    val name = config.getString(Const.Conf.UI_LOOK)
    Look.values.find(_.name == name).getOrElse {
      throw IllegalStateException(
        s"""${Const.Conf.UI_LOOK} is "$name", which names no look: set the ALTITUDE_UI_LOOK environment variable, or """ +
          s"${Const.Conf.UI_LOOK} in the config file, to one of ${Look.values.map(_.name).mkString(", ")}")
    }

  private val NON_LOCAL_FILE_STORES = Set("nfs", "nfs4", "cifs", "smb3", "9p", "virtiofs", "fakeowner")

  def sqliteDiskWarning(dir: Path, fileStoreType: String): Option[String] =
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
