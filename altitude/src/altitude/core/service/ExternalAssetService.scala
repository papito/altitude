package altitude.core.service

import java.time.OffsetDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.ContentImportedMeanwhileException
import altitude.core.FieldConst
import altitude.core.FileChangedException
import altitude.core.dao.AssetDao
import altitude.core.dao.ExternalFileDao
import altitude.core.models._
import altitude.core.service.LiveAssets.Leaving
import altitude.core.service.LiveAssets.Rejoined
import altitude.core.service.LiveAssets.Rejoining
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query
import altitude.core.util.RelPath
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.Util

object ExternalAssetService:

  /** The names that folders have for directories of these names */
  private[service] def mirroredNames(directories: Seq[String]): List[String] =
    directories.map(Util.withControlCharactersReplaced).toList

  /**
   * The folders that mirror the directories, each by the names on the way to it, with every one above them, which may have no
   * file of its own
   */
  def mirrored(directories: Set[List[String]]): Set[List[String]] = directories.flatMap(mirroredNames(_).inits)

/**
 * Has the External assets be what their files are now: removed as the files go, put where they were moved to, back as they come
 * back, and refreshed as they are rewritten. What a scan or an Admin decides comes from `ExternalFolderService` and `scan/`; the
 * writes of the assets are here.
 */
