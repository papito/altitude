package altitude.core.dao.sql.tables

import scalasql.Table

import altitude.core.dao.SqlDebugDao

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
