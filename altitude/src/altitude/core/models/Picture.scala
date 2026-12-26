package altitude.core.models

object Picture:
  def of(asset: Asset): Picture =
    Picture(asset.persistedId, asset.assetType.mediaType, asset.width, asset.height, asset.durationMs, asset.perceptualHash)

case class Picture(
    assetId: String,
    mediaType: String,
    width: Int,
    height: Int,
    durationMs: Option[Long],
    perceptualHash: Option[PerceptualHash]):

  def isStillImage: Boolean = Asset.isStill(mediaType, durationMs)