class ExternalAssetService(
    txManager: TransactionManager,
    assetDao: AssetDao,
    externalFileDao: ExternalFileDao,
    liveAssets: LiveAssets,
    externalFolderService: ExternalFolderService,
    folderService: FolderService,
    assetService: AssetService,
    searchService: SearchService,
    statsService: StatsService,
    assetEditService: AssetEditService,
    faceRecognitionService: FaceRecognitionService,
    faceScanService: FaceScanService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Removes External assets whose files are gone from their External folder's directory, or whose External folder is removed, and
   * answers how many. No Permission is asked: no account acts, or an Admin whom the route has checked. The folders they leave
   * empty go to the Trash (`FolderService.recycleEmptied`).
   *
   * In one transaction they are recycled, stamped with the time of their removal (`at`, now unless the caller's removal has a
   * time of its own) and marked for purging, so none is ever in the Trash to be restored, and out of every library operation,
   * stat and result. They are Recoverable assets: kept whole, with their Faces, Edit, metadata values and Preview, beside where
   * their files were and the memberships they left, and nothing is handed to the purge queue, then or at a start
   * (`PurgeService.requeuePurgePending`). All else that leaving the live assets takes, the move of their covers included, is in
   * [[LiveAssets.leave]].
   *
   * They may be all that a Library has, and everything that sorts, moves or imports waits for the tree's turn meanwhile, so each
   * table is written by one statement however many they are: the rows of the assets once for all of it (`AssetDao.setRemoved`;
   * two writes of 100,000 rows took 19 s on PostgreSQL), and what is kept of them by one `INSERT … SELECT` each. The removal of
   * 100,000 assets, each in an album and at a Location, has them wait for 15 s on PostgreSQL and 4 s on SQLite (on a local SSD),
   * over half of it on PostgreSQL in the checks of the keys of the rows kept. With the entry of the External folder history that
   * lists the file of each, as a scan's removal writes it, it is 17 s on PostgreSQL: the entry's files are few statements too
   * (`ExternalHistoryDao.addFiles`). The deletion of an External folder is such a removal of all of its assets, whose entry lists
   * no file.
   *
   * `choose` names the assets and `after` then writes what else goes with them, given the IDs of those it removed: the External
   * folder's memory of their files or its own row, and the entry of the External folder history that records the removal, all in
   * that transaction. Where their files were is kept before. It takes the tree's turn first, so `choose` decides on what no
   * import, edit or other removal of the External folder changes any more, and then locks the assets before `after` writes
   * (**Lock order**). So a caller with a transaction of its own calls it before it locks a row, as with
   * `LibrarySearchService.onMatching`.
   */
  def removeExternalAssets(externalFolderId: String, at: OffsetDateTime = Util.utcNow)(choose: => Set[String])(
      after: Set[String] => Unit): Int =
    txManager.withTransaction {
      folderService.lockTree()
      val chosen = choose
      val (assets, staying) = assetService.lockLiveStacks(chosen).partition(asset => chosen.contains(asset.persistedId))
      // Before `after`: it keeps where the files were, and a scan's removal then forgets the files
      liveAssets.leave(assets, Leaving.AsRecoverable(at), staying)
      folderService.recycleEmptied(externalFolderId)
      after(assets.map(_.persistedId).toSet)
      assets.size
    }

  /**
   * Puts External assets where their files are now, each by its path below the directory, after the files were moved or renamed
   * there: in the folder that mirrors the directory, which is made or restored as for an import (`IntakeService.completeImport`),
   * under the file's name, which the Search document follows. Nothing else of them changes. The folders they leave empty go to
   * the Trash. It takes the tree's turn, then locks the assets (**Lock order**); one that is marked for purging is left as it is.
   *
   * A folder is found by its name key, so where a directory was renamed in case or accents alone it is the folder that was there,
   * which is then given the directory's name as it is spelled now. `mirrored` are the folders of all the directories that have
   * files ([[ExternalAssetService.mirrored]]): while one spelled as the folder is there too, the two are one folder, which keeps
   * its name.
   */
  def placeExternalAssets(externalFolder: ExternalFolder, relPaths: Map[String, String], mirrored: Set[List[String]]): Unit =
    txManager.withTransaction {
      folderService.lockTree()
      val (moving, staying) =
        assetService.lockLiveStacks(relPaths.keySet).partition(asset => relPaths.contains(asset.persistedId))
      val placed = moving.map {
        asset =>
          val names = relPaths(asset.persistedId).split(RelPath.SEPARATOR).toList
          (asset, ExternalAssetService.mirroredNames(names.init), names.last)
      }

      val folderOf = placed
        .groupBy((_, folderNames, _) => folderNames)
        .toList
        .flatMap {
          (folderNames, inFolder) =>
            val folder = mirrorOf(externalFolder, folderNames, mirrored)
            inFolder.map((asset, _, _) => asset.persistedId -> folder.persistedId)
        }
        .toMap
      val stacks = StackRule.settle(moving, staying, asset => Some(Place(folderOf(asset.persistedId), asset.isTriaged)))
      def leavesStack(asset: Asset): Boolean = stacks.leaving.contains(asset.persistedId)

      // Each row is written once, the folder and the name together, as a second write of it would share-lock its owner, whom an
      // account write holds (**Lock order**): those moved alone a folder at a time
      val (renamed, kept) = placed.partition((asset, _, fileName) => asset.fileName != fileName)
      val moved = kept.map(_._1).filter(asset => asset.folderId != folderOf(asset.persistedId) || leavesStack(asset))
      moved.groupBy(asset => (folderOf(asset.persistedId), leavesStack(asset))).foreach {
        case ((folderId, leaves), assets) =>
          val changes = Map[String, Any](FieldConst.Asset.FOLDER_ID -> folderId) ++
            Option.when(leaves)(FieldConst.Asset.STACK_PRIMARY_ID -> None)
          assetService.updateByQuery(Query.withIds(assets.map(_.persistedId).toSet), changes): Unit
      }
      renamed.foreach {
        (asset, _, fileName) =>
          val folderId = Some(folderOf(asset.persistedId)).filter(_ != asset.folderId)
          assetService.renamed(asset.persistedId, fileName, folderId, leavesStack(asset)): Unit
      }
      assetDao.setStackPrimaries(stacks.pointers): Unit
      folderService.recycleEmptied(externalFolder.persistedId)
    }

  /**
   * The folder that mirrors the directory of these names below the External folder's, made or restored as for an import. Each
   * folder on the way is found by its name key and given the name that its directory is spelled with now, unless one spelled as
   * the folder is among the `mirrored` too ([[placeExternalAssets]]). The caller holds the tree's turn.
   */
  private def mirrorOf(externalFolder: ExternalFolder, folderNames: List[String], mirrored: Set[List[String]]): Folder =
    val folder = folderService.ensurePath(externalFolder.folderId, folderNames, externalFolder.id)
    folderService.getPath(folder.persistedId).tail.zip(folderNames.inits.toList.reverse.tail).foreach {
      (mirror, names) =>
        if mirror.name != names.last && !mirrored.contains(names.init :+ mirror.name) then
          folderService.respell(mirror, names.last)
    }
    folder

  /**
   * Has a Recoverable asset of the External folder come back, as its file has, at `relPath` below the directory: one whose row
   * the caller's transaction has locked as such (`AssetService.lockRecoverable`) under the tree's turn, once the contents that it
   * would have are free. In that transaction, and answers the asset as it is now.
   *
   * It comes back among the live ones ([[LiveAssets.rejoin]]) in the folder that mirrors the file's directory, made or restored
   * as for an import (`IntakeService.completeImport`), under the file's name, which the Search document follows. All else stayed
   * with it: its Faces, Edit, metadata values and Preview. It is refused where an import of its content has committed since the
   * caller found that content free (`ContentImportedMeanwhileException`); the caller's transaction then rolls back, the folder
   * with it.
   *
   * The locks are those of a library operation (**Lock order**): the tree's turn and the asset, which the caller holds, folder
   * names, the stats, the people, then the rows that hang off the asset.
   */
  def returnExternalAsset(asset: Asset, externalFolder: ExternalFolder, relPath: String, mirrored: Set[List[String]]): Asset =
    txManager.withTransaction {
      val assetId = asset.persistedId
      val names = relPath.split(RelPath.SEPARATOR).toList
      val folder = mirrorOf(externalFolder, ExternalAssetService.mirroredNames(names.init), mirrored)
      val returned =
        liveAssets.rejoin(List(asset), Rejoining.WithItsFile(folder.persistedId, names.last)).back.headOption.getOrElse {
          // The caller found the content free under the tree's turn, which every operation that brings an asset back takes first.
          // An import takes no turn, so only one that has committed since can have the content
          throw ContentImportedMeanwhileException()
        }
      // The Search document holds the words of the file name. The asset was read whole, metadata values and all, which this writes
      if returned.fileName != asset.fileName then searchService.reindexAsset(returned)
      logger.debug(
        s"Asset [$assetId] of External folder [${externalFolder.persistedId}] has come back into folder [${folder.persistedId}]")
      returned
    }

  /**
   * Brings back the Recoverable assets that the deletion of the External folder took, as an Admin restores it, in the caller's
   * transaction, which holds the turns of the paths and of the tree, the name of its top folder and the Admin's account (**Lock
   * order**), and writes the External folder's row once this is done. Answers which came back and which did not.
   *
   * They are its Recoverable assets whose files it still remembers (`ExternalFileDao.recoverableRemembered`): not by the time of
   * their removal, which two removals may share, and an asset that came back with no file would be an External asset that nothing
   * removes again. Those that its scans removed before stay Recoverable assets, as they would have. Locked as such in ID order
   * (`AssetService.lockRecoverableAmong`), they come back among the live ones ([[LiveAssets.rejoin]]) all at once, one statement
   * for each table however many they are, in the folders and under the names they had; those folders then come back with the top
   * folder (`FolderService.restoreExternal`).
   *
   * One whose content a live asset has now, imported since, cannot come back while that one has it (`asset_01`), as in a restore
   * from the Trash: it stays a Recoverable asset, and the answer names that one as the holder. An import of such a content whose
   * insert has not committed refuses the whole of it (`ContentImportedMeanwhileException`).
   */
  def restoreExternalAssets(externalFolder: ExternalFolder): ExternalRestore =
    txManager.withTransaction {
      val id = externalFolder.persistedId
      val recoverable = assetService.lockRecoverableAmong(externalFileDao.recoverableRemembered(id))
      val Rejoined(back, stayed) = liveAssets.rejoin(recoverable, Rejoining.WithItsExternalFolder)
      // After the assets: it brings back the folders that hold a live one
      folderService.restoreExternal(externalFolder): Unit
      logger.debug(s"${back.size} assets of External folder [$id] came back with it")
      ExternalRestore(back.map(_.persistedId).toSet, stayed)
    }

  /**
   * The last stage of a refresh, in one transaction: has the External asset whose original was rewritten be what an import would
   * make of the file as it is now. The asset stays the one it is, and only what is read off a file is written anew
   * (`AssetDao.setOfFile`), with its Preview, its bytes in the stats, its edited images, which are rendered again, and its Faces,
   * unless the file has the same picture (`AssetRefresh`). What a user has given it stays: its albums, Locations, metadata
   * values, Edit and shifted capture date. So does its Search document, which holds nothing of the file but its name. In the same
   * transaction the file is remembered as of the content it has (`ExternalFolderService.setRefreshed`).
   *
   * It is a drop that changes nothing where the file changed or went since it was read (`FileChangedException`) or the asset did;
   * where the External folder takes no more files (`ExternalFolderClosedException`); and where another asset of the Library has
   * come to have the content (`DuplicateException`).
   *
   * The Preview of the new content was stored before (`AssetService.addPreview`) beside the one that the asset has. The commit
   * makes it the asset's, as the content is, and the other is deleted after that. That one cannot be current again by then: one
   * refresh of an asset runs at a time (`FilesInFlight`). The images of the new Faces are stored before the transaction too
   * (`FaceRecognitionService.withImages`), and those of the former Faces deleted after it.
   *
   * The locks are those of a library operation (**Lock order**): the tree's turn, the asset, the stats, then the people.
   */
  def completeRefresh(dataAsset: AssetWithData): Asset =
    val file = refreshOf(dataAsset)
    externalFolderService.requireAsRead(file)
    val upright = Option.when(dataAsset.asset.isStillImage)(assetService.uprightSize(dataAsset))

    dataAsset.detectedFaces match
      case Some(detected) =>
        faceRecognitionService.withImages(dataAsset.asset.persistedId, detected) {
          faces => recordRefresh(dataAsset, upright, Some(faces))
        }
      case None => recordRefresh(dataAsset, upright, faces = None)

  private def refreshOf(dataAsset: AssetWithData): ImportOrigin.Source.External =
    dataAsset.refresh.map(_.file).getOrElse(throw IllegalStateException(s"No refresh: $dataAsset"))

  /** The transaction of [[completeRefresh]]. `faces` are the new ones, whose images are stored; none where the asset keeps its. */
  private[core] def recordRefresh(dataAsset: AssetWithData, upright: Option[(Int, Int)], faces: Option[List[Face]]): Asset =
    val file = refreshOf(dataAsset)
    val fresh = dataAsset.asset
    val assetId = fresh.persistedId
    txManager.withTransactionRetryingDeadlocks(s"The refresh of asset [$assetId]", IntakeService.COMPLETION_ATTEMPTS) {
      externalFolderService.requireOpenFor(file)
      val stored = assetDao.lockCompleted(Set(assetId)).headOption.getOrElse(throw FileChangedException())
      val isShifted = stored.originalCreatedAtSource.contains(CaptureDateSource.Shifted)
      val refreshed = assetService.setOfFile(
        if isShifted then
          fresh.copy(originalCreatedAt = stored.originalCreatedAt, originalCreatedAtSource = stored.originalCreatedAtSource)
        else fresh)
      statsService.transition(before = List(stored), after = List(stored.copy(sizeBytes = fresh.sizeBytes)))
      faces.foreach(faceRecognitionService.replaceFaces(refreshed, _))
      assetEditService.originalReplaced(assetId, upright)
      externalFolderService.setRefreshed(file, fresh)
      txManager.afterCommit(faceScanService.startFor(fresh))
      if stored.contentKey != refreshed.contentKey then
        txManager.afterCommit(assetService.deleteImages(assetId, List(AssetImage.Preview(stored.contentKey))))
      refreshed
    }
