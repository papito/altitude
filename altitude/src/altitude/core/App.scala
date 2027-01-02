package altitude.core
import cask.router.Decorator
import com.typesafe.config.Config
import com.typesafe.config.ConfigValueFactory
import io.undertow.server.HttpHandler
import io.undertow.server.handlers.GracefulShutdownHandler
import java.nio.file.Path
import java.time.ZoneId
import org.apache.pekko.actor.typed.ActorSystem
import org.bytedeco.javacpp.Loader
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.opencv.opencv_java
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.actors.MigrationFeed
import altitude.core.actors.MigrationWsActor
import altitude.core.routes.api.AlbumController
import altitude.core.routes.api.AssetController
import altitude.core.routes.api.CurationController
import altitude.core.routes.api.CustomFieldController
import altitude.core.routes.api.DuplicateController
import altitude.core.routes.api.FolderController
import altitude.core.routes.api.HealthController
import altitude.core.routes.api.LocationController
import altitude.core.routes.api.MapController
import altitude.core.routes.api.SearchController
import altitude.core.routes.api.StackController
import altitude.core.routes.api.UndoController
import altitude.core.routes.api.VersionCommentController
import altitude.core.routes.api.VersionController
import altitude.core.routes.decorators
import altitude.core.routes.web.ContentViewController
import altitude.core.routes.web.CustomFieldsController
import altitude.core.routes.web.DuplicatesController
import altitude.core.routes.web.ExportController
import altitude.core.routes.web.HelpController
import altitude.core.routes.web.ImportController
import altitude.core.routes.web.ImportOffController
import altitude.core.routes.web.IndexController
import altitude.core.routes.web.ProgressController
import altitude.core.routes.web.SessionController
import altitude.core.routes.web.SettingsController
import altitude.core.routes.web.SetupController
import altitude.core.routes.web.SqlDebugController
import altitude.core.routes.web.StaticController
import altitude.core.routes.web.StyleGuideController
import altitude.core.routes.web.UsersController
import altitude.core.routes.web.partial.AccountInfoController
import altitude.core.routes.web.partial.AlbumActionController
import altitude.core.routes.web.partial.AssetActionController
import altitude.core.routes.web.partial.BackupController
import altitude.core.routes.web.partial.BatchController
import altitude.core.routes.web.partial.CurationActionController
import altitude.core.routes.web.partial.CustomFieldActionController
import altitude.core.routes.web.partial.DuplicateSetsController
import altitude.core.routes.web.partial.ExternalFolderController
import altitude.core.routes.web.partial.FolderActionController
import altitude.core.routes.web.partial.ImportHistoryController
import altitude.core.routes.web.partial.LibraryActionController
import altitude.core.routes.web.partial.LibraryHistoryController
import altitude.core.routes.web.partial.LocationActionController
import altitude.core.routes.web.partial.NavController
import altitude.core.routes.web.partial.OwnPasswordController
import altitude.core.routes.web.partial.PeopleActionController
import altitude.core.routes.web.partial.SearchPanelController
import altitude.core.routes.web.partial.SearchResultsController
import altitude.core.routes.web.partial.SettingsFormController
import altitude.core.routes.web.partial.SetupFormController
import altitude.core.routes.web.partial.ShortcutController
import altitude.core.routes.web.partial.StatisticsController
import altitude.core.routes.web.partial.TrashActionController
import altitude.core.routes.web.partial.TriageController
import altitude.core.routes.web.partial.UserActionController
import altitude.core.routes.web.partial.ViewSettingsActionController
import altitude.core.routes.web.partial.WatchFolderController
import altitude.core.service.backup.ServerRestore
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.migration.MigrationService
import altitude.core.service.migration.MigrationService.DatabaseState
import altitude.core.service.scan.TreeWatch
import altitude.core.transactions.TransactionManager

