package altitude.core.service

import scala.annotation.tailrec

import altitude.core.dao.NearDuplicateDao
import altitude.core.dao.NearDuplicateDao.ShownPair
import altitude.core.models.Feature
import altitude.core.models.NearDuplicatePage
import altitude.core.models.NearDuplicateSet
import altitude.core.transactions.TransactionManager

object NearDuplicateService:
  val SETS_PAGE: Int = 50

  private def matchesAmong(pairs: List[ShownPair]): Map[String, Set[String]] =
    pairs
      .flatMap(pair => List(pair.copy.assetId -> pair.other.assetId, pair.other.assetId -> pair.copy.assetId))
      .groupMapReduce(_._1)((_, otherId) => Set(otherId))(_ ++ _)

  private def connected(matches: Map[String, Set[String]]): List[Set[String]] =
    @tailrec def reached(from: Set[String], found: Set[String]): Set[String] =
      if from.isEmpty then found
      else
        val next = from.flatMap(matches) -- found
        reached(next, found ++ next)

    List.unfold(matches.keySet) {
      left =>
        left.headOption.map {
          assetId =>
            val group = reached(Set(assetId), Set(assetId))
            (group, left -- group)
        }
    }

class NearDuplicateService(txManager: TransactionManager, settings: SettingsService, dao: NearDuplicateDao):
  import NearDuplicateService.*

  def sets(after: Option[NearDuplicateSet.Position] = None, limit: Int = SETS_PAGE): NearDuplicatePage =
    txManager.asReadOnly {
      val pairs = shownPairs
      val matches = matchesAmong(pairs)
      val positions = pairs
        .flatMap(_.copies)
        .map(copy => copy.assetId -> NearDuplicateSet.Position(copy.importedAt, copy.assetId))
        .toMap
      val latestFirst = Ordering[NearDuplicateSet.Position].reverse
      val rest = connected(matches)
        .map(assetIds => assetIds.map(positions).max -> assetIds)
        .filter((position, _) => after.forall(latestFirst.gt(position, _)))
        .sortBy(_._1)(using latestFirst)
      val listed = rest.take(limit)
      val copies = dao.getCopies(listed.flatMap(_._2).toSet).map(copy => copy.assetId -> copy).toMap
      NearDuplicatePage(
        listed.map {
          (_, assetIds) =>
            NearDuplicateSet(
              assetIds.toList.map(copies).sortBy(copy => (-copy.pixels, -copy.sizeBytes, copy.assetId)),
              matches.view.filterKeys(assetIds).toMap)
        },
        next = Option.when(rest.size > limit)(listed.last._1)
      )
    }

  def count: Int = connected(matchesAmong(txManager.asReadOnly(shownPairs))).size

  private def shownPairs: List[ShownPair] =
    val library = settings.library
    if !library.has(Feature.Triage) then Nil
    else
      dao.getShown(library.duplicateMaxDifference).filter {
        pair =>
          pair.copies.forall(AssetRules.mayRecycle) &&
          (library.duplicateMatchRaw || pair.copy.assetType.isRaw == pair.other.assetType.isRaw)
      }
