package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.dao.AssetDao
import altitude.core.models._
import altitude.core.service.LiveAssets.Leaving
import altitude.core.service.LiveAssets.Rejoined
import altitude.core.service.LiveAssets.Rejoining
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.Util

/**
 * The operations on assets of the context Library that users choose, by ID or as all that a search matches: a move, a recycle, a
 * restore and a shift of dates, and the delete of a folder with its assets. The sort is Triage's (`TriageService`) and the purge
 * is `PurgeService`'s. What becomes of External assets as their files change is `ExternalAssetService`'s.
 */
class LibraryService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    liveAssets: LiveAssets,
    librarySearch: LibrarySearchService,
    folderService: FolderService,
    assetService: AssetService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Deletes a folder (never the root, nor one of an External folder: `FolderService.requireManaged`) and its descendants,
   * recycling their assets, so a folder holding any takes Recycle. It takes its turn with imports sorting into the tree
   * (`FolderService.lockTree`), so no import leaves anything live under it.
   */
  def deleteFolderById(id: String): Unit =
    if folderService.isRootFolder(id) then throw IllegalOperationException("Cannot delete the root folder")

    txManager.withTransaction {
      // Before any read: an import sorting into these folders has committed by then, so what it created is recycled here
      folderService.lockTree()
      val folder: Folder = folderService.requireManaged(folderService.getById(id))
      logger.debug(s"Deleting folder $folder")

      val children = folderService.getChildrenRecursive(id)
      val allFoldersToDeleteIds = (children.map(_.persistedId) :+ folder.persistedId).toSet

      folderService.updateByQuery(Query.withIds(allFoldersToDeleteIds), Map(FieldConst.Folder.IS_RECYCLED -> true))

      // IDs alone: recycling reads and locks the rows it changes
      recycleAssets(assetService.getIdsInFolders(allFoldersToDeleteIds))
    }

  /**
   * Restores recycled assets in one transaction: the assets back among the live ones ([[LiveAssets.rejoin]]), then their folders.
   * An asset whose content is live again (imported anew since) stays in the Trash, its memberships and covers still kept aside,
   * and is reported; any other failure restores nothing. A live or purge-marked asset is ignored, but a Recoverable asset is not
   * found (`AssetDao.getByIds`). Restoring takes what recycling would, checked after the read, so another repository's asset is
   * not found rather than refused.
   */
  def restoreRecycledAssets(assetIds: Set[String]): RestoreResult =
    logger.debug(s"Restoring recycled assets: ${Util.inBrief(assetIds)}")

    val result = txManager.withTransaction {
      // Before the reads and row locks, as a folder delete takes it: a delete under way is seen done, restores take their
      // folders' name locks one at a time, and of two restores or moves of copies of one content the second sees the first's
      folderService.lockTree()
      val recycled = assetService.getAssetsToRestore(assetIds)
      requireAssets(assetIds -- recycled.map(_.persistedId))
      AssetRules.requireRestore(recycled)

      val Rejoined(back, stayed) = liveAssets.rejoin(recycled, Rejoining.OutOfTrash)
      restoreFoldersOf(back)
      RestoreResult(restored = back.map(_.persistedId).toSet, duplicates = stayed.keySet)
    }

    logger.debug(s"Restored ${result.restored.size} assets; ${result.duplicates.size} left in the trash as duplicates")
    result

  /** [[restoreRecycledAssets]] of every asset a search matches as the restore runs (`LibrarySearchService.onMatching`) */
  def restoreMatching(query: SearchQuery, description: Option[String]): BatchCounts =
    librarySearch.onMatching("Restore", query, description)(restoreRecycledAssets).counts

  /** Fails with NotFoundException when an ID is no asset of the context repository, a Recoverable asset's included */
  private def requireAssets(assetIds: Set[String]): Unit =
    if assetIds.isEmpty then return

    val unknown = assetIds -- assetDao.getByIds(assetIds).map(_.persistedId)
    if unknown.nonEmpty then throw NotFoundException.selectedAssets(unknown)

  /**
   * Brings the folder of each restored asset out of the Trash, with every folder above it. Each folder is read and restored once,
   * however many of the assets are in it, in the order of the first of them, which can decide the names of two folders that come
   * back under one name (`FolderService.restoreRecycled`). A folder of an External folder refuses the restore whole
   * (`FolderService.requireManaged`), as anything else put into one.
   */
  private def restoreFoldersOf(assets: List[Asset]): Unit =
    // An asset recycled from Triage may have no folder; a triaged one moved into a folder has one, restored as a sorted one's is
    assets.map(_.folderId).filter(_.nonEmpty).distinct.foreach {
      folderId =>
        val folder = folderService.requireManaged(folderService.getById(folderId))

        // Its ancestors top-down (from the top-level folder to the parent), then the folder, so the tree stays consistent
        val ancestors: List[Folder] = folderService.getAncestors(folderId)
        ancestors.foreach(ancestor => folderService.restoreRecycled(ancestor): Unit)

        folderService.restoreRecycled(folder): Unit
    }

  /**
   * Moves assets into a folder, taking them out of the Trash. A triaged asset stays in Triage and in its Sequence: only
   * `TriageService.sortAssets` takes an asset out of Triage. A Triaged folder that is given a sorted asset, one out of the Trash
   * included, enters Browse with every folder above it (`FolderService.enterBrowse`); triaged assets alone leave it triaged. An
   * asset moved out of the Trash is restored, taking what recycling it would and coming back among the live ones
   * ([[LiveAssets.rejoin]]); as in [[restoreRecycledAssets]], one whose content is live again stays in the Trash and is reported
   * among the `duplicates`, and the rest move. An External asset stays in its folder, which mirrors the directory its file is in,
   * and is named as left; only `ExternalAssetService.placeExternalAssets` puts one elsewhere. A destination in the Trash, as a
   * stale folder picker may still offer one, or of an External folder is refused (`IllegalOperationException`,
   * `FolderService.requireDestination`). It takes the tree's turn first, as a restore and a folder delete do, so of two restores
   * or moves of copies of one content the second sees the first's, and a delete of the destination at the same time is seen done.
   * Answers the destination, read whether or not there is anything to move, the assets it moved, of the recycled ones which it
   * restored and which stayed, and the External ones it left.
   *
   * `isRecycled` keeps the move to the assets in the Trash, or to those out of it, as their locked rows have them; any other is
   * left out, as an ID of no asset of the Library is. Picked assets dropped on a folder are moved from either. Those whose folder
   * is chosen in the Move to folder dialog, which is not offered in the Trash, are held to the ones out of it, so one recycled
   * since it was picked stays there (`BatchController.move`). [[moveMatching]] asks for the state its search is of.
   */
  def moveAssetsToFolder(assetIds: Set[String], destFolderId: String, isRecycled: Option[Boolean] = None): MoveResult =
    if destFolderId == null then throw IllegalOperationException("Destination folder ID cannot be null")

    val result = txManager.withTransaction {
      // Before the reads and row locks (**Lock order**)
      folderService.lockTree()
      val destination = folderService.requireDestination(destFolderId)
      val (recycled, live) = assetService.getAssetsToMove(assetIds, isRecycled).partition(_.isRecycled)
      AssetRules.requireRestore(recycled)

      // Each row is written once: a live one here, which stays in its stat, and one in the Trash by `rejoin`
      if live.nonEmpty then
        // A primary took the assets it hides along, so none stays behind
        val leavingStack = StackRule.settle(live, Nil, asset => Some(Place(destFolderId, asset.isTriaged))).leaving
        assetService.moveTo(live.map(_.persistedId).toSet, destFolderId, leavingStack): Unit
      val Rejoined(back, stayed) = liveAssets.rejoin(recycled, Rejoining.OutOfTrashInto(destFolderId))
      val moved = live ++ back
      logger.debug(s"Moved ${moved.length} assets to folder [$destFolderId], of those asked: ${Util.inBrief(assetIds)}")

      // The destination is as it was read, under the tree's turn, and a folder that is not triaged is under no Triaged folder
      if destination.isTriaged && moved.exists(!_.isTriaged) then folderService.enterBrowse(Set(destFolderId)): Unit

      MoveResult(
        destination = destination,
        moved = moved.map(_.persistedId).toSet,
        fromTrash = RestoreResult(restored = back.map(_.persistedId).toSet, duplicates = stayed.keySet),
        external = assetService.getExternalIds(assetIds)
      )
    }

    val duplicates = result.fromTrash.duplicates
    if duplicates.nonEmpty then logger.debug(s"Moving assets left ${duplicates.size} in the trash as duplicates")
    if result.external.nonEmpty then logger.debug(s"Moving assets left ${result.external.size} External ones in their folders")
    result

  /**
   * [[moveAssetsToFolder]] of every asset a search matches as the move runs (`LibrarySearchService.onMatching`), in the Trash or
   * out of it as the search asked. A recycle of picked assets takes no turn on the folder tree, so one under way as the matches
   * are read leaves its assets among them, and the move waits for their rows: without the search's flag it would find them
   * recycled and bring them back out of the Trash, though the search was of live assets.
   */
  def moveMatching(query: SearchQuery, description: Option[String], destFolderId: String): MoveResult =
    librarySearch.onMatching("Move", query, description)(moveAssetsToFolder(_, destFolderId, query.isRecycled))

  /**
   * [[moveAssetsToFolder]] into a folder added for the move under `parentId`, in one transaction: the folder and the move, or
   * neither. The folder is added as `FolderService.addOrAdopt` adds one: in Triage (`fromTriage`) a Triaged folder; in Browse,
   * under a name a Triaged folder holds there, that folder, adopted; and under a deleted folder's name that one, restored. A name
   * or a parent the add refuses moves nothing. The folder is added even where there is nothing to move, but where External assets
   * are all there is: then the move is refused (`IllegalOperationException`) and no folder is added, adopted or restored.
   *
   * Answers the add and the move. Both have the folder as it was before the assets were moved into it: one added in Triage that a
   * sorted asset then took into Browse, as one sorted since it was picked does, is still marked as a Triaged folder.
   */
  def moveAssetsToNewFolder(
      assetIds: Set[String],
      name: String,
      parentId: String,
      fromTriage: Boolean,
      isRecycled: Option[Boolean]): (Added[Folder], MoveResult) =
    txManager.withTransaction {
      // Takes the tree's turn and then the name's, before the move locks the assets' rows (**Lock order**)
      val added = folderService.addOrAdopt(name, Some(parentId), fromTriage)
      val result = moveAssetsToFolder(assetIds, added.row.persistedId, isRecycled)
      // Takes the folder back too
      if result.moved.isEmpty && result.external.nonEmpty then
        throw IllegalOperationException(Const.Msg.Err.NOTHING_TO_MOVE_BUT_EXTERNAL)
      // Worded for a folder adopted or restored too, which `FolderService` logs as such
      logger.info(s"Moved ${result.moved.size} asset(s) to folder [${added.row.name}], added with the move")
      (added, result)
    }

  /**
   * [[moveAssetsToNewFolder]] of every asset a search matches as the move runs (`LibrarySearchService.onMatching`), in the Trash
   * or out of it as the search asked ([[moveMatching]]). The folder is made in Triage when the search is of the Triage view, and
   * in Browse otherwise.
   */
  def moveMatchingToNewFolder(
      query: SearchQuery,
      description: Option[String],
      name: String,
      parentId: String): (Added[Folder], MoveResult) =
    librarySearch.onMatching("Move to new folder", query, description)(
      moveAssetsToNewFolder(_, name, parentId, fromTriage = query.isTriageView, isRecycled = query.isRecycled))

  /**
   * Moves the capture dates of the live assets among the IDs by a number of minutes, backward if negative, in one transaction,
   * and answers how many it moved. An asset with no date is left out. An External asset is included, since nothing is written to
   * its file and a refresh keeps the date (`ExternalAssetService.completeRefresh`). The shift is refused whole
   * (`IllegalOperationException`) if a date would leave the years 1 to 9999: beyond them SQLite's date functions give NULL or
   * text that is no date.
   *
   * A triaged asset stays in its Sequence. A new import does not join it by the shifted date (`SequenceRule.CameraClockSources`).
   */
  def shiftDates(assetIds: Set[String], minutes: Long): Int =
    txManager.withTransaction {
      val assets = assetDao.getAssetsToShift(assetIds)
      val years = assets.flatMap(_.originalCreatedAt).map(_.plusMinutes(minutes).getYear)
      if years.exists(year => year < 1 || year > 9999) then throw IllegalOperationException(Const.Msg.Err.SHIFTED_OUT_OF_YEARS)

      val shifted = assetDao.shiftDates(assets.map(_.persistedId).toSet, minutes)
      if shifted > 0 then logger.info(s"Shifted the capture dates of $shifted assets by $minutes minutes")
      shifted
    }

  /** [[shiftDates]] of every asset a search matches as the shift runs (`LibrarySearchService.onMatching`) */
  def shiftDatesMatching(query: SearchQuery, description: Option[String], minutes: Long): Int =
    librarySearch.onMatching("Shift dates", query, description)(shiftDates(_, minutes))

  /** What [[shiftDates]] would move among these assets now, and how many it would leave out, for its dialog */
  def countDates(assetIds: Set[String]): DatesToShift =
    txManager.asReadOnly(assetDao.countDates(assetIds))

  /** [[countDates]] of everything a search matches, scoped like `count` */
  def countDatesMatching(query: SearchQuery): DatesToShift =
    txManager.asReadOnly(countDates(librarySearch.matchingIds(query)))

  /**
   * Recycles the live assets among the IDs in one transaction, leaving out the rest; one asset the account may not recycle
   * (`AssetRules.requireRecycle`) recycles nothing. An External asset is left out too, and named as left: it goes when its file
   * does (`ExternalAssetService.removeExternalAssets`). Answers the assets it recycled and the External ones it left. All else
   * that leaving the live assets takes, the move of their covers included, is in [[LiveAssets.leave]].
   *
   * * A primary takes the assets that its Stack hides along.
   */
  def recycleAssets(assetIds: Set[String]): RecycleResult = recycled(assetIds, withStacks = true)

  /**
   * [[recycleAssets]] of the assets named alone, for Curation, where each was on show: the next asset of a Stack that loses its
   * primary is the primary then. Those of the assets that stay behind and are among `leavingSequence` leave their Sequence too,
   * in the same write of their rows. The caller has the tree's turn, as this writes assets that it does not take.
   */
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
        // One stamp for the whole recycle, which a Curation Undo holds and restores by, in the update that recycles the rows
        val recycledAt = Util.utcNow
        liveAssets.leave(assetsToRecycle, Leaving.ToTrash(recycledAt), staying, leavingSequence)
        RecycleResult(assetsToRecycle.map(_.persistedId).toSet, Some(recycledAt.toLocalDateTime), external)
    }

  /**
   * [[recycleAssets]] of every asset a search matches as the recycle runs (`LibrarySearchService.onMatching`); answers how many
   * it recycled and how many it left
   */
  def recycleMatching(query: SearchQuery, description: Option[String]): BatchCounts =
    librarySearch.onMatching("Recycle", query, description)(recycleAssets).counts
