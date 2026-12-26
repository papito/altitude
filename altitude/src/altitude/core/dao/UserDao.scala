package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.User

object UserDao:
  val EMAIL_KEY_INDEX: BaseDao.UniqueIndex = BaseDao.UniqueIndex("account_01", "account.email_key")
  val USERNAME_KEY_INDEX: BaseDao.UniqueIndex = BaseDao.UniqueIndex("account_02", "account.username_key")

trait UserDao extends BaseDao[User]:
  def addUser(user: User, passwordHash: String): User

  def getWithPasswordHash(key: String, byEmail: Boolean): Option[(User, String)]

  def lockWithPasswordHash(id: String): Option[(User, String)]

  def lockById(id: String): User =
    lockWithPasswordHash(id).map(_._1).getOrElse(throw altitude.core.NotFoundException(s"No account [$id]"))

  def shareLock(id: String): Option[User]

  def getAll: List[User]

  def getCreatedBy(accountId: String): List[User]

  def lockGrantees(creatorId: Option[String]): List[User]

  def lockActiveAdmins(): List[User]

  def update(account: User): Int

  def setActive(id: String, active: Boolean): Int

  def setPasswordHash(id: String, passwordHash: String): Int

  def replacePasswordHash(id: String, from: String, to: String): Int

  def recordLogin(id: String): Unit

  def getShortcuts(id: String): Option[String]

  def lockShortcuts(id: String): Option[String]

  def setShortcuts(id: String, json: String): Int

  def rememberLastActiveRepository(userId: String, repoId: String): Boolean
