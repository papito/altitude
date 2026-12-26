package altitude.core.dao.sql.tables

import java.time.LocalDate
import java.time.OffsetDateTime
import scalasql.Table

case class CustomFieldValueRow[T[_]](
    repositoryId: T[String],
    assetId: T[String],
    fieldId: T[String],
    presetId: T[Option[String]],
    valueText: T[Option[String]],
    valueNumber: T[Option[BigDecimal]],
    valueDate: T[Option[LocalDate]],
    valueBoolean: T[Option[Boolean]],
    valueKey: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object CustomFieldValueRow extends Table[CustomFieldValueRow]:
  override def tableName: String = "custom_field_value"
