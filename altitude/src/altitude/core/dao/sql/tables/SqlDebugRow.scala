package altitude.core.dao.sql.tables

import scalasql.Table

import altitude.core.dao.SqlDebugDao

/** The `dev_sql_debug` table: the queries of the SQL explain log. `SqlDebugDao` creates it, and no `all.sql` does. */
case class SqlDebugRow[T[_]](
    number: T[Int],
    explainedAt: T[String],
    origin: T[Option[String]],
    caller: T[Option[String]],
    statement: T[String],
    runnable: T[Option[String]],
    plan: T[String])

object SqlDebugRow extends Table[SqlDebugRow]:
  override def tableName: String = SqlDebugDao.TABLE
