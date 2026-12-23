package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.math.Ordering.Implicits.seqOrdering

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.ExportedAsset
import altitude.core.transactions.TransactionManager
import altitude.core.util.SearchQuery
import altitude.core.util.SortKey

/** What an Export takes of the Library. It only reads: no Permission is needed, and no lock is taken. */
class ExportService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val txManager: TransactionManager = app.txManager

  /**
   * What an export of the picked assets holds, read from one snapshot. Only live assets of the Library are taken, so none in the
   * Trash and no Recoverable asset, and for a Guest no triaged one. They are ordered by folder path, then by file name, both in
   * the natural order (`SortKey`), and last by ID. The assets with no folder path come first, and a folder comes before those
   * below it. So two reads of the same assets agree on their order.
   */
  def contents(assetIds: Set[String]): List[ExportedAsset] =
    txManager.asReadOnly {
      read(assetIds)
    }

  /**
   * [[contents]] of every asset a search matches now, scoped like `LibraryService.count`. A Describe search is refused, as
   * `LibraryService.onMatching` refuses it.
   */
  def contentsMatching(query: SearchQuery, description: Option[String]): List[ExportedAsset] =
    app.service.library.requireUndescribed(query, description)

    txManager.asReadOnly {
      read(app.service.search.matchingIds(app.service.search.withResolvedScope(query)))
    }

  private def read(assetIds: Set[String]): List[ExportedAsset] =
    val started = System.currentTimeMillis
    val assets = app.DAO.asset.getExportable(assetIds, withTriaged = !RequestContext.isGuest)
    val folders = app.service.folder
    val folderIds = assets.flatMap(_.folderId).toSet.filterNot(folders.isRootFolder)
    val pathOf = folders.getPaths(folderIds).map((id, path) => id -> path.map(_.name))
    val unreadable = app.service.externalFolder.unreadableOf(assets.filter(_.externalFolderId.isDefined).map(_.assetId).toSet)

    // Stable, so the assets of a folder keep the order they were read in
    val placeOf = pathOf.values.toSeq.sortBy(_.map(SortKey.of)).zipWithIndex.toMap
    val contents = assets
      .map {
        asset =>
          ExportedAsset(
            assetId = asset.assetId,
            fileName = asset.fileName,
            folderPath = asset.folderId.flatMap(pathOf.get).getOrElse(Nil),
            assetType = asset.assetType,
            sizeBytes = asset.sizeBytes,
            isEdited = asset.isEdited,
            isExternal = asset.externalFolderId.isDefined,
            isUnreadable = unreadable.has(asset.assetId, asset.externalFolderId)
          )
      }
      .sortBy(asset => placeOf.getOrElse(asset.folderPath, -1))
    logger.debug(
      s"Read ${contents.size} assets to export, ${contents.count(_.isUnreadable)} unreadable, of ${assetIds.size} asked, " +
        s"in ${System.currentTimeMillis - started}ms")
    contents
