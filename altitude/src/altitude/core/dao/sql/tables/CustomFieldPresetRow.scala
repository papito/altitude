package altitude.core.dao.sql.tables

import java.time.LocalDate
import java.time.OffsetDateTime
import scalasql.Table

/** The `custom_field_preset` table: the Presets of the Custom fields, each with its value in the column of its field's type */
case class CustomFieldPresetRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    fieldId: T[String],
    position: T[Int],
    valueText: T[Option[String]],
    valueNumber: T[Option[BigDecimal]],
    valueDate: T[Option[LocalDate]],
    valueKey: T[String],
    createdAt: T[Option[OffsetDateTime]])

object CustomFieldPresetRow extends Table[CustomFieldPresetRow]:
  override def tableName: String = "custom_field_preset"
