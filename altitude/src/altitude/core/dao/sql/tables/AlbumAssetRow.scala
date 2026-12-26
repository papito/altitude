package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class AlbumAssetRow[T[_]](
    repositoryId: T[String],
    albumId: T[String],
    assetId: T[String],
    createdAt: T[Option[OffsetDateTime]])

object AlbumAssetRow extends Table[AlbumAssetRow]:
  override def tableName: String = "album_asset"
