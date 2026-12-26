package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSession

trait AccountSessionDao extends BaseDao[AccountSession]:

  def getByTokenHash(tokenHash: String): Option[AccountSession]

  def deleteByTokenHash(tokenHash: String): Int

  def deleteByAccount(accountId: String): Int

  def deleteExpired(accountId: String, now: OffsetDateTime): Int
