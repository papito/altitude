package altitude.core.dao

import com.typesafe.config.Config

import altitude.core.Const
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.StepProgress

object MigrationStepDao:
  /** The DAO for the config's engine. A Migration has no `Altitude` to take it from. */
  def apply(config: Config): MigrationStepDao = config.getString(Const.Conf.DB_ENGINE) match
    case Const.DbEngineName.POSTGRES => new jdbc.MigrationStepDao(config) with postgres.PostgresOverrides
    case Const.DbEngineName.SQLITE => new jdbc.MigrationStepDao(config) with sqlite.SqliteOverrides
    case other => throw IllegalArgumentException(s"Unknown datasource [$other]")

/**
 * The Migration steps that have begun. These statements also run on databases of older schema versions, so each names its
 * columns. The generic reads do not: they select every column of the newest version.
 */
trait MigrationStepDao extends BaseDao[StepProgress]:
  /** The steps of every version, in no order */
  def getAll: List[StepProgress]

  /** Forgets the steps of every version up to this one */
  def deleteUpTo(version: Int): Unit

  /** Records that a step begins now, and answers it. A script has no `total`. Fails for a step that has begun already. */
  def begin(version: Int, key: String, total: Option[Int]): StepProgress

  /**
   * Saves the position and the number of items done after a batch, unless another server has saved one since `step` was read;
   * whether it saved them
   */
  def saveBatch(step: StepProgress, position: String, done: Int): Boolean

  /** Records that a step ends now, unless it has ended already; whether this call ended it */
  def end(version: Int, key: String): Boolean
