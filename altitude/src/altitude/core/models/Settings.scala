package altitude.core.models

import java.net.URI

import scala.util.Try

import altitude.core.Const
import altitude.core.util.ImageMeasurement

enum SettingGroup(val label: String):
  case Features extends SettingGroup("Features")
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
        case None if text.toDoubleOption.exists(_.isFinite) => Some("Use decimal notation, such as 0.001.")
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
        "Use an HTTP or HTTPS URL.")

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

  /** The Features the Library has turned on */
  val features: Set[Feature] = Feature.values.filter(feature => text(feature.setting) == "true").toSet

  def has(feature: Feature): Boolean = features.contains(feature)

  val faceYunetConfidenceThreshold: Double = number(FACE_YUNET_CONFIDENCE_THRESHOLD)
  val faceYunetNmsThreshold: Double = number(FACE_YUNET_NMS_THRESHOLD)
  val faceDetectionBoundingBoxSize: Int = number(FACE_DETECTION_BOUNDING_BOX_SIZE).toInt
  val faceDetectionMinFaceSize: Int = number(FACE_DETECTION_MIN_FACE_SIZE).toInt
  val faceRecognitionCosineDistanceThreshold: Double = number(FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD)
  val faceRecognitionMatchCount: Int = number(FACE_RECOGNITION_MATCH_COUNT).toInt
  val faceSuggestionCosineDistanceThreshold: Double = number(FACE_SUGGESTION_COSINE_DISTANCE_THRESHOLD)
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
  val curationEyesClosedLimit: Double = number(CURATION_EYES_CLOSED_LIMIT)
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
  val FACE_SUGGESTION_COSINE_DISTANCE_THRESHOLD = "face.suggestion.cosine_distance_threshold"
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
  val CURATION_EYES_CLOSED_LIMIT = "curation.eyes_closed_limit"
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
  private val everyFrameNotice = "If every frame has the issue, one notice is shown for the whole set."

  private val features: List[SettingDef] =
    Feature.values.toList.map(feature => SettingDef(feature.setting, Features, feature.label, feature.help, Flag))

  val all: List[SettingDef] = features ++ List(
    SettingDef(
      FACE_YUNET_CONFIDENCE_THRESHOLD,
      FaceDetection,
      "Detector confidence threshold",
      "Minimum detection score. Sharp faces typically score higher than blurred faces.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      FACE_YUNET_NMS_THRESHOLD,
      FaceDetection,
      "Detector NMS threshold",
      "Lower values remove more overlapping detections and may miss faces close together.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      FACE_DETECTION_BOUNDING_BOX_SIZE,
      FaceDetection,
      "Detection box size",
      "Side length of the image used for face detection. Set it to at least the Smallest face value.",
      Integer(1)
    ),
    SettingDef(
      FACE_DETECTION_MIN_FACE_SIZE,
      FaceDetection,
      "Smallest face",
      "Minimum face box size in original image pixels.",
      Integer(1)),
    SettingDef(
      FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD,
      FaceRecognition,
      "Cosine distance threshold",
      "Two faces count as the same person when their distance is below this value. Applies to matching against known " +
        "People and within a Video.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      FACE_RECOGNITION_MATCH_COUNT,
      FaceRecognition,
      "Match count",
      "How many of the closest matches vote on who a Face belongs to. The closest match breaks a tie.",
      Integer(1)
    ),
    SettingDef(
      FACE_RECOGNITION_HNSW_EF_SEARCH,
      FaceRecognition,
      "Vector index search width",
      "How many candidates a vector search considers. Higher values can improve matches but slow down searches. Must " +
        "be at least four times Match count. Describe searches raise this to their result limit when needed, up to 1,000.",
      Integer(4),
      engine = postgresOnly,
      // Set on each transaction as it opens, before and without a Library
      scope = Server
    ),
    SettingDef(
      FACE_SUGGESTION_COSINE_DISTANCE_THRESHOLD,
      FaceRecognition,
      "Merge suggestion distance threshold",
      "A person's page suggests people whose average face is closer than this. Higher values suggest more people.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      FACE_QUALITY_ENROLL_THRESHOLD,
      FaceRecognition,
      "Enroll threshold",
      "Minimum quality for a Face to start a new Person and be used to match other Faces. Higher quality means easier " +
        "to recognize. In test portraits, sharp faces scored 20.6 to 24.0 and blurred ones 15.6 to 20.9. Must be at " +
        "least the Keep threshold. Changes don't affect Faces already stored.",
      Decimal(0, minExclusive = true)
    ),
    SettingDef(
      FACE_QUALITY_KEEP_THRESHOLD,
      FaceRecognition,
      "Keep threshold",
      "Minimum quality for keeping a Face. A Face between this and the Enroll threshold can only join an existing " +
        "Person. Changes don't affect Faces already stored.",
      Decimal(0, minExclusive = true)
    ),
    SettingDef(
      VIDEO_FACES_SAMPLE_INTERVAL_MS,
      Video,
      "Sample interval (milliseconds)",
      "Minimum gap between sampled frames. Longer videos may use a wider gap to stay within Maximum sampled frames.",
      Integer(1)
    ),
    SettingDef(
      VIDEO_FACES_MAX_SAMPLED_FRAMES,
      Video,
      "Maximum sampled frames",
      "Maximum number of frames sampled from a Video. Must be at least the Minimum cluster frames value.",
      Integer(1)
    ),
    SettingDef(
      VIDEO_FACES_MIN_CLUSTER_FRAMES,
      Video,
      "Minimum cluster frames",
      "Minimum sampled frames needed to start a new Person. Fewer frames can still match an existing Person.",
      Integer(1)
    ),
    SettingDef(
      VIDEO_PREVIEW_MIN_LUMINANCE,
      Video,
      "Minimum preview brightness",
      "The Preview uses the first sampled frame that is at least this bright (0 to 255). If none is, it uses the frame " +
        "10% into the video.",
      Decimal(0, 255)
    ),
    SettingDef(
      SEQUENCE_MAX_GAP_MS,
      Triage,
      "Sequence gap (milliseconds)",
      "Maximum time between similar frames from the same camera. The limit is ten minutes (600,000 ms).",
      Integer(1, 600000)
    ),
    SettingDef(
      SEQUENCE_DINOV2_MIN_SIMILARITY,
      Triage,
      "Sequence DINOv2 similarity",
      "Minimum DINOv2 similarity (−1 to 1) for two frames to look alike. Meeting either Scene model's threshold is " +
        "enough. The two scales differ, so tune each separately.",
      Decimal(-1, 1)
    ),
    SettingDef(
      SEQUENCE_SIGLIP2_MIN_SIMILARITY,
      Triage,
      "Sequence SigLIP 2 similarity",
      "Minimum SigLIP 2 similarity (−1 to 1) for two frames to look alike. Meeting either Scene model's threshold is " +
        "enough. The two scales differ, so tune each separately.",
      Decimal(-1, 1)
    ),
    SettingDef(
      SEQUENCE_MAX_HASH_DISTANCE,
      Triage,
      "Sequence hash distance (bits)",
      s"Maximum hash difference (0–${PerceptualHash.BITS} bits). Used when the frames have no Scene model in common.",
      Integer(0, PerceptualHash.BITS)
    ),
    SettingDef(
      CURATION_BLUR_RATIO,
      Triage,
      "Curation blur ratio",
      "A frame is Blurry when a Person's Face is less sharp than this fraction of their sharpest Face, at a similar " +
        "size, in the Curation set. If a frame in a Sequence has no Face to compare, its overall sharpness is compared " +
        "with the Sequence's sharpest frame.",
      Decimal(0, 1)
    ),
    SettingDef(
      CURATION_FACE_QUALITY_GAP,
      Triage,
      "Curation face quality gap",
      "A frame has Poor faces when a Person's best Face in it scores at least this much lower than their best Face in " +
        "the set's other frames. Uses the same quality scale as the Enroll threshold. Must be above 0.",
      Decimal(0, minExclusive = true)
    ),
    SettingDef(
      CURATION_EYES_CLOSED_LIMIT,
      Triage,
      "Curation eyes closed limit",
      "A Person's eyes count as closed when their eye openness is below this value. Eye openness is the gap between the " +
        "eyelids as a fraction of the eye's width. Lowered eyes count as closed too. In a Sequence, a frame has Eyes " +
        "closed when a Person's eyes are closed in it and open in another frame. If they are closed in every frame of " +
        "the Sequence, one notice is shown for the whole set instead. 0 turns the check off.",
      Decimal(0, 1)
    ),
    SettingDef(
      CURATION_CLIPPED_FRACTION,
      Triage,
      "Curation clipped highlights",
      "A frame is Too bright when at least this fraction of its pixels are clipped highlights. Must be above 0. " +
        everyFrameNotice,
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      CURATION_CRUSHED_FRACTION,
      Triage,
      "Curation crushed shadows",
      "A frame is Too dark when at least this fraction of its pixels are crushed shadows. Must be above 0. " +
        everyFrameNotice,
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      CURATION_DARK_LUMINANCE,
      Triage,
      "Curation dark limit",
      "A frame is Too dark when its average brightness (0 to 1) is below this value. Must be below the Curation bright " +
        s"limit. $everyFrameNotice",
      Decimal(0, 1)
    ),
    SettingDef(
      CURATION_BRIGHT_LUMINANCE,
      Triage,
      "Curation bright limit",
      "A frame is Too bright when its average brightness (0 to 1) is above this value. Must be above the Curation dark " +
        s"limit. $everyFrameNotice",
      Decimal(0, 1)
    ),
    SettingDef(
      CURATION_LUMINANCE_GAP,
      Triage,
      "Curation brightness gap",
      s"The target average brightness is ${ImageMeasurement.TARGET_LUMINANCE} on a scale of 0 to 1. In a Sequence, a " +
        "frame is Too dark or Too bright when it is at least this much farther from the target than the closest frame. " +
        "Must be above 0.",
      Decimal(0, 1, minExclusive = true)
    ),
    SettingDef(
      SEARCH_DESCRIBE_MIN_PROBABILITY,
      Search,
      "Describe match threshold",
      "Minimum match probability for Describe results. Lower values show more photos.",
      Decimal(0, 1, minExclusive = true, maxExclusive = true)
    ),
    SettingDef(
      SEARCH_DESCRIBE_MAX_RESULTS,
      Search,
      "Describe result limit",
      "Maximum Describe results, best matches first.",
      // No more than a first page's total counts to: a Describe search's total is exact, the count of what it ranked
      Integer(1, Const.Search.TOTAL_CAP)
    ),
    SettingDef(
      SEARCH_DESCRIBE_WEAKER_MATCH_RATIO,
      Search,
      "Describe weaker matches",
      "Results below this fraction of the top score appear under Weaker matches. Set to 0 to hide the heading.",
      Decimal(0, 1)
    ),
    SettingDef(
      MAP_TILE_URL,
      Maps,
      "Tile URL",
      "Address of the map tiles. Must contain {z}, {x} and {y}, which the map fills in. The tile host can see which " +
        "areas you view. To keep that private, use your own tile server. The default is the public OpenStreetMap service " +
        "(see https://operations.osmfoundation.org/policies/tiles/).",
      TileUrl,
      scope = Server
    ),
    SettingDef(MAP_TILE_ATTRIBUTION, Maps, "Tile attribution", "Shown on the map, as HTML. May be empty.", Text, scope = Server),
    SettingDef(
      MAP_GEOCODER_ENABLED,
      Maps,
      "Place-name search",
      "Lets people search for places by name in the Add Location dialog. This server sends each search to the geocoder " +
        "below.",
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
      "Searches that exceed this database read limit return HTTP 503.",
      // PostgreSQL's statement_timeout is at most 2,147,483,647 milliseconds
      Integer(1, 2147483),
      engine = postgresOnly,
      scope = Server
    ),
    SettingDef(
      PIPELINE_SHUTDOWN_TIMEOUT,
      Operations,
      "Pipeline shutdown timeout (seconds)",
      "Time for imports, purges and Edit renders each to finish at shutdown. Allow three times this plus 30 seconds in " +
        "your container or service manager. Unfinished imports are lost.",
      Integer(1),
      scope = Server
    ),
    SettingDef(
      IMPORT_PARALLELISM,
      Operations,
      "Import parallelism",
      "Import threads, shared by all Libraries. Each uses up to about 512 MB of memory. Use 0 for automatic. Limited " +
        "by import.parallelism.max in the server config.",
      Integer(0),
      kind = SettingKind.Restart,
      scope = Server
    ),
    SettingDef(
      IMPORT_HISTORY_DAYS,
      Operations,
      "Import history (days)",
      "Days to keep closed Imports and their file records. Imported assets stay. Use 0 to keep the history indefinitely.",
      Integer(0, MAX_HISTORY_DAYS),
      scope = Server
    ),
    SettingDef(
      WATCH_FOLDER_SCAN_INTERVAL,
      Operations,
      "Watch folder scan interval (min)",
      "Minutes between Watch folder scans. Folders are also scanned at startup. A file is imported only after it has " +
        "stayed unchanged for at least 5 seconds, so a new file is usually picked up by the second scan.",
      Integer(2, 360),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_SCAN_INTERVAL,
      Operations,
      "External folder scan interval (min)",
      "Minutes between External folder scans. Folders are also scanned at startup. Scans never change your files.",
      Integer(2, 360),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_REMOVAL_LIMIT,
      Operations,
      "External folder removal limit (files)",
      "If this many files, or more than half of a folder's files, go missing within 24 hours, the folder goes on a " +
        "Removal hold. No more assets are removed until the files return or an Admin removes them.",
      Integer(1),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_RECOVERY_DAYS,
      Operations,
      "External folder recovery window (days)",
      "Days an asset can be recovered, with its albums, Locations, Faces and Edit, after its file goes missing or its " +
        "External folder is deleted. Changes also apply to assets already removed.",
      Integer(30, 365),
      scope = Server
    ),
    SettingDef(
      EXTERNAL_FOLDER_HISTORY_DAYS,
      Operations,
      "External folder history (days)",
      "Days to keep External folder history entries. Must be at least the recovery window, or 0 to keep them forever.",
      Integer(0, MAX_HISTORY_DAYS),
      scope = Server
    )
  )

  val byName: Map[String, SettingDef] = all.map(d => d.name -> d).toMap

  val crossRules: List[CrossRule] = List(
    CrossRule(
      FACE_DETECTION_BOUNDING_BOX_SIZE,
      FACE_DETECTION_MIN_FACE_SIZE,
      AtLeast(),
      "Must be at least the Smallest face value."),
    CrossRule(
      FACE_RECOGNITION_HNSW_EF_SEARCH,
      FACE_RECOGNITION_MATCH_COUNT,
      AtLeast(times = 4),
      "Must be at least four times the Match count value."),
    CrossRule(
      FACE_QUALITY_ENROLL_THRESHOLD,
      FACE_QUALITY_KEEP_THRESHOLD,
      AtLeast(),
      "Must be at least the Keep threshold value."),
    CrossRule(
      VIDEO_FACES_MAX_SAMPLED_FRAMES,
      VIDEO_FACES_MIN_CLUSTER_FRAMES,
      AtLeast(),
      "Must be at least the Minimum cluster frames value."),
    // At or above the bright limit, every frame would be Too dark or Too bright
    CrossRule(
      CURATION_DARK_LUMINANCE,
      CURATION_BRIGHT_LUMINANCE,
      Under,
      "Must be below the Curation bright limit value.",
      Some("Must be above the Curation dark limit value.")
    ),
    // What befell an External folder is told for at least as long as its assets can come back
    CrossRule(
      EXTERNAL_FOLDER_HISTORY_DAYS,
      EXTERNAL_FOLDER_RECOVERY_DAYS,
      AtLeast(orZero = true),
      "Must be at least the External folder recovery window, or 0 to keep the history forever.",
      Some("Must not be longer than the External folder history.")
    )
  )

  /**
   * Why each of `values` is invalid, by name. A cross-field rule is judged only when both fields pass their own rules and its
   * field applies to `engine`: another engine's Setting keeps a stored value nobody can see or change. `changed` names the values
   * that a save or a check changes, the others being kept as they are; a rule broken by a change of its `other` alone is reported
   * there.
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
