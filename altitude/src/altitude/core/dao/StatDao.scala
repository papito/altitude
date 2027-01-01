package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Stat
import altitude.core.models.StatsBreakdown
import altitude.core.models.Tally

trait StatDao extends BaseDao[Stat]:
  def lockAll(): List[Stat]

  def incrementStat(statName: String, count: Long = 1): Unit

  /** Returns only the stats that were wrong, with the values they had before the correction */
  def reconcile(): Map[String, Long]

  def breakdown(): StatsBreakdown

  def tallyByLibrary(): Map[String, Tally]
