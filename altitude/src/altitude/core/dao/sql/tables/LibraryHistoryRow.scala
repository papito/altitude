package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class LibraryHistoryRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    action: T[String],
    actorId: T[Option[String]],
    actor: T[Option[String]],
    assets: T[Option[Int]],
    names: T[String],
    detail: T[String],
    undoesId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object LibraryHistoryRow extends Table[LibraryHistoryRow]:
  override def tableName: String = "library_history"
