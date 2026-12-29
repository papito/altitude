package altitude.core.service

import java.time.Instant
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.dao.AssetDao
import altitude.core.models.Asset
import altitude.core.models.CurationFrame
import altitude.core.models.CurationOutcome
import altitude.core.models.CurationSet
import altitude.core.models.Feature
import altitude.core.models.Members
import altitude.core.models.Permission
import altitude.core.models.QueuedSequence
import altitude.core.models.RecycleResult
import altitude.core.models.Restoration
import altitude.core.models.RestoreResult
import altitude.core.models.Stacking
import altitude.core.transactions.TransactionManager
import altitude.core.util.CurationRule
import altitude.core.util.Query

class CurationService(val app: Altitude, writeLimit: java.time.Duration = C.Curation.WRITE_LIMIT):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val dao: AssetDao = app.DAO.asset
  protected val txManager: TransactionManager = app.txManager

  def queue(): List[QueuedSequence] =
    txManager.asReadOnly {
      dao.getSequencesToCurate(AssetRules.curatedOwner)
    }

  def countQueue(): Int =
    txManager.asReadOnly {
      dao.countSequencesToCurate(AssetRules.curatedOwner)
    }

  def framesOf(asset: Asset): Option[Members] =
    txManager.asReadOnly {
      val owner = AssetRules.curatedOwner
      asset.sequenceId
        .filter(_ => RequestContext.holds(Permission.CurateOwn, Permission.CurateAll))
        .filterNot(_ => asset.isRecycled || owner.exists(_ != asset.ownerUserId))
        .map {
          sequenceId =>
            val (frames, heldBack) = sequenceWindow(sequenceId, owner)
            Members(frames, frames.size + heldBack)
        }
        .filter(_.total >= C.Curation.MIN_FRAMES)
    }

  private def sequenceWindow(sequenceId: String, owner: Option[String]): (List[Asset], Int) =
    val window = dao.getSequenceFrames(sequenceId, C.Curation.MAX_SEQUENCE_FRAMES, owner)
    val heldBack =
      if window.size < C.Curation.MAX_SEQUENCE_FRAMES then 0 else dao.countSequenceFrames(sequenceId, owner) - window.size
    (window, heldBack)

  def curatableFrameCounts(sequenceIds: Set[String]): Option[Map[String, Int]] =
    AssetRules.curatedOwner.map {
      owner =>
        txManager.asReadOnly {
          dao.countOwnedSequenceFrames(sequenceIds, owner)
        }
    }

  def sequenceSet(sequenceId: String): Option[CurationSet] =
    txManager.asReadOnly {
      val (window, heldBack) = sequenceWindow(sequenceId, AssetRules.curatedOwner)
      assess(window).map(_.copy(heldBack = heldBack))
    }

  def selectionSet(assetIds: Set[String]): Option[CurationSet] =
    if assetIds.size < C.Curation.MIN_FRAMES then return None

    txManager.asReadOnly {
      assess(
        liveAmong(assetIds).filter(asset => asset.isStillImage && !asset.isExternal && AssetRules.mayCurateAndRecycle(asset)))
    }

  def resolve(keepIds: Set[String], recycleIds: Set[String], sequenceId: Option[String]): CurationOutcome =
    val outcome = txManager.withTransactionWithin(writeLimit) {
      val (cleared, recycled, unwritten) = resolved(keepIds, recycleIds, sequenceId)
      dao.clearSequence(unwritten): Unit
      outcomeOf(cleared, recycled)
    }
    logger.info(
      s"Resolved a Curation set${sequenceId.fold("")(id => s" of Sequence [$id]")}: ${keepIds.size} kept, " +
        s"${outcome.recycled.size} recycled, ${outcome.sequenceOf.size} out of Sequences ${outcome.sequenceOf.values.toSet}")
    outcome

  def stack(primaryId: String, assetIds: Set[String], sequenceId: Option[String]): CurationOutcome =
    if !assetIds.contains(primaryId) then throw IllegalOperationException("The primary is a frame of the set")
    val outcome = txManager.withTransactionWithin(writeLimit) {
      val (cleared, recycled, unwritten) = resolved(assetIds, Set.empty, sequenceId)
      outcomeOf(cleared, recycled, Some(Stacking(primaryId, app.service.stack.stackUnder(primaryId, assetIds, unwritten))))
    }
    logger.info(s"Stacked a Curation set of ${assetIds.size} frames, ${outcome.sequenceOf.size} of them out of their Sequences")
    outcome

  private def resolved(
      keepIds: Set[String],
      recycleIds: Set[String],
      sequenceId: Option[String]): (Map[String, String], RecycleResult, Set[String]) =
    requireOutcome(keepIds, recycleIds)

    val setIds = keepIds ++ recycleIds
    dao.lockSequences()
    app.service.folder.lockTree()
    val readSequenceIds = requireKnown(setIds).filter(asset => keepIds.contains(asset.persistedId)).flatMap(_.sequenceId).toSet

    val locked = dao.lockLiveFrames(readSequenceIds, setIds)
    val picks = locked.filter(asset => keepIds.contains(asset.persistedId))
    if picks.size < keepIds.size then throw IllegalOperationException("A frame marked Keep is no longer available.")
    AssetRules.requireCurate(picks.filter(_.isTriaged))

    val owner = AssetRules.curatedOwner
    val sequenceIds = picks.flatMap(_.sequenceId).toSet
    val members = locked.filter(m => m.sequenceId.exists(sequenceIds.contains) && owner.forall(_ == m.ownerUserId))
    val cleared = members
      .groupBy(_.sequenceId.get)
      .toList
      .flatMap {
        (sequenceId, frames) =>
          val frameIds = frames.map(_.persistedId).toSet
          if frameIds.subsetOf(setIds) then frameIds.intersect(keepIds).toList.map(_ -> sequenceId) else Nil
      }
      .toMap

    val ofTheSet = sequenceId.map(sequenceIds + _)
    val toRecycle = locked
      .filter(asset => recycleIds.contains(asset.persistedId))
      .filter(asset => ofTheSet.forall(ids => asset.sequenceId.exists(ids.contains)))
      .map(_.persistedId)
      .toSet
    val recycled = app.service.library.recycleFrames(toRecycle, leavingSequence = cleared.keySet)
    // PostgreSQL checks every foreign key of a row that a transaction writes twice, and the locks of those checks can deadlock
    val written = locked.filter(_.stackPrimaryId.exists(toRecycle.contains)).map(_.persistedId)
    (cleared, recycled, cleared.keySet -- written)

  def recycle(assetIds: Set[String]): CurationOutcome =
    requireSetSize(assetIds)
    val outcome = txManager.withTransactionWithin(writeLimit) {
      app.service.folder.lockTree()
      outcomeOf(Map.empty, app.service.library.recycleFrames(assetIds))
    }
    logger.info(s"Recycled ${outcome.recycled.size} of ${assetIds.size} frames of a Curation set")
    outcome

  def reopen(undo: String): RestoreResult =
    val restoration = app.service.undoSigner
      .open(undo, RequestContext.getRepository.persistedId, accountId, Instant.now)
      .getOrElse(throw IllegalOperationException(C.Msg.Err.UNDO_GONE))
    val pickIds = restoration.sequenceOf.keySet
    val setIds = pickIds ++ restoration.assetIds

    val (result, stamped) = txManager.withTransactionWithin(writeLimit) {
      dao.lockSequences()
      app.service.folder.lockTree()
      val stacked = restoration.stacking.fold(Set.empty[String]) {
        stacking => stacking.before.keySet ++ stacking.before.values.flatten + stacking.primaryId
      }
      dao.lockWithPrimaries(setIds ++ stacked): Unit
      val picks = requireKnown(setIds).filter(asset => pickIds.contains(asset.persistedId))
      AssetRules.requireCurate(picks.filter(_.isTriaged))
      val result = app.service.library.undoRecycle(restoration.assetIds, restoration.recycledAt)
      val stamps = app.service.sequence.stampsOf(restoration.sequenceOf, picks)
      val written = restoration.stacking.fold(Set.empty[String]) {
        stacking => app.service.stack.putBack(stacking.primaryId, stacking.before, stamps)
      }
      // PostgreSQL checks every foreign key of a row that a transaction writes twice, and the locks of those checks can deadlock
      stamps.removedAll(written).groupMap(_._2)(_._1).foreach {
        (sequenceId, assetIds) => dao.setSequence(assetIds.toSet, sequenceId): Unit
      }
      (result, stamps.size)
    }

    logger.info(
      s"Reopened a Curation set: ${result.restored.size} restored, ${result.duplicates.size} left in the trash as duplicates, " +
        s"$stamped of ${restoration.sequenceOf.size} back in Sequences ${restoration.sequenceOf.values.toSet}")
    result

  private def outcomeOf(
      sequenceOf: Map[String, String],
      recycled: RecycleResult,
      stacking: Option[Stacking] = None): CurationOutcome =
    val restoration = Restoration(recycled.recycled, sequenceOf, recycled.recycledAt, stacking)
    val undo = app.service.undoSigner.seal(
      restoration,
      RequestContext.getRepository.persistedId,
      accountId,
      Instant.now.plus(C.Curation.UNDO_LIFETIME))
    CurationOutcome(sequenceOf, recycled.recycled, undo)

  private def accountId: String = RequestContext.account.value.map(_.persistedId).getOrElse("")

  private def requireOutcome(keepIds: Set[String], recycleIds: Set[String]): Unit =
    if keepIds.isEmpty then throw IllegalOperationException("A Curation set needs a Pick")
    if keepIds.intersect(recycleIds).nonEmpty then throw IllegalOperationException("A Pick cannot be moved to Trash")
    requireSetSize(keepIds ++ recycleIds)

  private def requireSetSize(assetIds: Set[String]): Unit =
    if assetIds.size > C.Curation.MAX_SET_FRAMES then
      throw IllegalOperationException(s"A Curation set holds at most ${C.Curation.MAX_SET_FRAMES} frames")

  private def requireKnown(assetIds: Set[String]): List[Asset] =
    val found = dao.getByIds(assetIds)
    val unknown = assetIds -- found.map(_.persistedId)
    if unknown.nonEmpty then throw NotFoundException.selectedAssets(unknown)
    found

  private def liveAmong(assetIds: Set[String]): List[Asset] =
    val query = new Query().add(FieldConst.ID -> Query.IN(assetIds.toSet[Any]), FieldConst.Asset.IS_PIPELINE_PROCESSED -> true)
    dao.queryNotRecycled(query).records

  private def assess(assets: List[Asset]): Option[CurationSet] =
    Option.when(assets.size >= C.Curation.MIN_FRAMES) {
      val assetIds = assets.map(_.persistedId).toSet
      val library = app.settings.library
      val faces =
        if library.has(Feature.People) then app.service.person.getFacesOfAssets(assetIds).groupBy(_.assetId) else Map.empty
      val inAlbums = if library.has(Feature.Albums) then app.service.album.getAssetsInAnyAlbum(assetIds) else Set.empty
      val inLocations =
        if library.has(Feature.Locations) then app.service.location.getAssetsInAnyLocation(assetIds) else Set.empty
      val heldElsewhere = inAlbums ++ inLocations
      val histograms = dao.getHistograms(assetIds)
      val frames = assets.map {
        asset =>
          CurationFrame(
            asset,
            faces.getOrElse(asset.id, Nil),
            heldElsewhere.contains(asset.persistedId),
            histograms.get(asset.persistedId))
      }
      val set = CurationRule.assess(frames, library)
      logger.debug(s"Read a Curation set of ${frames.size} frames: ${set.bundles.map(_.kind)}, ${set.contenders.size} Contenders")
      set
    }
