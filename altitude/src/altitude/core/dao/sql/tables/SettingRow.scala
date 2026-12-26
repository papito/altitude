package altitude.core.dao.sql.tables

import scalasql.Table

case class SettingRow[T[_]](name: T[String], value: T[String], defaultValue: T[String])

object SettingRow extends Table[SettingRow]:
  override def tableName: String = "setting"
