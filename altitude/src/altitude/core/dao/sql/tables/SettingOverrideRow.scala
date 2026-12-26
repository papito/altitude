package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class SettingOverrideRow[T[_]](
    repositoryId: T[String],
    name: T[String],
    value: T[String],
    createdAt: T[Option[OffsetDateTime]])

object SettingOverrideRow extends Table[SettingOverrideRow]:
  override def tableName: String = "setting_override"
