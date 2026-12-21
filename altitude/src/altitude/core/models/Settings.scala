package altitude.core.models

import java.net.URI

import scala.util.Try

import altitude.core.Const
import altitude.core.util.ImageMeasurement

enum SettingGroup(val label: String):
  case FaceDetection extends SettingGroup("Face detection")
  case FaceRecognition extends SettingGroup("Face recognition and quality")
  case Video extends SettingGroup("Video")
  case Triage extends SettingGroup("Triage")
  case Search extends SettingGroup("Search")
  case Maps extends SettingGroup("Map")
  case Operations extends SettingGroup("Operations")

/** A Live setting is used from the next operation that reads it; a Restart setting from the next server start */
enum SettingKind:
  case Live, Restart

/** A Server setting holds for the whole server; a Library setting for each Library, which may override the Default */
enum SettingScope:
  case Server, Library

/** What a Setting's text must be. `error` is why a text is not one, or nothing when it is. */
enum SettingType:
  /** A number between the bounds, written as a plain decimal ([[SettingType.PLAIN_DECIMAL]]) */
  case Decimal(min: Double, max: Double = Double.MaxValue, minExclusive: Boolean = false, maxExclusive: Boolean = false)

  case Integer(min: Int, max: Int = Int.MaxValue)
  case Flag
  case Text

  /** A tile URL template, with the three placeholders the map fills in */
  case TileUrl
  case HttpUrl

  /** The one parse every reading of a number goes through; nothing for a non-numeric type or text */
  def number(text: String): Option[Double] = this match
    case Decimal(_, _, _, _) => Option.when(SettingType.PLAIN_DECIMAL.matches(text))(text.toDouble)
    case Integer(_, _) => text.toIntOption.map(_.toDouble)
    case _ => None

  def error(text: String): Option[String] = this match
    case Decimal(min, max, minExclusive, maxExclusive) =>
      number(text) match
        // What a JVM reads as a number and a Setting does not take is refused for how it is written, not as no number
        case None if text.toDoubleOption.exists(_.isFinite) => Some("Must be a plain decimal, with no exponent")
        case None => Some("Must be a number")
        case Some(value) if value < min || (minExclusive && value == min) =>
          Some(if minExclusive then s"Must be above ${SettingType.plain(min)}" else s"Must be at least ${SettingType.plain(min)}")
        case Some(value) if value > max || (maxExclusive && value == max) =>
          Some(if maxExclusive then s"Must be below ${SettingType.plain(max)}" else s"Must be at most ${SettingType.plain(max)}")
        case _ => None
    case Integer(min, max) =>
      number(text) match
        case None => Some("Must be a whole number")
        case Some(value) if value < min => Some(s"Must be at least $min")
        case Some(value) if value > max => Some(s"Must be at most $max")
        case _ => None
    case Flag => Option.unless(text == "true" || text == "false")("Must be true or false")
    case Text => None
    case TileUrl =>
      Option.unless(List("{z}", "{x}", "{y}").forall(text.contains))("Must contain {z}, {x} and {y}")
    case HttpUrl =>
      val uri = Try(URI.create(text)).toOption
      val scheme = uri.flatMap(uri => Option(uri.getScheme)).map(_.toLowerCase)
      Option.unless((scheme.contains("http") || scheme.contains("https")) && uri.exists(_.getHost != null))(
        "Must be an http or https URL")

  /** Whether two valid texts mean the same value: a number by its value, anything else by its text */
  def same(a: String, b: String): Boolean = this match
    case Decimal(_, _, _, _) | Integer(_, _) => number(a) == number(b)
    case _ => a == b

object SettingType:
  /**
   * Digits with at most one point, after an optional sign. A Setting is stored and shown as the text saved, so an exponent is
   * refused though a JVM reads it (and prints 0.00009 as 9.0E-5), as are hexadecimal, a type suffix, Infinity and NaN.
   */
  private val PLAIN_DECIMAL = """[+-]?(\d+\.?\d*|\.\d+)""".r

  /** A number as a Setting's text, in plain notation: `255`, not `255.0`, and `0.00002`, not `2.0E-5` */
  def plain(number: Double): String = BigDecimal(number).bigDecimal.stripTrailingZeros.toPlainString

/** `engine` names the one database engine a Setting applies to, when not both. Its default is its row's `default_value`. */
case class SettingDef(
    name: String,
    group: SettingGroup,
    label: String,
    help: String,
    valueType: SettingType,
    kind: SettingKind = SettingKind.Live,
    engine: Option[String] = None,
    scope: SettingScope = SettingScope.Library)

