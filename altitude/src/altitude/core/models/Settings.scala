package altitude.core.models

import java.net.URI

import scala.util.Try
import scala.util.matching.Regex

import altitude.core.Const
import altitude.core.util.ImageMeasurement
import altitude.core.util.NearDuplicateRule

enum SettingGroup(val label: String):
  case Features extends SettingGroup("Features")
  case FaceDetection extends SettingGroup("Face detection")
  case FaceRecognition extends SettingGroup("Face recognition and quality")
  case Video extends SettingGroup("Video")
  case Triage extends SettingGroup("Triage")
  case Search extends SettingGroup("Search")
  case Maps extends SettingGroup("Map")
  case Operations extends SettingGroup("Operations")

enum SettingKind:
  case Live, Restart

enum SettingScope:
  case Server, Library

enum SettingType:
  case Decimal(min: Double, max: Double = Double.MaxValue, minExclusive: Boolean = false, maxExclusive: Boolean = false)

  case Integer(min: Int, max: Int = Int.MaxValue)
  case Flag
  case Text

  case TileUrl
  case HttpUrl

  def number(text: String): Option[Double] = this match
    case Decimal(_, _, _, _) => Option.when(SettingType.PLAIN_DECIMAL.matches(text))(text.toDouble)
    case Integer(_, _) => text.toIntOption.map(_.toDouble)
    case _ => None

  def error(text: String): Option[String] = this match
    case Decimal(min, max, minExclusive, maxExclusive) =>
      number(text) match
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
      Option
        .unless((scheme.contains("http") || scheme.contains("https")) && uri.exists(_.getHost != null))(Const.Msg.Err.URL_INVALID)

  def same(a: String, b: String): Boolean = this match
    case Decimal(_, _, _, _) | Integer(_, _) => number(a) == number(b)
    case _ => a == b

object SettingType:
  // `toDouble` also accepts exponents, hexadecimal, type suffixes and NaN, and a Setting is stored and shown as typed
  val PLAIN_DECIMAL: Regex = """[+-]?(\d+(\.\d*)?|\.\d+)""".r

  def plain(number: BigDecimal): String = number.bigDecimal.stripTrailingZeros.toPlainString

case class SettingDef(
    name: String,
    group: SettingGroup,
    label: String,
    help: String,
    valueType: SettingType,
    kind: SettingKind = SettingKind.Live,
    engine: Option[String] = None,
    scope: SettingScope = SettingScope.Library)

enum Relation:
  case AtLeast(times: Int = 1, orZero: Boolean = false)
  case Under

  def holds(field: Double, other: Double): Boolean = this match
    case AtLeast(times, orZero) => (orZero && field == 0) || field >= times * other
    case Under => field < other

case class Bound(n: Double, kind: Bound.Kind):
  import Bound.Kind.*

  def words: String = kind match
    case AtLeast => s"${SettingType.plain(n)} or higher"
    case AtMost => s"${SettingType.plain(n)} or lower"
    case Over => s"over ${SettingType.plain(n)}"
    case Under => s"under ${SettingType.plain(n)}"

  def implies(other: Bound): Boolean = kind match
    case AtLeast | Over => n >= other.n
    case AtMost | Under => n <= other.n

object Bound:
  enum Kind:
    case AtLeast, AtMost, Over, Under

case class CrossRule(field: String, other: String, relation: Relation, message: String, otherMessage: Option[String] = None):

  def holds(fieldValue: Double, otherValue: Double): Boolean = relation.holds(fieldValue, otherValue)

  def fieldBound(otherValue: Double): Bound = relation match
    case Relation.AtLeast(times, _) => Bound(times * otherValue, Bound.Kind.AtLeast)
    case Relation.Under => Bound(otherValue, Bound.Kind.Under)

  def otherBound(fieldValue: Double): Bound = relation match
    case Relation.AtLeast(times, _) =>
      val most = Settings.byName(other).valueType match
        case SettingType.Integer(_, _) => math.floor(fieldValue / times)
        case _ => fieldValue / times
      Bound(most, Bound.Kind.AtMost)
    case Relation.Under => Bound(fieldValue, Bound.Kind.Over)

case class Settings(private val text: Map[String, String], private val defaults: Map[String, String]):

  def value(name: String): String = text(name)

  def default(name: String): String = defaults(name)

  val server: ServerSettings = ServerSettings(text)

  def libraryWith(overrides: Map[String, String]): LibrarySettings = LibrarySettings(text ++ overrides)

sealed abstract class ScopedSettings(scope: SettingScope, values: Map[String, String]):

  protected def text(name: String): String =
    require(Settings.byName(name).scope == scope, s"[$name] is not a $scope setting")
    values(name)

  protected def number(name: String): Double = Settings.byName(name).valueType.number(text(name)).get

