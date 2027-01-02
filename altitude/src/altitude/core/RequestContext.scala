package altitude.core

import java.sql.Connection
import java.time.Instant

import altitude.core.models.AccountType
import altitude.core.models.Feature
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.ShortcutKeys
import altitude.core.models.User

// Not Scala's `DynamicVariable`: threads inherit its value, so a pooled thread would keep the Library and account of the request
// that created it.
class ThreadVariable[T](init: T):
  protected val local: ThreadLocal[T] = ThreadLocal.withInitial[T](() => init)

  def value: T = local.get

  def withValue[A](newValue: T)(f: => A): A =
    val previous = local.get
    local.set(newValue)
    try f
    finally local.set(previous)

final class RequestVariable[T](init: T) extends ThreadVariable[T](init):
  def value_=(newValue: T): Unit = local.set(newValue)

object RequestContext:
  val conn: ThreadVariable[Option[Connection]] = new ThreadVariable(None)
  val account: RequestVariable[Option[User]] = new RequestVariable(None)
  val repository: RequestVariable[Option[Repository]] = new RequestVariable(None)
  val permissions: RequestVariable[Permissions] = new RequestVariable(Permissions.none)
  val grants: RequestVariable[Map[String, Permissions]] = new RequestVariable(Map.empty)
  val sessionExpiresAt: RequestVariable[Option[Instant]] = new RequestVariable(None)
  val shortcutKeys: RequestVariable[Option[ShortcutKeys]] = new RequestVariable(None)
  val libraryHistoryEntryId: RequestVariable[Option[String]] = new RequestVariable(None)
  val readQueryCount: RequestVariable[Int] = new RequestVariable(0)
  val isForSqlDebug: RequestVariable[Boolean] = new RequestVariable(false)

  def getConn: Connection = conn.value.getOrElse(throw RuntimeException("No connection in context"))
  def getAccount: User = account.value.getOrElse(throw RuntimeException("No account in context"))
  def getRepository: Repository = repository.value.getOrElse(throw RuntimeException("No repository in context"))

  def holds(anyOf: Permission*): Boolean = anyOf.exists(permissions.value.has)

  def holdsAnywhere(anyOf: Permission*): Boolean =
    account.value.exists(_.accountType == AccountType.Admin) || grants.value.values.exists(held => anyOf.exists(held.has))

  def createsAccounts: Boolean = holdsAnywhere(Permission.CreateUsers, Permission.CreateGuests)

  def isMember: Boolean = account.value.exists(_.accountType != AccountType.Guest)

  def curatesIn(view: String): Boolean =
    holds(Permission.CurateOwn, Permission.CurateAll) && recyclesIn(view) && App.altitude.settings.library.has(Feature.Triage)

  def recyclesIn(view: String): Boolean = view match
    case Const.Search.View.TRIAGE => holds(Permission.CurateOwn, Permission.CurateAll)
    case Const.Search.View.TRASHBIN => false
    case _ => holds(Permission.Recycle)

  def restores: Boolean = holds(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)

  def selectsAllIn(view: String): Boolean = view != Const.Search.View.TRASHBIN || holds(Permission.Purge) || restores

  def isGuest: Boolean = account.value.exists(_.accountType == AccountType.Guest)

  def clear(): Unit =
    account.value = None
    repository.value = None
    permissions.value = Permissions.none
    grants.value = Map.empty
    sessionExpiresAt.value = None
    libraryHistoryEntryId.value = None
    readQueryCount.value = 0
    shortcutKeys.value = None
    isForSqlDebug.value = false
