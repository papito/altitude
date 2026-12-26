package altitude.core.models

import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given

object ImageQuality:
  given JsonCodec.ReadWriter[ImageQuality] = JsonCodec.macroRW
  given Conversion[ujson.Value, ImageQuality] = json => JsonCodec.read[ImageQuality](json)

  def fromColumns(
      sharpness: Option[Double],
      luminance: Option[Double],
      clippedHighlights: Option[Double],
      crushedShadows: Option[Double],
      score: Option[Int]): Option[ImageQuality] =
    for
      sharpnessValue <- sharpness
      luminanceValue <- luminance
      clippedValue <- clippedHighlights
      crushedValue <- crushedShadows
      scoreValue <- score
    yield ImageQuality(
      sharpness = sharpnessValue,
      luminance = luminanceValue,
      clippedHighlights = clippedValue,
      crushedShadows = crushedValue,
      score = scoreValue
    )

case class ImageQuality(sharpness: Double, luminance: Double, clippedHighlights: Double, crushedShadows: Double, score: Int)
