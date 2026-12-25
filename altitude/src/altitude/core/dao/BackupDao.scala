package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BackupFormat
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupState

/**
 * The one row of the server's backups. What an Admin saves and what a run records are separate writes, so a run that ends never
 * overwrites a form saved meanwhile.
 */
trait BackupDao extends BaseDao[BackupState]:
  def get: BackupState

  /** Stores what an Admin saved, as of now; a schedule that a Server restore turned off is the Admin's again */
  def save(
      destination: String,
      markerId: String,
      format: BackupFormat,
      leavesOutPreviews: Boolean,
      includesJsonCopy: Boolean,
      schedule: BackupSchedule,
      keepCount: Int): Unit

  /** Records that a run starts now, in place of the last one */
  def startRun(): Unit

  /** Ends the run under way with a Backup made; whether there was such a run */
  def finishRun(missingFiles: Int): Boolean

  /** Ends the run under way with no Backup made; whether there was such a run */
  def failRun(error: String): Boolean
