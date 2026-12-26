package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class RecoverableMembershipRow[T[_]](
    repositoryId: T[String],
    assetId: T[String],
    albumId: T[Option[String]],
    locationId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]])

object RecoverableMembershipRow extends Table[RecoverableMembershipRow]:
  override def tableName: String = "recoverable_membership"