final class ServerSettings(values: Map[String, String]) extends ScopedSettings(SettingScope.Server, values):
  import Settings.*

  val faceRecognitionHnswEfSearch: Int = number(FACE_RECOGNITION_HNSW_EF_SEARCH).toInt
  val mapTileUrl: String = text(MAP_TILE_URL)
  val mapTileAttribution: String = text(MAP_TILE_ATTRIBUTION)
  val mapGeocoderEnabled: Boolean = text(MAP_GEOCODER_ENABLED) == "true"
  val mapGeocoderUrl: String = text(MAP_GEOCODER_URL)

  val dbPostgresReadStatementTimeout: Int = number(DB_POSTGRES_READ_STATEMENT_TIMEOUT).toInt

  val pipelineShutdownTimeout: Int = number(PIPELINE_SHUTDOWN_TIMEOUT).toInt

  val importParallelism: Int = number(IMPORT_PARALLELISM).toInt

  val importHistoryDays: Int = number(IMPORT_HISTORY_DAYS).toInt

  val watchFolderScanInterval: Int = number(WATCH_FOLDER_SCAN_INTERVAL).toInt

  val externalFolderScanInterval: Int = number(EXTERNAL_FOLDER_SCAN_INTERVAL).toInt

  val externalFolderRemovalLimit: Int = number(EXTERNAL_FOLDER_REMOVAL_LIMIT).toInt

  val externalFolderRecoveryDays: Int = number(EXTERNAL_FOLDER_RECOVERY_DAYS).toInt

  val externalFolderHistoryDays: Int = number(EXTERNAL_FOLDER_HISTORY_DAYS).toInt

  val libraryHistoryDays: Int = number(LIBRARY_HISTORY_DAYS).toInt

final class LibrarySettings(values: Map[String, String]) extends ScopedSettings(SettingScope.Library, values):
  import Settings.*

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
  val duplicateMaxDifference: Double = number(DUPLICATE_MAX_DIFFERENCE)
  val duplicateMatchRaw: Boolean = text(DUPLICATE_MATCH_RAW) == "true"

  val searchDescribeMinProbability: Double = number(SEARCH_DESCRIBE_MIN_PROBABILITY)

  val searchDescribeMaxResults: Int = number(SEARCH_DESCRIBE_MAX_RESULTS).toInt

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
  val DUPLICATE_MAX_DIFFERENCE = "duplicate.max_difference"
  val DUPLICATE_MATCH_RAW = "duplicate.match_raw"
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
  val LIBRARY_HISTORY_DAYS = "library.history_days"

  import Relation.*
  import SettingGroup.*
  import SettingScope.Server
  import SettingType.*

  // PostgreSQL has no dates before 4713 BC, so a cutoff millions of days back would fail
  private val MAX_HISTORY_DAYS = 36_500

  private val postgresOnly = Some(Const.DbEngineName.POSTGRES)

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
        "eyelids as a fraction of the eye's width. Lowered eyes count as closed too. A frame has Eyes closed when a " +
        "Person's eyes are closed in it. If they are closed in every frame of a Sequence, one notice is shown for the " +
        "whole set instead. 0 turns the check off.",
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
      DUPLICATE_MAX_DIFFERENCE,
      Triage,
      "Duplicate sensitivity",
      "Higher values show more, less certain matches. 0 shows only copies with no measured difference. Changes apply at once.",
      Decimal(0, NearDuplicateRule.MAX_STORED_SCORE)
    ),
    SettingDef(
      DUPLICATE_MATCH_RAW,
      Triage,
      "Match raw files and JPEGs",
      "Also shows a raw photo and its JPEG as duplicates. Changes apply at once.",
      Flag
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
      Integer(1, Const.Search.MAX_DESCRIBE_RESULTS)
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
      "Time for imports, purges and Previews each to finish at shutdown. Allow three times this plus 30 seconds in " +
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
    ),
    SettingDef(
      LIBRARY_HISTORY_DAYS,
      Operations,
      "Library history (days)",
      "Days to keep Library history entries. Use 0 to keep them forever.",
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
    CrossRule(
      CURATION_DARK_LUMINANCE,
      CURATION_BRIGHT_LUMINANCE,
      Under,
      "Must be below the Curation bright limit value.",
      Some("Must be above the Curation dark limit value.")
    ),
    CrossRule(
      EXTERNAL_FOLDER_HISTORY_DAYS,
      EXTERNAL_FOLDER_RECOVERY_DAYS,
      AtLeast(orZero = true),
      "Must be at least the External folder recovery window, or 0 to keep the history forever.",
      Some("Must not be longer than the External folder history.")
    )
  )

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
