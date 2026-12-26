package altitude.core.dao.sql.tables

import scalasql.Table

case class StatRow[T[_]](repositoryId: T[String], dimension: T[String], dimVal: T[Long])

object StatRow extends Table[StatRow]:
  override def tableName: String = "stats"
