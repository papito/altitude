package altitude.core.service.migration

import com.typesafe.config.Config
import java.sql.Connection
import java.sql.SQLException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.concurrent.duration.FiniteDuration
import scala.io.Source
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Const
import altitude.core.MigrationStopped
import altitude.core.RequestContext
import altitude.core.dao.Daos
import altitude.core.dao.MigrationStepDao
import altitude.core.dao.SqlDebugDao
import altitude.core.dao.SystemMetadataDao
import altitude.core.models.MigrationState
import altitude.core.models.MigrationStatus
import altitude.core.models.StepProgress
import altitude.core.models.StepState
import altitude.core.models.StepStatus
import altitude.core.models.SystemMetadata
import altitude.core.service.TaskHandle
import altitude.core.service.UserService
import altitude.core.service.filestore.ObjectStore
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

/**
 * Brings the schema to the latest of `versions` with their steps and the scripts under `migrationsDir`, which has a folder for
 * each engine. It needs no `Altitude`, which can be built only once the schema is at that version.
 */
class MigrationService(
    config: Config,
    txManager: TransactionManager,
    versions: List[MigrationVersion] = Migrations.VERSIONS,
    migrationsDir: String = "/migrations"):
  import MigrationService.DatabaseState

  protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val currentVersion: Int = Migrations.latestOf(versions)
  private val engine: String = config.getString(Const.Conf.DB_ENGINE)
  private val scriptsDir = s"$migrationsDir/$engine"
  private val daos: Daos = Daos(config)
  private val systemMetadataDao: SystemMetadataDao = daos.systemMetadata
  private val migrationStepDao: MigrationStepDao = daos.migrationStep

  @volatile private var isStopped = false

  // Held by the Migration under way. A stop takes it and keeps it, so that no other Migration begins.
  private val turn = ReentrantLock()

  private def executeCommand(command: String): Unit =
    val stmt = RequestContext.getConn.createStatement()

    // `executeUpdate` fails on a Postgres script whose statements return values (nextval); `execute` fails on SQLite
    try
      engine match {
        case Const.DbEngineName.SQLITE =>
          stmt.executeUpdate(command)
        case Const.DbEngineName.POSTGRES =>
          stmt.execute(command)
      }
    finally stmt.close()

  /** The script at `path`; a missing one fails naming it and the versions */
  private def script(path: String, fromVersion: Int): String =
    logger.debug(s"Reading migration script: $path")
    val resourceUrl = Option(getClass.getResource(path)).getOrElse {
      throw IllegalStateException(
        s"No migration script $path: the database is at schema version $fromVersion, this build at $currentVersion, and nothing " +
          "else brings it forward")
    }
    val source = Source.fromURL(resourceUrl)
    try source.mkString
    finally source.close()

  /** The script that creates the whole schema of this build on `engine`, which need not be the database's own */
  def schemaOf(engine: String): String = script(s"$migrationsDir/$engine/all.sql", fromVersion = 0)

  /**
   * Refuses, before `all.sql` runs, a database whose `system` table the search found nowhere but which is no empty database, so
   * whatever it holds stays as it is: `all.sql` drops nothing, and would otherwise create the schema beside those tables or fail
   * part way. Refused: a schema to create into that holds a table (another application's database, or an Altitude one whose
   * `system` table is gone), and on PostgreSQL a search path that leads to no schema to create into or past Altitude's own
   * ([[MigrationService.requireSearchPathToSchema]]).
   */
  private def requireEmpty(): Unit =
    if engine == Const.DbEngineName.POSTGRES then MigrationService.requireSearchPathToSchema(RequestContext.getConn)
    MigrationService.tablesIn(RequestContext.getConn, engine).foreach {
      named =>
        throw IllegalStateException(
          s"The database holds tables ($named) but no Altitude schema, which is created only in an empty database: point the " +
            "database URL at an empty database or at Altitude's own")
    }

  /**
   * The state of the database. Refuses one that a newer build has upgraded, or has begun to upgrade. A database with no `system`
   * table has no schema yet. Any other failure to read it is rethrown: taken for a fresh database, an existing one would have
   * `all.sql` run over it.
   */
  def state: DatabaseState =
    val stored =
      txManager.asReadOnly {
        try Some(systemMetadataDao.getById(SystemMetadataDao.SYSTEM_RECORD_ID.toString))
        catch case ex: SQLException if MigrationService.isMissingTable(ex) => None
      }
    logger.debug(s"Database: ${stored.getOrElse("no schema")}. This build's schema version: $currentVersion")

    stored match
      case None => DatabaseState.Empty
      case Some(system) =>
        val latest = system.upgradingTo.getOrElse(system.version)
        if latest > currentVersion then
          val at = if system.upgradingTo.isDefined then "partly upgraded to" else "at"
          throw IllegalStateException(
            s"The database is $at schema version $latest, but this version of Altitude needs $currentVersion. Install the version " +
              "of Altitude that last used the database, or a later one")
        else if system.version == currentVersion then DatabaseState.Current
        else DatabaseState.Behind(system, isUnderWay = system.upgradingTo.isDefined)

  /** Creates the schema in an empty database. Refuses a database at another version, which only a Migration may change. */
  def ensureSchema(): Unit = state match
    case DatabaseState.Empty => createSchema()
    case DatabaseState.Current => ()
    case DatabaseState.Behind(system, _) =>
      throw IllegalStateException(
        s"The database is at schema version ${system.version}, but this version of Altitude needs $currentVersion. The " +
          "database must be upgraded first")

  /**
   * Creates the whole schema from `all.sql`, stamped with the current version (the script seeds 0), in one transaction: DDL is
   * transactional on both engines, so a failure leaves the database empty. A SQLite connection opened before the schema existed
   * registers its vector columns at its next transaction.
   */
  private def createSchema(): Unit =
    logger.info("Creating the schema of a fresh database")
    txManager.withTransaction {
      requireEmpty()
      executeCommand(schemaOf(engine))
      // A schema with no row stamped would read as a fresh database at the next start, and get the schema script run over it
      if !systemMetadataDao.updateVersion(toVersion = currentVersion) then
        throw IllegalStateException(s"No system row was stamped with schema version $currentVersion")
    }

  /** The versions that lead from the stored one to this build's, or an `IllegalStateException` if one between them is missing */
  private def versionsAfter(stored: Int): List[MigrationVersion] =
    val ahead = versions.filter(_.number > stored)
    if ahead.map(_.number) != (stored + 1 to currentVersion) then
      throw IllegalStateException(
        s"The database is at schema version $stored and this build needs $currentVersion, but the build has Migration steps " +
          s"only for versions ${versions.map(_.number).mkString("[", ", ", "]")}")
    ahead

  /**
   * Brings a database that is behind to this build's version, or goes on with a Migration that was cut off. Every script is read
   * before anything is written, and a SQLite database is copied before the first step. A failure is logged here, once, and keeps
   * what was done, so the Migration can be run again. If the copy failed, the failure is an [[altitude.core.SnapshotException]]
   * and nothing was changed. A [[stop]] ends it with [[altitude.core.MigrationStopped]]. `reporter` is told how the steps go.
   */
  def migrate(objectStores: Map[String, ObjectStore], reporter: StepReporter = StepReporter.none): Unit =
    turn.lock()
    try
      state match
        case DatabaseState.Behind(system, isUnderWay) =>
          val ahead = versionsAfter(system.version)
          val scripts = scriptsOf(ahead, system.version)
          logger.info(
            s"${if isUnderWay then "Resuming" else "Starting"} the Migration of the database from schema version " +
              s"${system.version} to $currentVersion")
          if engine == Const.DbEngineName.SQLITE && !isUnderWay then
            reporter.snapshot(DatabaseSnapshot.take(config, txManager, system.version, carryOn = () => endIfStopped()))
          txManager.withTransaction {
            // Otherwise `statusOf` could not tell an earlier Migration's steps from those of a version that this one has stamped
            if !isUnderWay then migrationStepDao.deleteUpTo(system.version)
            // Also on a resume: an older build may have begun the Migration, and stamping its version would then end it too early
            systemMetadataDao.setUpgradingTo(currentVersion)
          }
          run(ahead, scripts, StepContext(config, objectStores), reporter)
        case DatabaseState.Empty | DatabaseState.Current => logger.info("The database needs no Migration")
    catch
      // What the stop cut off, or a failure that the next start will meet again
      case NonFatal(ex) if isStopped =>
        logger.info(s"The server's stop ended the Migration of the database. ${ex.getMessage}")
        throw MigrationStopped
      case NonFatal(ex) =>
        logger.error(s"The Migration of the database stopped. ${ex.getMessage}", ex)
        throw ex
    finally turn.unlock()

  /**
   * Ends the Migration under way from another thread, for the server's stop. The copy of the database is cut off. A batch or a
   * script gets `limit` to be saved, and no other begins, nor does another Migration.
   */
  def stop(limit: FiniteDuration): Unit =
    isStopped = true
    txManager.endSnapshots()
    if !turn.tryLock() then
      logger.info(s"The Migration under way gets $limit to finish its batch or script")
      if !turn.tryLock(limit.toMillis, TimeUnit.MILLISECONDS) then
        logger.warn(s"The Migration's batch or script did not finish within $limit. It is cut off, and none of its work is saved")

  private def endIfStopped(): Unit = if isStopped then throw MigrationStopped

  /**
   * The ID of the active Admin that logs in with `login` and `password`. The database may be at any older schema version, so the
   * statement names only columns that every version keeps.
   */
  def adminOf(login: String, password: String): Option[String] =
    val (admin, passwordMatches) = UserService.checkLogin(login, password) {
      (key, byEmail) =>
        val sql = s"""
          SELECT id, password_hash
            FROM account
           WHERE ${if byEmail then "email_key" else "username_key"} = ? AND account_type = 'Admin' AND is_active
        """
        txManager.asReadOnly {
          Using.resource(RequestContext.getConn.prepareStatement(sql)) {
            statement =>
              statement.setString(1, key)
              val rows = statement.executeQuery()
              Option.when(rows.next())((rows.getString(1), rows.getString(2)))
          }
        }
    }
    admin.filter(_ => passwordMatches).map(_._1)

  /** The number of assets of the whole server. The table's name is all that the statement needs of an older schema version. */
  def assetCount: Long =
    txManager.asReadOnly {
      TransactionManager.rowsOf(RequestContext.getConn, "SELECT COUNT(*) FROM asset")(_.getLong(1)).head
    }

  /**
   * The whole plan of the Migration that `database` needs. For a Migration under way, it includes what was done so far, even in
   * versions that are already stamped.
   */
  def statusOf(database: DatabaseState.Behind): MigrationStatus =
    val DatabaseState.Behind(system, isUnderWay) = database
    val begun = begunSteps
    val steps =
      for
        MigrationVersion(number, steps) <- versions
        if number > system.version || isUnderWay && begun.keys.exists(_._1 == number)
        step <- steps
      yield
        val progress = begun.get(number -> step.key)
        val endedAt = progress.flatMap(_.endedAt)
        StepStatus(
          step.key,
          Some(number),
          step.message,
          if endedAt.isDefined then StepState.Finished else StepState.Waiting,
          done = progress.fold(0)(_.done),
          total = progress.flatMap(_.total),
          startedAt = progress.map(step => Util.instantOf(step.startedAt)),
          endedAt = endedAt.map(Util.instantOf)
        )
    val isCopied = engine == Const.DbEngineName.SQLITE
    val copy = StepStatus(
      Migrations.SNAPSHOT_KEY,
      version = None,
      Migrations.SNAPSHOT,
      if isUnderWay then StepState.Finished else StepState.Waiting)
    // The steps of the Migration's first version tell where it began, also once that version is stamped
    val beganAt = begun.keys.map(_._1 - 1).minOption.getOrElse(system.version)
    val snapshot = if isCopied && isUnderWay then DatabaseSnapshot.latest(config, beganAt) else None

    MigrationStatus(MigrationState.Waiting, snapshot.map(_.getFileName.toString), if isCopied then copy :: steps else steps)

  /** The steps that have begun, by version and key. Until a Migration begins, they are those of the one before it. */
  private def begunSteps: Map[(Int, String), StepProgress] =
    txManager.asReadOnly(migrationStepDao.getAll).map(step => (step.version, step.key) -> step).toMap

  /** The script of each script step, by its version and key */
  private def scriptsOf(ahead: List[MigrationVersion], fromVersion: Int): Map[(Int, String), String] =
    ahead.flatMap {
      case MigrationVersion(number, steps) =>
        steps.collect { case ScriptStep(key, _) => (number, key) -> script(s"$scriptsDir/$number/$key.sql", fromVersion) }
    }.toMap

  /** Runs the steps that have not ended, and stamps each version after its last one */
  private def run(
      ahead: List[MigrationVersion],
      scripts: Map[(Int, String), String],
      context: StepContext,
      reporter: StepReporter): Unit =
    val begun = begunSteps

    for MigrationVersion(number, steps) <- ahead do
      val left = steps.filterNot(step => begun.get(number -> step.key).exists(_.endedAt.isDefined))
      logger.info(s"Migrating to schema version $number: ${left.size} of ${steps.size} steps left")
      left.foreach {
        step =>
          endIfStopped()
          try
            reporter.step(number, step.key) {
              counts =>
                step match
                  case ScriptStep(key, _) => runScript(number, key, scripts(number -> key))
                  case data: DataStep => runBatches(number, data, begun.get(number -> data.key), context, counts)
            }
          catch
            // `NonFatal` leaves out a class or a native library that does not load. That would end the process, and each restart
            // would resume the step and end the same way.
            case ex @ (NonFatal(_) | _: LinkageError) =>
              throw IllegalStateException(s"Step ${step.key} of version $number failed: ${ex.getMessage}", ex)
      }
      txManager.withTransaction(requireOurs(systemMetadataDao.updateVersion(toVersion = number)))
      logger.info(s"The database is at schema version $number")

  private def runScript(version: Int, key: String, script: String): Unit =
    logger.info(s"Running step $key of version $version, a script")
    txManager.withTableRebuilds {
      migrationStepDao.begin(version, key, total = None)
      executeCommand(script)
      requireOurs(migrationStepDao.end(version, key))
    }
    logger.info(s"Finished step $key of version $version")

  /**
   * Does the batches that are left, each in one transaction with its position, and counts its items on `counts` once they are
   * saved. `begun` is the progress of a step that was cut off.
   */
  private def runBatches(
      version: Int,
      step: DataStep,
      begun: Option[StepProgress],
      context: StepContext,
      counts: TaskHandle): Unit =
    val name = s"step ${step.key} of version $version"

    @tailrec
    def goOn(from: StepProgress): Unit =
      endIfStopped()
      val saved = txManager.withTransaction {
        step.work.nextBatch(context, from.position) match
          case Some(Batch(position, done)) =>
            if from.position.contains(position) then
              throw IllegalStateException(s"A batch ended at the position where it began: $position")
            val after = from.copy(position = Some(position), done = from.done + done)
            requireOurs(migrationStepDao.saveBatch(from, position, after.done))
            Some(after)
          case None =>
            requireOurs(migrationStepDao.end(version, step.key))
            None
      }
      saved match
        case Some(after) =>
          logger.debug(s"Saved a batch of $name: ${itemsOf(after)}")
          counts.advance(after.done - from.done)
          goOn(after)
        case None => logger.info(s"Finished $name: ${itemsOf(from)}")

    val progress = begun.getOrElse {
      txManager.withTransaction(migrationStepDao.begin(version, step.key, Some(step.work.count(context))))
    }
    logger.info(s"${if begun.isDefined then "Resuming" else "Running"} $name: ${itemsOf(progress)}")
    // The total last, as only a report with a total is taken for the step's counts
    counts.advance(progress.done)
    progress.total.foreach(counts.expect(_))
    goOn(progress)

  private def itemsOf(step: StepProgress): String = s"${step.done} of ${step.total.getOrElse(0)} items done"

  /** Fails the transaction, which undoes its work, if another server has changed the step or the version since this one read it */
  private def requireOurs(isSaved: Boolean): Unit =
    if !isSaved then throw IllegalStateException("Another server is migrating the same database")

