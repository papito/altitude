package altitude.core.unit

import altitude.test.TestFocus
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifIFD0Directory
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.must.Matchers.be
import org.scalatest.matchers.should.Matchers.{ convertToStringShouldWrapperForVerb, should }

import scala.language.implicitConversions

import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.ExtractedMetadata
import altitude.core.models.Face
import altitude.core.models.Folder
import altitude.core.models.Histogram
import altitude.core.models.HistoryValue
import altitude.core.models.HistoryValues
import altitude.core.models.HoldReason
import altitude.core.models.ImageQuality
import altitude.core.models.Import
import altitude.core.models.ImportSource
import altitude.core.models.PerceptualHash
import altitude.core.models.RawFormat
import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneEmbeddings
import altitude.core.models.Stat
import altitude.core.service.scan.ExternalReturns

@DoNotDiscover class CoreModelTests extends funsuite.AnyFunSuite with TestFocus {

  test("The upright size follows the EXIF orientation in the stored metadata") {

    /**
     * Setup:
     *
     * An asset stored 640 × 480 with the metadata of each of the eight EXIF orientations, as the metadata reader words them.
     *
     * Assertions:
     *
     * Its upright size is the stored one for orientations 1 to 4, and has the sides swapped for 5 to 8, which turn it a quarter.
     *
     * Edge cases:
     *
     * An asset with no metadata is upright.
     */
    val stored = Asset(
      ownerUserId = "u",
      originalOwner = AccountSnapshot("u", "U", "u", "u@example.com"),
      assetType = AssetType("image", "jpeg", "image/jpeg"),
      fileName = "photo.jpg",
      checksum = "a" * 64,
      sizeBytes = 10,
      folderId = "",
      width = 640,
      height = 480
    )
    stored.uprightSize should be((640, 480))

    val sizes = (1 to 8).map {
      orientation =>
        val exif = ExifIFD0Directory()
        exif.setInt(ExifDirectoryBase.TAG_ORIENTATION, orientation)
        val metadata = ExtractedMetadata()
        exif.getTags.forEach(tag => metadata.addValue(exif.getName, tag.getTagName, tag.getDescription))
        stored.copy(extractedMetadata = metadata).uprightSize
    }
    sizes should be(List.fill(4)((640, 480)) ++ List.fill(4)((480, 640)))
  }

  test("A Library history entry keeps 20 values, counts the rest, and shortens long texts to 500 characters") {

    /**
     * Setup:
     *
     * Folders of 1 to 25 assets, and texts of 500 and 501 characters.
     *
     * Assertions:
     *
     * The 20 folders with the most assets are kept, and the other 5 counted. The text of 500 characters is kept whole. The one of
     * 501 keeps 500, followed by an ellipsis.
     *
     * Edge cases:
     *
     * Each character of the texts takes two UTF-16 units, and none is cut in half.
     */
    val counted = HistoryValues.counted((1 to 25).map(n => Some(s"Folder $n") -> n).toMap)
    counted.values should be((25 to 6 by -1).map(n => HistoryValue(Some(s"Folder $n"), Some(n))).toList)
    counted.omitted should be(5)

    val clef = "\uD834\uDD1E"
    HistoryValues.of(clef * 500, clef * 501).values.flatMap(_.text) should be(List(clef * 500, clef * 500 + "…"))
  }

