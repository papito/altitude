package altitude.core.service

import java.time.Duration
import java.time.Instant
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.dao.SqlDebugDao
import altitude.core.models.SqlDebugEntry
import altitude.core.models.SqlDebugQuery
import altitude.core.transactions.SqlExplainer
import altitude.core.transactions.TransactionManager

object SqlDebugService:
  /** How long a stop waits for the last saves */
  private val STOP_WAIT = Duration.ofSeconds(5)

  /** How many queries are listed at once */
  val MAX_LISTED = 150

/**
 * Saves what the `explainer` logs in a table, if there is an explainer. A separate thread saves the entries: the query's own
 * transaction may be read-only or roll back, and on SQLite may hold the only write connection.
 */
class SqlDebugService(txManager: TransactionManager, sqlDebugDao: SqlDebugDao, explainer: Option[SqlExplainer]):
  import SqlDebugService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  @volatile private var saving: Option[Thread] = None

  /** Recreates the table, then saves the entries logged so far and each new one. With the log off, only drops the table. */
  def start(): Unit =
    txManager.withTransaction {
      sqlDebugDao.drop()
      if explainer.isDefined then sqlDebugDao.create()
    }
    saving = explainer.map(log => Thread.ofVirtual().name("sql-debug").start(() => log.entries.foreach(save)))

  /** Closes the log and waits up to `STOP_WAIT` for its remaining entries to be saved */
  def stop(): Unit =
    explainer.foreach(_.close())
    if !saving.forall(_.join(STOP_WAIT)) then logger.warn("The last entries of the SQL explain log were not saved in time")

  /**
   * The queries that ran last, latest first: all of them, or only the writes or the reads, and only those that ran `since` then.
   * Leaves out a query whose entry is not saved yet. None if the log is off.
   */
  def queries(
      isWrite: Option[Boolean] = None,
      since: Option[Instant] = None,
      limit: Int = MAX_LISTED): Option[List[SqlDebugQuery]] =
    explainer.map {
      log =>
        val runs = log.lastRuns(isWrite, since, limit)
        val entries = txManager.asReadOnly(sqlDebugDao.byNumber(runs.map((number, _) => number)))
        for
          (number, ranAt) <- runs
          entry <- entries.get(number)
        yield SqlDebugQuery(entry, ranAt)
    }

  /** Empties the table and forgets the queries, so that the next run of each is logged as new. Does nothing with the log off. */
  def clear(): Unit =
    explainer.foreach {
      log =>
        txManager.withTransaction(sqlDebugDao.deleteAll())
        // Last: a query logged before this is only logged again, but one whose row went and is not forgotten never would be
        log.forget()
        logger.info("Cleared the SQL explain log")
    }

  private def save(entry: SqlDebugEntry): Unit =
    try txManager.withTransaction(sqlDebugDao.add(entry)): Unit
    catch case NonFatal(e) => logger.warn(s"Could not save entry #${entry.number} of the SQL explain log: ${e.getMessage}")
