package altitude.core.service.scan

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.AdminOwnedDao
import altitude.core.models.AccountType
import altitude.core.models.User
import altitude.core.transactions.TransactionManager

object OwnerRules:
  def mayOwn(account: User): Boolean = account.isActive && account.accountType == AccountType.Admin

class OwnerRules(
    app: Altitude,
    dao: AdminOwnedDao,
    named: String,
    pausedForOwner: (String, User, String) => Unit = (_, _, _) => ()):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager

  def lockEditor(): Unit =
    app.service.user.lockActor(RequestContext.getAccount.persistedId, mustBeAdmin = true): Unit

  def takeOver(id: String, ownerId: String): Unit =
    txManager.withTransaction {
      if !OwnerRules.mayOwn(app.DAO.user.getById(ownerId)) then
        val owner = RequestContext.getAccount
        dao.setOwner(id, owner.persistedId): Unit
        logger.info(s"$named [$id] is owned by account [${owner.persistedId}] from here on, who resumed it")
    }

  def pauseFor(id: String, owner: User): Option[String] =
    txManager.withTransaction {
      val now = app.DAO.user.shareLock(owner.persistedId)
      if now.exists(OwnerRules.mayOwn) then None
      else
        val R = Const.ScannedDirectory
        val reason = if now.exists(_.isActive) then R.OWNER_DEMOTED else R.OWNER_DEACTIVATED
        val isPaused = dao.pauseForOwner(id, owner.persistedId, reason) > 0
        if isPaused then pausedForOwner(id, now.getOrElse(owner), reason)
        Option.when(isPaused)(reason)
    }

  def pauseOwnedBy(accountId: String, reason: String): Unit =
    txManager.withTransaction {
      val paused = dao.pauseOwnedBy(accountId, reason)
      if paused > 0 then logger.info(s"Paused $paused ${named}s of account [$accountId]: $reason")
    }

  def passOn(fromAccountId: String, toAccountId: String): Unit =
    txManager.withTransaction {
      val passed = dao.reassignOwner(fromAccountId, toAccountId)
      if passed > 0 then logger.info(s"$passed ${named}s of account [$fromAccountId] pass to account [$toAccountId]")
    }
