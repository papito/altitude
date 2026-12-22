package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

/** The `external_history_file` table: the files of each entry of the External folder history. `params` is JSON text. */
case class ExternalHistoryFileRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    entryId: T[String],
    relPath: T[String],
    assetId: T[Option[String]],
    reason: T[Option[String]],
    params: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object ExternalHistoryFileRow extends Table[ExternalHistoryFileRow]:
  override def tableName: String = "external_history_file"
