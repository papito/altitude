package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.math.Ordering.Implicits.seqOrdering

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.ExportedAsset
import altitude.core.models.SeenVersion
import altitude.core.transactions.TransactionManager
import altitude.core.util.ExportNames
import altitude.core.util.SearchQuery
import altitude.core.util.SortKey

class ExportService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val txManager: TransactionManager = app.txManager

  def contents(assetIds: Set[String]): List[ExportedAsset] =
    txManager.asReadOnly {
      read(assetIds)
    }

  def contentsMatching(query: SearchQuery, description: Option[String]): List[ExportedAsset] =
    app.service.librarySearch.requireUndescribed(query, description)

    txManager.asReadOnly {
      read(app.service.librarySearch.matchingIds(query))
    }

  def file(assetId: String, version: Option[SeenVersion] = None): Option[Asset] =
    txManager.asReadOnly {
      val isExportable = read(Set(assetId)).exists(_.assetId == assetId)
      Option.when(isExportable)(app.service.asset.getById(assetId)).flatMap {
        latest => version.filterNot(_ == SeenVersion.of(latest)).fold(Some(latest))(olderVersion(latest, _))
      }
    }

  private def olderVersion(latest: Asset, asked: SeenVersion): Option[Asset] =
    app.service.asset
      .versionsOf(latest.persistedId)
      .find(older => SeenVersion(older.version, older.fileKey) == asked)
      .map(
        older =>
          latest.copy(
            fileName = ExportNames.ofVersion(latest.fileNameOf(older), older.version),
            fileKey = older.fileKey,
            assetType = older.assetType))

  private def read(assetIds: Set[String]): List[ExportedAsset] =
    val started = System.currentTimeMillis
    val assets = app.DAO.asset.getExportable(assetIds, withTriaged = !RequestContext.isGuest)
    val folders = app.service.folder
    val folderIds = assets.flatMap(_.folderId).toSet.filterNot(folders.isRootFolder)
    val pathOf = folders.getPaths(folderIds).map((id, path) => id -> path.map(_.name))
    val unreadable = app.service.externalFolder.unreadableOf(assets.filter(_.externalFolderId.isDefined).map(_.assetId).toSet)

    val placeOf = pathOf.values.toSeq.sortBy(_.map(SortKey.of)).zipWithIndex.toMap
    val contents = assets
      .map {
        asset =>
          ExportedAsset(
            assetId = asset.assetId,
            fileName = asset.fileName,
            folderPath = asset.folderId.flatMap(pathOf.get).getOrElse(Nil),
            sizeBytes = asset.sizeBytes,
            isExternal = asset.externalFolderId.isDefined,
            isUnreadable = unreadable.has(asset.assetId, asset.externalFolderId),
            isHidden = !assetIds.contains(asset.assetId)
          )
      }
      .sortBy(asset => placeOf.getOrElse(asset.folderPath, -1))
    logger.debug(
      s"Read ${contents.size} assets to export, ${contents.count(_.isUnreadable)} unreadable, of ${assetIds.size} asked, " +
        s"in ${System.currentTimeMillis - started}ms")
    contents