  test("JSON preserves Image quality, perceptual hash, and Sequence and omits them when unset") {

    /**
     * Setup:
     *
     * A still image with an Image quality, a perceptual hash with the high bit set and a Sequence id, a copy with a small hash,
     * and a copy with none of the three.
     *
     * Assertions:
     *
     * The three are written under their snake_case names, the metrics nested under `image_quality` and the hash always as 16
     * lowercase hex digits (upickle would write a Long past 2^53 as a string), and read back as given; the last copy's JSON has
     * none of the three keys.
     */
    val quality = ImageQuality(sharpness = 123.5, luminance = 0.45, clippedHighlights = 0.01, crushedShadows = 0.002, score = 87)
    val highBit = PerceptualHash(Long.MinValue + 42)
    val measured = Asset(
      ownerUserId = "u",
      originalOwner = AccountSnapshot("u", "U", "u", "u@example.com"),
      assetType = AssetType("image", "jpeg", "image/jpeg"),
      fileName = "burst-1.jpg",
      checksum = "a" * 64,
      sizeBytes = 10,
      folderId = "",
      imageQuality = Some(quality),
      perceptualHash = Some(highBit),
      sequenceId = Some("seq-id")
    )
    measured.toJson("image_quality")("clipped_highlights").num should be(0.01)
    measured.toJson("image_quality")("score").num should be(87)
    measured.toJson("perceptual_hash").str should be("800000000000002a")
    measured.toJson("sequence_id").str should be("seq-id")
    val reread = Asset.fromJson(measured.toJson)
    reread.imageQuality should be(Some(quality))
    reread.perceptualHash should be(Some(highBit))
    reread.sequenceId should be(Some("seq-id"))

    val small = measured.copy(perceptualHash = Some(PerceptualHash(255)))
    small.toJson("perceptual_hash").str should be("00000000000000ff")
    Asset.fromJson(small.toJson).perceptualHash should be(Some(PerceptualHash(255)))

    val unmeasured = measured.copy(imageQuality = None, perceptualHash = None, sequenceId = None)
    unmeasured.toJson.value.keySet.intersect(Set("image_quality", "perceptual_hash", "sequence_id")) should be(Set())
    val rereadUnmeasured = Asset.fromJson(unmeasured.toJson)
    rereadUnmeasured.imageQuality should be(None)
    rereadUnmeasured.perceptualHash should be(None)
    rereadUnmeasured.sequenceId should be(None)
  }

  test("JSON stores Scene embeddings as float arrays and omits them when unset") {

    /**
     * Setup:
     *
     * A still image with a short embedding of one Scene model and none of the other, and a copy with neither.
     *
     * Assertions:
     *
     * The embedding is written under `scene_embeddings` as a float array keyed by its model, with no key for the other, and reads
     * back value for value; the copy's JSON, as every general read of an asset emits it, has no `scene_embeddings` key.
     */
    val embedding = SceneEmbedding(IArray(0.6f, 0.8f))
    val embedded = Asset(
      ownerUserId = "u",
      originalOwner = AccountSnapshot("u", "U", "u", "u@example.com"),
      assetType = AssetType("image", "jpeg", "image/jpeg"),
      fileName = "scene.jpg",
      checksum = "a" * 64,
      sizeBytes = 10,
      folderId = "",
      sceneEmbeddings = SceneEmbeddings(dinov2 = Some(embedding))
    )
    embedded.toJson("scene_embeddings")("dinov2").arr.map(_.num.toFloat) should be(Seq(0.6f, 0.8f))
    embedded.toJson("scene_embeddings").obj.keySet should be(Set("dinov2"))
    Asset.fromJson(embedded.toJson).sceneEmbeddings.dinov2 should be(Some(embedding))
    Asset.fromJson(embedded.toJson).sceneEmbeddings.siglip2 should be(None)

    val unembedded = embedded.copy(sceneEmbeddings = SceneEmbeddings())
    unembedded.toJson.value.keySet.contains("scene_embeddings") should be(false)
    Asset.fromJson(unembedded.toJson).sceneEmbeddings should be(SceneEmbeddings())
  }

  /** A Histogram whose channels each hold one pixel fraction per bin: the bin's index over `scale`, offset by the channel */
  private def histogramOf(scale: Float): Histogram =
    def channel(offset: Int): IArray[Float] = IArray.tabulate(Histogram.BINS)(bin => (bin + offset) / scale)
    Histogram(luminance = channel(0), red = channel(1), green = channel(2), blue = channel(3))

