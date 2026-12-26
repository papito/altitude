package altitude.core.service

import java.util.concurrent.CopyOnWriteArrayList
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

object AccountChanges:

  enum Change:
    case Changed
    case SignedOut

  val processWide: AccountChanges = AccountChanges()

final class AccountChanges:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val listeners = CopyOnWriteArrayList[(String, AccountChanges.Change) => Unit]()

  def tell(accountId: String, change: AccountChanges.Change): Unit =
    listeners.asScala.foreach {
      listener =>
        try listener(accountId, change)
        catch case NonFatal(e) => logger.warn(s"A listener failed on $change of account [$accountId]", e)
    }

  def onChange(listener: (String, AccountChanges.Change) => Unit): Unit = listeners.add(listener): Unit
