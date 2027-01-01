package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.dao.StatDao
import altitude.core.models.Asset
import altitude.core.models.Stat
import altitude.core.models.Stats
import altitude.core.models.StatsBreakdown
import altitude.core.models.Tally
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query

class StatsService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val dao: StatDao = app.DAO.stats
  protected val txManager: TransactionManager = app.txManager

  def getStats: Stats =
    txManager.asReadOnly[Stats] {
      val stats: List[Stat] = dao.query(new Query()).records

      val totalAssets = stats.filter(stat => Stats.ASSETS.contains(stat.dimension)).map(_.dimVal).sum

      val totalBytes = stats.filter(stat => Stats.BYTES.contains(stat.dimension)).map(_.dimVal).sum

      val wTotals = Stat(Stats.TOTAL_ASSETS, totalAssets) :: Stat(Stats.TOTAL_BYTES, totalBytes) :: stats

      Stats(wTotals)
    }

  def tallyByLibrary: Map[String, Tally] = txManager.asReadOnly(dao.tallyByLibrary())

  def getBreakdown: StatsBreakdown = txManager.asReadOnly(dao.breakdown())

  def adjust(deltas: Map[String, Long]): Unit =
    txManager.withTransaction {
      deltas.toList.filter(_._2 != 0).sortBy(_._1).foreach {
        (dimension, delta) =>
          logger.trace(s"Stat [$dimension] changes by [$delta]")
          dao.incrementStat(dimension, delta)
      }
    }

  def incrementStat(statName: String, count: Long = 1): Unit =
    adjust(Map(statName -> count))

  def decrementStat(statName: String, count: Long = 1): Unit =
    adjust(Map(statName -> -count))

  def createStat(dimension: String): Stat =
    txManager.withTransaction {
      val stat = Stat(dimension, 0)
      dao.add(stat)
    }

  def reconcile(): Map[String, Long] =
    txManager.withTransaction {
      val repository = RequestContext.getRepository.name
      val corrected = dao.reconcile()

      if corrected.isEmpty then logger.debug(s"Stats verified. Repo: $repository")
      else
        val stats = getStats
        corrected.toList.sortBy(_._1).foreach {
          (dimension, old) =>
            logger.warn(s"Stat [$dimension] was $old, corrected to ${stats.getStatValue(dimension)}. Repo: $repository")
        }

      corrected
    }

  def reconcileAll(): Unit = app.service.repository.forEachRepository(_ => reconcile(): Unit)

  def addAsset(asset: Asset): Unit =
    logger.trace(s"Counting asset [${asset.id}]")
    transition(before = Nil, after = List(asset))

  private[service] def lockAll(): Unit = txManager.withTransaction(dao.lockAll()): Unit

  def transition(before: Seq[Asset], after: Seq[Asset]): Unit =
    val counted = before.map(_ -> -1L) ++ after.map(_ -> 1L)

    val deltas = counted.foldLeft(Map.empty[String, Long].withDefaultValue(0L)) {
      case (deltas, (asset, sign)) =>
        val (assetsDimension, bytesDimension) = dimensionsOf(asset)
        deltas
          .updated(assetsDimension, deltas(assetsDimension) + sign)
          .updated(bytesDimension, deltas(bytesDimension) + sign * asset.storedBytes)
    }

    adjust(deltas)

  private def dimensionsOf(asset: Asset): (String, String) =
    if asset.isRecycled then (Stats.RECYCLED_ASSETS, Stats.RECYCLED_BYTES)
    else if asset.isTriaged then (Stats.TRIAGE_ASSETS, Stats.TRIAGE_BYTES)
    else (Stats.SORTED_ASSETS, Stats.SORTED_BYTES)
