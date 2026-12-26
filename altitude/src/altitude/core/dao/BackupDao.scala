package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BackupFormat
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupState

trait BackupDao extends BaseDao[BackupState]:
  def get: BackupState

  def save(
      destination: String,
      markerId: String,
      format: BackupFormat,
      leavesOutPreviews: Boolean,
      includesJsonCopy: Boolean,
      schedule: BackupSchedule,
      keepCount: Int): Unit

  def startRun(): Unit

  def finishRun(missingFiles: Int): Boolean

  def failRun(error: String): Boolean
