package altitude.core.service

import java.time.Duration
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.dao.SqlDebugDao
import altitude.core.models.SqlDebugEntry
import altitude.core.transactions.SqlExplainer
import altitude.core.transactions.TransactionManager

object SqlDebugService:
  /** How long a stop waits for the last saves */
  private val STOP_WAIT = Duration.ofSeconds(5)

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

  /** The entries, newest first; None if the log is off */
  def entries: Option[List[SqlDebugEntry]] = explainer.map(_ => txManager.asReadOnly(sqlDebugDao.newestFirst))

  private def save(entry: SqlDebugEntry): Unit =
    try txManager.withTransaction(sqlDebugDao.add(entry)): Unit
    catch case NonFatal(e) => logger.warn(s"Could not save entry #${entry.number} of the SQL explain log: ${e.getMessage}")
