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
  /** What a stop waits for the last entries to be saved */
  private val STOP_WAIT = Duration.ofSeconds(5)

/**
 * Keeps what the `explainer` logs in a table, where there is one. A thread of its own saves the entries, as the one that runs a
 * query is in a transaction that may be read-only or roll back, and on SQLite may hold the one write connection.
 */
class SqlDebugService(txManager: TransactionManager, sqlDebugDao: SqlDebugDao, explainer: Option[SqlExplainer]):
  import SqlDebugService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  @volatile private var saving: Option[Thread] = None

  /** Makes the table anew and saves each entry from then on, with those logged before. With the log off it only drops the table. */
  def start(): Unit =
    txManager.withTransaction {
      sqlDebugDao.drop()
      if explainer.isDefined then sqlDebugDao.create()
    }
    saving = explainer.map(log => Thread.ofVirtual().name("sql-debug").start(() => log.entries.foreach(save)))

  /** Ends the log, and waits a while for what it still holds to be saved */
  def stop(): Unit =
    explainer.foreach(_.close())
    if !saving.forall(_.join(STOP_WAIT)) then logger.warn("The last entries of the SQL explain log were not saved in time")

  /** The entries, the last one first; None with the log off */
  def entries: Option[List[SqlDebugEntry]] = explainer.map(_ => txManager.asReadOnly(sqlDebugDao.newestFirst))

  private def save(entry: SqlDebugEntry): Unit =
    try txManager.withTransaction(sqlDebugDao.add(entry)): Unit
    catch case NonFatal(e) => logger.warn(s"Could not save entry #${entry.number} of the SQL explain log: ${e.getMessage}")
