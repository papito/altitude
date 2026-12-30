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
import altitude.core.models.HistoryAction
import altitude.core.models.LibraryChange
import altitude.core.models.Members
import altitude.core.models.Stack
import altitude.core.models.StackRemoval
import altitude.core.transactions.TransactionManager
import altitude.core.util.StackRule

class StackService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val dao: AssetDao = app.DAO.asset
  protected val txManager: TransactionManager = app.txManager
  private def history: LibraryHistoryService = app.service.libraryHistory

  def stack(assetIds: List[String]): Stack =
    val stacked = history.recordingWith[Stack, Boolean](
      (stack, isChanged) => Option.when(isChanged)(history.entryFor(HistoryAction.AssetsStacked, stack.assetIds.toSet))) {
      app.service.folder.lockTree()
      app.service.asset.requireAssets(assetIds.toSet)

      val (inTrash, live) = dao.lockStacks(assetIds.toSet).partition(_.isRecycled)
      val liveById = live.map(asset => asset.persistedId -> asset).toMap
      val picked = assetIds.distinct.flatMap(liveById.get)
      if picked.size < 2 then throw IllegalOperationException(Const.Msg.Err.STACK_TOO_FEW)
      requireStackable(live)

      val primaries = live.flatMap(_.stackPrimaryId).toSet
      val primary = picked.find(asset => primaries.contains(asset.persistedId)).getOrElse(picked.head)
      val pickedIds = picked.map(_.persistedId).toSet
      name(primary, live ++ inTrash.filter(_.stackPrimaryId.exists(pickedIds.contains)))
      val isChanged = live.exists(asset => asset.persistedId != primary.persistedId && asset.stackPrimaryId != primary.id)
      (Stack(dao.getStack(primary.persistedId)), isChanged)
    }
    logger.info(s"Stacked ${stacked.size} assets under [${stacked.primaryId}]")
    stacked

  def makePrimary(assetId: String): Stack =
    history.recordingWith[Stack, Boolean](
      (_, isChanged) => Option.when(isChanged)(history.entryFor(HistoryAction.PrimaryChosen, Set(assetId)))) {
      val (asset, locked) = lockStackOf(assetId)
      if asset.stackPrimaryId.isDefined then
        name(asset, locked)
        logger.info(s"Asset [$assetId] is the primary of the Stack of [${asset.stackPrimaryId.get}] now")
      (Stack(dao.getStack(assetId)), asset.stackPrimaryId.isDefined)
    }

  def remove(assetId: String): StackRemoval =
    history.recording[StackRemoval](removal => history.entryOf(removal.change)) {
      val (asset, locked) = lockStackOf(assetId)
      val pointers =
        if asset.stackPrimaryId.isDefined then Map(assetId -> None)
        else StackRule.handedOver(locked.filter(other => !other.isRecycled && other.persistedId != assetId))
      dao.setStackPrimaries(pointers): Unit
      logger.info(s"Took asset [$assetId] out of its Stack")
      val primaryId = asset.stackPrimaryId.getOrElse(pointers.collectFirst { case (heirId, None) => heirId }.get)
      StackRemoval(
        left = Some(Stack(dao.getStack(primaryId))).filter(_.size > 1),
        LibraryChange.RemoveFromStack(assetId, primaryId, wasPrimary = asset.stackPrimaryId.isEmpty))
    }

  def undoRemoval(removal: LibraryChange.RemoveFromStack): Set[String] =
    txManager.withTransaction {
      app.service.folder.lockTree()
      val locked = dao.lockStacks(Set(removal.assetId, removal.primaryId))
      val live = locked.filterNot(_.isRecycled)
      val hiding = live.flatMap(_.stackPrimaryId).toSet
      def shown(assetId: String): Option[Asset] =
        live.find(asset => asset.persistedId == assetId && asset.stackPrimaryId.isEmpty)

      val pair =
        for
          asset <- shown(removal.assetId) if !hiding.contains(removal.assetId)
          primary <- shown(removal.primaryId) if StackRule.Place.of(primary) == StackRule.Place.of(asset)
        yield (asset, primary)
      pair.fold(Set.empty) {
        (asset, primary) =>
          requireStackable(live)
          name(if removal.wasPrimary then asset else primary, locked)
          logger.info(s"Put asset [${removal.assetId}] back into its Stack")
          Set(removal.assetId)
      }
    }

  def unstack(assetIds: Set[String]): Set[String] =
    history.recordingWith[Set[String], Set[String]](
      (shown, primaryIds) => Option.when(shown.nonEmpty)(history.entryFor(HistoryAction.AssetsUnstacked, shown ++ primaryIds))) {
      app.service.folder.lockTree()
      val primaryIds = dao.getByIds(assetIds).map(asset => asset.stackPrimaryId.getOrElse(asset.persistedId)).toSet
      val locked = dao.lockStacks(primaryIds)
      AssetRules.requireStack(locked.filterNot(_.isRecycled))
      val hidden = locked.filter(_.stackPrimaryId.exists(primaryIds.contains))
      dao.setStackPrimaries(hidden.map(_.persistedId -> None).toMap): Unit
      val live = hidden.filterNot(_.isRecycled)
      val shown = live.map(_.persistedId).toSet
      logger.info(s"Unstacked ${shown.size} hidden assets of the Stacks of ${assetIds.size} assets")
      (shown, live.flatMap(_.stackPrimaryId).toSet)
    }

  def stackOf(asset: Asset): Option[Stack] =
    txManager.asReadOnly {
      Option.unless(asset.isRecycled)(Stack(dao.getStack(asset.stackPrimaryId.getOrElse(asset.persistedId)))).filter(_.size > 1)
    }

  def membersOf(asset: Asset): Option[Members] =
    txManager.asReadOnly {
      Option
        .unless(asset.isRecycled)(dao.getStackMembers(asset.stackPrimaryId.getOrElse(asset.persistedId)))
        .filter(_.size > 1)
        .map(members => Members(members, members.size))
    }

  def sizesOf(assetIds: Set[String]): Map[String, Int] =
    txManager.asReadOnly {
      dao.countHiddenBy(assetIds).map((primaryId, hidden) => primaryId -> (hidden + 1))
    }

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

  private def requireStackable(live: List[Asset]): Unit =
    if live.size > Const.Stack.MAX_ASSETS then
      throw IllegalOperationException(Const.Msg.Err.STACK_TOO_MANY.format(Const.Stack.MAX_ASSETS))
    if live.map(_.isTriaged).distinct.size > 1 then throw IllegalOperationException(Const.Msg.Err.STACK_WITH_TRIAGE)
    if live.map(_.folderId).distinct.size > 1 then
      val showsFolders = app.settings.library.has(Feature.Folders)
      throw IllegalOperationException(
        if showsFolders then Const.Msg.Err.STACK_OF_FOLDERS else Const.Msg.Err.STACK_OF_HIDDEN_FOLDERS)
    AssetRules.requireStack(live)

  private def name(primary: Asset, assets: List[Asset]): Unit =
    val named = assets.map(asset => asset -> Option.when(asset.persistedId != primary.persistedId)(primary.persistedId))
    dao.setStackPrimaries(named.collect { case (asset, to) if asset.stackPrimaryId != to => asset.persistedId -> to }.toMap): Unit
