package altitude.core

import cask.router.Result
import java.util.concurrent.LinkedTransferQueue
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.util.control.NonFatal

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
 */
class MigrationApp(migrate: () => Unit, adminOf: (String, String) => Option[String], needsBackup: Boolean) extends ServerApp:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // Takes an approval only while `run` waits for one
  private val approvals = LinkedTransferQueue[Unit]()

  // Until the Migration begins: a backup made after a failure would hold a half-changed database
  @volatile private var asksForBackup = needsBackup

  @volatile private var healthStatus = "migrating"

  private val migrationController = MigrationController(
    adminOf,
    isWaiting = () => approvals.hasWaitingConsumer,
    asksForBackup = () => asksForBackup,
    approve = () => approvals.tryTransfer(()))

  /**
   * Returns once the database is migrated. An Admin starts each try, except the first if `isApproved`. A [[MigrationStopped]]
   * passes through and ends the tries.
   */
  @tailrec
  final def run(isApproved: Boolean): Unit =
    if !isApproved then
      logger.info("Waiting for an Admin to start the Migration of the database")
      approvals.take()
    asksForBackup = false
    try
      migrate()
      healthStatus = "starting"
    catch case NonFatal(_) => run(isApproved = false)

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
