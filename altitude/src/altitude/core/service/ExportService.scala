package altitude.core.service

import java.util.concurrent.Semaphore
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.math.Ordering.Implicits.seqOrdering
import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.Altitude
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

  /** What an Export takes for an asset's Edit */
  enum EditedFile:
    /** The edited photo. `newExtension`, without a dot, is there only where its format is not the original's. */
    case Rendered(data: Array[Byte], mimeType: String, newExtension: Option[String])

    /** The asset has no Edit, or one that changes nothing: its original is what it shows */
    case NotEdited

    /** The Edit cannot be applied to the original as it is now, which is exported without it */
    case Unrenderable

  private val JPEG = "image/jpeg"
  private val PNG = "image/png"

/** What an Export takes of the Library. It only reads: no Permission is needed, and no lock is taken. */
class ExportService(val app: Altitude):
  import ExportService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val txManager: TransactionManager = app.txManager

  /** As many as the render queue has, but apart from those. All exports share them, first come, first served. */
  private[core] val renderSlots = Semaphore(app.editRenderParallelism, true)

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
   * [[contents]] of every asset a search matches now, scoped like `LibrarySearchService.count`. A Describe search is refused, as
   * `LibrarySearchService.onMatching` refuses it.
   */
  def contentsMatching(query: SearchQuery, description: Option[String]): List[ExportedAsset] =
    app.service.librarySearch.requireUndescribed(query, description)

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
            isUnreadable = unreadable.has(asset.assetId, asset.externalFolderId),
            isHidden = !assetIds.contains(asset.assetId)
          )
      }
      .sortBy(asset => placeOf.getOrElse(asset.folderPath, -1))
    logger.debug(
      s"Read ${contents.size} assets to export, ${contents.count(_.isUnreadable)} unreadable, of ${assetIds.size} asked, " +
        s"in ${System.currentTimeMillis - started}ms")
    contents

  /**
   * The asset with its last saved Edit, rendered at full size. A JPEG stays a JPEG unless the Edit leaves a pixel that is not
   * opaque; anything else is a PNG. It has the original's EXIF, where that can be copied. The caller checks that the account may
   * see the asset. Renders on the calling thread, which first waits for one of [[renderSlots]], however long that takes.
   *
   * @throws NotFoundException
   *   for an asset that is gone, or a Recoverable one
   * @throws IllegalOperationException
   *   for an edited asset with no original that the server may read
   * @throws StorageException
   *   when the original is there and cannot be read, an `ObjectStoreException` where its Object store failed. That says nothing
   *   of the Edit.
   * @throws InterruptedException
   *   when the thread is interrupted while it waits
   */
  def editedFile(assetId: String): EditedFile =
    val (asset, edit) = txManager.asReadOnly((app.DAO.asset.getById(assetId), app.DAO.assetEdit.get(assetId)))

    def unrenderable(why: String, cause: Option[Throwable] = None): EditedFile =
      logger.warn(s"Asset [$assetId] cannot be exported with its Edit, $why", cause.orNull)
      EditedFile.Unrenderable

    edit.map(_.recipe).filterNot(_.isIdentity) match
      case None => EditedFile.NotEdited
      // An External asset's file can come to be a Video, which is not read into memory
      case Some(_) if !asset.isStillImage => unrenderable("its original is no still image any more")
      case Some(recipe) =>
        // Before the original is read, so that no waiting export holds a whole file in memory
        renderSlots.acquire()
        try
          app.service.asset.bytesOfItsOriginal(asset) match
            case None => unrenderable("its original may have changed")
            case Some(original) =>
              Try(rendered(asset, original, recipe))
                .fold(ex => unrenderable("its original cannot be rendered", Some(ex)), identity)
        catch
          // Such as an OutOfMemoryError, also from the read: it must not end the export, or reach a handler that stops the server
          case fatal: Throwable if !NonFatal(fatal) =>
            if fatal.isInstanceOf[InterruptedException] then Thread.currentThread.interrupt()
            logger.error(s"Asset [$assetId] cannot be exported with its Edit: a fatal error", fatal)
            EditedFile.Unrenderable
        finally renderSlots.release()

  private def rendered(asset: Asset, original: Array[Byte], recipe: EditRecipe): EditedFile =
    val image = EditRenderer.render(original, recipe, longEdge = None)
    try
      ImageUtil.dropOpaqueAlpha(image)
      val isJpeg = asset.assetType.mime == JPEG && image.channels == 3
      val encoded = if isJpeg then ImageUtil.encodeJpeg(image, C.Edit.EXPORT_JPEG_QUALITY) else ImageUtil.encodePng(image)
      val data = ExifCopy
        .withExif(encoded, original, image.width, image.height)
        .fold(
          ex =>
            logger.warn(s"Asset [${asset.persistedId}] is exported with its Edit but without the original's EXIF", ex)
            encoded
          ,
          identity)
      if isJpeg then EditedFile.Rendered(data, JPEG, newExtension = None)
      else EditedFile.Rendered(data, PNG, Option.when(asset.assetType.mime != PNG)("png"))
    finally image.release()
