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
  private val STOP_WAIT = Duration.ofSeconds(5)

  val MAX_LISTED = 150

class SqlDebugService(txManager: TransactionManager, sqlDebugDao: SqlDebugDao, explainer: Option[SqlExplainer]):
  import SqlDebugService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  @volatile private var saving: Option[Thread] = None

  def start(): Unit =
    txManager.withTransaction {
      sqlDebugDao.drop()
      if explainer.isDefined then sqlDebugDao.create()
    }
    // A query's own transaction may be read-only or roll back, and on SQLite may hold the only write connection
    saving = explainer.map(log => Thread.ofVirtual().name("sql-debug").start(() => log.entries.foreach(save)))

  def stop(): Unit =
    explainer.foreach(_.close())
    if !saving.forall(_.join(STOP_WAIT)) then logger.warn("The last entries of the SQL explain log were not saved in time")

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

  def clear(): Unit =
    explainer.foreach {
      log =>
        txManager.withTransaction(sqlDebugDao.deleteAll())
        // If forgotten first, a query that ran before the delete would lose its new row and never be logged again
        log.forget()
        logger.info("Cleared the SQL explain log")
    }

  private def save(entry: SqlDebugEntry): Unit =
    try txManager.withTransaction(sqlDebugDao.add(entry)): Unit
    catch case NonFatal(e) => logger.warn(s"Could not save entry #${entry.number} of the SQL explain log: ${e.getMessage}")