  test("A Histogram round-trips through bytes and JSON, is omitted when unset, and rejects invalid byte lengths") {

    /**
     * Setup:
     *
     * A Histogram of four different channels, a still image carrying it, and a copy of the image with none.
     *
     * Assertions:
     *
     * Its bytes are four channels of 64 little-endian float32 values, luminance first, and read back equal, as does the image's
     * JSON; the copy's JSON has no `histogram` key. A channel or bytes of another length are refused.
     */
    val histogram = histogramOf(scale = 1000f)
    val bytes = histogram.toBytes
    bytes.length should be(4 * Histogram.BINS * java.lang.Float.BYTES)
    java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getFloat(java.lang.Float.BYTES) should be(0.001f)
    Histogram.fromBytes(bytes) should be(histogram)
    Histogram.fromBytes(bytes).hashCode should be(histogram.hashCode)

    val measured = Asset(
      ownerUserId = "u",
      originalOwner = AccountSnapshot("u", "U", "u", "u@example.com"),
      assetType = AssetType("image", "jpeg", "image/jpeg"),
      fileName = "histogram.jpg",
      checksum = "a" * 64,
      sizeBytes = 10,
      folderId = "",
      histogram = Some(histogram)
    )
    Asset.fromJson(measured.toJson).histogram should be(Some(histogram))

    val unmeasured = measured.copy(histogram = None)
    unmeasured.toJson.value.keySet.contains("histogram") should be(false)
    Asset.fromJson(unmeasured.toJson).histogram should be(None)

    intercept[IllegalArgumentException](histogram.copy(red = IArray(1f)))
    intercept[IllegalArgumentException](Histogram.fromBytes(bytes.dropRight(1)))
  }

  test("A Histogram scales every channel relative to the tallest bin") {

    /**
     * Setup:
     *
     * A Histogram whose tallest bin is the blue channel's last, 66 over the scale, with the luminance channel's first bin empty.
     *
     * Assertions:
     *
     * The relative bytes are a byte per bin, channels in stored order: the tallest bin is 255, an empty bin 0, and every other
     * bin its rounded share of the tallest, whichever channel it is in.
     */
    val relative = histogramOf(scale = 1000f).relativeBytes.map(_ & 0xff)
    relative.length should be(4 * Histogram.BINS)
    relative.last should be(255)
    relative.head should be(0)
    // The red channel's bin 21 holds 22 of the tallest bin's 66, a third
    relative(Histogram.BINS + 21) should be(85)
    // The last bins of luminance, red and green: 63, 64 and 65 of 66
    List(1, 2, 3).map(channel => relative(channel * Histogram.BINS - 1)) should be(List(243, 247, 251))
  }

  test("JSON preserves video duration and a Face's Frame time, quality, and enrollment and omits unset times") {

    /**
     * Setup:
     *
     * A video asset with a duration and a copy of it as an image with none, plus a Face from a video Frame with a quality and an
     * enrollment flag, and a copy of the Face with no Frame time.
     *
     * Assertions:
     *
     * The duration, the Frame time, the quality and the enrollment flag are written under their snake_case names and read back;
     * the image's JSON has no duration key.
     */
    val video = Asset(
      ownerUserId = "u",
      originalOwner = AccountSnapshot("u", "U", "u", "u@example.com"),
      assetType = AssetType("video", "mp4", "video/mp4"),
      fileName = "clip.mp4",
      checksum = "a" * 64,
      sizeBytes = 10,
      folderId = "",
      durationMs = Some(90_500L)
    )
    video.toJson("duration_ms").num should be(90500)
    Asset.fromJson(video.toJson).durationMs should be(Some(90_500L))
    val image = video.copy(assetType = AssetType("image", "png", "image/png"), durationMs = None)
    image.toJson.value.contains("duration_ms") should be(false)
    Asset.fromJson(image.toJson).durationMs should be(None)

    val face = Face(
      x1 = 1,
      y1 = 2,
      width = 3,
      height = 4,
      detectionScore = 0.5,
      checksum = "a" * 64,
      features = Array(0.1f),
      quality = 21.5,
      isEnrolled = false,
      frameTimeMs = Some(1500L))
    face.toJson("frame_time_ms").num should be(1500)
    (face.toJson: Face).frameTimeMs should be(Some(1500L))
    (face.copy(frameTimeMs = None).toJson: Face).frameTimeMs should be(None)
    face.toJson("quality").num should be(21.5)
    face.toJson("is_enrolled").bool should be(false)
    (face.toJson: Face).isEnrolled should be(false)
  }

