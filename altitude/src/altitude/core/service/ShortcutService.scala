package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.Validators
import altitude.core.dao.UserDao
import altitude.core.models.Shortcut
import altitude.core.models.ShortcutChange
import altitude.core.models.ShortcutKeys
import altitude.core.models.Shortcuts
import altitude.core.transactions.TransactionManager

class ShortcutService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: UserDao = app.DAO.user
  private val txManager: TransactionManager = app.txManager

  def keysOf(accountId: String): ShortcutKeys =
    txManager.asReadOnly {
      ShortcutKeys.parse(dao.getShortcuts(accountId).getOrElse(throw NotFoundException(s"No account [$accountId]")))
    }

  def ofRequest: ShortcutKeys =
    RequestContext.shortcutKeys.value.getOrElse {
      val keys = keysOf(RequestContext.getAccount.persistedId)
      RequestContext.shortcutKeys.value = Some(keys)
      keys
    }

  def change(accountId: String, shortcutId: String, keys: String): ShortcutChange =
    val shortcut = shortcutOf(shortcutId)
    write(accountId, shortcut) {
      current =>
        current.change(shortcut, keys) match
          case Right(changed) => changed
          case Left(why) => throw Validators.refusal(Api.Field.Shortcut.KEYS, why)
    }

  def reset(accountId: String, shortcutId: String): ShortcutChange =
    val shortcut = shortcutOf(shortcutId)
    write(accountId, shortcut) {
      current =>
        current.taken(shortcut, shortcut.keys) match
          case Some(taken) => throw IllegalOperationException(taken.text)
          case _ =>
            val next = ShortcutKeys(current.changes - shortcut.id)
            next -> ShortcutChange.Reset(shortcut.keys)
    }

  def resetAll(accountId: String): Unit =
    txManager.withTransaction {
      dao.lockShortcuts(accountId).getOrElse(throw NotFoundException(s"No account [$accountId]"))
      dao.setShortcuts(accountId, ShortcutKeys().toJson)
      logger.info(s"Account [$accountId] reset all its shortcuts")
    }

  private def shortcutOf(id: String): Shortcut =
    Shortcuts.get(id).getOrElse(throw NotFoundException(s"No shortcut [$id]"))

  private def write(accountId: String, shortcut: Shortcut)(
      decide: ShortcutKeys => (ShortcutKeys, ShortcutChange)): ShortcutChange =
    txManager.withTransaction {
      val stored = dao.lockShortcuts(accountId).getOrElse(throw NotFoundException(s"No account [$accountId]"))
      val (next, outcome) = decide(ShortcutKeys.parse(stored))
      dao.setShortcuts(accountId, next.toJson)
      logger.info(s"Account [$accountId] changed shortcut [${shortcut.id}]: ${outcome.message} Its changes: ${next.toJson}")
      outcome
    }