object MigrationService:
  /** The state of a database, for the build that opens it */
  enum DatabaseState:
    /** Has no schema yet */
    case Empty

    /** Is at the build's version */
    case Current

    /** Needs a Migration. `isUnderWay`: one has begun and not ended. */
    case Behind(system: SystemMetadata, isUnderWay: Boolean)

  // PostgreSQL's undefined_table; sqlite-jdbc reports a missing table as a plain SQLITE_ERROR with this message
  private def isMissingTable(ex: SQLException): Boolean =
    ex.getSQLState == "42P01" || Option(ex.getMessage).exists(_.contains("no such table"))

  /**
   * The PostgreSQL relations `c` of the current schema, the first of the search path that exists, but for an extension's own and
   * the SQL explain log's table: no `all.sql` creates that one, so a Backup that held it could not be restored
   */
  val IS_OURS: String =
    s"""c.relnamespace = quote_ident(current_schema())::regnamespace AND c.relname <> '${SqlDebugDao.TABLE}' AND NOT EXISTS (
          SELECT 1 FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')"""

  /**
   * The names in SQLite's catalog, but for its own tables', the SQL explain log's, left out as in [[IS_OURS]], and
   * sqlite-vector's, which it creates in every database it is loaded into
   */
  val IS_OURS_ON_SQLITE: String =
    raw"""name NOT LIKE 'sqlite\_%' ESCAPE '\' AND name NOT IN ('_sqliteai_vector', '${SqlDebugDao.TABLE}')"""

  /** The first column of each row `sql` answers, less the NULLs */
  private def firstColumn(conn: Connection, sql: String): List[String] =
    TransactionManager.rowsOf(conn, sql)(row => Option(row.getString(1))).flatten

  /**
   * The names of a few of the tables and views in the schema that `all.sql` creates into, to show; None if there are none. On
   * PostgreSQL an extension's own do not count (`pg_stat_statements`' views, PostGIS' table); on SQLite neither do those that
   * [[IS_OURS_ON_SQLITE]] leaves out.
   */
  def tablesIn(conn: Connection, engine: String): Option[String] =
    // One more than is shown, to know whether there are more
    val tables = firstColumn(
      conn,
      engine match
        case Const.DbEngineName.POSTGRES =>
          s"""SELECT format('%s.%s', c.relnamespace::regnamespace, c.relname) FROM pg_class c
            WHERE $IS_OURS AND c.relkind IN ('r', 'p', 'v', 'm', 'f')
            ORDER BY 1 LIMIT 6"""
        case _ =>
          s"SELECT name FROM sqlite_master WHERE type IN ('table', 'view') AND $IS_OURS_ON_SQLITE ORDER BY 1 LIMIT 6"
    )

    Option.when(tables.nonEmpty)(tables.take(5).mkString(", ") + (if tables.size > 5 then ", …" else ""))

  /**
   * PostgreSQL: refuses a search path that names no schema that exists, or that leads past a schema holding a `system` table (a
   * role whose search path changed since the first start)
   */
  def requireSearchPathToSchema(conn: Connection): Unit =
    val searchPath = firstColumn(conn, "SELECT current_setting('search_path')").mkString
    if firstColumn(conn, "SELECT current_schema()").isEmpty then
      throw IllegalStateException(
        s"No schema of the search path ($searchPath) exists, so there is none to create Altitude's schema in: set the role's " +
          "search_path to a schema that exists, such as public")

    val elsewhere = firstColumn(
      conn,
      """SELECT n.nspname
           FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
          WHERE c.relname = 'system' AND c.relkind IN ('r', 'p')
            AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname <> current_schema()
          ORDER BY 1"""
    )
    if elsewhere.nonEmpty then
      throw IllegalStateException(
        s"Altitude's system table is in the schema ${elsewhere.mkString(", ")}, which the search path ($searchPath) does not " +
          "lead to: set the role's search_path to lead to it, or point the database URL at an empty database")
