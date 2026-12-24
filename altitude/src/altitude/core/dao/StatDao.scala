package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Stat
import altitude.core.models.StatsBreakdown

trait StatDao extends BaseDao[Stat]:
  def incrementStat(statName: String, count: Long = 1): Unit

  /** Recounts the repository's stats from its assets; returns those that differed, with their old values */
  def reconcile(): Map[String, Long]

  /** Counts the repository's assets in Browse and Triage: every one is read */
  def breakdown(): StatsBreakdown
