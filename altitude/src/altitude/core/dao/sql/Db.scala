package altitude.core.dao.sql

import java.sql.SQLException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import scalasql.core.Context
import scalasql.dialects.Dialect

import altitude.core.QueryTimeoutException
import altitude.core.RequestContext

/**
 * The DAO layer's ScalaSql entry point. It runs on the request's connection and never opens, commits or closes one. A `DbApi` is
 * a cheap wrapper built per call and never closed: closing it would close the transaction's connection.
 */
object Db:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** Logs every statement ScalaSql runs */
  val config: scalasql.Config = new scalasql.Config:
    override def logSql(sql: String, file: String, line: Int): Unit =
      logger.trace(s"SQL: $sql ($file:$line)")

  /** The SQLSTATE of a statement PostgreSQL cancelled, as it does one that runs past its `statement_timeout` */
  private val QUERY_CANCELED = "57014"

  /** One read query, counted as the raw paths count theirs, and [[withinTimeLimit]] as theirs are */
  def read[R](dialect: Dialect)(f: scalasql.DbApi => R): R =
    RequestContext.readQueryCount.value = RequestContext.readQueryCount.value + 1
    withinTimeLimit(f(api(dialect)))

  /**
   * Runs a read, typed ([[read]]) or raw (`BaseDao.runQuery`): a statement cancelled at its time limit is a
   * [[QueryTimeoutException]], and any other failure is thrown as it is
   */
  def withinTimeLimit[R](read: => R): R =
    try read
    catch
      case ex: SQLException if ex.getSQLState == QUERY_CANCELED =>
        logger.warn(s"A read statement ran past its time limit: ${ex.getMessage}")
        throw QueryTimeoutException(ex.getMessage)

  /** One write query */
  def write[R](dialect: Dialect)(f: scalasql.DbApi => R): R = f(api(dialect))

  /** The context a typed query renders in when it is spliced into a hand-written statement */
  def rootContext(dialect: Dialect): Context =
    Context.Impl(Map(), Map(), valueMarker = false, config, dialect)

  /** Renders a typed query to a fragment that carries its own bind values */
  def render(query: scalasql.core.SqlStr.Renderable, dialect: Dialect): scalasql.SqlStr =
    scalasql.core.SqlStr.Renderable.renderSql(query)(rootContext(dialect))

  private def api(dialect: Dialect): scalasql.DbApi =
    new scalasql.core.DbApi.Impl(RequestContext.getConn, config, dialect, Nil, autoCommit = false)
