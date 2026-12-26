package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class ExternalRemovalRow[T[_]](
    repositoryId: T[String],
    externalFolderId: T[String],
    removedAt: T[OffsetDateTime],
    lostAt: T[OffsetDateTime],
    assets: T[Int],
    files: T[Int])

object ExternalRemovalRow extends Table[ExternalRemovalRow]:
  override def tableName: String = "external_removal"
