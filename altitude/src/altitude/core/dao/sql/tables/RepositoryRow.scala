package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class RepositoryRow[T[_]](
    id: T[String],
    name: T[String],
    nameKey: T[String],
    description: T[Option[String]],
    rootFolderId: T[String],
    fileStoreType: T[String],
    fileStoreConfig: T[String],
    isDeleted: T[Boolean],
    createdAt: T[Option[OffsetDateTime]])

object RepositoryRow extends Table[RepositoryRow]:
  override def tableName: String = "repository"
