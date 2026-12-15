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
  /** Whether the account may own a scanned directory, and so the assets its scans bring in */
  def mayOwn(account: User): Boolean = account.isActive && account.accountType == AccountType.Admin

/**
 * The rules of the owner of a scanned directory, the account whose the assets of its scans are, which must be an active Admin: a
 * directory is paused when its owner is deactivated or demoted, passes to the Admin who deletes its owner, and is taken over by
 * the Admin who resumes it. `dao` holds one kind of them, and `named` is what the log calls one, its plural made with an "s".
 * `pausedForOwner` is told of a scan's pause of one for its owner ([[pauseFor]]), in its transaction: the directory's ID, the
 * owner as the account is then, and the reason.
 *
 * An account write locks the accounts first and then the rows they own, so whatever writes such a row with a reference to an
 * account share-locks the account before the row (**Lock order** in `docs/concurrency.md`).
 */
class OwnerRules(
    app: Altitude,
    dao: AdminOwnedDao,
    named: String,
    pausedForOwner: (String, User, String) => Unit = (_, _, _) => ()):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager

  /**
   * Share-locks the context account (`UserService.lockActor`), which an add makes the owner and an edit or a resume may, so each
   * takes its turn with a write of that account. Called before the row is locked or written, and after every turn
   * (`advisoryLock`) the add or the edit takes. An editor deactivated, deleted or demoted by then is refused, since an owner must
   * be an active Admin.
   */
  def lockEditor(): Unit =
    app.service.user.lockActor(RequestContext.getAccount.persistedId, mustBeAdmin = true): Unit

  /**
   * Gives one that is being resumed to the context account when its owner can no longer own it (which paused it), since the
   * assets it brings in need an owner. The caller has share-locked the editor ([[lockEditor]]), then locked the row, and
   * `ownerId` is the owner as that lock found it: an edit committed meanwhile made its editor, an active Admin, the owner, which
   * stands.
   */
  def takeOver(id: String, ownerId: String): Unit =
    txManager.withTransaction {
      if !OwnerRules.mayOwn(app.DAO.user.getById(ownerId)) then
        val owner = RequestContext.getAccount
        dao.setOwner(id, owner.persistedId): Unit
        logger.info(s"$named [$id] is owned by account [${owner.persistedId}] from here on, who resumed it")
    }

  /**
   * Pauses one whose owner, as a scan read it, can no longer own it, as the account change would have, and returns the reason.
   * The owner is share-locked and read again first, before the row, so an account write of it either committed and is read here
   * or waits for the pause. None, pausing nothing, when the owner may own it again (reactivated, promoted), or when it is no
   * longer theirs or unpaused, as the scan read it: an Admin who edited or resumed it since owns it now, or one paused it.
   */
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

  /** Pauses every one the account owns, in every Library, in the transaction that deactivates or demotes it */
  def pauseOwnedBy(accountId: String, reason: String): Unit =
    txManager.withTransaction {
      val paused = dao.pauseOwnedBy(accountId, reason)
      if paused > 0 then logger.info(s"Paused $paused ${named}s of account [$accountId]: $reason")
    }

  /** Gives every one of a deleted account, in every Library, to the Admin who deletes it, in that transaction */
  def passOn(fromAccountId: String, toAccountId: String): Unit =
    txManager.withTransaction {
      val passed = dao.reassignOwner(fromAccountId, toAccountId)
      if passed > 0 then logger.info(s"$passed ${named}s of account [$fromAccountId] pass to account [$toAccountId]")
    }
