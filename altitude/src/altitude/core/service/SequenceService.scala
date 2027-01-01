package altitude.core.service

import java.time.LocalDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.dao.AssetDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.LibrarySettings
import altitude.core.transactions.TransactionManager
import altitude.core.util.SequenceRule

class SequenceService(val app: Altitude, undatedCandidates: Int):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val dao: AssetDao = app.DAO.asset
  protected val txManager: TransactionManager = app.txManager

  def assign(asset: Asset): Asset =
    txManager.withTransaction {
      if !SequenceRule.isEligible(asset) then asset
      else
        dao.lockSequences()
        val settings = app.settings.library
        val matches = if SequenceRule.isDated(asset) then datedMatches(asset, settings) else undatedMatches(asset, settings)
        if matches.isEmpty then asset else assignMatched(asset, matches)
    }

  private[service] def stampsOf(sequenceOf: Map[String, String], assets: List[Asset]): Map[String, String] =
    txManager.withTransaction {
      val free =
        assets.filter(asset => asset.isStillImage && asset.isTriaged && asset.sequenceId.isEmpty).map(_.persistedId).toSet
      val back = sequenceOf.filter((assetId, _) => free.contains(assetId)).groupMap(_._2)(_._1)
      val carriers = dao.countSequenceMembers(back.keySet).map(sequence => sequence.sequenceId -> sequence.members).toMap
      for
        (sequenceId, assetIds) <- back
        if carriers.getOrElse(sequenceId, 0) + assetIds.size > 1
        assetId <- assetIds
      yield assetId -> sequenceId
    }

  private def datedMatches(asset: Asset, settings: LibrarySettings): List[Asset] =
    dao.getSequenceCandidates(asset, settings.sequenceMaxGapMs)(SequenceRule.matches(asset, _, settings)).kept

  private def undatedMatches(asset: Asset, settings: LibrarySettings): List[Asset] =
    val collected = dao.getUndatedSequenceMatches(asset, undatedCandidates)(SequenceRule.matches(asset, _, settings))
    if collected.scanned == undatedCandidates then
      logger.debug(
        s"Asset [${asset.persistedId}] was compared with the $undatedCandidates newest undated frames of " +
          s"${asset.width}x${asset.height}; older undated frames of that size, if any, were not")
    collected.kept

  private def assignMatched(asset: Asset, matches: List[Asset]): Asset =
    val assetId = asset.persistedId
    val matchIds = matches.map(_.persistedId).toSet
    val possibleSequences = matches.flatMap(_.sequenceId).toSet
    val locked = dao.lockSequenceFrames(matchIds + assetId, if possibleSequences.size > 1 then possibleSequences else Set.empty)
    val lockedMatches = locked.filter(frame => matchIds.contains(frame.persistedId))
    if lockedMatches.isEmpty || !locked.exists(frame => frame.persistedId == assetId && SequenceRule.isEligible(frame)) then asset
    else
      val sequences = lockedMatches.flatMap(_.sequenceId).toSet
      val sequenceId = sequenceOf(sequences)
      val merged = sequences - sequenceId
      val repointed = locked.filter(frame => frame.sequenceId.exists(merged.contains)).map(_.persistedId)
      val joining = lockedMatches.filter(_.sequenceId.isEmpty).map(_.persistedId)
      dao.setSequence((assetId :: joining ::: repointed).toSet, sequenceId)
      if merged.nonEmpty then logger.info(s"Merged Sequences $merged into [$sequenceId]: ${repointed.size} assets repointed")
      logger.debug(s"Asset [$assetId] is in Sequence [$sequenceId] with ${lockedMatches.map(_.persistedId)}")
      asset.copy(sequenceId = Some(sequenceId))

  private def sequenceOf(sequences: Set[String]): String =
    sequences.toList match
      case Nil => BaseDao.genId
      case one :: Nil => one
      case _ =>
        given Ordering[LocalDateTime] = Ordering.fromLessThan(_.isBefore(_))
        dao
          .countSequenceMembers(sequences)
          .minByOption(sequence => (-sequence.members, sequence.firstCapturedAt, sequence.sequenceId))
          .fold(BaseDao.genId)(_.sequenceId)
