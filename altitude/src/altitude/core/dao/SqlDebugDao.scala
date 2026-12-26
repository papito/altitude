package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.SqlDebugEntry

object SqlDebugDao:
  val TABLE = "dev_sql_debug"

/** The SQL explain log's table. It is in neither `all.sql`, as only a dev start creates it */
trait SqlDebugDao extends BaseDao[SqlDebugEntry]:
  /** Drops the table, if it is there */
  def drop(): Unit

  def create(): Unit

  def deleteAll(): Unit

  /** The entries that have these numbers, each by its number */
  def byNumber(numbers: List[Int]): Map[Int, SqlDebugEntry]
