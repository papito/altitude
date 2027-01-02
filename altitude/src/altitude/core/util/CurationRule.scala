package altitude.core.util

import java.time.LocalDateTime

import altitude.core.models.BundledFrame
import altitude.core.models.BundleKind
import altitude.core.models.CurationBundle
import altitude.core.models.CurationFrame
import altitude.core.models.CurationSet
import altitude.core.models.Face
import altitude.core.models.ImageQuality
import altitude.core.models.LibrarySettings

object CurationRule:

  private val SIMILAR_SIZE_FACTOR = 2.0

  def assess(frames: List[CurationFrame], settings: LibrarySettings): CurationSet =
    val inCaptureOrder = frames.sorted(captureOrder)
    val darkFrames = inCaptureOrder.filter(_.asset.imageQuality.exists(isDark(_, settings)))
    val brightFrames = inCaptureOrder.filter(_.asset.imageQuality.exists(isBright(_, settings)))
    val darkIds = avoidableIds(darkFrames, frames.size)
    val brightIds = avoidableIds(brightFrames, frames.size)

    val assessed = inCaptureOrder.map {
      frame =>
        val others = inCaptureOrder.filterNot(_ eq frame)
        val mates = others.filter(other => frame.asset.sequenceId.exists(other.asset.sequenceId.contains))
        val closed = closedEyes(frame, settings)
        val mateEyes = mates.flatMap(eyesByPerson).groupMap(_._1)(_._2)
        val avoidableBlink = closed.exists(person => mateEyes.get(person).forall(_.exists(_ >= settings.curationEyesClosedLimit)))
        val id = frame.asset.persistedId
        val problems = frame.asset.imageQuality.toList.flatMap {
          quality =>
            val distant = hasLuminanceGap(quality, mates, settings)
            val darker = quality.luminance < ImageMeasurement.TARGET_LUMINANCE
            List(
              BundleKind.PoorFaces -> hasPoorFaces(frame, others, mates, settings),
              BundleKind.EyesClosed -> avoidableBlink,
              BundleKind.Blurry -> isBlurry(frame, quality, others, mates, settings),
              BundleKind.TooDark -> (darkIds(id) || (distant && darker)),
              BundleKind.TooBright -> (brightIds(id) || (distant && !darker))
            ).collect { case (kind, true) => kind }
        }
        (frame, problems, closed.map(id -> _))
    }

    val byKind = assessed
      .collect { case (frame, main :: rest, _) => main -> BundledFrame(frame, rest) }
      .groupMap(_._1)(_._2)

    CurationSet(
      frames = inCaptureOrder,
      bundles = BundleKind.values.toList.flatMap(kind => byKind.get(kind).map(CurationBundle(kind, _))),
      contenders = assessed.collect { case (frame, Nil, _) => frame },
      closedEyes = assessed.flatMap(_._3).toSet
    )

  private val captureOrder: Ordering[CurationFrame] =
    given Ordering[LocalDateTime] = Ordering.fromLessThan(_.isBefore(_))
    Ordering.by(
      frame => (frame.asset.originalCreatedAt.isEmpty, frame.asset.originalCreatedAt, frame.asset.createdAt, frame.asset.id))

  private def avoidableIds(flagged: List[CurationFrame], total: Int): Set[String] =
    if flagged.size == total then Set.empty else flagged.map(_.asset.persistedId).toSet

  private def hasPoorFaces(
      frame: CurationFrame,
      others: List[CurationFrame],
      mates: List[CurationFrame],
      settings: LibrarySettings): Boolean =
    val people = facesByPerson(frame)
    val belowBest = people.exists {
      (person, faces) =>
        val bestHere = faces.map(_.quality).max
        others.exists(
          _.faces.exists(face => face.personId.contains(person) && face.quality - bestHere >= settings.curationFaceQualityGap))
    }
    val mateAppearances = mates.flatMap(mate => facesByPerson(mate).keys).groupMapReduce(identity)(_ => 1)(_ + _)
    belowBest || mateAppearances.exists((person, count) => !people.contains(person) && count * 2 > mates.size + 1)

  private def eyesByPerson(frame: CurationFrame): Map[String, Double] =
    facesByPerson(frame).flatMap((person, faces) => faces.flatMap(_.eyeOpenness).maxOption.map(person -> _))

  private def closedEyes(frame: CurationFrame, settings: LibrarySettings): Set[String] =
    eyesByPerson(frame).collect { case (person, openness) if openness < settings.curationEyesClosedLimit => person }.toSet

  private def isBlurry(
      frame: CurationFrame,
      quality: ImageQuality,
      others: List[CurationFrame],
      mates: List[CurationFrame],
      settings: LibrarySettings): Boolean =
    val ratio = settings.curationBlurRatio
    val comparisons = facesByPerson(frame).toList.flatMap {
      (person, faces) =>
        val bestByFace = for
          face <- faces
          sharpness <- face.sharpness
          best <- others.flatMap {
            other =>
              other.faces
                .filter(candidate => candidate.personId.contains(person) && isSimilarSize(face, frame, candidate, other))
                .flatMap(_.sharpness)
          }.maxOption
        yield sharpness < ratio * best

        Option.when(bestByFace.nonEmpty)(bestByFace.forall(identity))
    }

    if comparisons.nonEmpty then comparisons.contains(true)
    else mates.exists(_.asset.imageQuality.exists(other => quality.sharpness < ratio * other.sharpness))

  private def isDark(quality: ImageQuality, settings: LibrarySettings): Boolean =
    quality.crushedShadows >= settings.curationCrushedFraction || quality.luminance < settings.curationDarkLuminance

  private def isBright(quality: ImageQuality, settings: LibrarySettings): Boolean =
    quality.clippedHighlights >= settings.curationClippedFraction || quality.luminance > settings.curationBrightLuminance

  private def hasLuminanceGap(quality: ImageQuality, mates: List[CurationFrame], settings: LibrarySettings): Boolean =
    val distance = distanceFromTarget(quality.luminance)
    mates.exists(
      _.asset.imageQuality.exists(other => distance - distanceFromTarget(other.luminance) >= settings.curationLuminanceGap))

  private def distanceFromTarget(luminance: Double): Double = Math.abs(luminance - ImageMeasurement.TARGET_LUMINANCE)

  private def facesByPerson(frame: CurationFrame): Map[String, List[Face]] =
    frame.faces.flatMap(face => face.personId.map(_ -> face)).groupMap(_._1)(_._2)

  private def isSimilarSize(face: Face, frame: CurationFrame, other: Face, otherFrame: CurationFrame): Boolean =
    val (area, otherArea) = (measuredArea(face, frame), measuredArea(other, otherFrame))
    Math.max(area, otherArea) <= SIMILAR_SIZE_FACTOR * Math.min(area, otherArea)

  private def measuredArea(face: Face, frame: CurationFrame): Double =
    val scale = ImageMeasurement.fitScale(frame.asset.width, frame.asset.height)
    face.width.toDouble * face.height * scale * scale
