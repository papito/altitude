package altitude.core.service

import java.util.concurrent.Semaphore
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.math.Ordering.Implicits.seqOrdering
import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.models.ExportedAsset
import altitude.core.transactions.TransactionManager
import altitude.core.util.EditRenderer
import altitude.core.util.ExifCopy
import altitude.core.util.ImageUtil
import altitude.core.util.SearchQuery
import altitude.core.util.SortKey

object ExportService:

  enum EditedFile:
    case Rendered(data: Array[Byte], mimeType: String, newExtension: Option[String])

    case NotEdited

    case Unrenderable

  private val JPEG = "image/jpeg"
  private val PNG = "image/png"

class ExportService(val app: Altitude):
  import ExportService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val txManager: TransactionManager = app.txManager

  private[core] val renderSlots = Semaphore(app.renderParallelism, true)

  def contents(assetIds: Set[String]): List[ExportedAsset] =
    txManager.asReadOnly {
      read(assetIds)
    }

  def contentsMatching(query: SearchQuery, description: Option[String]): List[ExportedAsset] =
    app.service.librarySearch.requireUndescribed(query, description)

    txManager.asReadOnly {
      read(app.service.librarySearch.matchingIds(query))
    }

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
            assetType = asset.assetType,
            sizeBytes = asset.sizeBytes,
            isEdited = asset.isEdited,
            isExternal = asset.externalFolderId.isDefined,
            isUnreadable = unreadable.has(asset.assetId, asset.externalFolderId) && !(asset.isEdited && asset.assetType.isRaw),
            isHidden = !assetIds.contains(asset.assetId)
          )
      }
      .sortBy(asset => placeOf.getOrElse(asset.folderPath, -1))
    logger.debug(
      s"Read ${contents.size} assets to export, ${contents.count(_.isUnreadable)} unreadable, of ${assetIds.size} asked, " +
        s"in ${System.currentTimeMillis - started}ms")
    contents

  def editedFile(assetId: String): EditedFile =
    val (asset, edit) = txManager.asReadOnly((app.DAO.asset.getById(assetId), app.DAO.assetEdit.get(assetId)))

    def unrenderable(why: String, cause: Option[Throwable] = None): EditedFile =
      logger.warn(s"Asset [$assetId] cannot be exported with its Edit, $why", cause.orNull)
      EditedFile.Unrenderable

    edit.map(_.recipe).filterNot(_.isIdentity) match
      case None => EditedFile.NotEdited
      case Some(_) if !asset.isStillImage => unrenderable("its original is no still image any more")
      case Some(recipe) =>
        renderSlots.acquire()
        try
          app.service.asset.bytesToEdit(asset) match
            case None => unrenderable("its original may have changed")
            case Some(original) =>
              Try(rendered(asset, original, recipe))
                .fold(ex => unrenderable("its original cannot be rendered", Some(ex)), identity)
        catch
          case _: IllegalOperationException if asset.isRaw => unrenderable("its Camera picture is missing")
          // Decoding a huge original can throw an OutOfMemoryError, which would end the whole export
          case fatal: Throwable if !NonFatal(fatal) =>
            if fatal.isInstanceOf[InterruptedException] then Thread.currentThread.interrupt()
            logger.error(s"Asset [$assetId] cannot be exported with its Edit: a fatal error", fatal)
            EditedFile.Unrenderable
        finally renderSlots.release()

  private def rendered(asset: Asset, original: Array[Byte], recipe: EditRecipe): EditedFile =
    val image = EditRenderer.render(original, recipe, longEdge = None)
    try
      ImageUtil.dropOpaqueAlpha(image)
      val isJpeg = (asset.isRaw || asset.assetType.mime == JPEG) && image.channels == 3
      val encoded = if isJpeg then ImageUtil.encodeJpeg(image, C.Edit.EXPORT_JPEG_QUALITY) else ImageUtil.encodePng(image)
      val data = ExifCopy
        .withExif(encoded, original, image.width, image.height)
        .fold(
          ex =>
            logger.warn(s"Asset [${asset.persistedId}] is exported with its Edit but without the original's EXIF", ex)
            encoded
          ,
          identity)
      if isJpeg then EditedFile.Rendered(data, JPEG, Option.when(asset.isRaw)("jpg"))
      else EditedFile.Rendered(data, PNG, Option.when(asset.assetType.mime != PNG)("png"))
    finally image.release()
