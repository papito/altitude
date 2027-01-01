package altitude.core.util

import altitude.core.models.Picture
import altitude.core.models.SceneEmbedding

object NearDuplicateRule:

  val MAX_LOG_ASPECT_DIFFERENCE: Double = 0.01
  val MAX_HASH_DISTANCE: Int = 4
  val MIN_DINOV2_SIMILARITY: Double = 0.96
  val MAX_STORED_SCORE: Double = 20

  def isCandidate(picture: Picture, other: Picture): Boolean =
    hasNearHash(picture, other) && hasSameShape(picture, other)

  def isSimilar(dinov2: Option[SceneEmbedding], other: Option[SceneEmbedding]): Boolean =
    dinov2.zip(other).exists((a, b) => a.similarity(b) >= MIN_DINOV2_SIMILARITY)

  private def hasNearHash(picture: Picture, other: Picture): Boolean =
    picture.perceptualHash.isDefined && other.perceptualHash.isDefined &&
      picture.perceptualHash.get.distance(other.perceptualHash.get) <= MAX_HASH_DISTANCE

  private def hasSameShape(picture: Picture, other: Picture): Boolean =
    picture.width > 0 && picture.height > 0 && other.width > 0 && other.height > 0 &&
      math.abs(math.log(aspectRatio(picture) / aspectRatio(other))) <= MAX_LOG_ASPECT_DIFFERENCE

  private def aspectRatio(picture: Picture): Double = picture.width.toDouble / picture.height
