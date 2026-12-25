package altitude.core.models

/**
 * A frame of a Curation set as read for the rule. `faces` leaves out hidden and bad-match people. The rule never reads
 * `inAlbumOrLocation` or `histogram`, which only the view uses.
 */
case class CurationFrame(asset: Asset, faces: List[Face], inAlbumOrLocation: Boolean, histogram: Option[Histogram] = None):

  /** An unmeasured still image has no metrics, so it is a Contender */
  def isMeasured: Boolean = asset.imageQuality.isDefined

/** The problems a frame can be bundled under, most serious first: a frame sits under the first that holds for it */
enum BundleKind:
  case PoorFaces, EyesClosed, Blurry, TooDark, TooBright

/** An absolute exposure test: the metric read and the Setting it is held against */
enum ExposureMeasure:
  case CrushedShadows, DarkLuminance, ClippedHighlights, BrightLuminance

/** Why a frame has a problem: what is wrong, how much, and compared to what */
sealed trait CurationReason

object CurationReason:
  /** One of the frame's Faces against the best quality of the same Person in the set's other frames */
  case class FaceQuality(personId: String, quality: Double, best: Double) extends CurationReason

  /** A Person with no Face in this frame, found in `foundIn` of the `frames` frames of its Sequence in the set */
  case class PersonMissing(personId: String, foundIn: Int, frames: Int) extends CurationReason

  /**
   * A Person's eyes under the limit its Setting gives. `best` is their most open eyes in the set's other frames of the same
   * Sequence, where those are open: None where no other frame read that Person's eyes
   */
  case class EyesClosed(personId: String, openness: Double, limit: Double, best: Option[Double]) extends CurationReason

  /** One of the frame's Faces against the sharpest Face of the same Person at a similar size in the set's other frames */
  case class FaceSharpness(personId: String, sharpness: Double, best: Double) extends CurationReason

  /** The whole frame against the sharpest other frame of its Sequence in the set */
  case class FrameSharpness(sharpness: Double, sharpest: Double) extends CurationReason

  /** A metric past the limit its Setting gives */
  case class Exposure(measure: ExposureMeasure, value: Double, limit: Double) extends CurationReason

  /**
   * The frame's luminance against that of its Sequence's frame nearest `ImageMeasurement.TARGET_LUMINANCE`; the problem holding
   * it says which side of the target the frame is on
   */
  case class LuminanceGap(luminance: Double, nearest: Double) extends CurationReason

/** One problem of a frame with its reasons. A frame's problems other than the one that bundles it show as chips. */
case class CurationProblem(kind: BundleKind, reasons: List[CurationReason])

/** A frame under its most serious problem: the reasons for that problem, and its other problems in priority order */
case class BundledFrame(frame: CurationFrame, reasons: List[CurationReason], chips: List[CurationProblem])

/** The frames of a Curation set whose main problem is the same, in capture order */
case class CurationBundle(kind: BundleKind, frames: List[BundledFrame])

/**
 * A problem no Pick can fix: it belongs to the set, not to a Bundle.
 *
 * An absolute Too dark or Too bright that holds for every frame. Its readings are the tests every frame is past, or failing any,
 * each test some frame is past (`anyOf`): then every frame is past at least one of them. Each reading is the mildest value among
 * the frames past that test, so it holds for each of those frames.
 *
 * Eyes closed has no readings: `people` counts the Persons whose eyes are closed in every frame of a Sequence where their eyes
 * were read.
 */
case class CurationNotice(kind: BundleKind, readings: List[CurationReason.Exposure], anyOf: Boolean = false, people: Int = 0)

/**
 * What a resolve or a Curation recycling did: each Pick that left its Sequence, with that Sequence; the frames it recycled, which
 * may be fewer than it was asked to (a frame already in the trash, or one that left a Sequence's set meanwhile); and its Undo,
 * the sealed [[Restoration]] a reopen takes back
 */
case class CurationOutcome(sequenceOf: Map[String, String], recycled: Set[String], undo: String)

/** A row of the face strip: a Person of the set and its Face in each frame holding one, by the frame's asset ID */
case class CurationFaceRow(personId: String, faces: Map[String, Face])

/**
 * What `CurationRule` decides for a Curation set. Nothing here is stored.
 *
 * @param frames
 *   every frame, in capture order
 * @param notices
 *   the problems no Pick can fix, in the Bundles' order
 * @param bundles
 *   the Bundles that hold a frame, in priority order
 * @param contenders
 *   the frames in no Bundle, in capture order
 * @param closedEyes
 *   each frame and Person, by their IDs, where the rule found the Person's eyes closed: in a Bundle's reason, or in every frame
 *   of a Sequence, which is the notice's
 * @param heldBack
 *   how many frames of the Sequence lie past the window the set reads (set by `CurationService`, not the rule); a set with some
 *   holds only part of the Sequence, which stays in the queue
 */
case class CurationSet(
    frames: List[CurationFrame],
    notices: List[CurationNotice],
    bundles: List[CurationBundle],
    contenders: List[CurationFrame],
    closedEyes: Set[(String, String)] = Set.empty,
    heldBack: Int = 0):

  /** With no Bundle, the measurements cannot separate the frames */
  def isTooCloseToCall: Boolean = bundles.isEmpty

  /**
   * The rule's one suggestion: the only frame with no problem, when others have one. An unmeasured frame is a Contender for what
   * is not known of it, so it is never suggested.
   */
  def soleContender: Option[CurationFrame] = contenders match
    case List(only) if bundles.nonEmpty && only.isMeasured => Some(only)
    case _ => None

  /** The frames in the order of the Bundle rail */
  def railFrames: List[CurationFrame] = contenders ++ bundles.flatMap(_.frames.map(_.frame))

  /** What the stage opens on, the pinned frame and the focused one: the rail's first two frames, or a one-frame set's only frame */
  def openingFrames: (Option[CurationFrame], CurationFrame) = railFrames match
    case first :: second :: _ => (Some(first), second)
    case only => (None, only.head)

  /**
   * The face strip's rows: Persons found in the most frames first, ties in the rail's order. A Person twice in one frame shows
   * the better-quality Face.
   */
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
