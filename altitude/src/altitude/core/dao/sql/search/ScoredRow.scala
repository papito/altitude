package altitude.core.dao.sql.search

import java.time.LocalDate
import java.time.LocalDateTime
import scalasql.Table

private[search] case class ScoredRow[T[_]](
    id: T[String],
    day: T[Option[LocalDate]],
    sortValue: T[Int],
    secondSortValue: T[Option[LocalDateTime]])

private[search] object ScoredRow extends Table[ScoredRow]:
  override def tableName: String = "scored"
