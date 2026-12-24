package altitude.core.service

import java.util.concurrent.CopyOnWriteArrayList
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

object AccountChanges:

  enum Change:
    // The account, its access or one of its sessions changed: what was read of its login may no longer hold
    case Changed
    // Every session of the account was ended
    case SignedOut

  /** One serves every `Altitude` of the process, so the test server's instance hears of the tests' changes */
  val processWide: AccountChanges = AccountChanges()

/**
 * Tells listeners of a change to an account, for what outlives the request that read its login: an open socket. A request needs
 * none of it, as each reads its session and account from the database (`UserService.checkToken`).
 */
final class AccountChanges:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val listeners = CopyOnWriteArrayList[(String, AccountChanges.Change) => Unit]()

  /** Called once the change has committed (`TransactionManager.afterCommit`), so a listener's client that comes back meets it */
  def tell(accountId: String, change: AccountChanges.Change): Unit =
    listeners.asScala.foreach {
      listener =>
        try listener(accountId, change)
        catch case NonFatal(e) => logger.warn(s"A listener failed on $change of account [$accountId]", e)
    }

  /** A listener that throws is logged and does not stop the others */
  def onChange(listener: (String, AccountChanges.Change) => Unit): Unit = listeners.add(listener): Unit