  test("The device model comes from EXIF or, for a phone video, from QuickTime metadata") {

    /**
     * Setup:
     *
     * Extracted metadata with a model only in the QuickTime keys, the same with an EXIF model added, and empty metadata.
     *
     * Assertions:
     *
     * The public device model is the EXIF one when present, falls back to the QuickTime one, and is absent when neither exists.
     */
    val quickTime = ExtractedMetadata(Map("QuickTime Metadata" -> Map("Model" -> "iPhone 15")))
    Asset.getPublicMetadata(quickTime).deviceModel should be(Some("iPhone 15"))
    val both = ExtractedMetadata(quickTime.data + ("Exif IFD0" -> Map("Model" -> "NIKON D90")))
    Asset.getPublicMetadata(both).deviceModel should be(Some("NIKON D90"))
    Asset.getPublicMetadata(ExtractedMetadata()).deviceModel should be(None)
  }

  test("Faces with the same ID are equal and have the same hash") {

    /**
     * Setup:
     *
     * Two Faces with one ID but different boxes and scores, and a third Face with another ID.
     *
     * Assertions:
     *
     * The first two are equal and share a hash code, and the third equals neither.
     */
    val face = Face(
      id = Some("1"),
      x1 = 1,
      y1 = 2,
      width = 3,
      height = 4,
      detectionScore = 0.5,
      checksum = "a" * 64,
      features = Array(0.1f),
      quality = 21.5,
      isEnrolled = false)
    val sameId = face.copy(x1 = 10, detectionScore = 0.9)

    sameId should be(face)
    sameId.hashCode should be(face.hashCode)
    (face.copy(id = Some("2")) == face) should be(false)
  }

  test("External folder history reasons serialize as enum names with snake_case fields") {

    /**
     * Setup:
     *
     * Cases of the enums behind the writers' decisions: with no field, with a number, a flag, an option that is empty or not, and
     * a list; several reasons of one Removal hold; and a case with a field of a type that no reason has.
     *
     * Assertions:
     *
     * Each has its case's name as the code and its fields as JSON values under their snake_case names: none for a case without
     * fields, null for an empty option. Of several reasons, the first holds the others under "also", each with its code and
     * parameters; no reasons give no result. The field of another type is refused.
     */
    val Why = ExternalReturns.Why
    val cases = List[(Product, ExternalHistoryReason)](
      HoldReason.PathUnproven -> ExternalHistoryReason("PathUnproven"),
      HoldReason.AtLimit(3) -> ExternalHistoryReason("AtLimit", ujson.Obj("removed_lately" -> 3)),
      Why.ContentTaken("a", "b", isNewContent = true) ->
        ExternalHistoryReason("ContentTaken", ujson.Obj("asset_id" -> "a", "holder_id" -> "b", "is_new_content" -> true)),
      Why.ImportedMeanwhile("a", None) ->
        ExternalHistoryReason("ImportedMeanwhile", ujson.Obj("asset_id" -> "a", "holder_id" -> ujson.Null)),
      Why.ImportedMeanwhile("a", Some("b")) ->
        ExternalHistoryReason("ImportedMeanwhile", ujson.Obj("asset_id" -> "a", "holder_id" -> "b")),
      Why.Several(List("a", "b")) -> ExternalHistoryReason("Several", ujson.Obj("asset_ids" -> ujson.Arr("a", "b")))
    )
    for ((cause, reason) <- cases) assert(ExternalHistoryReason.of(cause) == reason, cause)

    val several = ExternalHistoryReason.ofAll(List(HoldReason.AtLimit(1), HoldReason.VolumeAway("Photos"), HoldReason.InDoubt))
    assert(
      several == Some(ExternalHistoryReason(
        "AtLimit",
        ujson.Obj(
          "removed_lately" -> 1,
          ExternalHistoryReason.ALSO -> ujson.Arr(
            ujson.Obj("code" -> "VolumeAway", "params" -> ujson.Obj("directory" -> "Photos")),
            ujson.Obj("code" -> "InDoubt", "params" -> ujson.Obj()))
        )
      )))
    assert(ExternalHistoryReason.ofAll(Nil).isEmpty)
    assertThrows[IllegalArgumentException](ExternalHistoryReason.of(Tuple1(1.5)))
  }