object App extends ServerApp:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private[core] var newMigrationService: (Config, TransactionManager) => MigrationService = MigrationService(_, _)

  private[core] var newInstance: (Config, Map[String, ObjectStore]) => Altitude =
    Altitude(_, _, newMigrationService = newMigrationService)

  // The failure is kept because Scala reruns a lazy val's initializer that threw on the next access, which would start a second
  // instance over the partly started first.
  private lazy val started: Either[Throwable, Altitude] =
    try Right(start())
    catch case failure: Throwable => Left(failure)

  lazy val altitude: Altitude = started.fold(failure => throw failure, identity)

  @volatile var look: Look = Look.Default

  @volatile private var stoppable: Option[ActorSystem[?]] = None

  @volatile private var server: Option[HttpServer] = None

  private def prepare(): Unit =
    // Otherwise the first image drawn with AWT makes the server the active app on macOS, which switches desktops
    System.setProperty("java.awt.headless", "true")

    TempFolder.prepare()

    LogSettings.requireValid(sys.props.toMap, sys.env)

    NativeLibraries.prepare()

  private def start(): Altitude =
    prepare()

    val loadedConfig = if Environment.CURRENT == Environment.Name.TEST then Altitude.testConfig() else Altitude.loadConfig()
    val objectStores = ObjectStore.allOf(loadedConfig)
    val config = Altitude.prepareConfig(loadedConfig)
    look = Altitude.lookOf(config)

    // OpenCV's own Java loader does not link Bytedeco's native build: https://stackoverflow.com/a/58064096/53687
    Loader.load(classOf[opencv_java])
    // On Linux FFmpeg links ALSA and XCB, which Bytedeco does not bundle. Without this, a system that lacks them starts and
    // then fails each video.
    FFmpegFrameGrabber.tryLoad()

    prepareDatabase(config, objectStores)

    val instance = newInstance(config, objectStores)

    onStop(instance.actorSystem)(instance.cleanup())

    if Environment.isDev then instance.service.sqlDebug.start()

    instance.setIsInitializedState()

    instance.service.fileStores.start()

    instance.service.backup.startup()
    instance.service.libraryRemoval.resume()
    instance.service.imports.startup()
    instance.service.purge.pruneDanglingAssets()
    instance.service.externalFolder.pruneHistory()
    instance.service.libraryHistory.prune()
    instance.service.folder.deleteSpentFolders()
    instance.service.purge.requeuePurgePending()
    instance.service.version.deleteUnusedFiles()
    instance.service.preview.queueMissing()
    instance.service.triage.endTriageWhereOff()
    instance.service.stats.reconcileAll()
    instance.service.faceScan.startAll()
    instance.service.nearDuplicateCheck.startAll()
    instance.service.watchFolder.start()
    instance.service.externalFolder.start(watch = Some(TreeWatch(_))): Unit

    instance

  private def prepareDatabase(config: Config, objectStores: Map[String, ObjectStore]): Unit =
    val isSqlite = config.getString(Const.Conf.DB_ENGINE) == Const.DbEngineName.SQLITE
    val withoutLeakDetection = config.withValue(Const.Conf.DB_POOL_LEAK_DETECTION_THRESHOLD, ConfigValueFactory.fromAnyRef(0))
    val txManager = TransactionManager(withoutLeakDetection, None, () => None)
    try
      val migration = newMigrationService(config, txManager)
      migration.state match
        case database @ DatabaseState.Behind(system, isUnderWay) =>
          val actorSystem =
            ActorSystem(
              MigrationWsActor(migration.statusOf(database)),
              "altitude-migration",
              ServerShutdown.withPhaseTimeouts(config))
          onStop(actorSystem) {
            migration.stop(ServerShutdown.MIGRATION_GRACE)
            txManager.shutdown()
          }

          if system.isInitialized then
            val feed = MigrationFeed(actorSystem)
            val migrationApp = MigrationApp(
              () => migration.migrate(objectStores, feed),
              migration.adminOf,
              needsBackup = !isSqlite,
              migration.assetCount,
              tellFeed = actorSystem ! _)
            serveWith(migrationApp.defaultHandler, config)
            migrationApp.run(isApproved = isUnderWay)
            feed.close()
          else
            logger.info("The database is behind and Altitude is not set up yet: migrating without waiting for an Admin")
            try migration.migrate(objectStores)
            catch case NonFatal(e) => throw MigrationException(s"The Migration of the database failed. ${e.getMessage}")

          ServerShutdown.endWithoutStop(actorSystem)
        case DatabaseState.Empty | DatabaseState.Current => ()
    finally txManager.shutdown()

  override def main(args: Array[String]): Unit =
    val (skipDamaged, others) = args.toList.partition(_ == ServerRestore.SKIP_DAMAGED)
    (others, skipDamaged) match
      case (Nil, Nil) => serveOrExit()
      case (List(ServerRestore.RESTORE, path), Nil | List(_)) if path.nonEmpty => restore(path, skipDamaged.nonEmpty)
      case _ =>
        logger.error(
          s"Invalid arguments (${args.mkString(" ")}). Start with no arguments, or use " +
            s"${ServerRestore.RESTORE} <path> [${ServerRestore.SKIP_DAMAGED}] on an empty server. " +
            s"${ServerRestore.SKIP_DAMAGED} skips and lists damaged files.")
        System.exit(1)

  private def restore(path: String, skipDamaged: Boolean): Unit =
    try
      if path.startsWith("~") then
        throw BackupException(s"The path $path starts with ~, which the shell does not expand inside quotes. Give the full path.")
      prepare()
      ServerRestore(Altitude.loadConfig(), Path.of(path), skipDamaged).run()
    catch
      case failure: Throwable =>
        val message = s"The Server restore failed: ${reasonOf(failure)}"
        failure match
          case BackupException(_, None) => logger.error(message)
          case _ => logger.error(message, failure)
        System.exit(1)
    System.exit(0)

  private def serveOrExit(): Unit =
    try serve()
    catch
      case failure: Throwable if stoppable.exists(ServerShutdown.hasBegun) =>
        logger.info(s"The start ended with the stop that began during it (${reasonOf(failure)})")
      case failure: Throwable =>
        val message = s"Altitude could not start: ${reasonOf(failure)}"
        failure match
          case MigrationException(_) => logger.error(message)
          case _ => logger.error(message, failure)
        // Pekko's non-daemon threads would keep the process alive with no HTTP server.
        System.exit(1)

  private def reasonOf(failure: Throwable): String =
    SystemLibraries.missingFrom(failure, sys.props.getOrElse("os.name", "")).getOrElse {
      val refusal = failure match
        case wrapped: ExceptionInInitializerError if wrapped.getCause != null => wrapped.getCause
        case other => other
      Option(refusal.getMessage).getOrElse(refusal.toString)
    }

  private def serve(): Unit =
    val system = altitude.actorSystem

    val requests = GracefulShutdownHandler(defaultHandler)
    ServerShutdown.registerRequests(system, requests)

    if ServerShutdown.hasBegun(system) then logger.info("The stop began during the start: the app is not served")
    else
      logStart(serveWith(requests, altitude.config))
      altitude.service.backup.startSchedule()

  private def serveWith(handler: HttpHandler, config: Config): String =
    val httpServer = server.getOrElse(HttpServer(config))
    server = Some(httpServer)
    httpServer.serve(handler)

  private def onStop(system: ActorSystem[?])(cleanup: => Unit): Unit =
    stoppable = Some(system)
    ServerShutdown.registerCleanup(system, cleanup = () => cleanup, stopServer = () => stopServer())

  private def stopServer(): Boolean =
    val built = server
    built.foreach(_.stop())
    executionContext.shutdown()
    built.isDefined

  private def logStart(address: String): Unit =
    logger.info(s"Data directory: ${altitude.dataPath}")
    logger.info(s"Models directory: ${altitude.models.root}")
    logger.info(s"Time zone: ${ZoneId.systemDefault}")

    if !altitude.secureCookies then
      logger.warn(
        s"${Const.Conf.SERVER_SECURE_COOKIES} is false: the session cookie is sent over plain HTTP, where the network can read " +
          "it. This is for a LAN or VPN address alone; anywhere else, serve HTTPS and set it back to true.")

    if !altitude.isInitialized then
      logger.warn(
        s"Altitude is not set up yet and no Admin exists: the first visitor to $address runs Setup and becomes the Admin. " +
          "Run Setup now, before anyone else can reach this address.")

  override def mainDecorators: Seq[Decorator[?, ?, ?, ?]] =
    Seq(decorators.compress(), decorators.requestResponseLogger(), decorators.repoContext())

  override def allRoutes: Seq[cask.Routes] = appRoutes ++ devRoutes

  private def devRoutes: Seq[cask.Routes] =
    if Environment.isDev then
      logger.info("Style guide enabled at /style-guide/r/<repoId>, SQL Debug at /sql-debug/r/<repoId>")
      Seq(new StyleGuideController, new SqlDebugController)
    else Seq.empty

  private def importRoutes: Seq[cask.Routes] =
    if altitude.isImportEnabled then
      Seq(new ImportController, new ImportHistoryController, new WatchFolderController, new VersionController)
    else Seq(new ImportOffController)

  private def appRoutes: Seq[cask.Routes] = importRoutes ++ Seq(
    new HealthController,
    new AlbumController,
    new CustomFieldController,
    new LocationController,
    new MapController,
    new SearchController,
    new AssetController,
    new StackController,
    new UndoController,
    new CurationController,
    new DuplicateController,
    new VersionCommentController,
    new FolderController,
    new IndexController,
    new StaticController,
    new SessionController,
    new SetupController,
    new ProgressController,
    new SettingsController,
    new UsersController,
    new CustomFieldsController,
    new HelpController,
    new DuplicatesController,
    new ContentViewController,
    new ExportController,
    new SetupFormController,
    new SettingsFormController,
    new BackupController,
    new StatisticsController,
    new NavController,
    new LibraryActionController,
    new LibraryHistoryController,
    new UserActionController,
    new OwnPasswordController,
    new ShortcutController,
    new AccountInfoController,
    new AlbumActionController,
    new LocationActionController,
    new AssetActionController,
    new BatchController,
    new CurationActionController,
    new CustomFieldActionController,
    new DuplicateSetsController,
    new FolderActionController,
    new ExternalFolderController,
    new PeopleActionController,
    new SearchResultsController,
    new SearchPanelController,
    new TrashActionController,
    new TriageController,
    new ViewSettingsActionController
  )
