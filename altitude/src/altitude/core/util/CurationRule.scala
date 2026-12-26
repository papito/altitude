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

object CurationRule:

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

  private val captureOrder: Ordering[CurationFrame] =
    given Ordering[LocalDateTime] = Ordering.fromLessThan(_.isBefore(_))
    Ordering.by(
      frame => (frame.asset.originalCreatedAt.isEmpty, frame.asset.originalCreatedAt, frame.asset.createdAt, frame.asset.id))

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
        Option.when(foundIn * 2 > sequenceSize)(PersonMissing(person, foundIn, sequenceSize))
    }

    belowBest ++ missing

  private def isSameSequence(frame: CurationFrame, other: CurationFrame): Boolean =
    frame.asset.sequenceId.exists(other.asset.sequenceId.contains)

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

  private def eyesByPerson(frame: CurationFrame): List[(String, Double)] =
    facesByPerson(frame).flatMap((person, faces) => faces.flatMap(_.eyeOpenness).maxOption.map(person -> _))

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

  private def noticeOf(kind: BundleKind, readingsPerFrame: List[List[Exposure]]): Option[CurationNotice] =
    Option.when(readingsPerFrame.nonEmpty && readingsPerFrame.forall(_.nonEmpty)) {
      val byMeasure = readingsPerFrame.flatten.groupBy(_.measure)
      val inEveryFrame = byMeasure.filter((_, readings) => readings.size == readingsPerFrame.size)
      val named = if inEveryFrame.nonEmpty then inEveryFrame else byMeasure
      CurationNotice(kind, named.values.map(mildest).toList.sortBy(_.measure.ordinal), anyOf = inEveryFrame.isEmpty)
    }

  private def mildest(readings: List[Exposure]): Exposure =
    if readings.head.measure == ExposureMeasure.DarkLuminance then readings.maxBy(_.value) else readings.minBy(_.value)

  private def facesOf(person: String, frames: List[CurationFrame]): List[Face] =
    frames.flatMap(_.faces).filter(_.personId.contains(person))

  private def personIds(frame: CurationFrame): List[String] = frame.faces.flatMap(_.personId)

  private def facesByPerson(frame: CurationFrame): List[(String, List[Face])] =
    personIds(frame).distinct.map(person => person -> frame.faces.filter(_.personId.contains(person)))

  private def isSimilarSize(face: Face, frame: CurationFrame, other: Face, otherFrame: CurationFrame): Boolean =
    val (area, otherArea) = (measuredArea(face, frame), measuredArea(other, otherFrame))
    Math.max(area, otherArea) <= SIMILAR_SIZE_FACTOR * Math.min(area, otherArea)

  private def measuredArea(face: Face, frame: CurationFrame): Double =
    val scale = ImageMeasurement.fitScale(frame.asset.width, frame.asset.height)
    face.width.toDouble * face.height * scale * scale