  test("Each step of an Import raises its progress") {

    /**
     * Setup:
     *
     * An upload's Import expects 10 files and has 3 pending. A fourth is added, one file settles with each outcome, it is marked
     * complete before the last one settles, and it closes.
     *
     * Assertions:
     *
     * Each step raises its progress.
     *
     * Edge cases:
     *
     * Marking it complete at 4 of the 10 files lowers its expected total, and still raises its progress.
     */
    val steps = List[(String, Import => Import)](
      ("a file is added", _.copy(pending = 4)),
      ("a file is imported", _.copy(pending = 3, imported = 1)),
      ("a file is a duplicate", _.copy(pending = 2, duplicate = 1)),
      ("a file is unsupported", _.copy(pending = 1, unsupported = 1)),
      ("it is marked complete", _.copy(isComplete = true)),
      ("its last file fails", _.copy(pending = 0, failed = 1)),
      ("it closes", _.copy(closedAt = Some(LocalDateTime.now())))
    )

    steps.foldLeft(Import(source = ImportSource.Upload, expectedFiles = Some(10), pending = 3)) {
      case (before, (step, take)) =>
        val after = take(before)
        assert(after.progress > before.progress, step)
        after
    }
  }

  test("Each media type has the file extension its originals are stored under") {

    /**
     * Setup:
     *
     * The media types of images and videos that can be imported, and of every Raw format.
     *
     * Assertions:
     *
     * Each gives its usual extension, and a Raw format its own.
     *
     * Edge cases:
     *
     * A type with no usual extension on record gives its subtype without the leading "x-", in letters and digits only.
     */
    val extensions = List(
      "image/jpeg" -> "jpg",
      "image/png" -> "png",
      "image/gif" -> "gif",
      "image/bmp" -> "bmp",
      "image/tiff" -> "tiff",
      "image/webp" -> "webp",
      "image/vnd.zbrush.pcx" -> "pcx",
      "video/mp4" -> "mp4",
      "video/quicktime" -> "mov",
      "video/x-msvideo" -> "avi",
      "video/x-matroska" -> "mkv",
      "video/x-ms-wmv" -> "wmv",
      "video/x-ms-asf" -> "asf",
      "video/mpeg" -> "mpg",
      "video/3gpp" -> "3gp",
      "video/3gpp2" -> "3g2",
      "video/x-m4v" -> "m4v",
      "video/x-flv" -> "flv",
      "video/mj2" -> "mj2",
      "video/x-sgi-movie" -> "mv",
      "video/x-dirac" -> "ogv",
      "image/x-new.kind+v2" -> "newkindv2"
    )
    for ((mime, extension) <- extensions) {
      val Array(mediaType, mediaSubtype) = mime.split('/'): @unchecked
      assert(AssetType(mediaType, mediaSubtype, mime).fileExtension == extension, mime)
    }

    RawFormat.values.map(_.assetType.fileExtension).toList should be(List("cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "dng"))
  }
}
