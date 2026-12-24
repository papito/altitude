package altitude.core

import cask.router.Result
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.util.control.NonFatal

import altitude.core.actors.MigrationWsActor
import altitude.core.models.MigrationState
import altitude.core.routes.api.HealthController
import altitude.core.routes.decorators
import altitude.core.routes.web.MigrationController
import altitude.core.routes.web.StaticController

/**
 * What the server answers when its database is behind, until the app is served: the migration page, on every path but its few
 * routes. Nothing that runs for a request here may ask for `App.altitude`, which would wait for that same start. Nor may it use
 * the database once [[run]] has returned: its connections are closed then.
 *
 * @param migrate
 *   migrates the database, and logs its own failure
 * @param adminOf
 *   the ID of the active Admin with this username or email address and this password
 * @param needsBackup
 *   whether the Admin must confirm a backup before the Migration begins, as the Migration makes no copy of the database
 * @param assets
 *   the number of assets, for the page
 * @param tellFeed
 *   tells the actor of the migration feed
 */
class MigrationApp(
    migrate: () => Unit,
    adminOf: (String, String) => Option[String],
    needsBackup: Boolean,
    assets: Long,
    tellFeed: MigrationWsActor.Command => Unit)
  extends ServerApp:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // Written only under this object's lock, on which `run` waits for an Admin
  @volatile private var state = MigrationState.Waiting

  private val migrationController = MigrationController(adminOf, needsBackup, assets, () => state, approve, tellFeed)

  /**
   * Returns once the database is migrated. An Admin starts each try, except the first if `isApproved`. A [[MigrationStopped]]
   * passes through and ends the tries.
   */
  @tailrec
  final def run(isApproved: Boolean): Unit =
    if isApproved then become(MigrationState.Running)
    else
      logger.info("Waiting for an Admin to start the Migration of the database")
      synchronized(while state.awaitsAdmin do wait())
    try
      migrate()
      become(MigrationState.Starting)
    catch
      case NonFatal(_) =>
        become(MigrationState.Failed)
        run(isApproved = false)

  /** Lets the Migration begin, or go on after a failure. Returns whether it was waiting for that. */
  private def approve(): Boolean = synchronized {
    val wasWaiting = state.awaitsAdmin
    if wasWaiting then
      become(MigrationState.Running)
      notifyAll()
    wasWaiting
  }

  private def become(newState: MigrationState): Unit = synchronized {
    state = newState
    tellFeed(MigrationWsActor.Changed((status, _) => status.in(newState)))
  }

  private def healthStatus: String = if state == MigrationState.Starting then "starting" else "migrating"

  override def mainDecorators: Seq[cask.RawDecorator] = Seq(decorators.compress(), decorators.requestResponseLogger())

  override def allRoutes: Seq[cask.Routes] = Seq(HealthController(() => healthStatus), new StaticController, migrationController)

  override def handleNotFound(req: cask.Request): cask.Response.Raw = unavailable(req)

  override def handleMethodNotAllowed(req: cask.Request): cask.Response.Raw = unavailable(req)

  /** Runs the decorators itself, as cask runs them only for routes */
  private def unavailable(req: cask.Request): cask.Response.Raw =
    val answer: cask.RawDecorator#Delegate = (_, _) => Result.Success(migrationController.unavailable(req))
    val decorated = mainDecorators.foldRight(answer)((decorator, inner) => (req, _) => decorator.wrapFunction(req, inner))
    val Result.Success(response) = decorated(req, Map()): @unchecked
    response
