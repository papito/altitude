package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.OffsetDateTime
import java.time.ZoneOffset
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.tables.AccountSessionRow
import altitude.core.models.AccountSession

abstract class AccountSessionDao(override val config: Config)
  extends BaseDao[AccountSession]
  with altitude.core.dao.AccountSessionDao:

  final override val tableName = "account_session"

  // Read before a request has its Library
  final override protected val repositoryScoped = false

  final override type Row[T[_]] = AccountSessionRow[T]
  final override protected def table: Table[Row] = AccountSessionRow

  override protected def toModel(row: AccountSessionRow[Sc]): AccountSession =
    AccountSession(tokenHash = row.tokenHash, accountId = row.accountId, expiresAt = toLocalDateTime(row.expiresAt))

  override protected def makeModel(rec: Map[String, AnyRef]): AccountSession =
    AccountSession(
      tokenHash = rec(FieldConst.AccountSession.TOKEN_HASH).asInstanceOf[String],
      accountId = rec(FieldConst.AccountSession.ACCOUNT_ID).asInstanceOf[String],
      expiresAt = getDateTimeField(rec.get(FieldConst.AccountSession.EXPIRES_AT)).get
    )

  override def add(session: AccountSession): AccountSession =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.AccountSession.TOKEN_HASH}, ${FieldConst.AccountSession.ACCOUNT_ID},
                                ${FieldConst.AccountSession.EXPIRES_AT})
             VALUES (?, ?, ?)
    """
    addRecord(sql, List(session.tokenHash, session.accountId, nativeUtcTimestamp(session.expiresAt.atOffset(ZoneOffset.UTC))))
    session

  override def getByTokenHash(tokenHash: String): Option[AccountSession] =
    import dialect.*
    Db.read(dialect)(_.run(table.select.filter(_.tokenHash === tokenHash))).headOption.map(toModel)

  override def deleteByTokenHash(tokenHash: String): Int =
    updateByBySql(s"DELETE FROM $tableName WHERE ${FieldConst.AccountSession.TOKEN_HASH} = ?", List(tokenHash))

  override def deleteByAccount(accountId: String): Int =
    updateByBySql(s"DELETE FROM $tableName WHERE ${FieldConst.AccountSession.ACCOUNT_ID} = ?", List(accountId))

  override def deleteExpired(accountId: String, now: OffsetDateTime): Int =
    val sql = s"""
        DELETE FROM $tableName
         WHERE ${FieldConst.AccountSession.ACCOUNT_ID} = ? AND ${FieldConst.AccountSession.EXPIRES_AT} <= ?
    """
    updateByBySql(sql, List(accountId, nativeUtcTimestamp(now)))
