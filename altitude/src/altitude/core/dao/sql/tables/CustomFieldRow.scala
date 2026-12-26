package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Bytes
import scalasql.Table

case class CustomFieldRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    name: T[String],
    nameKey: T[String],
    nameSort: T[Bytes],
    fieldType: T[String],
    color: T[Option[String]],
    isMultiple: T[Boolean],
    hasPresets: T[Boolean],
    createdAt: T[Option[OffsetDateTime]])

object CustomFieldRow extends Table[CustomFieldRow]:
  override def tableName: String = "custom_field"
