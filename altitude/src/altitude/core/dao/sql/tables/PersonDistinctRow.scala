package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class PersonDistinctRow[T[_]](
    repositoryId: T[String],
    personId: T[String],
    otherPersonId: T[String],
    createdAt: T[Option[OffsetDateTime]])

object PersonDistinctRow extends Table[PersonDistinctRow]:
  override def tableName: String = "person_distinct"
