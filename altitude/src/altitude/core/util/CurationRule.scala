package altitude.core.util

import java.time.LocalDateTime

import altitude.core.models.BundledFrame
import altitude.core.models.BundleKind
import altitude.core.models.CurationBundle
import altitude.core.models.CurationFrame
import altitude.core.models.CurationNotice
import altitude.core.models.CurationProblem
import altitude.core.models.CurationReason
import altitude.core.models.CurationReason._
import altitude.core.models.CurationSet
import altitude.core.models.ExposureMeasure
import altitude.core.models.Face
import altitude.core.models.ImageQuality
import altitude.core.models.LibrarySettings

/**
 * Sorts the frames of a Curation set into Bundles, notices and Contenders. Pure, and run when a set is read: nothing is stored,
 * so a changed threshold applies from the next read.
 *
 * Relative tests compare only what is comparable: sharpness and exposure across scenes mostly reflect content, so whole-frame and
 * luminance comparisons stay within one Sequence, while same-Person tests run across the set. Eyes are the exception among those:
 * a Person's eyes compare within one Sequence, and with no other reading there they are held to the limit alone. Faces are never
 * compared across Persons, and the Image quality's score is never read.
 */
object CurationRule:

  /**
   * One Person's Faces compare on sharpness only within this factor of box area at the measurement box, where their sharpness was
   * measured: sharpness falls as a face fills the frame
   */
  private val SIMILAR_SIZE_FACTOR = 2.0

  def assess(frames: List[CurationFrame], settings: LibrarySettings): CurationSet =
    val inCaptureOrder = frames.sorted(captureOrder)
    val darkNotice = noticeOf(BundleKind.TooDark, inCaptureOrder.map(absoluteDark(_, settings)))
    val brightNotice = noticeOf(BundleKind.TooBright, inCaptureOrder.map(absoluteBright(_, settings)))

    val inSequence = inCaptureOrder.map {
      frame =>
        val sequenceMates = inCaptureOrder.filter(other => (other ne frame) && isSameSequence(frame, other))
        (frame, sequenceMates, closedEyes(frame, sequenceMates, settings))
    }
    val closedThroughout = inSequence.flatMap(_._3.collect { case (person, None) => person }).toSet
    val eyesNotice =
      Option.when(closedThroughout.nonEmpty)(CurationNotice(BundleKind.EyesClosed, Nil, people = closedThroughout.size))

    val assessed = inSequence.map {
      (frame, sequenceMates, eyes) =>
        val others = inCaptureOrder.filterNot(_ eq frame)
        val (darker, brighter) = luminanceGap(frame, sequenceMates, settings).toList
          .partition(_.luminance < ImageMeasurement.TARGET_LUMINANCE)

        // An absolute problem of every frame is the set's notice, so it no longer tells this frame from the others
        val dark = if darkNotice.isDefined then Nil else absoluteDark(frame, settings)
        val bright = if brightNotice.isDefined then Nil else absoluteBright(frame, settings)

        val problems =
          if frame.isMeasured then
            List(
              CurationProblem(BundleKind.PoorFaces, poorFaces(frame, others, sequenceMates, settings)),
              CurationProblem(BundleKind.EyesClosed, eyes.collect { case (_, Some(reason)) => reason }),
              CurationProblem(BundleKind.Blurry, blurry(frame, others, sequenceMates, settings)),
              CurationProblem(BundleKind.TooDark, dark ++ darker),
              CurationProblem(BundleKind.TooBright, bright ++ brighter)
            ).filter(_.reasons.nonEmpty)
          else Nil

        frame -> problems
    }

    val bundledByKind = assessed
      .collect { case (frame, main :: chips) => main.kind -> BundledFrame(frame, main.reasons, chips) }
      .groupMap(_._1)(_._2)

    CurationSet(
      frames = inCaptureOrder,
      notices = eyesNotice.toList ++ darkNotice ++ brightNotice,
      bundles = BundleKind.values.toList.flatMap(kind => bundledByKind.get(kind).map(CurationBundle(kind, _))),
      contenders = assessed.collect { case (frame, Nil) => frame },
      closedEyes = inSequence.flatMap((frame, _, eyes) => eyes.map((person, _) => frame.asset.persistedId -> person)).toSet
    )

  /**
   * Capture order, undated frames last, then import time and ID, so the order is stable and an undated Sequence shows as uploaded
   * rather than by random IDs. `AssetDao.sequenceFramesStatement`, which cuts a window, and the queue's cover in
   * `sequencesToCurateStatement` must sort the same way.
   */
  private val captureOrder: Ordering[CurationFrame] =
    given Ordering[LocalDateTime] = Ordering.fromLessThan(_.isBefore(_))
    Ordering.by(
      frame => (frame.asset.originalCreatedAt.isEmpty, frame.asset.originalCreatedAt, frame.asset.createdAt, frame.asset.id))

  /**
   * A Person whose best Face here is at least the gap under that Person's best in the other frames, or, in a Sequence, a Person
   * in most of its frames missing here. The best comes from the other frames only: a Person twice in this one (twins) is nothing
   * a Pick can tell apart, so only this frame's better Face of them is compared, as the face strip shows it.
   */
  private def poorFaces(
      frame: CurationFrame,
      others: List[CurationFrame],
      sequenceMates: List[CurationFrame],
      settings: LibrarySettings): List[CurationReason] =
    val belowBest = for
      (person, faces) <- facesByPerson(frame)
      quality = faces.map(_.quality).max
      best <- facesOf(person, others).map(_.quality).maxOption
      if best - quality >= settings.curationFaceQualityGap
    yield FaceQuality(person, quality, best)

    val sequenceSize = sequenceMates.size + 1
    val foundInMates = sequenceMates.flatMap(mate => personIds(mate).distinct)
    val missing = foundInMates.distinct.filterNot(personIds(frame).contains).flatMap {
      person =>
        val foundIn = foundInMates.count(_ == person)
        // A strict majority: at half, two halves holding a Person each would put every frame in the Bundle. As this frame lacks
        // the Person, a majority is always at least two frames
        Option.when(foundIn * 2 > sequenceSize)(PersonMissing(person, foundIn, sequenceSize))
    }

    belowBest ++ missing

  private def isSameSequence(frame: CurationFrame, other: CurationFrame): Boolean =
    frame.asset.sequenceId.exists(other.asset.sequenceId.contains)

  /**
   * Each Person whose eyes are closed here, with the reason, or with None where the Sequence's other frames read their eyes and
   * found them closed in every one (the set's notice, as no Pick can fix it). A Person twice in this frame is judged by their
   * more open eyes, as in Poor faces.
   */
  private def closedEyes(
      frame: CurationFrame,
      sequenceMates: List[CurationFrame],
      settings: LibrarySettings): List[(String, Option[EyesClosed])] =
    val limit = settings.curationEyesClosedLimit
    val matesEyes = sequenceMates.map(eyesByPerson(_).toMap)
    for
      (person, openness) <- eyesByPerson(frame)
      if openness < limit
      best = matesEyes.flatMap(_.get(person)).maxOption
    yield person -> Option.when(best.forall(_ >= limit))(EyesClosed(person, openness, limit, best))

  /** The most open eyes of each Person whose eyes were read in the frame, the Persons in the order of their first Face */
  private def eyesByPerson(frame: CurationFrame): List[(String, Double)] =
    facesByPerson(frame).flatMap((person, faces) => faces.flatMap(_.eyeOpenness).maxOption.map(person -> _))

  /**
   * A Person under the ratio of their sharpest similar-size Face in another frame. Of a Person twice here, only the Face that
   * fares best against its comparison is judged, as for Poor faces. A frame with no such Person is compared whole against the
   * sharpest of its Sequence, and not at all outside one.
   */
  private def blurry(
      frame: CurationFrame,
      others: List[CurationFrame],
      sequenceMates: List[CurationFrame],
      settings: LibrarySettings): List[CurationReason] =
    val ratio = settings.curationBlurRatio
    val comparablePeople = for
      (person, faces) <- facesByPerson(frame)
      compared = for
        face <- faces
        sharpness <- face.sharpness
        best <- others
          .flatMap(other => facesOf(person, List(other)).filter(isSimilarSize(face, frame, _, other)))
          .flatMap(_.sharpness)
          .maxOption
      yield FaceSharpness(person, sharpness, best)
      // The margin over the ratio, which needs no division by a best of 0
      bestCompared <- compared.maxByOption(reason => reason.sharpness - ratio * reason.best)
    yield bestCompared

    if comparablePeople.nonEmpty then comparablePeople.filter(reason => reason.sharpness < ratio * reason.best)
    else
      (for
        quality <- frame.asset.imageQuality
        sharpest <- sequenceMates.flatMap(_.asset.imageQuality).map(_.sharpness).maxOption
        if quality.sharpness < ratio * sharpest
      yield FrameSharpness(quality.sharpness, sharpest)).toList

  private def absoluteDark(frame: CurationFrame, settings: LibrarySettings): List[Exposure] =
    exposureReadings(frame) {
      quality =>
        List(
          Option.when(quality.crushedShadows >= settings.curationCrushedFraction)(
            Exposure(ExposureMeasure.CrushedShadows, quality.crushedShadows, settings.curationCrushedFraction)),
          Option.when(quality.luminance < settings.curationDarkLuminance)(
            Exposure(ExposureMeasure.DarkLuminance, quality.luminance, settings.curationDarkLuminance))
        )
    }

  private def absoluteBright(frame: CurationFrame, settings: LibrarySettings): List[Exposure] =
    exposureReadings(frame) {
      quality =>
        List(
          Option.when(quality.clippedHighlights >= settings.curationClippedFraction)(
            Exposure(ExposureMeasure.ClippedHighlights, quality.clippedHighlights, settings.curationClippedFraction)),
          Option.when(quality.luminance > settings.curationBrightLuminance)(
            Exposure(ExposureMeasure.BrightLuminance, quality.luminance, settings.curationBrightLuminance))
        )
    }

  private def exposureReadings(frame: CurationFrame)(tests: ImageQuality => List[Option[Exposure]]): List[Exposure] =
    frame.asset.imageQuality.toList.flatMap(tests(_).flatten)

  /** The frame's luminance when it is at least the gap farther from the target than its Sequence's nearest frame */
  private def luminanceGap(
      frame: CurationFrame,
      sequenceMates: List[CurationFrame],
      settings: LibrarySettings): Option[LuminanceGap] =
    for
      quality <- frame.asset.imageQuality
      nearest <- sequenceMates.flatMap(_.asset.imageQuality).map(_.luminance).minByOption(distanceFromTarget)
      if distanceFromTarget(quality.luminance) - distanceFromTarget(nearest) >= settings.curationLuminanceGap
    yield LuminanceGap(quality.luminance, nearest)

  private def distanceFromTarget(luminance: Double): Double = Math.abs(luminance - ImageMeasurement.TARGET_LUMINANCE)

  /**
   * The notice of one absolute problem, when every frame has it (an unmeasured frame has no readings, so it stops the notice). It
   * names the tests every frame fails, or else every test some frame fails, as any of them: each frame fails at least one.
   */
  private def noticeOf(kind: BundleKind, readingsPerFrame: List[List[Exposure]]): Option[CurationNotice] =
    Option.when(readingsPerFrame.nonEmpty && readingsPerFrame.forall(_.nonEmpty)) {
      val byMeasure = readingsPerFrame.flatten.groupBy(_.measure)
      val inEveryFrame = byMeasure.filter((_, readings) => readings.size == readingsPerFrame.size)
      val named = if inEveryFrame.nonEmpty then inEveryFrame else byMeasure
      CurationNotice(kind, named.values.map(mildest).toList.sortBy(_.measure.ordinal), anyOf = inEveryFrame.isEmpty)
    }

  /** The reading true of all a notice's frames: a dark luminance is mildest at its highest, the others at their lowest */
  private def mildest(readings: List[Exposure]): Exposure =
    if readings.head.measure == ExposureMeasure.DarkLuminance then readings.maxBy(_.value) else readings.minBy(_.value)

  private def facesOf(person: String, frames: List[CurationFrame]): List[Face] =
    frames.flatMap(_.faces).filter(_.personId.contains(person))

  private def personIds(frame: CurationFrame): List[String] = frame.faces.flatMap(_.personId)

  /** The frame's Faces of each Person, the Persons in the order of their first Face, so the reasons keep the Faces' order */
  private def facesByPerson(frame: CurationFrame): List[(String, List[Face])] =
    personIds(frame).distinct.map(person => person -> frame.faces.filter(_.personId.contains(person)))

  /**
   * Whether two Faces, each of its frame, are of a similar size as measured: their box areas scaled by each frame's fit into the
   * measurement box, so a face framed alike in a 45 MP frame and a 12 MP one is compared, and one of the same pixel width is not
   */
  private def isSimilarSize(face: Face, frame: CurationFrame, other: Face, otherFrame: CurationFrame): Boolean =
    val (area, otherArea) = (measuredArea(face, frame), measuredArea(other, otherFrame))
    Math.max(area, otherArea) <= SIMILAR_SIZE_FACTOR * Math.min(area, otherArea)

  private def measuredArea(face: Face, frame: CurationFrame): Double =
    val scale = ImageMeasurement.fitScale(frame.asset.width, frame.asset.height)
    face.width.toDouble * face.height * scale * scale
