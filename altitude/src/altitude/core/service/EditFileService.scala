package altitude.core.service

import java.util.concurrent.Semaphore
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.VersionRefusedException
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.util.EditRenderer
import altitude.core.util.ExifBlock
import altitude.core.util.ExifCopy
import altitude.core.util.ImageUtil
import altitude.core.util.RawFile

class EditFileService(assetService: AssetService, renderParallelism: Int):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private[core] val renderSlots = Semaphore(renderParallelism, true)

  def edited(asset: Asset, recipe: EditRecipe): Array[Byte] =
    renderSlots.acquire()
    try
      val original = assetService.readShown(asset)(_.readAllBytes())
      try rendered(asset, original, recipe)
      catch
        case NonFatal(failure) =>
          logger.warn(s"The Edit of asset [${asset.persistedId}] cannot be rendered", failure)
          throw VersionRefusedException(C.Msg.Err.EDIT_UNRENDERABLE)
    finally renderSlots.release()

  private def rendered(asset: Asset, original: Array[Byte], recipe: EditRecipe): Array[Byte] =
    val image = EditRenderer.render(original, recipe)
    try
      ImageUtil.dropOpaqueAlpha(image)
      val isJpeg = (asset.isRaw || asset.assetType.mime == "image/jpeg") && image.channels == 3
      val encoded = if isJpeg then ImageUtil.encodeJpeg(image, C.Edit.JPEG_QUALITY) else ImageUtil.encodePng(image)
      ExifCopy
        .withExif(encoded, exifSourceOf(asset, original), image.width, image.height)
        .fold(
          ex =>
            logger.warn(s"The EXIF of asset [${asset.persistedId}] could not be copied to its edited photo", ex)
            encoded
          ,
          identity)
    finally image.release()

  private def exifSourceOf(asset: Asset, shown: Array[Byte]): Array[Byte] =
    if !asset.isRaw then shown
    else
      Try(assetService.readOriginal(asset)(raw => ExifBlock.of(RawFile.metadataOf(raw, asset.sizeBytes))))
        .getOrElse(shown)
