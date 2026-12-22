package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

/**
 * The `recoverable_membership` table: the album and Location memberships that assets left for the Trash or as Recoverable assets,
 * one of either kind a row
 */
case class RecoverableMembershipRow[T[_]](
    repositoryId: T[String],
    assetId: T[String],
    albumId: T[Option[String]],
    locationId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object RecoverableMembershipRow extends Table[RecoverableMembershipRow]:
  override def tableName: String = "recoverable_membership"
