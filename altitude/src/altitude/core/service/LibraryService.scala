package altitude.core.service

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.dao.AssetDao
import altitude.core.models._
import altitude.core.models.LibraryChange.AddedFolder
import altitude.core.models.LibraryChange.DateTaken
import altitude.core.models.LibraryChange.Origin
import altitude.core.service.LiveAssets.Leaving
import altitude.core.service.LiveAssets.Rejoined
import altitude.core.service.LiveAssets.Rejoining
import altitude.core.transactions.TransactionManager
import altitude.core.util.CaptureDate
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.Util

class LibraryService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    liveAssets: LiveAssets,
    librarySearch: LibrarySearchService,
    folderService: FolderService,
    assetService: AssetService,
    history: LibraryHistoryService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def deleteFolderById(id: String, onlyEmpty: Boolean = false): LibraryChange.DeleteFolder =
    if folderService.isRootFolder(id) then throw IllegalOperationException("Cannot delete the root folder")

    history.recordingChange {
      folderService.lockTree()
      val folder: Folder = folderService.requireManaged(folderService.getById(id))
      logger.debug(s"Deleting folder $folder")

      val folders = folder :: folderService.getChildrenRecursive(id)
      val folderIds = folders.map(_.persistedId).toSet

      folderService.updateByQuery(Query.withIds(folderIds), Map(FieldConst.Folder.IS_RECYCLED -> true))

      val assetIds = assetService.getIdsInFolders(folderIds)
      if onlyEmpty && assetService.getAssetsToRecycle(assetIds).nonEmpty then
        throw IllegalOperationException("The folder has assets")
      val recycle = recycleAssets(assetIds).change
      LibraryChange.DeleteFolder(folder, folders.filterNot(_.isRecycled).map(_.persistedId).toSet, recycle)
    }

  def undoFolderDelete(delete: LibraryChange.DeleteFolder): (Set[String], Boolean) =
    txManager.withTransaction {
      folderService.lockTree()
      val isFolderBack = folderService.restorePaths(delete.folderIds.toList)
      (undoRecycle(delete.recycle.assetIds, delete.recycle.recycledAt).restored, isFolderBack)
    }

  def restoreRecycledAssets(assetIds: Set[String]): RestoreResult =
    logger.debug(s"Restoring recycled assets: ${Util.inBrief(assetIds)}")

    val result = history.recording[RestoreResult](history.entryOfRestore) {
      folderService.lockTree()
      val recycled = assetService.getAssetsToRestore(assetIds)
      assetService.requireAssets(assetIds -- recycled.map(_.persistedId))
      restored(recycled)
    }

    logger.debug(s"Restored ${result.restored.size} assets; ${result.duplicates.size} left in the trash as duplicates")
    result

  def undoRecycle(assetIds: Set[String], recycledAt: Option[LocalDateTime]): RestoreResult =
    txManager.withTransaction {
      folderService.lockTree()
      val inTrash = assetService.getAssetsToRestore(assetIds)
      val stamps = assetDao.getRecycledAt(inTrash.map(_.persistedId).toSet)
      restored(inTrash.filter(asset => stamps.get(asset.persistedId) == recycledAt))
    }

  private def restored(recycled: List[Asset]): RestoreResult =
    AssetRules.requireRestore(recycled)
    val Rejoined(back, stayed) = liveAssets.rejoin(recycled, Rejoining.OutOfTrash)
    restoreFoldersOf(back)
    RestoreResult(restored = back.map(_.persistedId).toSet, duplicates = stayed.keySet)

  def restoreMatching(query: SearchQuery, description: Option[String]): BatchCounts =
    librarySearch.onMatching("Restore", query, description)(restoreRecycledAssets).counts

  private def restoreFoldersOf(assets: List[Asset]): Unit =
    folderService.restorePaths(assets.map(_.folderId).filter(_.nonEmpty).distinct): Unit

  def moveAssetsToFolder(assetIds: Set[String], destFolderId: String, isRecycled: Option[Boolean] = None): MoveResult =
    if destFolderId == null then throw IllegalOperationException("Destination folder ID cannot be null")

    val result = history.recording[MoveResult](moved => history.entryOf(moved.change)) {
      folderService.lockTree()
      val destination = folderService.requireDestination(destFolderId)
      val (recycled, live) = assetService.getAssetsToMove(assetIds, isRecycled).partition(_.isRecycled)
      AssetRules.requireRestore(recycled)
      val recycledAt = assetDao.getRecycledAt(recycled.map(_.persistedId).toSet)

      val leavingStack = StackRule.settle(live, Nil, asset => Some(Place(destFolderId, asset.isTriaged))).leaving
      assetService.moveTo(live.map(_.persistedId).toSet, destFolderId, leavingStack): Unit
      val Rejoined(back, stayed) = liveAssets.rejoin(recycled, Rejoining.OutOfTrashInto(destFolderId))
      val moved = live ++ back
      logger.debug(s"Moved ${moved.length} assets to folder [$destFolderId], of those asked: ${Util.inBrief(assetIds)}")

      val intoBrowse =
        if destination.isTriaged && moved.exists(!_.isTriaged) then folderService.enterBrowse(Set(destFolderId)) else Set.empty

      val outOfStack = leavingStack ++ back.filter(_.stackPrimaryId.isEmpty).map(_.persistedId)
      val before = live ++ recycled.filterNot(asset => stayed.contains(asset.persistedId))
      MoveResult(
        destination = destination,
        moved = moved.map(_.persistedId).toSet,
        fromTrash = RestoreResult(restored = back.map(_.persistedId).toSet, duplicates = stayed.keySet),
        external = assetService.getExternalIds(assetIds),
        change = changeOf(destFolderId, before, recycledAt, outOfStack, intoBrowse)
      )
    }

    val duplicates = result.fromTrash.duplicates
    if duplicates.nonEmpty then logger.debug(s"Moving assets left ${duplicates.size} in the trash as duplicates")
    if result.external.nonEmpty then logger.debug(s"Moving assets left ${result.external.size} External ones in their folders")
    result

  private def changeOf(
      destFolderId: String,
      before: List[Asset],
      recycledAt: Map[String, LocalDateTime],
      outOfStack: Set[String],
      intoBrowse: Set[String]): LibraryChange.Move =
    val from = before
      .filter(asset => asset.isRecycled || asset.folderId != destFolderId)
      .groupMap(asset => Origin(asset.folderId, asset.isRecycled, recycledAt.get(asset.persistedId)))(_.persistedId)
    LibraryChange.Move(
      destFolderId,
      from.map((origin, assetIds) => origin -> assetIds.toSet),
      StackRule.primariesOf(before, outOfStack),
      intoBrowse)

  def undoMove(move: LibraryChange.Move): (Set[String], Boolean) =
    txManager.withTransaction {
      folderService.lockTree()
      val originOf = move.from.flatMap((origin, assetIds) => assetIds.map(_ -> origin))
      val existingFolders = folderService.getPaths(move.from.keySet.map(_.folderId).filter(_.nonEmpty)).keySet
      val locked = assetService.getAssetsToMove(originOf.keySet ++ move.primaryOf.values, isRecycled = None)

      def canGoBack(asset: Asset): Boolean =
        !asset.isRecycled && asset.folderId == move.destinationId && originOf.get(asset.persistedId).exists {
          origin => if origin.folderId.isEmpty then asset.isTriaged else existingFolders.contains(origin.folderId)
        }
      def asItWas(asset: Asset): Asset =
        val origin = originOf(asset.persistedId)
        asset.copy(folderId = origin.folderId, isRecycled = origin.isRecycled)

      val (goingBack, others) = locked.partition(canGoBack)
      val (toTrash, toFolders) =
        StackRule.restacked(goingBack, move.primaryOf, locked).partition(asset => originOf(asset.persistedId).isRecycled)
      AssetRules.requireRecycle(toTrash)

      val staying = others.filterNot(_.isRecycled)
      val back = toFolders.map(asItWas)
      assetService.putBack(back, staying)
      val recycledAt = originOf.collect { case (assetId, Origin(_, _, Some(at))) => assetId -> at }
      liveAssets.leave(toTrash, Leaving.BackToTrash(toTrash.map(asItWas), recycledAt), staying)

      restoreFoldersOf(back)
      folderService.enterBrowse(goingBack.filterNot(_.isTriaged).map(asItWas).map(_.folderId).toSet): Unit
      val gone = move.added.filter(folderService.undoAdd).map(_.id)
      val isTriagedAgain = move.intoBrowse.nonEmpty && folderService.returnToTriage(move.intoBrowse ++ gone).nonEmpty
      (goingBack.map(_.persistedId).toSet, gone.isDefined || isTriagedAgain)
    }

  def moveMatching(query: SearchQuery, description: Option[String], destFolderId: String): MoveResult =
    librarySearch.onMatching("Move", query, description)(moveAssetsToFolder(_, destFolderId, query.isRecycled))

  def moveAssetsToNewFolder(
      assetIds: Set[String],
      name: String,
      parentId: String,
      fromTriage: Boolean,
      isRecycled: Option[Boolean]): (Added[Folder], MoveResult) =
    history.recording[(Added[Folder], MoveResult)]((_, moved) => history.entryOf(moved.change)) {
      val added = folderService.addOrAdopt(name, Some(parentId), fromTriage)
      val result = moveAssetsToFolder(assetIds, added.row.persistedId, isRecycled)
      if result.moved.isEmpty && result.external.nonEmpty then
        throw IllegalOperationException(Const.Msg.Err.NOTHING_TO_MOVE_BUT_EXTERNAL)
      logger.info(s"Moved ${result.moved.size} asset(s) to folder [${added.row.name}], added with the move")
      val folder = Option.unless(added.adopted) {
        AddedFolder(added.row.persistedId, added.row.parentId, added.row.name, added.inTrash.map(_.name))
      }
      val change = result.change.copy(added = folder, intoBrowse = result.change.intoBrowse ++ added.intoBrowse)
      (added, result.copy(change = change))
    }

  def moveMatchingToNewFolder(
      query: SearchQuery,
      description: Option[String],
      name: String,
      parentId: String): (Added[Folder], MoveResult) =
    librarySearch.onMatching("Move to new folder", query, description)(
      moveAssetsToNewFolder(_, name, parentId, fromTriage = query.isTriageView, isRecycled = query.isRecycled))

  def shiftDates(assetIds: Set[String], minutes: Long): LibraryChange.ShiftDate =
    history.recordingChange {
      val former =
        assetDao.getAssetsToShift(assetIds).groupBy(_.originalCreatedAtSource).map((source, assets) => source -> datesOf(assets))
      val dates = former.values.flatten.toMap
      // SQLite's date functions give NULL past year 9999 and text that is no date before year 0
      if dates.values.map(_.plusMinutes(minutes).getYear).exists(year => year < 1 || year > 9999) then
        throw IllegalOperationException(Const.Msg.Err.SHIFTED_OUT_OF_YEARS)

      val shifted = assetDao.shiftDates(dates.keySet, minutes, Some(CaptureDateSource.Shifted))
      if shifted > 0 then logger.info(s"Shifted the capture dates of $shifted assets by $minutes minutes")
      LibraryChange.ShiftDate(minutes, former)
    }

  def undoShift(shift: LibraryChange.ShiftDate): Set[String] =
    txManager.withTransaction {
      val shifted = datesOf(
        assetDao
          .getAssetsToShift(shift.from.values.flatMap(_.keys).toSet)
          .filter(_.originalCreatedAtSource.contains(CaptureDateSource.Shifted)))
      val back = shift.from.map {
        (source, dates) =>
          source -> dates.filter((assetId, date) => shifted.get(assetId).contains(date.plusMinutes(shift.minutes))).keySet
      }
      back.foreach((source, assetIds) => assetDao.shiftDates(assetIds, -shift.minutes, source))
      back.values.flatten.toSet
    }

  private def datesOf(assets: List[Asset]): Map[String, LocalDateTime] =
    assets.flatMap(asset => asset.originalCreatedAt.map(asset.persistedId -> _)).toMap

  def shiftDatesMatching(query: SearchQuery, description: Option[String], minutes: Long): LibraryChange.ShiftDate =
    librarySearch.onMatching("Shift dates", query, description)(shiftDates(_, minutes))

  def setDate(assetIds: Set[String], taken: CaptureDate): LibraryChange.SetDate =
    history.recordingChange(dated(assetService.lockLiveStacks(assetIds), taken))

  def setDateAlone(assetId: String, taken: CaptureDate): LibraryChange.SetDate =
    history.recordingChange {
      val asset = assetService.lockLiveAlone(assetId, Const.Msg.Err.DATE_OF_RECYCLED_ASSET)
      dated(List(asset), withSecondsOf(asset, taken))
    }

  private def withSecondsOf(asset: Asset, taken: CaptureDate): CaptureDate =
    asset.originalCreatedAt
      .filter(_ => taken.source.hasTime && asset.originalCreatedAtSource.forall(_.hasTime))
      .filter(_.toLocalTime.truncatedTo(ChronoUnit.MINUTES) == taken.at.toLocalTime)
      .fold(taken)(stored => taken.copy(at = stored.`with`(taken.at.toLocalDate)))

  private def dated(locked: List[Asset], taken: CaptureDate): LibraryChange.SetDate =
    val date = dateOf(taken)
    val former = locked.map(asset => asset.persistedId -> dateOf(asset)).toMap.filter((_, former) => former != date)
    val changed = assetDao.setDates(former.map((assetId, _) => assetId -> date))
    if changed > 0 then logger.info(s"Set the capture date of $changed assets")
    LibraryChange.SetDate(taken, former)

  private def dateOf(asset: Asset): DateTaken = DateTaken(asset.originalCreatedAt, asset.originalCreatedAtSource)

  private def dateOf(taken: CaptureDate): DateTaken = DateTaken(Some(taken.at), Some(taken.source))

  def setDateMatching(query: SearchQuery, description: Option[String], taken: CaptureDate): LibraryChange.SetDate =
    librarySearch.onMatching("Set date", query, description)(setDate(_, taken))

  def undoSetDate(set: LibraryChange.SetDate): Set[String] =
    txManager.withTransaction {
      val date = dateOf(set.taken)
      val asSet = assetDao.lockCompleted(set.from.keySet).filter(asset => !asset.isRecycled && dateOf(asset) == date)
      val back = asSet.map(_.persistedId).toSet
      assetDao.setDates(set.from.filter((assetId, _) => back.contains(assetId))): Unit
      back
    }

  def countDates(assetIds: Set[String]): DatesToShift =
    txManager.asReadOnly(assetDao.countDates(assetIds))

  def countDatesMatching(query: SearchQuery): DatesToShift =
    txManager.asReadOnly(countDates(librarySearch.matchingIds(query)))

  def recycleAssets(assetIds: Set[String]): RecycleResult =
    history.recording[RecycleResult](result => history.entryOf(result.change))(recycled(assetIds, withStacks = true))

  private[service] def recycleFrames(assetIds: Set[String], leavingSequence: Set[String] = Set.empty): RecycleResult =
    recycled(assetIds, withStacks = false, leavingSequence)

  private def recycled(assetIds: Set[String], withStacks: Boolean, leavingSequence: Set[String] = Set.empty): RecycleResult =
    txManager.withTransaction {
      val (assetsToRecycle, staying) =
        assetService.getAssetsToRecycle(assetIds).partition(asset => withStacks || assetIds.contains(asset.persistedId))
      AssetRules.requireRecycle(assetsToRecycle)
      val external = assetService.getExternalIds(assetIds)
      logger.debug(s"Recycling assets: ${Util.inBrief(assetIds)}, ${assetsToRecycle.size} recyclable, ${external.size} External")

      if assetsToRecycle.isEmpty then RecycleResult(Set.empty, None, external)
      else
        val recycledAt = Util.utcNow
        liveAssets.leave(assetsToRecycle, Leaving.ToTrash(recycledAt), staying, leavingSequence)
        RecycleResult(assetsToRecycle.map(_.persistedId).toSet, Some(recycledAt.toLocalDateTime), external)
    }

  def recycleMatching(query: SearchQuery, description: Option[String]): RecycleResult =
    librarySearch.onMatching("Recycle", query, description)(recycleAssets)
