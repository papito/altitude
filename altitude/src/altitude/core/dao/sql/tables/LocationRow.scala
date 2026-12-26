package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Bytes
import scalasql.Table

case class LocationRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    categoryId: T[Option[String]],
    kind: T[String],
    name: T[String],
    nameKey: T[String],
    nameSort: T[Bytes],
    latitude: T[Option[Double]],
    longitude: T[Option[Double]],
    isTriaged: T[Boolean],
    createdAt: T[Option[OffsetDateTime]])

object LocationRow extends Table[LocationRow]:
  override def tableName: String = "location"
