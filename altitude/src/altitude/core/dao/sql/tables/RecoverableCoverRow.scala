package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

/**
 * The `recoverable_cover` table: the covers moved off the Faces of assets in the Trash and of Recoverable assets, each with the
 * one given in its place
 */
case class RecoverableCoverRow[T[_]](
    repositoryId: T[String],
    personId: T[String],
    faceId: T[String],
    givenFaceId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object RecoverableCoverRow extends Table[RecoverableCoverRow]:
  override def tableName: String = "recoverable_cover"
