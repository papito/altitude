package altitude.core.dao

trait AdminOwnedDao:
  def pauseForOwner(id: String, accountId: String, reason: String): Int

  def setOwner(id: String, accountId: String): Int

  def pauseOwnedBy(accountId: String, reason: String): Int

  def reassignOwner(fromAccountId: String, toAccountId: String): Int
