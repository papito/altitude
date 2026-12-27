package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.SqlDebugEntry

object SqlDebugDao:
  val TABLE = "dev_sql_debug"

trait SqlDebugDao extends BaseDao[SqlDebugEntry]:
  def drop(): Unit

  def create(): Unit

  def deleteAll(): Unit

  def byNumber(numbers: List[Int]): Map[Int, SqlDebugEntry]
