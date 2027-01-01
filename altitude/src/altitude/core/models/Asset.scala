package altitude.core.models

import java.time.LocalDateTime
import java.util.Locale

import altitude.core.FieldConst
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.--
import altitude.core.util.JsonCodec.given

object Asset:
  given JsonCodec.ReadWriter[Asset] = JsonCodec.macroRW
  given Conversion[ujson.Value, Asset] = json => JsonCodec.read[Asset](json)

  def fromJson(json: ujson.Value): Asset = JsonCodec.read[Asset](json)

  private val QUARTER_TURN = "(?i)rotate (90|270) CW".r.unanchored

  private val FILE_KEY_LENGTH = 16

  private val WITH_EXTENSION = """(?s)(.+)\.([^.]+)""".r

  def fileKeyOf(checksum: String): String = checksum.take(FILE_KEY_LENGTH)

  def keySuffix(fileKey: String): String = if fileKey.isEmpty then "" else s"-c$fileKey"

  def upright(size: (Int, Int), orientation: Option[String]): (Int, Int) =
    if orientation.exists(QUARTER_TURN.matches) then size.swap else size

  def isStill(mediaType: String, durationMs: Option[Long]): Boolean = mediaType == "image" && durationMs.isEmpty

  def getPublicMetadata(extractedMetadata: ExtractedMetadata): PublicMetadata =
    PublicMetadata(
      deviceModel = extractedMetadata
        .getFieldValues(ExtractedMetadata.EXIF_IFD0)
        .get("Model")
        .orElse(extractedMetadata.getFieldValues("QuickTime Metadata").get("Model")),
      fNumber = extractedMetadata.getFieldValues("Exif SubIFD").get("F-Number"),
      focalLength = extractedMetadata.getFieldValues("Exif SubIFD").get("Focal Length"),
      iso = extractedMetadata.getFieldValues("Exif SubIFD").get("ISO Speed Ratings"),
      exposureTime = extractedMetadata.getFieldValues("Exif SubIFD").get("Exposure Time"),
      dateTimeOriginal = extractedMetadata.getFieldValues("Exif SubIFD").get("Date/Time Original")
    )

case class Asset(
    id: Option[String] = None,
    ownerUserId: String,
    originalOwner: AccountSnapshot,
    assetType: AssetType,
    fileName: String,
    checksum: String,
    sizeBytes: Long,
    folderId: String,
    externalFolderId: Option[String] = None,
    width: Int = 0,
    height: Int = 0,
    durationMs: Option[Long] = None,
    publicMetadata: PublicMetadata = PublicMetadata(),
    extractedMetadata: ExtractedMetadata = ExtractedMetadata(),
    isTriaged: Boolean = false,
    isRecycled: Boolean = false,
    isPipelineProcessed: Boolean = false,
    isInFaceRecModel: Boolean = false,
    originalCreatedAt: Option[LocalDateTime] = None,
    originalCreatedAtSource: Option[CaptureDateSource] = None,
    latitude: Option[Double] = None,
    longitude: Option[Double] = None,
    imageQuality: Option[ImageQuality] = None,
    perceptualHash: Option[PerceptualHash] = None,
    sceneEmbeddings: SceneEmbeddings = SceneEmbeddings(),
    histogram: Option[Histogram] = None,
    isFaceScanned: Option[Boolean] = None,
    sequenceId: Option[String] = None,
    stackPrimaryId: Option[String] = None,
    version: Int = 1,
    fileKey: String = "",
    storedBytes: Long = 0,
    needsPreview: Boolean = false,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
  with OriginalFile
  with OwnedAsset:

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]

  lazy val toBrowserJson: ujson.Obj = toJson -- (
    FieldConst.Asset.ORIGINAL_OWNER,
    FieldConst.Asset.OWNER_USER_ID,
    FieldConst.Asset.VERSION,
    FieldConst.Asset.STORED_BYTES)

  def assetId: String = persistedId

  def fileNameOf(file: OriginalFile): String =
    val extension = file.assetType.fileExtension
    fileName match
      case _ if file.assetType == assetType => fileName
      case Asset.WITH_EXTENSION(_, former) if file.assetType.hasExtension(former) => fileName
      case Asset.WITH_EXTENSION(stem, former) if assetType.hasExtension(former) =>
        val isUpperCase = former == former.toUpperCase(Locale.ROOT)
        s"$stem.${if isUpperCase then extension.toUpperCase(Locale.ROOT) else extension}"
      case _ => s"$fileName.$extension"

  def isExternal: Boolean = externalFolderId.isDefined

  def keyedByContent: Asset = copy(fileKey = Asset.fileKeyOf(checksum))

  def uprightSize: (Int, Int) = upright((width, height))

  def uprightRawSize: Option[(Int, Int)] = extractedMetadata.rawSize.map(upright)

  private def upright(size: (Int, Int)): (Int, Int) =
    Asset.upright(size, extractedMetadata.getFieldValues(ExtractedMetadata.EXIF_IFD0).get(ExtractedMetadata.ORIENTATION))

  def isStillImage: Boolean = Asset.isStill(assetType.mediaType, durationMs)

  def isRaw: Boolean = assetType.isRaw

  override def toString: String =
    s"Asset: [$id] [$fileName] Recycled: [$isRecycled] Triaged: [$isTriaged] Type: [${assetType.mediaType}:${assetType.mediaSubtype}]"
