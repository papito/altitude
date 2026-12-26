package altitude.core.dao.sql

import java.sql.SQLException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import scalasql.core.Context
import scalasql.dialects.Dialect

import altitude.core.QueryTimeoutException
import altitude.core.RequestContext

object Db:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val config: scalasql.Config = new scalasql.Config:
    override def logSql(sql: String, file: String, line: Int): Unit =
      logger.trace(s"SQL: $sql ($file:$line)")

  private val QUERY_CANCELED = "57014"

  def read[R](dialect: Dialect)(f: scalasql.DbApi => R): R =
    RequestContext.readQueryCount.value = RequestContext.readQueryCount.value + 1
    withinTimeLimit(f(api(dialect)))

  def withinTimeLimit[R](read: => R): R =
    try read
    catch
      case ex: SQLException if ex.getSQLState == QUERY_CANCELED =>
        logger.warn(s"A read statement ran past its time limit: ${ex.getMessage}")
        throw QueryTimeoutException(ex.getMessage)

  def write[R](dialect: Dialect)(f: scalasql.DbApi => R): R = f(api(dialect))

  def rootContext(dialect: Dialect): Context =
    Context.Impl(Map(), Map(), valueMarker = false, config, dialect)

  def render(query: scalasql.core.SqlStr.Renderable, dialect: Dialect): scalasql.SqlStr =
    scalasql.core.SqlStr.Renderable.renderSql(query)(rootContext(dialect))

  // Never close a `DbApi`: ScalaSql closes the connection with it, here the one of the open transaction
  private def api(dialect: Dialect): scalasql.DbApi =
    new scalasql.core.DbApi.Impl(RequestContext.getConn, config, dialect, Nil, autoCommit = false)
