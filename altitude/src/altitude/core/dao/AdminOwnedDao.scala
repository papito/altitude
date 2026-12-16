package altitude.core.dao

/**
 * The writes `OwnerRules` needs from the DAO of a kind of scanned directory, whose owner must be an active Admin. Scoped to the
 * context repository, except [[pauseOwnedBy]] and [[reassignOwner]], which serve an account write.
 */
trait AdminOwnedDao:
  /**
   * Pauses the directory for the reason, only while the account still owns it and it is not paused: a scan that read an owner who
   * can no longer own the directory leaves it alone when an Admin has since become its owner or paused it. How many rows changed.
   */
  def pauseForOwner(id: String, accountId: String, reason: String): Int

  /** Makes the account the directory's owner; how many rows changed */
  def setOwner(id: String, accountId: String): Int

  /** Pauses every directory the account owns, in every Library, for the reason, but those that an Admin paused; how many rows */
  def pauseOwnedBy(accountId: String, reason: String): Int

  /** Gives every directory the first account owns, in every Library, to the second; how many rows changed */
  def reassignOwner(fromAccountId: String, toAccountId: String): Int
