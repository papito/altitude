package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

/** The `external_history` table: the entries of the External folder history. `actor` and `params` are JSON text. */
case class ExternalHistoryRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    externalFolderId: T[String],
    name: T[String],
    path: T[String],
    kind: T[String],
    actor: T[Option[String]],
    reason: T[Option[String]],
    params: T[Option[String]],
    assets: T[Option[Int]],
    createdAt: T[Option[OffsetDateTime]])

object ExternalHistoryRow extends Table[ExternalHistoryRow]:
  override def tableName: String = "external_history"
