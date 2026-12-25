package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSession

/** Not scoped to a Library: a session is its account's in every one */
trait AccountSessionDao extends BaseDao[AccountSession]:

  /** The session of the token hash, expired or not */
  def getByTokenHash(tokenHash: String): Option[AccountSession]

  /** Returns how many rows changed */
  def deleteByTokenHash(tokenHash: String): Int

  /** Returns how many rows changed */
  def deleteByAccount(accountId: String): Int

  /** Deletes the account's sessions that have expired at `now`. Returns how many rows changed. */
  def deleteExpired(accountId: String, now: OffsetDateTime): Int
