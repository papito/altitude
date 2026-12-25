package altitude.core
import cask.router.Decorator
import cask.router.EndpointMetadata
import cask.router.Result
import io.undertow.Undertow
import io.undertow.UndertowOptions
import io.undertow.server.handlers.GracefulShutdownHandler
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.ZoneId
import org.bytedeco.javacpp.Loader
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.opencv.opencv_java
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.routes.CaskLog
import altitude.core.routes.api.AlbumController
import altitude.core.routes.api.AssetController
import altitude.core.routes.api.CurationController
import altitude.core.routes.api.EditController
import altitude.core.routes.api.FolderController
import altitude.core.routes.api.HealthController
import altitude.core.routes.api.LocationController
import altitude.core.routes.api.MapController
import altitude.core.routes.api.StackController
import altitude.core.routes.decorators
import altitude.core.routes.web.ContentViewController
import altitude.core.routes.web.ExportController
import altitude.core.routes.web.ImportController
import altitude.core.routes.web.ImportOffController
import altitude.core.routes.web.IndexController
import altitude.core.routes.web.ProgressController
import altitude.core.routes.web.SessionController
import altitude.core.routes.web.SettingsController
import altitude.core.routes.web.SetupController
import altitude.core.routes.web.StaticController
import altitude.core.routes.web.StyleGuideController
import altitude.core.routes.web.UsersController
import altitude.core.routes.web.partial.AccountInfoController
import altitude.core.routes.web.partial.AlbumActionController
import altitude.core.routes.web.partial.AssetActionController
import altitude.core.routes.web.partial.BackupController
import altitude.core.routes.web.partial.BatchController
import altitude.core.routes.web.partial.CurationActionController
import altitude.core.routes.web.partial.ExternalFolderController
import altitude.core.routes.web.partial.FolderActionController
import altitude.core.routes.web.partial.ImportHistoryController
import altitude.core.routes.web.partial.LibraryActionController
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
import altitude.core.service.scan.TreeWatch

