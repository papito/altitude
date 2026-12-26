package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class AccountSessionRow[T[_]](tokenHash: T[String], accountId: T[String], expiresAt: T[OffsetDateTime])

object AccountSessionRow extends Table[AccountSessionRow]:
  override def tableName: String = "account_session"
