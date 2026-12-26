package altitude.core.dao.sql.tables

import scalasql.Table

case class SystemRow[T[_]](
    id: T[Int],
    version: T[Int],
    isInitialized: T[Boolean],
    signingKey: T[Option[String]],
    serverId: T[Option[String]],
    upgradingTo: T[Option[Int]])

object SystemRow extends Table[SystemRow]:
  override def tableName: String = "system"