/** How the value of a rule's field must stand to that of its other */
enum Relation:
  /** At least `times` the other; with `orZero`, 0 also holds */
  case AtLeast(times: Int = 1, orZero: Boolean = false)
  case Under

  def holds(field: Double, other: Double): Boolean = this match
    case AtLeast(times, orZero) => (orZero && field == 0) || field >= times * other
    case Under => field < other

/** What a rule asks of one side, for the other side's value: `n` or higher, `n` or lower, over or under `n` */
case class Bound(n: Double, kind: Bound.Kind):
  import Bound.Kind.*

  def words: String = kind match
    case AtLeast => s"${SettingType.plain(n)} or higher"
    case AtMost => s"${SettingType.plain(n)} or lower"
    case Over => s"over ${SettingType.plain(n)}"
    case Under => s"under ${SettingType.plain(n)}"

  /** Whether a value that meets this bound also meets `other`, a bound of the same kind */
  def implies(other: Bound): Boolean = kind match
    case AtLeast | Over => n >= other.n
    case AtMost | Under => n <= other.n

object Bound:
  enum Kind:
    case AtLeast, AtMost, Over, Under

/**
 * A rule between two numeric Settings: how the value of `field` must stand to that of `other`. Judged only when both pass their
 * own rules, and reported against `field`, or, with an `otherMessage`, against `other` when only `other` changed: the value that
 * broke the rule is the one just typed.
 */
case class CrossRule(field: String, other: String, relation: Relation, message: String, otherMessage: Option[String] = None):

  def holds(fieldValue: Double, otherValue: Double): Boolean = relation.holds(fieldValue, otherValue)

  /** What `field` must be for `otherValue`, besides the 0 that `orZero` allows */
  def fieldBound(otherValue: Double): Bound = relation match
    case Relation.AtLeast(times, _) => Bound(times * otherValue, Bound.Kind.AtLeast)
    case Relation.Under => Bound(otherValue, Bound.Kind.Under)

  /** What `other` must be for `fieldValue`: a whole number where `other` is one */
  def otherBound(fieldValue: Double): Bound = relation match
    case Relation.AtLeast(times, _) =>
      val most = Settings.byName(other).valueType match
        case SettingType.Integer(_, _) => math.floor(fieldValue / times)
        case _ => fieldValue / times
      Bound(most, Bound.Kind.AtMost)
    case Relation.Under => Bound(fieldValue, Bound.Kind.Over)

/**
 * An immutable snapshot of the `setting` table, the Defaults, replaced whole on every load and save; the companion is the
 * registry. Both maps are keyed by name and hold valid text for every registered Setting.
 */
case class Settings(private val text: Map[String, String], private val defaults: Map[String, String]):

  def value(name: String): String = text(name)

  def default(name: String): String = defaults(name)

  val server: ServerSettings = ServerSettings(text)

  /** The values of a Library that overrides none of the Defaults */
  val library: LibrarySettings = libraryWith(Map.empty)

  /** The values of a Library that overrides some of the Defaults, with valid text by name */
  def libraryWith(overrides: Map[String, String]): LibrarySettings = LibrarySettings(text ++ overrides)

/** The typed values of the Settings of one scope, read from valid text by name */
sealed abstract class ScopedSettings(scope: SettingScope, values: Map[String, String]):

  // Every accessor reads through here, so one that reads a Setting of the other scope fails at the first load
  protected def text(name: String): String =
    require(Settings.byName(name).scope == scope, s"[$name] is not a $scope setting")
    values(name)

  protected def number(name: String): Double = Settings.byName(name).valueType.number(text(name)).get

