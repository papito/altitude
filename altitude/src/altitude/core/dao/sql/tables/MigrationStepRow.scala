package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class MigrationStepRow[T[_]](
    version: T[Int],
    key: T[String],
    position: T[Option[String]],
    done: T[Int],
    total: T[Option[Int]],
    startedAt: T[OffsetDateTime],
    endedAt: T[Option[OffsetDateTime]])

object MigrationStepRow extends Table[MigrationStepRow]:
  override def tableName: String = "migration_step"
