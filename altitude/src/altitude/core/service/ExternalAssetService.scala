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
  def mirrored(directories: Set[List[String]]): Set[List[String]] =
    directories.flatMap(FolderService.mirroredNames(_).inits)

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

  def removeExternalAssets(externalFolderId: String, at: OffsetDateTime = Util.utcNow)(choose: => Set[String])(
      after: Set[String] => Unit): Int =
    txManager.withTransaction {
      folderService.lockTree()
      val chosen = choose
      val (assets, staying) = assetService.lockLiveStacks(chosen).partition(asset => chosen.contains(asset.persistedId))
      liveAssets.leave(assets, Leaving.AsRecoverable(at), staying)
      folderService.recycleEmptied(externalFolderId)
      after(assets.map(_.persistedId).toSet)
      assets.size
    }

  def placeExternalAssets(externalFolder: ExternalFolder, relPaths: Map[String, String], mirrored: Set[List[String]]): Unit =
    txManager.withTransaction {
      folderService.lockTree()
      val (moving, staying) =
        assetService.lockLiveStacks(relPaths.keySet).partition(asset => relPaths.contains(asset.persistedId))
      val placed = moving.map {
        asset =>
          val names = relPaths(asset.persistedId).split(RelPath.SEPARATOR).toList
          (asset, FolderService.mirroredNames(names.init), names.last)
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

      // Folder and name go in one write: PostgreSQL checks every foreign key of a row that a transaction writes twice, and the
      // lock on its owner can deadlock with a write of that account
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

  private def mirrorOf(externalFolder: ExternalFolder, folderNames: List[String], mirrored: Set[List[String]]): Folder =
    val folder = folderService.ensurePath(externalFolder.folderId, folderNames, externalFolder.id)
    folderService.getPath(folder.persistedId).tail.zip(folderNames.inits.toList.reverse.tail).foreach {
      (mirror, names) =>
        if mirror.name != names.last && !mirrored.contains(names.init :+ mirror.name) then
          folderService.respell(mirror, names.last)
    }
    folder

  def returnExternalAsset(asset: Asset, externalFolder: ExternalFolder, relPath: String, mirrored: Set[List[String]]): Asset =
    txManager.withTransaction {
      val assetId = asset.persistedId
      val names = relPath.split(RelPath.SEPARATOR).toList
      val folder = mirrorOf(externalFolder, FolderService.mirroredNames(names.init), mirrored)
      val returned =
        liveAssets.rejoin(List(asset), Rejoining.WithItsFile(folder.persistedId, names.last)).back.headOption.getOrElse {
          throw ContentImportedMeanwhileException()
        }
      if returned.fileName != asset.fileName then searchService.indexAsset(assetId)
      logger.debug(
        s"Asset [$assetId] of External folder [${externalFolder.persistedId}] has come back into folder [${folder.persistedId}]")
      returned
    }

  def restoreExternalAssets(externalFolder: ExternalFolder): ExternalRestore =
    txManager.withTransaction {
      val id = externalFolder.persistedId
      val recoverable = assetService.lockRecoverableAmong(externalFileDao.recoverableRemembered(id))
      val Rejoined(back, stayed) = liveAssets.rejoin(recoverable, Rejoining.WithItsExternalFolder)
      folderService.restoreExternal(externalFolder): Unit
      logger.debug(s"${back.size} assets of External folder [$id] came back with it")
      ExternalRestore(back.map(_.persistedId).toSet, stayed)
    }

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

  private[core] def recordRefresh(dataAsset: AssetWithData, upright: Option[(Int, Int)], faces: Option[List[Face]]): Asset =
    val file = refreshOf(dataAsset)
    val fresh = dataAsset.asset.copy(storedBytes = dataAsset.asset.sizeBytes)
    val assetId = fresh.persistedId
    txManager.withTransactionRetryingDeadlocks(s"The refresh of asset [$assetId]", IntakeService.COMPLETION_ATTEMPTS) {
      externalFolderService.requireOpenFor(file)
      val stored = assetDao.lockCompleted(Set(assetId)).headOption.getOrElse(throw FileChangedException())
      val isShifted = stored.originalCreatedAtSource.contains(CaptureDateSource.Shifted)
      val refreshed = assetService.setOfFile(
        if isShifted then
          fresh.copy(originalCreatedAt = stored.originalCreatedAt, originalCreatedAtSource = stored.originalCreatedAtSource)
        else fresh)
      statsService.transition(before = List(stored), after = List(refreshed))
      faces.foreach(faceRecognitionService.replaceFaces(refreshed, _))
      assetEditService.originalReplaced(assetId, upright)
      externalFolderService.setRefreshed(file, fresh)
      txManager.afterCommit(faceScanService.startFor(fresh))
      if stored.fileKey != refreshed.fileKey then
        txManager.afterCommit(assetService.deleteImages(assetId, AssetImage.uneditedAt(stored.fileKey)))
      refreshed
    }
