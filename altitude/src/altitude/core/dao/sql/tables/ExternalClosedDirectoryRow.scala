package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

/** The `external_closed_directory` table, which the DAO of the External folders reads and writes beside theirs */
case class ExternalClosedDirectoryRow[T[_]](
    repositoryId: T[String],
    externalFolderId: T[String],
    relPath: T[String],
    look: T[Long],
    foundAt: T[OffsetDateTime])

object ExternalClosedDirectoryRow extends Table[ExternalClosedDirectoryRow]:
  override def tableName: String = "external_closed_directory"
