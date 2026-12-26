package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class RecoverableCoverRow[T[_]](
    repositoryId: T[String],
    personId: T[String],
    faceId: T[String],
    givenFaceId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object RecoverableCoverRow extends Table[RecoverableCoverRow]:
  override def tableName: String = "recoverable_cover"
