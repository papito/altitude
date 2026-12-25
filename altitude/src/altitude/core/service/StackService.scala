package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.dao.AssetDao
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Stack
import altitude.core.transactions.TransactionManager
import altitude.core.util.StackRule

/**
 * Makes and changes Stacks. A Stack has no row of its own: it is a primary and the live assets that name it
 * (`Asset.stackPrimaryId`), so there is none of one asset. The operations that move assets keep their Stacks whole by
 * [[StackRule]], which says what must hold.
 *
 * Every write here takes the tree's turn before it reads which assets are in a Stack, as the operations that move assets do: a
 * lock of the rows alone would miss an asset that joins between the read and the lock. A recycle takes no turn, so what is
 * decided is decided on the rows as locked.
 */
class StackService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val dao: AssetDao = app.DAO.asset
  protected val txManager: TransactionManager = app.txManager

  /**
   * Stacks the assets and answers the Stack. The first of them is its primary, unless some are a Stack's primary already: then
   * the first of those stays the primary, and all of their Stacks become this one. That is how assets are added to a Stack too.
   * One that another primary hides leaves that Stack for this one.
   *
   * An asset in the Trash is left out. Refused whole (`IllegalOperationException`) are fewer than two assets, more than a Stack
   * holds, and assets that are not all in one folder and all in Triage or all out of it ([[StackRule]]).
   */
  def stack(assetIds: List[String]): Stack =
    val stacked = txManager.withTransaction {
      app.service.folder.lockTree()
      // The lock finds Recoverable assets too, which nobody may learn of
      val unknown = assetIds.toSet -- dao.getByIds(assetIds.toSet).map(_.persistedId)
      if unknown.nonEmpty then throw NotFoundException.selectedAssets(unknown)

      val (inTrash, live) = dao.lockStacks(assetIds.toSet).partition(_.isRecycled)
      val liveById = live.map(asset => asset.persistedId -> asset).toMap
      val picked = assetIds.distinct.flatMap(liveById.get)
      if picked.size < 2 then throw IllegalOperationException(Const.Msg.Err.STACK_TOO_FEW)
      requireStackable(live)

      val primaries = live.flatMap(_.stackPrimaryId).toSet
      val primary = picked.find(asset => primaries.contains(asset.persistedId)).getOrElse(picked.head)
      // With those in the Trash that name one of the picked, not a picked one that is in the Trash itself
      val pickedIds = picked.map(_.persistedId).toSet
      name(primary, live ++ inTrash.filter(_.stackPrimaryId.exists(pickedIds.contains)))
      Stack(dao.getStack(primary.persistedId))
    }
    logger.info(s"Stacked ${stacked.size} assets under [${stacked.primaryId}]")
    stacked

  /**
   * Stacks live assets under the primary, one of them, with all that they hide, and answers what each asset whose primary changed
   * named before, for [[putBack]]. Those among `leavingSequence` leave their Sequence in the one write of their rows. For a
   * caller that has the tree's turn and has locked the assets with all that they hide.
   */
  private[service] def stackUnder(
      primaryId: String,
      assetIds: Set[String],
      leavingSequence: Set[String]): Map[String, Option[String]] =
    txManager.withTransaction {
      val live = dao.lockLiveStacks(assetIds)
      requireStackable(live)
      val primary = live.find(_.persistedId == primaryId).getOrElse(throw NotFoundException.selectedAssets(Set(primaryId)))
      name(primary, live, leavingSequence)
      logger.info(s"Stacked ${live.size} assets under [$primaryId]")
      live.filter(changes(primary)).map(asset => asset.persistedId -> asset.stackPrimaryId).toMap
    }

  /**
   * Undoes a [[stackUnder]]: each asset that is still in the Stack of the primary names what it did `before`, or none where that
   * asset is not beside it any more. An asset added to the Stack since stays in it, and so does the primary then. For a caller
   * that has the tree's turn and has locked all of these. Answers the assets whose rows it wrote: those among `sequenceOf` are in
   * the Sequence that it gives by the same write.
   */
  private[service] def putBack(
      primaryId: String,
      before: Map[String, Option[String]],
      sequenceOf: Map[String, String]): Set[String] =
    txManager.withTransaction {
      val stack = dao.getByIds(dao.getStack(primaryId).toSet).filterNot(_.isRecycled)
      val isGrown = stack.exists(asset => asset.persistedId != primaryId && !before.contains(asset.persistedId))
      val back = stack
        .filter(asset => before.contains(asset.persistedId) && !(isGrown && asset.persistedId == primaryId))
        .map(asset => asset.copy(stackPrimaryId = before(asset.persistedId)))
      AssetRules.requireStack(back)
      val primaries = dao.getByIds(back.flatMap(_.stackPrimaryId).toSet -- back.map(_.persistedId)).filterNot(_.isRecycled)
      val onTheirOwn = StackRule.returning(back, primaries, StackRule.Place.of)
      val primaryOf = back
        .map(asset => asset.persistedId -> asset.stackPrimaryId.filterNot(_ => onTheirOwn.contains(asset.persistedId)))
        .toMap
      dao.setStackPrimaries(primaryOf, sequenceOf.filter((id, _) => primaryOf.contains(id)).view.mapValues(Some(_)).toMap): Unit
      primaryOf.keySet
    }

  /** Makes an asset that its Stack hides the primary of it, and answers the Stack; a primary stays as it is */
  def makePrimary(assetId: String): Stack =
    txManager.withTransaction {
      val (asset, locked) = lockStackOf(assetId)
      if asset.stackPrimaryId.isDefined then
        name(asset, locked)
        logger.info(s"Asset [$assetId] is the primary of the Stack of [${asset.stackPrimaryId.get}] now")
      Stack(dao.getStack(assetId))
    }

  /**
   * Takes one asset out of its Stack, and answers what is left of the Stack, none where one asset alone is. The next in the
   * Stack's order takes a primary's place.
   */
  def remove(assetId: String): Option[Stack] =
    txManager.withTransaction {
      val (asset, locked) = lockStackOf(assetId)
      val pointers =
        if asset.stackPrimaryId.isDefined then Map(assetId -> None)
        else StackRule.handedOver(locked.filter(other => !other.isRecycled && other.persistedId != assetId))
      dao.setStackPrimaries(pointers): Unit
      logger.info(s"Took asset [$assetId] out of its Stack")
      val primaryId = asset.stackPrimaryId.getOrElse(pointers.collectFirst { case (heirId, None) => heirId }.get)
      Some(Stack(dao.getStack(primaryId))).filter(_.size > 1)
    }

  /** Ends the Stacks that any of the assets is in, and answers the assets that were hidden and are not any more */
  def unstack(assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      app.service.folder.lockTree()
      val primaryIds = dao.getByIds(assetIds).map(asset => asset.stackPrimaryId.getOrElse(asset.persistedId)).toSet
      val locked = dao.lockStacks(primaryIds)
      AssetRules.requireStack(locked.filterNot(_.isRecycled))
      // Those in the Trash too, or a restore would have one hidden again
      val hidden = locked.filter(_.stackPrimaryId.exists(primaryIds.contains))
      dao.setStackPrimaries(hidden.map(_.persistedId -> None).toMap): Unit
      val shown = hidden.filterNot(_.isRecycled).map(_.persistedId).toSet
      logger.info(s"Unstacked ${shown.size} hidden assets of the Stacks of ${assetIds.size} assets")
      shown
    }

  /** The Stack that a live asset is in, as its primary or hidden by it */
  def stackOf(asset: Asset): Option[Stack] =
    txManager.asReadOnly {
      Option.unless(asset.isRecycled)(Stack(dao.getStack(asset.stackPrimaryId.getOrElse(asset.persistedId)))).filter(_.size > 1)
    }

  /** How many assets the Stack of each primary among the assets has; no entry for any other asset */
  def sizesOf(assetIds: Set[String]): Map[String, Int] =
    txManager.asReadOnly {
      dao.countHiddenBy(assetIds).map((primaryId, hidden) => primaryId -> (hidden + 1))
    }

  /**
   * A live asset, and every asset of its Stack, the asset too, all locked under the tree's turn, for a change of the Stack that
   * the account may make. Refused where the asset is in no Stack, as when a recycle, which takes no turn, came first.
   */
  private def lockStackOf(assetId: String): (Asset, List[Asset]) =
    app.service.folder.lockTree()
    val found = dao.getByIds(Set(assetId)).headOption.getOrElse(throw NotFoundException.selectedAssets(Set(assetId)))
    val primaryId = found.stackPrimaryId.getOrElse(assetId)
    val locked = dao.lockStacks(Set(primaryId))
    val live = locked.filterNot(_.isRecycled)
    val asset = live
      .find(asset => asset.persistedId == assetId && live.size > 1)
      .getOrElse(throw IllegalOperationException(Const.Msg.Err.NOT_IN_STACK))
    AssetRules.requireStack(live)
    (asset, locked)

  /** What must be so of live assets for one Stack to hold them ([[StackRule]]), and that the account may stack them */
  private def requireStackable(live: List[Asset]): Unit =
    if live.size > Const.Stack.MAX_ASSETS then
      throw IllegalOperationException(Const.Msg.Err.STACK_TOO_MANY.format(Const.Stack.MAX_ASSETS))
    if live.map(_.isTriaged).distinct.size > 1 then throw IllegalOperationException(Const.Msg.Err.STACK_WITH_TRIAGE)
    if live.map(_.folderId).distinct.size > 1 then
      val showsFolders = app.settings.library.has(Feature.Folders)
      throw IllegalOperationException(
        if showsFolders then Const.Msg.Err.STACK_OF_FOLDERS else Const.Msg.Err.STACK_OF_HIDDEN_FOLDERS)
    AssetRules.requireStack(live)

  /** The primary that an asset of the Stack names, none for the primary itself */
  private def named(primary: Asset)(asset: Asset): Option[String] =
    Option.when(asset.persistedId != primary.persistedId)(primary.persistedId)

  private def changes(primary: Asset)(asset: Asset): Boolean = asset.stackPrimaryId != named(primary)(asset)

  /** Has the assets name the primary, which then names none, and those `leavingSequence` be in none; no other row is written */
  private def name(primary: Asset, assets: List[Asset], leavingSequence: Set[String] = Set.empty): Unit =
    val written = assets.filter(asset => changes(primary)(asset) || leavingSequence.contains(asset.persistedId))
    dao.setStackPrimaries(
      written.map(asset => asset.persistedId -> named(primary)(asset)).toMap,
      leavingSequence.map(_ -> None).toMap): Unit