/** The Server settings, which hold for the whole server */
final class ServerSettings(values: Map[String, String]) extends ScopedSettings(SettingScope.Server, values):
  import Settings.*

  val faceRecognitionHnswEfSearch: Int = number(FACE_RECOGNITION_HNSW_EF_SEARCH).toInt
  val mapTileUrl: String = text(MAP_TILE_URL)
  val mapTileAttribution: String = text(MAP_TILE_ATTRIBUTION)
  val mapGeocoderEnabled: Boolean = text(MAP_GEOCODER_ENABLED) == "true"
  val mapGeocoderUrl: String = text(MAP_GEOCODER_URL)

  /** Seconds */
  val dbPostgresReadStatementTimeout: Int = number(DB_POSTGRES_READ_STATEMENT_TIMEOUT).toInt

  /** Seconds */
  val pipelineShutdownTimeout: Int = number(PIPELINE_SHUTDOWN_TIMEOUT).toInt

  /** 0 means what the machine affords, see `util.ImportParallelism` */
  val importParallelism: Int = number(IMPORT_PARALLELISM).toInt

  /** Days an Import stays in the Import history; 0 keeps every Import */
  val importHistoryDays: Int = number(IMPORT_HISTORY_DAYS).toInt

  /** Minutes between two scans of the Watch folders */
  val watchFolderScanInterval: Int = number(WATCH_FOLDER_SCAN_INTERVAL).toInt

  /** Minutes between two scans of the External folders */
  val externalFolderScanInterval: Int = number(EXTERNAL_FOLDER_SCAN_INTERVAL).toInt

  /** From how many files on that are gone at once an External folder is put on a Removal hold */
  val externalFolderRemovalLimit: Int = number(EXTERNAL_FOLDER_REMOVAL_LIMIT).toInt

  /**
   * Days for which an asset removed from an External folder can come back, counted from its removal by the value as it is now, so
   * a change applies to every Recoverable asset
   */
  val externalFolderRecoveryDays: Int = number(EXTERNAL_FOLDER_RECOVERY_DAYS).toInt

  /**
   * Days for which an entry stays in the External folder history, or longer while an asset of it is a Recoverable asset; 0 keeps
   * every entry. Never less than [[externalFolderRecoveryDays]] but at 0
   */
  val externalFolderHistoryDays: Int = number(EXTERNAL_FOLDER_HISTORY_DAYS).toInt

/** The Library settings of one Library: the Defaults, with its overrides over them */
final class LibrarySettings(values: Map[String, String]) extends ScopedSettings(SettingScope.Library, values):
  import Settings.*

  val faceYunetConfidenceThreshold: Double = number(FACE_YUNET_CONFIDENCE_THRESHOLD)
  val faceYunetNmsThreshold: Double = number(FACE_YUNET_NMS_THRESHOLD)
  val faceDetectionBoundingBoxSize: Int = number(FACE_DETECTION_BOUNDING_BOX_SIZE).toInt
  val faceDetectionMinFaceSize: Int = number(FACE_DETECTION_MIN_FACE_SIZE).toInt
  val faceRecognitionCosineDistanceThreshold: Double = number(FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD)
  val faceRecognitionMatchCount: Int = number(FACE_RECOGNITION_MATCH_COUNT).toInt
  val faceQualityEnrollThreshold: Double = number(FACE_QUALITY_ENROLL_THRESHOLD)
  val faceQualityKeepThreshold: Double = number(FACE_QUALITY_KEEP_THRESHOLD)
  val videoFacesSampleIntervalMs: Int = number(VIDEO_FACES_SAMPLE_INTERVAL_MS).toInt
  val videoFacesMaxSampledFrames: Int = number(VIDEO_FACES_MAX_SAMPLED_FRAMES).toInt
  val videoFacesMinClusterFrames: Int = number(VIDEO_FACES_MIN_CLUSTER_FRAMES).toInt
  val videoPreviewMinLuminance: Double = number(VIDEO_PREVIEW_MIN_LUMINANCE)
  val sequenceMaxGapMs: Int = number(SEQUENCE_MAX_GAP_MS).toInt
  val sequenceDinov2MinSimilarity: Double = number(SEQUENCE_DINOV2_MIN_SIMILARITY)
  val sequenceSiglip2MinSimilarity: Double = number(SEQUENCE_SIGLIP2_MIN_SIMILARITY)
  val sequenceMaxHashDistance: Int = number(SEQUENCE_MAX_HASH_DISTANCE).toInt

  /** The least cosine similarity of two frames' embeddings of `model` to look alike */
  def sequenceMinSimilarity(model: SceneModel): Double = model match
    case SceneModel.Dinov2 => sequenceDinov2MinSimilarity
    case SceneModel.Siglip2 => sequenceSiglip2MinSimilarity
  val curationBlurRatio: Double = number(CURATION_BLUR_RATIO)
  val curationFaceQualityGap: Double = number(CURATION_FACE_QUALITY_GAP)
  val curationClippedFraction: Double = number(CURATION_CLIPPED_FRACTION)
  val curationCrushedFraction: Double = number(CURATION_CRUSHED_FRACTION)
  val curationDarkLuminance: Double = number(CURATION_DARK_LUMINANCE)
  val curationBrightLuminance: Double = number(CURATION_BRIGHT_LUMINANCE)
  val curationLuminanceGap: Double = number(CURATION_LUMINANCE_GAP)

  /** The least probability, by SigLIP 2, that a still image matches a description for a Describe search to show it */
  val searchDescribeMinProbability: Double = number(SEARCH_DESCRIBE_MIN_PROBABILITY)

  val searchDescribeMaxResults: Int = number(SEARCH_DESCRIBE_MAX_RESULTS).toInt

  /** Below this fraction of the best match's cosine, a Describe result is a weaker match; 0 means none is */
  val searchDescribeWeakerMatchRatio: Double = number(SEARCH_DESCRIBE_WEAKER_MATCH_RATIO)

