package altitude.core.util

import java.time.Duration

import altitude.core.models.Asset
import altitude.core.models.CaptureDateSource
import altitude.core.models.LibrarySettings
import altitude.core.models.SceneModel

object SequenceRule:

  val CameraClockSources: Set[CaptureDateSource] =
    Set(
      CaptureDateSource.ExifOriginal,
      CaptureDateSource.ExifDigitized,
      CaptureDateSource.XmpCreateDate,
      CaptureDateSource.FileName)

  def isDated(asset: Asset): Boolean =
    isFrame(asset) && asset.originalCreatedAt.isDefined && asset.originalCreatedAtSource.exists(CameraClockSources.contains)

  def isUndated(asset: Asset): Boolean =
    isFrame(asset) && asset.originalCreatedAt.isEmpty

  def isEligible(asset: Asset): Boolean =
    isDated(asset) || isUndated(asset)

  private def isFrame(asset: Asset): Boolean =
    asset.isStillImage && asset.isTriaged && asset.perceptualHash.isDefined

  def matches(asset: Asset, candidate: Asset, settings: LibrarySettings): Boolean =
    asset.ownerUserId == candidate.ownerUserId &&
      shotTogether(asset, candidate, settings) &&
      asset.width == candidate.width && asset.height == candidate.height &&
      lookAlike(asset, candidate, settings)

  private def shotTogether(asset: Asset, candidate: Asset, settings: LibrarySettings): Boolean =
    if isDated(asset) && isDated(candidate) then
      gapMs(asset, candidate) <= settings.sequenceMaxGapMs &&
      asset.publicMetadata.deviceModel == candidate.publicMetadata.deviceModel
    else isUndated(asset) && isUndated(candidate)

  private def lookAlike(asset: Asset, candidate: Asset, settings: LibrarySettings): Boolean =
    val similarities = SceneModel.values.toList.flatMap {
      model =>
        for
          embedding <- asset.sceneEmbeddings.of(model)
          other <- candidate.sceneEmbeddings.of(model)
        yield model -> embedding.similarity(other)
    }
    if similarities.isEmpty then
      asset.perceptualHash.get.distance(candidate.perceptualHash.get) <= settings.sequenceMaxHashDistance
    else similarities.exists((model, similarity) => similarity >= settings.sequenceMinSimilarity(model))

  private def gapMs(asset: Asset, candidate: Asset): Long =
    Duration.between(asset.originalCreatedAt.get, candidate.originalCreatedAt.get).abs.toMillis
