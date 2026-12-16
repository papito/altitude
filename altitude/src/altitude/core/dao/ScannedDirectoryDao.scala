package altitude.core.dao

import java.time.LocalDateTime
import java.time.OffsetDateTime

import altitude.core.models.ExternalDeletion
import altitude.core.models.RecoveryWindow

object ScannedDirectoryDao:
  /**
   * The directory of a Watch folder or of an External folder of any Library: that one's ID and name, and the Library it is in.
   * `removedAt` is when it was deleted, where it is an External folder that was deleted and whose row is still there: through its
   * Recovery window, which is counted from then (`RecoveryWindow`), and until its Recoverable assets are purged. `isPurged` is
   * whether an Admin has purged it now since, so that it can be restored no more and is only waiting for its rows to go.
   */
  case class Placed(
      id: String,
      path: String,
      name: String,
      repositoryId: String,
      repositoryName: String,
      removedAt: Option[LocalDateTime] = None,
      isPurged: Boolean = false):
    def isRemoved: Boolean = removedAt.isDefined

    /**
     * Until when it can be restored at `now`, where it is a deleted External folder: the end of its Recovery window by `window`.
     * None where it is not deleted, was purged now, or its window has ended, as then only its purge is left.
     */
    def restorableUntil(window: RecoveryWindow, now: LocalDateTime): Option[LocalDateTime] =
      removedAt.map(at => ExternalDeletion(window.endOf(at), isPurged)).filter(_.isOpen(now)).map(_.until)

/**
 * What the DAO of every kind of scanned directory holds, a Watch folder's and an External folder's: the reads and the writes of
 * the columns their tables share (`FieldConst.ScannedDirectory`). Scoped to the context repository, except [[everywhere]] and the
 * two of [[AdminOwnedDao]] that serve an account write.
 */
trait ScannedDirectoryDao[Directory] extends AdminOwnedDao:
  /**
   * The directory's row as it is committed, locked until the transaction ends (`FOR NO KEY UPDATE`: its key stays, so a row
   * referencing it waits for nothing); none when it is not in the context repository. With `toDelete` the lock is its delete's
   * (`FOR UPDATE`), so no row that refers to it is added before it is gone.
   */
  def lock(id: String, toDelete: Boolean = false): Option[Directory]

  /** Every directory of the kind in every Library, by path */
  def everywhere(): List[ScannedDirectoryDao.Placed]

  /** A resumed one has no reason; how many rows changed */
  def setPaused(id: String, isPaused: Boolean, reason: Option[String]): Int

  /**
   * Why the directory at `path` is unavailable, none when available, written only while that is still its path, since the reason
   * is of no other; while it is not paused, since a paused one's reason is its pause's; and only where it differs. How many rows
   * changed.
   */
  def setStatusReason(id: String, path: String, reason: Option[String]): Int

  /**
   * Records a scan at `at`, and the status reason it leaves the directory with, in one write of its row, which the scan has
   * locked ([[lock]]) and so read as it is; how many rows changed
   */
  def scanned(id: String, at: OffsetDateTime, statusReason: Option[String]): Int