object Settings:
  val FACE_YUNET_CONFIDENCE_THRESHOLD = "face.yunet.confidence_threshold"
  val FACE_YUNET_NMS_THRESHOLD = "face.yunet.nms_threshold"
  val FACE_DETECTION_BOUNDING_BOX_SIZE = "face.detection.bounding_box_size"
  val FACE_DETECTION_MIN_FACE_SIZE = "face.detection.min_face_size"
  val FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD = "face.recognition.cosine_distance_threshold"
  val FACE_RECOGNITION_MATCH_COUNT = "face.recognition.match_count"
  val FACE_RECOGNITION_HNSW_EF_SEARCH = "face.recognition.hnsw_ef_search"
  val FACE_QUALITY_ENROLL_THRESHOLD = "face.quality.enroll_threshold"
  val FACE_QUALITY_KEEP_THRESHOLD = "face.quality.keep_threshold"
  val VIDEO_FACES_SAMPLE_INTERVAL_MS = "video.faces.sample_interval_ms"
  val VIDEO_FACES_MAX_SAMPLED_FRAMES = "video.faces.max_sampled_frames"
  val VIDEO_FACES_MIN_CLUSTER_FRAMES = "video.faces.min_cluster_frames"
  val VIDEO_PREVIEW_MIN_LUMINANCE = "video.preview.min_luminance"
  val SEQUENCE_MAX_GAP_MS = "sequence.max_gap_ms"
  val SEQUENCE_DINOV2_MIN_SIMILARITY = "sequence.dinov2.min_similarity"
  val SEQUENCE_SIGLIP2_MIN_SIMILARITY = "sequence.siglip2.min_similarity"
  val SEQUENCE_MAX_HASH_DISTANCE = "sequence.max_hash_distance"
  val CURATION_BLUR_RATIO = "curation.blur_ratio"
  val CURATION_FACE_QUALITY_GAP = "curation.face_quality_gap"
  val CURATION_CLIPPED_FRACTION = "curation.clipped_fraction"
  val CURATION_CRUSHED_FRACTION = "curation.crushed_fraction"
  val CURATION_DARK_LUMINANCE = "curation.dark_luminance"
  val CURATION_BRIGHT_LUMINANCE = "curation.bright_luminance"
  val CURATION_LUMINANCE_GAP = "curation.luminance_gap"
  val SEARCH_DESCRIBE_MIN_PROBABILITY = "search.describe.min_probability"
  val SEARCH_DESCRIBE_MAX_RESULTS = "search.describe.max_results"
  val SEARCH_DESCRIBE_WEAKER_MATCH_RATIO = "search.describe.weaker_match_ratio"
  val MAP_TILE_URL = "map.tile.url"
  val MAP_TILE_ATTRIBUTION = "map.tile.attribution"
  val MAP_GEOCODER_ENABLED = "map.geocoder.enabled"
  val MAP_GEOCODER_URL = "map.geocoder.url"
  val DB_POSTGRES_READ_STATEMENT_TIMEOUT = "db.postgres.read_statement_timeout"
  val PIPELINE_SHUTDOWN_TIMEOUT = "pipeline.shutdown_timeout"
  val IMPORT_PARALLELISM = "import.parallelism"
  val IMPORT_HISTORY_DAYS = "import.history.days"
  val WATCH_FOLDER_SCAN_INTERVAL = "watch_folder.scan_interval"
  val EXTERNAL_FOLDER_SCAN_INTERVAL = "external_folder.scan_interval"
  val EXTERNAL_FOLDER_REMOVAL_LIMIT = "external_folder.removal_limit"
  val EXTERNAL_FOLDER_RECOVERY_DAYS = "external_folder.recovery_days"
  val EXTERNAL_FOLDER_HISTORY_DAYS = "external_folder.history_days"

  import Relation.*
  import SettingGroup.*
  import SettingScope.Server
  import SettingType.*

  // A hundred years. The time that a prune goes by is that of so many days ago, and one of millions of days is before the first
  // that PostgreSQL stores
  private val MAX_HISTORY_DAYS = 36_500

  private val postgresOnly = Some(Const.DbEngineName.POSTGRES)

  // The four absolute exposure Settings say the same thing about a problem no Pick can fix
  private val everyFrameNotice = "When every frame of a Curation set is, that is a notice on the set and not a Bundle."

  val all: List[SettingDef] = List(
    SettingDef(
      FACE_YUNET_CONFIDENCE_THRESHOLD,
      FaceDetection,
      "Detector confidence threshold",
      "The detector's score floor. A non-face rarely scores 0.85, a sharp face 0.91 to 0.95, a blurred one 0.80 to 0.90.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      FACE_YUNET_NMS_THRESHOLD,
      FaceDetection,
      "Detector NMS threshold",
      "Non-maximum suppression, OpenCV's YuNet default. Tighter, and one of two cheek-to-cheek faces is suppressed as a " +
        "duplicate.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      FACE_DETECTION_BOUNDING_BOX_SIZE,
      FaceDetection,
      "Detection box size",
      "Detection runs on the image shrunk to fit this square, so it decides how small a face in a 12 to 48 MP photo can be " +
        "found. At least the smallest face.",
      Integer(1)
    ),
    SettingDef(
      FACE_DETECTION_MIN_FACE_SIZE,
      FaceDetection,
      "Smallest face",
      "The smallest face box, in original pixels.",
      Integer(1)),
    SettingDef(
      FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD,
      FaceRecognition,
      "Cosine distance threshold",
      "Two detections closer than this are the same person, both in the vector index and within one Video.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      FACE_RECOGNITION_MATCH_COUNT,
      FaceRecognition,
      "Match count",
      "The nearest candidates that vote; a tie goes to the closest.",
      Integer(1)),
    SettingDef(
      FACE_RECOGNITION_HNSW_EF_SEARCH,
      FaceRecognition,
      "Vector index search width",
      "How many candidates a search of the vector index keeps as it goes (pgvector's hnsw.ef_search). Higher finds more of " +
        "the true nearest Faces and reads more of the index. At least four times the match count. A Describe search keeps " +
        "its result limit of candidates when that is more, up to pgvector's 1000.",
      Integer(4),
      engine = postgresOnly,
      // Set on each transaction as it opens, before and without a Library
      scope = Server
    ),
    SettingDef(
      FACE_QUALITY_ENROLL_THRESHOLD,
      FaceRecognition,
      "Enroll threshold",
      "Face quality is the L2 norm of the raw ArcFace embedding (higher is more recognizable). A Face at or above this is " +
        "enrolled: it can start a new Person and is a match candidate. Calibrated on the test portraits: sharp faces 18.8 " +
        "to 22.4, the same faces blurred at 5% of their width 15.1 to 19.6, at 8% 14.3 to 17.3, eyes covered 15.9 to 19.5. " +
        "At least the keep threshold. Faces already stored keep their tier.",
      Decimal(0, minExclusive = true)
    ),
    SettingDef(
      FACE_QUALITY_KEEP_THRESHOLD,
      FaceRecognition,
      "Keep threshold",
      "A Face between this and the enroll threshold is match-only: it may join a known Person but never starts one and is " +
        "not a candidate. Below it, the Face is dropped. Faces already stored keep their tier.",
      Decimal(0, minExclusive = true)
    ),
    SettingDef(
      VIDEO_FACES_SAMPLE_INTERVAL_MS,
      Video,
      "Sample interval (milliseconds)",
      "The Faces and the Preview of a Video come from its Sampled frames: evenly spaced from the start at whichever is " +
        "longer, this interval or the duration divided by the maximum count, so a short clip is sampled every second and a " +
        "two-hour recording about every minute.",
      Integer(1)
    ),
    SettingDef(
      VIDEO_FACES_MAX_SAMPLED_FRAMES,
      Video,
      "Maximum sampled frames",
      "The most Sampled frames a Video has. At least the minimum cluster frames.",
      Integer(1)
    ),
    SettingDef(
      VIDEO_FACES_MIN_CLUSTER_FRAMES,
      Video,
      "Minimum cluster frames",
      "A person seen in fewer Sampled frames than this is match-only in that Video: the Face may join a known Person but " +
        "cannot start one.",
      Integer(1)
    ),
    SettingDef(
      VIDEO_PREVIEW_MIN_LUMINANCE,
      Video,
      "Preview minimum brightness",
      "The Preview is the first Sampled frame whose mean brightness (0 to 255) clears this floor, which skips a black leader " +
        "or a fade-in; when no frame does, the frame at a tenth of the duration.",
      Decimal(0, 255)
    ),
    SettingDef(
      SEQUENCE_MAX_GAP_MS,
      Triage,
      "Sequence gap (milliseconds)",
      "A Sequence is frames of one scene shot within this long of each other on one camera, looking alike: a minute, so a " +
        "scene with its pauses to reframe is one Sequence, not only a burst of a few seconds. At most ten minutes " +
        "(600000), since an import compares its frame with every frame of that size shot on its camera within the gap.",
      Integer(1, 600000)
    ),
    SettingDef(
      SEQUENCE_DINOV2_MIN_SIMILARITY,
      Triage,
      "Sequence DINOv2 similarity",
      "The least cosine similarity, -1 to 1, of two frames' DINOv2 Scene embeddings to look alike. Higher groups more " +
        "strictly. Two frames are one Sequence when either Scene model finds them alike, so lowering one threshold groups more " +
        "freely whatever the other says. DINOv2's similarities spread lower than SigLIP 2's, so the two thresholds are on " +
        "different scales. A starting point to calibrate on real files.",
      Decimal(-1, 1)
    ),
    SettingDef(
      SEQUENCE_SIGLIP2_MIN_SIMILARITY,
      Triage,
      "Sequence SigLIP 2 similarity",
      "The least cosine similarity, -1 to 1, of two frames' SigLIP 2 Scene embeddings to look alike. Higher groups more " +
        "strictly. Two frames are one Sequence when either Scene model finds them alike, so lowering one threshold groups more " +
        "freely whatever the other says. SigLIP 2's similarities sit closer to 1 than DINOv2's, so the two thresholds are on " +
        "different scales. A starting point to calibrate on real files.",
      Decimal(-1, 1)
    ),
    SettingDef(
      SEQUENCE_MAX_HASH_DISTANCE,
      Triage,
      "Sequence hash distance (bits)",
      s"How far apart two frames' perceptual hashes may be, 0 to ${PerceptualHash.BITS} bits, to still look alike. Decides " +
        "only two frames no Scene model embedded both of (a still image the models could not embed); otherwise the " +
        "similarities do. Higher groups more freely.",
      Integer(0, PerceptualHash.BITS)
    ),
    SettingDef(
      CURATION_BLUR_RATIO,
      Triage,
      "Curation blur ratio",
      "A frame is Blurry when a Person it shares with another frame of the Curation set, at a similar size, has under this " +
        "fraction of that Person's best Face sharpness. A frame with no such Person, in a Sequence, is compared on its whole " +
        "frame's sharpness against the Sequence's sharpest frame.",
      Decimal(0, 1)
    ),
    SettingDef(
      CURATION_FACE_QUALITY_GAP,
      Triage,
      "Curation face quality gap",
      "A frame has Poor faces when its best Face of a Person is at least this far below that Person's best in the set's " +
        "other frames. On the scale of the enroll threshold. Above 0, or every frame with a Face would have Poor faces.",
      Decimal(0, minExclusive = true)
    ),
    SettingDef(
      CURATION_CLIPPED_FRACTION,
      Triage,
      "Curation clipped highlights",
      "A frame is Too bright when at least this fraction of its pixels are clipped highlights. Above 0, or every frame would be " +
        "Too bright. " +
        everyFrameNotice,
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      CURATION_CRUSHED_FRACTION,
      Triage,
      "Curation crushed shadows",
      "A frame is Too dark when at least this fraction of its pixels are crushed shadows. Above 0, or every frame would be " +
        "Too dark. " +
        everyFrameNotice,
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      CURATION_DARK_LUMINANCE,
      Triage,
      "Curation dark limit",
      "A frame is Too dark when its mean brightness, 0 to 1, is under this. Under the bright limit, or every frame would be " +
        s"Too dark or Too bright. $everyFrameNotice",
      Decimal(0, 1)
    ),
    SettingDef(
      CURATION_BRIGHT_LUMINANCE,
      Triage,
      "Curation bright limit",
      s"A frame is Too bright when its mean brightness, 0 to 1, is over this. Over the dark limit. $everyFrameNotice",
      Decimal(0, 1)
    ),
    SettingDef(
      CURATION_LUMINANCE_GAP,
      Triage,
      "Curation brightness gap",
      "In a Sequence, a frame is Too dark or Too bright when its mean brightness, 0 to 1, is at least this much farther from " +
        s"the target of ${ImageMeasurement.TARGET_LUMINANCE} than the Sequence's frame nearest the target. Above 0, or every frame " +
        "of a Sequence but the nearest would be Too dark or Too bright.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      SEARCH_DESCRIBE_MIN_PROBABILITY,
      Search,
      "Describe match threshold",
      "How likely, by the model, a photo must be to match a description to be shown. Lower shows more, weaker matches.",
      Decimal(0, 1, minExclusive = true, maxExclusive = true)
    ),
    SettingDef(
      SEARCH_DESCRIBE_MAX_RESULTS,
      Search,
      "Describe result limit",
      "The most photos a description shows, best first.",
      // No more than a first page's total counts to: a Describe search's total is exact, the count of what it ranked
      Integer(1, Const.Search.TOTAL_CAP)
    ),
    SettingDef(
      SEARCH_DESCRIBE_WEAKER_MATCH_RATIO,
      Search,
      "Describe weaker matches",
      "A photo that looks less than this fraction as much like a description as the best match does is a weaker match, " +
        "shown after the others under its own header. Higher puts more photos under it; 0 shows no such header.",
      Decimal(0, 1)
    ),
    SettingDef(
      MAP_TILE_URL,
      Maps,
      "Tile URL",
      "Every tile the browser loads tells the tile host which part of the world you are looking at; the default is the " +
        "public OpenStreetMap raster service (see https://operations.osmfoundation.org/policies/tiles/). Point the template " +
        "at a self-hosted tile server to keep that traffic on your own network. {z}, {x} and {y} are filled in by the map.",
      TileUrl,
      scope = Server
    ),
    SettingDef(MAP_TILE_ATTRIBUTION, Maps, "Tile attribution", "Shown on the map, as HTML. May be empty.", Text, scope = Server),
    SettingDef(
      MAP_GEOCODER_ENABLED,
      Maps,
      "Place-name search",
      "Place-name search in the Add Location dialog. Off by default: every query is sent, through this server, to the " +
        "geocoder below.",
      Flag,
      scope = Server
    ),
    SettingDef(
      MAP_GEOCODER_URL,
      Maps,
      "Geocoder URL",
      "A Nominatim-compatible endpoint (see https://operations.osmfoundation.org/policies/nominatim/ for the public one).",
      HttpUrl,
      scope = Server
    ),
    SettingDef(
      DB_POSTGRES_READ_STATEMENT_TIMEOUT,
      Operations,
      "Read statement timeout (seconds)",
      "A read statement running longer is cancelled, and the search answers 503 instead of holding a backend.",
      // PostgreSQL's statement_timeout is at most 2,147,483,647 milliseconds
      Integer(1, 2147483),
      engine = postgresOnly,
      scope = Server
    ),
    SettingDef(
      PIPELINE_SHUTDOWN_TIMEOUT,
      Operations,
      "Pipeline shutdown timeout (seconds)",
      "At shutdown, the import queue, the purge queue and the Edit renders are each given this long to finish what they " +
        "have already accepted, before the database closes. Whatever stops the server (a container's stop grace period, a " +
        "service manager's stop timeout) must allow three times this value plus 30 seconds, or the stop is cut short. " +
        "Whatever the limit cuts off is handled at the next startup: an unfinished import is discarded (its upload is " +
        "lost), and a purge or a render is queued again.",
      Integer(1),
      scope = Server
    ),
    SettingDef(
      IMPORT_PARALLELISM,
      Operations,
      "Import parallelism",
      "How many threads do the import's work: metadata, face detection and recognition, image measurement, previews and the " +
        "database writes, for every library at once. Each thread takes up to about 512 MB of native memory at its worst, " +
        "for its own face detector and the decode of a large image in flight, and the threads share one face recognition " +
        "network of about 370 MB and the two Scene models of about 1 GB together, so this bounds memory as well as CPU. 0 " +
        "means half the cores or as many threads as " +
        "half the machine's memory affords, whichever is fewer, and never fewer than 2. import.parallelism.max in the server " +
        "config caps this, whatever is set here.",
      Integer(0),
      kind = SettingKind.Restart,
      scope = Server
    ),
    SettingDef(
      IMPORT_HISTORY_DAYS,
      Operations,
      "Import history (days)",
      "An Import and its Import files leave the Import history once the Import is closed and older than this many days; a " +
        "daily prune deletes them. The assets they imported stay. 0 keeps the history forever.",
      Integer(0, MAX_HISTORY_DAYS),
      scope = Server
    ),
    SettingDef(
      WATCH_FOLDER_SCAN_INTERVAL,
      Operations,
      "Watch folder scan interval (min)",
      "Minutes between two scans of the Watch folders, after the scan at startup. A file is read once it has been seen " +
        "unchanged for at least 5 seconds, so a new file is normally read by the second scan after it appears.",
      Integer(2, 360),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_SCAN_INTERVAL,
      Operations,
      "External folder scan interval (min)",
      "Minutes between two scans of the External folders, after the scan at startup. A scan only reads their directories: it " +
        "never writes to one.",
      Integer(2, 360),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_REMOVAL_LIMIT,
      Operations,
      "External folder removal limit (files)",
      "An asset leaves the Library once two scans have found its file gone from an External folder's directory. Where this " +
        "many files are gone, or more than half of the folder's, none is removed, as a drive may be away or the files be on " +
        "their way to another one: the folder is on a Removal hold until an Admin removes the assets or the files are back. " +
        "Counted are the files that are gone now and those of the last 24 hours whose assets the scans have removed, against " +
        "all that were there before the first of them went.",
      Integer(1),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_RECOVERY_DAYS,
      Operations,
      "External folder recovery window (days)",
      "An asset that leaves the Library because its file is gone from an External folder's directory, or because the " +
        "External folder is deleted, can come back for this many days after its removal. Meanwhile it is a Recoverable " +
        "asset: out of sight, with its albums, Locations, Faces and Edit, which come back with it if its file comes back to " +
        "the External folder or the External folder is restored. Unless the External folder is deleted, an asset is not " +
        "purged while its file may still be there unseen, as on a drive that is away. Its Preview, edited images and face " +
        "images stay in its Library's Storage until it is purged, by the daily purge once the window has ended, or sooner by " +
        "Purge now in the External folder history. A change applies to every Recoverable asset, also those removed before it.",
      Integer(30, 365),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_HISTORY_DAYS,
      Operations,
      "External folder history (days)",
      "The External folder history, which only an Admin sees, tells what became of each External folder and its files, and " +
        "why: removals, Removal holds, path edits, pauses, deletions, Restores, returns and purges, with the names of the " +
        "files and who acted. A daily prune deletes an entry once it is older than this many days, but never while an asset " +
        "of it can still come back. It is never shorter than the recovery window. A change applies to every entry, also those " +
        "written before it. 0 keeps the history forever.",
      Integer(0, MAX_HISTORY_DAYS),
      scope = Server
    )
  )

  val byName: Map[String, SettingDef] = all.map(d => d.name -> d).toMap

  val crossRules: List[CrossRule] = List(
    CrossRule(FACE_DETECTION_BOUNDING_BOX_SIZE, FACE_DETECTION_MIN_FACE_SIZE, AtLeast(), "Use Smallest face or higher."),
    CrossRule(
      FACE_RECOGNITION_HNSW_EF_SEARCH,
      FACE_RECOGNITION_MATCH_COUNT,
      AtLeast(times = 4),
      "Must be at least four times the match count"),
    CrossRule(FACE_QUALITY_ENROLL_THRESHOLD, FACE_QUALITY_KEEP_THRESHOLD, AtLeast(), "Must be at least the keep threshold"),
    CrossRule(VIDEO_FACES_MAX_SAMPLED_FRAMES, VIDEO_FACES_MIN_CLUSTER_FRAMES, AtLeast(), "Use Minimum cluster frames or higher."),
    // At or above the bright limit, every frame would be Too dark or Too bright
    CrossRule(
      CURATION_DARK_LUMINANCE,
      CURATION_BRIGHT_LUMINANCE,
      Under,
      "Must be under the bright limit",
      Some("Must be over the dark limit")),
    // What befell an External folder is told for at least as long as its assets can come back
    CrossRule(
      EXTERNAL_FOLDER_HISTORY_DAYS,
      EXTERNAL_FOLDER_RECOVERY_DAYS,
      AtLeast(orZero = true),
      "Use 0 for unlimited history, or at least the Recovery window in days.",
      Some("Keep the Recovery window within the history retention period.")
    )
  )

  /**
   * Why each of `values` is invalid, by name. A cross-field rule is judged only when both fields pass their own rules and its
   * field applies to `engine`: another engine's Setting keeps a stored value nobody can see or change. `changed` are the names
   * whose values a save or a check changes, the rest being the values kept, as the Settings screen sends every field; a rule
   * broken by a change of its `other` alone is reported there.
   */
  def validate(values: Map[String, String], engine: String, changed: Set[String] = Set.empty): Map[String, String] =
    val own: Map[String, String] = values.flatMap {
      (name, text) =>
        byName.get(name) match
          case None => Some(name -> "Unknown setting")
          case Some(definition) => definition.valueType.error(text).map(name -> _)
    }
    val cross: Map[String, String] = crossRules
      .filter(rule => byName(rule.field).engine.forall(_ == engine))
      .flatMap {
        rule =>
          (values.get(rule.field), values.get(rule.other)) match
            case (Some(field), Some(other)) if !own.contains(rule.field) && !own.contains(rule.other) =>
              val holds =
                rule.holds(byName(rule.field).valueType.number(field).get, byName(rule.other).valueType.number(other).get)
              val reportedOnOther = !changed.contains(rule.field) && changed.contains(rule.other)
              Option.unless(holds) {
                rule.otherMessage.filter(_ => reportedOnOther).map(rule.other -> _).getOrElse(rule.field -> rule.message)
              }
            case _ => None
      }
      .toMap
    own ++ cross