object App extends cask.Main:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** What the start builds the instance with. A test sets its own before anything asks for [[altitude]]. */
  private[core] var newInstance: () => Altitude = () => new Altitude()

  /**
   * Keep startup out of the object initializer so the shutdown thread can enter `App` during startup. Cache failures so a later
   * caller cannot start a second instance over a partially started one.
   */
  private lazy val started: Either[Throwable, Altitude] =
    try Right(start())
    catch case failure: Throwable => Left(failure)

  /** The instance. Where the start failed, this throws what it failed with, each time it is asked. */
  lazy val altitude: Altitude = started.fold(failure => throw failure, identity)

  /** The instance the start built, whether or not the start then finished: its stop may have begun meanwhile */
  @volatile private var built: Option[Altitude] = None

  /** The HTTP server, once [[main]] has built it: the stop's last task stops it after the cleanup */
  @volatile private var server: Option[Undertow] = None

  /** What comes before all else, of a start and of a Server restore alike */
  private def prepare(): Unit =
    // First of all, before anything can spool to it: what an earlier run left in a temp folder that is the server's own
    TempFolder.prepare()

    LogSettings.requireValid(sys.props.toMap, sys.env)

    NativeLibraries.prepare()

  private def start(): Altitude =
    prepare()

    // Load OpenCV through Bytedeco because the standard org.opencv loader does not link this native build.
    // https://stackoverflow.com/a/58064096/53687
    Loader.load(classOf[opencv_java])
    // FFmpeg's libraries, all of them, now rather than at the first Video: on Linux `avdevice` links ALSA and XCB, and without
    // them the start fails naming the packages to install (`SystemLibraries`), where a Video's import would fail on its own
    FFmpegFrameGrabber.tryLoad()

    val instance = newInstance()
    built = Some(instance)

    // From the moment there is an instance to clean up, and not from `main`, which comes after the startup tasks: those can
    // take long (a large Library's stats, requeued purges and renders, a Watch folder's first scan), and a SIGTERM during them
    // drains the queues and closes the database as any other does. The functions take the local instance, never `altitude`,
    // which a shutdown thread would wait for while the start is still under way.
    ServerShutdown.registerCleanup(instance.actorSystem, cleanup = () => instance.cleanup(), stopServer = () => stopServer())

    instance.setIsInitializedState()

    // Ahead of whatever uses files, which waits for a check that has not ended
    instance.service.fileStores.start()

    instance.service.backup.startup()
    instance.service.imports.startup()
    instance.service.library.pruneDanglingAssets()
    // As the Import history is pruned at the start (`ImportService.startup`): a server restarted more often than daily still keeps
    // its External folder history within the Setting
    instance.service.externalFolder.pruneHistory()
    // After the interrupted Imports are closed, which keep their destinations until then, and before the requeued purges, which
    // run in the background: the folders those leave empty go with the next daily run
    instance.service.library.deleteSpentFolders()
    instance.service.library.requeuePurgePending()
    instance.service.editRender.requeuePendingRenders()
    instance.service.library.endTriageWhereOff()
    instance.service.library.reconcileStats()
    instance.service.faceScan.startAll()
    instance.service.watchFolder.start()
    // After the Watch folders, whose start warns of the encoding that file names are read in for both. Once its first scans have
    // ended, in the background, it ends the Recovery windows that ended meanwhile
    instance.service.externalFolder.start(watch = Some(TreeWatch(_))): Unit

    instance

  override def host: String = altitude.serverHost

  override def port: Int = altitude.serverPort

  /** In debug mode cask answers an error with its stack trace, which holds SQL and paths: dev alone */
  override def debugMode: Boolean = Environment.isDev

  implicit override def log: cask.util.Logger = CaskLog

  /** Answers as cask does, without its report of the failure: `requestResponseLogger` logged it */
  override def handleEndpointError(
      routes: cask.Routes,
      metadata: EndpointMetadata[?],
      e: Result.Error,
      req: cask.Request): cask.Response.Raw =
    cask.main.Main.defaultHandleError(routes, metadata, e, debugMode, req)(using CaskLog.Silent)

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

  /** Restores the Backup at `path`, a relative one taken from the working directory, and ends the process */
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

  /**
   * Exit on startup failure because the actor system's non-daemon threads could otherwise keep the process alive without an HTTP
   * server.
   */
  private def serveOrExit(): Unit =
    try serve()
    catch
      // A start that fails because the stop is cleaning its instance up is no failed start: the process is ending already
      case failure: Throwable if built.exists(instance => ServerShutdown.hasBegun(instance.actorSystem)) =>
        logger.info(s"The start ended with the stop that began during it (${reasonOf(failure)})")
      case failure: Throwable =>
        logger.error(s"Altitude could not start: ${reasonOf(failure)}", failure)
        System.exit(1)

  /**
   * What a start failed with, in a line: the message of the refusal itself, where an initializer's error wraps it, or, for a
   * system library that OpenCV or FFmpeg could not load, its name and the packages to install
   */
  private def reasonOf(failure: Throwable): String =
    SystemLibraries.missingFrom(failure, sys.props.getOrElse("os.name", "")).getOrElse {
      val refusal = failure match
        // What an object throws as it initializes (`Environment`, of a value that names no environment) arrives as the cause
        case wrapped: ExceptionInInitializerError if wrapped.getCause != null => wrapped.getCause
        case other => other
      Option(refusal.getMessage).getOrElse(refusal.toString)
    }

  /** Own HTTP startup so Cask does not install a shutdown hook that stops the server before the coordinated drain and cleanup. */
  private def serve(): Unit =
    if !verbose then cask.main.Main.silenceJboss()

    val system = altitude.actorSystem

    val requests = GracefulShutdownHandler(defaultHandler)
    val undertow = Undertow.builder
      .addHttpListener(port, host)
      // Without it the stop waits without limit for a request still held
      .setServerOption[Integer](UndertowOptions.SHUTDOWN_TIMEOUT, ServerShutdown.SERVER_STOP_TIMEOUT.toMillis.toInt)
      .setHandler(requests)
      .build
    server = Some(undertow)
    ServerShutdown.registerRequests(system, requests)

    // A stop that began during the start has cleaned the instance up, or is doing so: nothing is served on it
    if ServerShutdown.hasBegun(system) then logger.info("The stop began during the start: the HTTP server is not started")
    else
      // Undertow's own failure names neither the address nor, in its message, more than the cause's class
      try undertow.start()
      catch
        case NonFatal(e) =>
          val cause = Iterator.iterate(e)(_.getCause).takeWhile(_ != null).toSeq.last
          throw IllegalStateException(s"The HTTP server cannot listen on $host, port $port: ${cause.getMessage}", e)
      // The port bound, which differs from `port` when that is 0
      val boundPort = undertow.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort
      logStart(boundPort)
      altitude.service.backup.startSchedule()

  /** Stops the HTTP server, if [[main]] has built one, and cask's execution context; whether there was a server to stop */
  private def stopServer(): Boolean =
    val built = server
    built.foreach(_.stop())
    // cask's own, which runs the WebSocket actors
    executionContext.shutdown()
    built.isDefined

  private def logStart(boundPort: Int): Unit =
    // An IPv6 literal is bracketed in a URL
    val address = s"http://${if host.contains(":") then s"[$host]" else host}:$boundPort"
    logger.info(s"Altitude is listening on $address (environment: ${Environment.CURRENT})")
    logger.info(s"Data directory: ${altitude.dataPath}")
    logger.info(s"Models directory: ${altitude.models.root}")
    // Date Imported's day is a day in this zone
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

  /** Routes that exist only in dev; anywhere else their paths answer 404 */
  private def devRoutes: Seq[cask.Routes] =
    if Environment.isDev then
      logger.info("Style guide enabled at /style-guide/r/<repoId>")
      Seq(new StyleGuideController)
    else Seq.empty

  /** With Import off a page left open since before the restart gets a 404 of each */
  private def importRoutes: Seq[cask.Routes] =
    if altitude.isImportEnabled then Seq(new ImportController, new ImportHistoryController, new WatchFolderController)
    else Seq(new ImportOffController)

  private def appRoutes: Seq[cask.Routes] = importRoutes ++ Seq(
    new HealthController,
    new AlbumController,
    new LocationController,
    new MapController,
    new AssetController,
    new StackController,
    new CurationController,
    new EditController,
    new FolderController,
    new IndexController,
    new StaticController,
    new SessionController,
    new SetupController,
    new ProgressController,
    new SettingsController,
    new UsersController,
    new ContentViewController,
    new ExportController,

    // partials
    new SetupFormController,
    new SettingsFormController,
    new BackupController,
    new StatisticsController,
    new NavController,
    new LibraryActionController,
    new UserActionController,
    new OwnPasswordController,
    new ShortcutController,
    new AccountInfoController,
    new AlbumActionController,
    new LocationActionController,
    new AssetActionController,
    new BatchController,
    new CurationActionController,
    new FolderActionController,
    new ExternalFolderController,
    new PeopleActionController,
    new SearchResultsController,
    new SearchPanelController,
    new TrashActionController,
    new TriageController,
    new ViewSettingsActionController
  )
