package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

/** The `setting_override` table: a Library's own value of a Library-scoped Setting, as text, keyed by the Setting's name */
case class SettingOverrideRow[T[_]](
    repositoryId: T[String],
    name: T[String],
    value: T[String],
    createdAt: T[Option[OffsetDateTime]])

object SettingOverrideRow extends Table[SettingOverrideRow]:
  override def tableName: String = "setting_override"
