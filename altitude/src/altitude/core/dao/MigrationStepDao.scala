package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.StepProgress

trait MigrationStepDao extends BaseDao[StepProgress]:
  def getAll: List[StepProgress]

  def deleteUpTo(version: Int): Unit

  def begin(version: Int, key: String, total: Option[Int]): StepProgress

  def saveBatch(step: StepProgress, position: String, done: Int): Boolean

  def end(version: Int, key: String): Boolean
