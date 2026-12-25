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
import altitude.core.models.QueuedSequence
import altitude.core.models.RecycleResult
import altitude.core.models.Restoration
import altitude.core.models.RestoreResult
import altitude.core.models.Stacking
import altitude.core.transactions.TransactionManager
import altitude.core.util.CurationRule
import altitude.core.util.Query

/**
 * Reads the Curation queue and sets, sorted by `CurationRule` as they are read, so nothing the rule decides is stored; a set's
 * reads share one snapshot. With Curate own alone an account is shown only its own frames (`AssetRules.curatedOwner`), so a set
 * never holds a frame its outcome would be refused for. Each write (a resolve, a recycling, a reopen) has `writeLimit` from its
 * start, its waits for the database and its commit included (`TransactionManager.withTransactionWithin`,
 * `Const.Curation.WRITE_LIMIT`, a parameter so a test can set its own), and past it saves nothing and is a
 * `LibraryBusyException`.
 */
class CurationService(val app: Altitude, writeLimit: java.time.Duration = C.Curation.WRITE_LIMIT):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val dao: AssetDao = app.DAO.asset
  protected val txManager: TransactionManager = app.txManager

  /** Sequences with enough live frames to compare, by first capture with undated ones last, each with its first frame as cover */
  def queue(): List[QueuedSequence] =
    txManager.asReadOnly {
      dao.getSequencesToCurate(AssetRules.curatedOwner)
    }

  def countQueue(): Int =
    txManager.asReadOnly {
      dao.countSequencesToCurate(AssetRules.curatedOwner)
    }

  /**
   * How many frames Curation would compare for the asset's Sequence: its whole live size, past the window a set reads. None for
   * an asset in the trash, which Curation does not show, another account's under Curate own, or a Sequence with too few frames
   * left.
   */
  def setSizeOf(asset: Asset): Option[Int] =
    txManager.asReadOnly {
      val owner = AssetRules.curatedOwner
      // Under Curate own another account's frame is in none of the account's sets, so a set opened from it would not hold it
      asset.sequenceId
        .filterNot(_ => asset.isRecycled || owner.exists(_ != asset.ownerUserId))
        .map(dao.countSequenceFrames(_, owner))
        .filter(_ >= C.Curation.MIN_FRAMES)
    }

  /**
   * With Curate own alone, the account's own live frames per Sequence (a Sequence with none left out); None with Curate all, when
   * the grid's own counts hold
   */
  def curatableFrameCounts(sequenceIds: Set[String]): Option[Map[String, Int]] =
    AssetRules.curatedOwner.map {
      owner =>
        txManager.asReadOnly {
          dao.countOwnedSequenceFrames(sequenceIds, owner)
        }
    }

  /**
   * A Sequence's live frames, whatever a search shows of them, read as a window of the first `MAX_SEQUENCE_FRAMES` in capture
   * order. A set holding part of a Sequence keeps its Picks in it and stays in the queue ([[resolve]] decides by all its frames).
   */
  def sequenceSet(sequenceId: String): Option[CurationSet] =
    txManager.asReadOnly {
      val owner = AssetRules.curatedOwner
      val window = dao.getSequenceFrames(sequenceId, C.Curation.MAX_SEQUENCE_FRAMES, owner)
      // Only a full window can hold a frame back
      val heldBack =
        if window.size < C.Curation.MAX_SEQUENCE_FRAMES then 0 else dao.countSequenceFrames(sequenceId, owner) - window.size
      assess(window).map(_.copy(heldBack = heldBack))
    }

  /** The live still images among the IDs; the cap on a selection's size is the route's */
  def selectionSet(assetIds: Set[String]): Option[CurationSet] =
    if assetIds.size < C.Curation.MIN_FRAMES then return None

    txManager.asReadOnly {
      val owner = AssetRules.curatedOwner
      assess(liveAmong(assetIds).filter(asset => asset.isStillImage && owner.forall(_ == asset.ownerUserId)))
    }

  /**
   * Keeps the Picks and recycles the others, in one transaction. When the set holds every live frame of a Sequence the account is
   * shown, its Picks leave that Sequence so the set does not return to the queue; otherwise they stay, to be compared with the
   * other frames. Every ID is read before any Permission is checked, so an unknown ID is not found rather than refused. A Pick
   * that is not live once locked is refused, as the set would otherwise be recycled with nothing kept. Answers each Pick that
   * left its Sequence, with that Sequence, the frames it recycled (the ones live and still of the set) and its Undo, which
   * [[reopen]] takes back.
   *
   * A selection names its assets, and its frames are recycled wherever they are now. A Sequence's set (`sequenceId`, the Sequence
   * it was read as) recycles only the frames still in that Sequence or a Pick's, which a merge may have moved them to: a frame
   * sorted out of triage meanwhile, or kept by another resolve, was taken out of the set by someone else, and stays.
   */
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

  /**
   * Keeps every frame of the set, as a [[resolve]] that recycles none, and stacks them under the primary, one of them, with all
   * that they hide. A set that `StackService` refuses is left in its Sequence. The Undo ends the Stack too, and puts back those
   * that the frames were in.
   */
  def stack(primaryId: String, assetIds: Set[String], sequenceId: Option[String]): CurationOutcome =
    if !assetIds.contains(primaryId) then throw IllegalOperationException("The primary is a frame of the set")
    val outcome = txManager.withTransactionWithin(writeLimit) {
      // This locks the frames with all that they hide, under the tree's turn
      val (cleared, recycled, unwritten) = resolved(assetIds, Set.empty, sequenceId)
      outcomeOf(cleared, recycled, Some(Stacking(primaryId, app.service.stack.stackUnder(primaryId, assetIds, unwritten))))
    }
    logger.info(s"Stacked a Curation set of ${assetIds.size} frames, ${outcome.sequenceOf.size} of them out of their Sequences")
    outcome

  /**
   * [[resolve]] within its transaction, but for a last write: each Pick that leaves its Sequence, with that Sequence, what the
   * recycle did, and those of these Picks whose rows still name their Sequence, for the caller to clear with all else that it
   * writes of them. The others lost their Stack's primary to the recycle, whose write of their rows cleared it.
   */
  private def resolved(
      keepIds: Set[String],
      recycleIds: Set[String],
      sequenceId: Option[String]): (Map[String, String], RecycleResult, Set[String]) =
    requireOutcome(keepIds, recycleIds)

    val setIds = keepIds ++ recycleIds
    dao.lockSequences()
    // A frame of the set may be a Stack's primary, whose place another asset takes as it is recycled: under the tree's turn no
    // asset is stacked under one between the lock of the set below and that recycle
    app.service.folder.lockTree()
    // Read unlocked only to learn which Sequences to lock with the set, from every Pick in the trash or not: one restored
    // before the lock below is then live with its Sequence's other frames locked and counted. This writer holds the turn, so
    // the only other change to a Pick's Sequence meanwhile is a move clearing it, which its locked row then says
    val readSequenceIds = requireKnown(setIds).filter(asset => keepIds.contains(asset.persistedId)).flatMap(_.sequenceId).toSet

    // The set's live rows and the live frames of its Picks' Sequences, locked in one pass in ID order, as a library operation
    // locks the rows it writes, so the two never wait on each other in a cycle. Everything below is judged on these rows, so
    // a move or a recycle meanwhile is settled in what they say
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
    val written = locked.filter(_.stackPrimaryId.exists(toRecycle.contains)).map(_.persistedId)
    (cleared, recycled, cleared.keySet -- written)

  /** A Curation recycling of a Bundle or a frame, recycled as the grid's Recycle does, answered with its Undo */
  def recycle(assetIds: Set[String]): CurationOutcome =
    requireSetSize(assetIds)
    val outcome = txManager.withTransactionWithin(writeLimit) {
      // The next asset of a Stack takes the place of its primary, so no other writer may count on that Stack meanwhile
      app.service.folder.lockTree()
      outcomeOf(Map.empty, app.service.library.recycleFrames(assetIds))
    }
    logger.info(s"Recycled ${outcome.recycled.size} of ${assetIds.size} frames of a Curation set")
    outcome

  /**
   * Undoes a [[resolve]], a [[stack]] or a [[recycle]] in one transaction, by the Undo it answered: restores the frames it
   * recycled that still carry its recycle's stamp (`recycled_at`; a frame recycled again since, by anyone, is left in the trash),
   * as a restore does, and puts each Pick back in the Sequence it left ([[stampsOf]]). The Undo is sealed (`UndoSigner`), so a
   * reopen puts back only what the outcome did, and one sealed for another Library or account, or expired, is refused. Every
   * triaged Pick, in the trash or not, takes a Curate Permission, since it may be written.
   */
  def reopen(undo: String): RestoreResult =
    val restoration = app.service.undoSigner
      .open(undo, RequestContext.getRepository.persistedId, accountId, Instant.now)
      .getOrElse(throw IllegalOperationException("Undo is no longer available."))
    val pickIds = restoration.sequenceOf.keySet
    val setIds = pickIds ++ restoration.assetIds

    val (result, stamped) = txManager.withTransactionWithin(writeLimit) {
      dao.lockSequences()
      // The tree's turn, which the restore takes, comes before any row lock, as a restore and a folder delete take it. Then the
      // Picks it stamps and all that the restore locks are locked in one pass, in ID order, as a move locks them
      app.service.folder.lockTree()
      val stacked = restoration.stacking.fold(Set.empty[String]) {
        stacking => stacking.before.keySet ++ stacking.before.values.flatten + stacking.primaryId
      }
      dao.lockWithPrimaries(setIds ++ stacked): Unit
      val picks = requireKnown(setIds).filter(asset => pickIds.contains(asset.persistedId))
      AssetRules.requireCurate(picks.filter(_.isTriaged))
      // Only the frames still in the trash from this outcome's recycle: one restored since and recycled again, by anyone, carries
      // a later stamp, and a replayed Undo must not take back that recycle
      val stamped = dao.getRecycledAt(restoration.assetIds)
      val ofThisRecycle = restoration.assetIds.filter(id => restoration.recycledAt.exists(stamped.get(id).contains))
      val result = app.service.library.restoreRecycledAssets(ofThisRecycle)
      val stamps = stampsOf(restoration.sequenceOf, picks)
      val written = restoration.stacking.fold(Set.empty[String]) {
        stacking => app.service.stack.putBack(stacking.primaryId, stacking.before, stamps)
      }
      stamps.removedAll(written).groupMap(_._2)(_._1).foreach {
        (sequenceId, assetIds) => dao.setSequence(assetIds.toSet, sequenceId): Unit
      }
      (result, stamps.size)
    }

    logger.info(
      s"Reopened a Curation set: ${result.restored.size} restored, ${result.duplicates.size} left in the trash as duplicates, " +
        s"$stamped of ${restoration.sequenceOf.size} back in Sequences ${restoration.sequenceOf.values.toSet}")
    result

  /** The outcome of a resolve or a recycling, with its Undo sealed for this Library and account */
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

  /**
   * Which Picks go back in the Sequence that a resolve cleared them from. Only a still image in triage carrying no Sequence goes
   * back: a Pick sorted since stays sorted, and one a later frame of its burst paired with stays in the Sequence they formed. And
   * only into a Sequence it would not be alone in: one some frame still carries (the frames the resolve recycled, back from the
   * trash or not), or one that goes back to two Picks or more, as a Keep all clears every frame.
   */
  private def stampsOf(sequenceOf: Map[String, String], picks: List[Asset]): Map[String, String] =
    val free = picks.filter(pick => pick.isStillImage && pick.isTriaged && pick.sequenceId.isEmpty).map(_.persistedId).toSet
    val back = sequenceOf.filter((pick, _) => free.contains(pick)).groupMap(_._2)(_._1)
    val carriers = dao.countSequenceMembers(back.keySet).map(sequence => sequence.sequenceId -> sequence.members).toMap
    for
      (sequenceId, assetIds) <- back
      // A lone image is never a Sequence
      if carriers.getOrElse(sequenceId, 0) + assetIds.size > 1
      assetId <- assetIds
    yield assetId -> sequenceId

  // With no account in the context, an Undo is sealed for none, as a Curate own test reaches no asset
  private def accountId: String = RequestContext.account.value.map(_.persistedId).getOrElse("")

  private def requireOutcome(keepIds: Set[String], recycleIds: Set[String]): Unit =
    if keepIds.isEmpty then throw IllegalOperationException("A Curation set needs a Pick")
    if keepIds.intersect(recycleIds).nonEmpty then throw IllegalOperationException("A Pick cannot be moved to Trash")
    requireSetSize(keepIds ++ recycleIds)

  /** No set holds more frames, and the cap keeps a write's work small within its limit, so a larger body is refused unread */
  private def requireSetSize(assetIds: Set[String]): Unit =
    if assetIds.size > C.Curation.MAX_SET_FRAMES then
      throw IllegalOperationException(s"A Curation set holds at most ${C.Curation.MAX_SET_FRAMES} frames")

  /**
   * In the trash or not; read before any Permission is checked, so an unknown ID is never answered as refused. A Recoverable
   * asset is not found, as by any read by ID.
   */
  private def requireKnown(assetIds: Set[String]): List[Asset] =
    val found = dao.getByIds(assetIds)
    val unknown = assetIds -- found.map(_.persistedId)
    if unknown.nonEmpty then throw NotFoundException.selectedAssets(unknown)
    found

  /** The completed assets among the IDs, out of the trash */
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
