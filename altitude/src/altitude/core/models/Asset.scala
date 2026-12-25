package altitude.core.models

import java.time.LocalDateTime

import altitude.core.FieldConst
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.--
import altitude.core.util.JsonCodec.given

/** An asset's metadata. The file itself is never in the database and travels in [[AssetWithData]]. */
object Asset:
  given JsonCodec.ReadWriter[Asset] = JsonCodec.macroRW
  given Conversion[ujson.Value, Asset] = json => JsonCodec.read[Asset](json)

  def fromJson(json: ujson.Value): Asset = JsonCodec.read[Asset](json)

  // As the metadata reader words the EXIF orientations 5 to 8: "Right side, top (Rotate 90 CW)"
  private val QUARTER_TURN = "(?i)rotate (90|270) CW".r.unanchored

  // Long enough that no two contents an asset has had share it
  private val CONTENT_KEY_LENGTH = 16

  /** What stands for a content in a URL, from its checksum: [[Asset.contentKey]] */
  def contentKeyOf(checksum: String): String = checksum.take(CONTENT_KEY_LENGTH)

  /** Whether an asset of the media type and the length is a still image: a Video is no image, and an animated image has a length */
  def isStill(mediaType: String, durationMs: Option[Long]): Boolean = mediaType == "image" && durationMs.isEmpty

  def getPublicMetadata(extractedMetadata: ExtractedMetadata): PublicMetadata =
    PublicMetadata(
      // A phone video names its model in the QuickTime keys rather than EXIF
      deviceModel = extractedMetadata
        .getFieldValues("Exif IFD0")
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
    // The account that owns the asset: its importer, until that account is deleted and the asset moves to the deleting Admin
    ownerUserId: String,
    // The account that imported the asset, as it was then or as its last edit left it
    originalOwner: AccountSnapshot,
    assetType: AssetType,
    fileName: String,
    checksum: String,
    sizeBytes: Long,
    folderId: String,
    // The External folder whose file is the asset's original, which makes it an External asset (`CONTEXT.md`); None for one whose
    // original the Library keeps
    externalFolderId: Option[String] = None,
    width: Int = 0,
    height: Int = 0,
    // How long a Video or an animated GIF plays; None for a still image
    durationMs: Option[Long] = None,
    userMetadata: UserMetadata = UserMetadata(),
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
    // Measured at import; None for a Video, an animated image, or a still image the pipeline did not measure
    imageQuality: Option[ImageQuality] = None,
    // The DCT perceptual hash of a still image; None as for the Image quality
    perceptualHash: Option[PerceptualHash] = None,
    // One per Scene model, for a still image the model could embed. Bulky, so only the Sequence candidates' read carries them
    sceneEmbeddings: SceneEmbeddings = SceneEmbeddings(),
    // Measured with the Image quality; None as for it. Bulky, so only Curation's read of a set's frames carries it
    histogram: Option[Histogram] = None,
    // Whether the pipeline looked for faces in the file, which its write of what it read records; None where the write leaves the
    // stored value as it is. No read of an asset carries it
    isFaceScanned: Option[Boolean] = None,
    // The Sequence the image is in while in triage; None otherwise
    sequenceId: Option[String] = None,
    // The primary of the Stack that hides the asset; None for a primary and for an asset in no Stack. An asset in the Trash keeps
    // the one it had
    stackPrimaryId: Option[String] = None,
    // The revision of the asset's edited images (the edited Preview and Display image), their URLs' cache key; 0 when it has
    // none, so the original's are shown
    editRev: Int = 0,
    // The Preview, or the edited one that the asset shows, is still to be made after a Server restore (`PreviewService`)
    needsPreview: Boolean = false,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]

  /**
   * [[toJson]] for the browser, without the owner and importer record: no page reads them, and they would expose an account to
   * anyone who can see the Library
   */
  lazy val toBrowserJson: ujson.Obj = toJson -- (FieldConst.Asset.ORIGINAL_OWNER, FieldConst.Asset.OWNER_USER_ID)

  /** Whether its original is a file of an External folder's directory, where it stays, and not one of the store's */
  def isExternal: Boolean = externalFolderId.isDefined

  /**
   * What the URLs of an External asset's original and Preview carry of its content, so that each content has URLs of its own: the
   * asset keeps its ID as its file is rewritten. None for any other asset, whose content never changes.
   */
  def contentKey: Option[String] = Option.when(isExternal)(Asset.contentKeyOf(checksum))

  /**
   * The size turned by the EXIF orientation in the stored metadata. `AssetService.uprightSize` reads the original for it, which
   * may be away
   */
  def uprightSize: (Int, Int) =
    if extractedMetadata.getFieldValues("Exif IFD0").get("Orientation").exists(Asset.QUARTER_TURN.matches) then (height, width)
    else (width, height)

  def isStillImage: Boolean = Asset.isStill(assetType.mediaType, durationMs)

  override def toString: String =
    s"Asset: [$id] [$fileName] Recycled: [$isRecycled] Triaged: [$isTriaged] Type: [${assetType.mediaType}:${assetType.mediaSubtype}]"
