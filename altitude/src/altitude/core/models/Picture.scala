package altitude.core.models

object Picture:
  def of(asset: Asset): Picture =
    Picture(asset.persistedId, asset.assetType.mediaType, asset.width, asset.height, asset.durationMs, asset.perceptualHash)

/**
 * What tells the picture that the asset of `assetId` was made from, as a file is compared with it (`AssetService.hasPictureOf`):
 * its media type, its size and, for a Video or an animated image, its length. A still image is told by its perceptual hash, where
 * the import measured one, and any other by the Preview kept under the asset's ID.
 */
case class Picture(
    assetId: String,
    mediaType: String,
    width: Int,
    height: Int,
    durationMs: Option[Long],
    perceptualHash: Option[PerceptualHash]):

  /** An image that is one picture, as [[Asset.isStillImage]] */
  def isStillImage: Boolean = Asset.isStill(mediaType, durationMs)
