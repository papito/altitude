package altitude.core.dao.sql.search

import scalasql.Table

private[search] case class DescribedRow[T[_]](id: T[String], similarity: T[Double])

private[search] object DescribedRow extends Table[DescribedRow]:
  override def tableName: String = "described"
