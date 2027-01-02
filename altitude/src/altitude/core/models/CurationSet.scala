package altitude.core.models

case class CurationFrame(asset: Asset, faces: List[Face], inAlbumOrLocation: Boolean, histogram: Option[Histogram] = None):

  def isMeasured: Boolean = asset.imageQuality.isDefined

enum BundleKind:
  case PoorFaces, EyesClosed, Blurry, TooDark, TooBright

enum ExposureMeasure:
  case CrushedShadows, DarkLuminance, ClippedHighlights, BrightLuminance

sealed trait CurationReason

object CurationReason:
  case class FaceQuality(personId: String, quality: Double, best: Double) extends CurationReason

  case class PersonMissing(personId: String, foundIn: Int, frames: Int) extends CurationReason

  case class EyesClosed(personId: String, openness: Double, limit: Double, best: Option[Double]) extends CurationReason

  case class FaceSharpness(personId: String, sharpness: Double, best: Double) extends CurationReason

  case class FrameSharpness(sharpness: Double, sharpest: Double) extends CurationReason

  case class Exposure(measure: ExposureMeasure, value: Double, limit: Double) extends CurationReason

  case class LuminanceGap(luminance: Double, nearest: Double) extends CurationReason

case class CurationProblem(kind: BundleKind, reasons: List[CurationReason])

case class BundledFrame(frame: CurationFrame, reasons: List[CurationReason], chips: List[CurationProblem])

case class CurationBundle(kind: BundleKind, frames: List[BundledFrame])

case class CurationNotice(kind: BundleKind, readings: List[CurationReason.Exposure], anyOf: Boolean = false, people: Int = 0)

case class CurationOutcome(change: LibraryChange.Curate, undo: String):

  def sequenceOf: Map[String, String] = change.restoration.sequenceOf

  def recycled: Set[String] = change.restoration.assetIds

case class CurationFaceRow(personId: String, faces: Map[String, Face])

object CurationSet:
  case class Summary(sequenceId: String, size: Int)

case class CurationSet(
    frames: List[CurationFrame],
    notices: List[CurationNotice],
    bundles: List[CurationBundle],
    contenders: List[CurationFrame],
    closedEyes: Set[(String, String)] = Set.empty,
    heldBack: Int = 0):

  def isTooCloseToCall: Boolean = bundles.isEmpty

  def soleContender: Option[CurationFrame] = contenders match
    case List(only) if bundles.nonEmpty && only.isMeasured => Some(only)
    case _ => None

  def railFrames: List[CurationFrame] = contenders ++ bundles.flatMap(_.frames.map(_.frame))

  def openingFrames: (Option[CurationFrame], CurationFrame) = railFrames match
    case first :: second :: _ => (Some(first), second)
    case only => (None, only.head)

  def faceRows: List[CurationFaceRow] =
    val placed = for
      frame <- railFrames
      face <- frame.faces
      personId <- face.personId
    yield (personId, frame.asset.persistedId, face)

    placed
      .groupBy(_._1)
      .toList
      .sortBy((personId, faces) => (-faces.map(_._2).distinct.size, placed.indexWhere(_._1 == personId)))
      .map((personId, faces) => CurationFaceRow(personId, faces.groupMap(_._2)(_._3).view.mapValues(_.maxBy(_.quality)).toMap))
