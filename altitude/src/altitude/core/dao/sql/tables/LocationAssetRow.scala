package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class LocationAssetRow[T[_]](
    repositoryId: T[String],
    locationId: T[String],
    assetId: T[String],
    createdAt: T[Option[OffsetDateTime]])

object LocationAssetRow extends Table[LocationAssetRow]:
  override def tableName: String = "location_asset"
