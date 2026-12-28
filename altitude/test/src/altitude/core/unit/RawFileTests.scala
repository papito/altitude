package altitude.core.unit

import altitude.test.TestFocus
import altitude.test.TestRawFiles
import altitude.test.TestRawFiles.COLOR_FILTER_ARRAY
import altitude.test.TestRawFiles.Directory
import altitude.test.TestRawFiles.Rationals
import com.drew.metadata.exif.ExifDirectoryBase.TAG_DATETIME_ORIGINAL
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MAKE
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MODEL
import com.drew.metadata.exif.ExifDirectoryBase.TAG_ORIENTATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_PHOTOMETRIC_INTERPRETATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_SUBSECOND_TIME_ORIGINAL
import com.drew.metadata.exif.ExifIFD0Directory.TAG_EXIF_SUB_IFD_OFFSET
import com.drew.metadata.exif.ExifIFD0Directory.TAG_GPS_INFO_OFFSET
import com.drew.metadata.exif.GpsDirectory.TAG_LATITUDE
import com.drew.metadata.exif.GpsDirectory.TAG_LATITUDE_REF
import com.drew.metadata.exif.GpsDirectory.TAG_LONGITUDE
import com.drew.metadata.exif.GpsDirectory.TAG_LONGITUDE_REF
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.NoCameraPictureException
import altitude.core.models.AssetType
import altitude.core.models.GeoPoint
import altitude.core.models.RawFormat
import altitude.core.service.MetadataExtractionService
import altitude.core.util.CaptureDateInputs
import altitude.core.util.CaptureDateResolver
import altitude.core.util.ExifCopy
import altitude.core.util.GeoLocationResolver
import altitude.core.util.ImageUtil
import altitude.core.util.RawFile
import altitude.core.util.RawFile.Detected

@DoNotDiscover class RawFileTests extends AnyFunSuite with TestFocus {

  private def fromFile[A](content: Array[Byte])(read: Path => A): A = {
    val file = Files.createTempFile("raw", "")
    try read(Files.write(file, content))
    finally Files.delete(file)
  }

  private def typeOf(content: Array[Byte]): AssetType =
    fromFile(content)(new MetadataExtractionService().detectAssetType)

  test("Each covered raw format is recognized by its content") {

    /**
     * Setup:
     *
     * One file of each format with a JPEG inside. The DNG was converted from a NEF, so it still names Nikon as the maker.
     *
     * Assertions:
     *
     * An import gives each file the type of its own format.
     */
    for (format <- RawFormat.values)
      withClue(s"$format: ") {
        typeOf(TestRawFiles.raw(format, TestRawFiles.jpeg(160, 120))) shouldBe format.assetType
      }
  }

  test("Raw files of other formats are told apart from files that are not raw") {

    /**
     * Setup:
     *
     * A Pentax raw file and a CR3, then files that are not raw: a TIFF from a Nikon scanner and a text file.
     *
     * Assertions:
     *
     * The first two are raw but not covered, and an import does not treat them as images. The others are not raw, and the TIFF is
     * still an image.
     *
     * Edge cases:
     *
     * A TIFF cut off inside its header is not raw. A file that cannot be read throws, so that it does not pass for one that is
     * not raw.
     */
    val pentax = Directory(TAG_PHOTOMETRIC_INTERPRETATION -> COLOR_FILTER_ARRAY, TAG_MAKE -> "PENTAX Corporation")
    val scan = TestRawFiles.tiff(Directory(TAG_PHOTOMETRIC_INTERPRETATION -> 2, TAG_MAKE -> "NIKON CORPORATION"))

    for (
      (name, content, expected, isImage) <- List(
        ("Pentax", TestRawFiles.tiff(pentax), Detected.NotCovered, false),
        ("CR3", "\u0000\u0000\u0000\u0018ftypcrx \u0000\u0000\u0000\u0001".getBytes, Detected.NotCovered, false),
        ("scan", scan, Detected.NotRaw, true),
        ("cut off", scan.take(6), Detected.NotRaw, true),
        ("text", "II".getBytes, Detected.NotRaw, false)
      )
    )
      withClue(s"$name: ") {
        fromFile(content)(RawFile.detect) shouldBe expected
        (typeOf(content).mediaType == "image") shouldBe isImage
      }

    an[IOException] should be thrownBy RawFile.detect(Path.of("no-such-file.nef"))
  }

  test("The Camera picture is the largest embedded JPEG, not the first") {

    /**
     * Setup:
     *
     * A raw file with a thumbnail, a JPEG of 1600 by 1200 and one of 1300 by 1000, each followed by padding, then sensor data as
     * a lossless JPEG of 3000 by 2000.
     *
     * Assertions:
     *
     * The Camera picture is the second JPEG, whole, with nothing of what follows it in the file.
     */
    val largest = TestRawFiles.jpeg(1600, 1200)
    val sensorData = TestRawFiles.jpeg(3000, 2000)
    // Marks the JPEG as lossless (SOF3) instead of baseline (SOF0)
    sensorData(sensorData.indexOfSlice(Seq[Byte](-1, 0xc0.toByte)) + 1) = 0xc3.toByte
    val embedded = List(TestRawFiles.jpeg(160, 120), largest, TestRawFiles.jpeg(1300, 1000), sensorData)

    val picture = RawFile.cameraPicture(TestRawFiles.raw(RawFormat.Dng, embedded.map(_ ++ new Array[Byte](50))*))

    ImageUtil.jpegSize(picture) shouldBe Some((1600, 1200))
    picture.takeRight(largest.length - 2) shouldBe largest.drop(2)
  }

  test("A raw file whose largest JPEG is missing, too small or cut off is refused") {

    /**
     * Setup:
     *
     * Raw files with no JPEG, with a JPEG of 1279 pixels on its long edge, and with a larger JPEG that is cut off by the end of
     * the file or by a smaller, complete JPEG.
     *
     * Assertions:
     *
     * Each is refused with `NoCameraPictureException`.
     *
     * Edge cases:
     *
     * A JPEG of 1280 pixels on its long edge is accepted, whether that edge is its width or its height.
     */
    val cutOff = TestRawFiles.jpeg(1600, 1200).dropRight(100)

    for (
      (name, jpegs) <- List(
        "none" -> Nil,
        "small" -> List(TestRawFiles.jpeg(1279, 1000)),
        "cut off by the end" -> List(cutOff),
        "cut off by another" -> List(cutOff, TestRawFiles.jpeg(1300, 1000))
      )
    )
      withClue(s"$name: ") {
        a[NoCameraPictureException] should be thrownBy RawFile.cameraPicture(TestRawFiles.raw(RawFormat.Nef, jpegs*))
      }

    for ((width, height) <- List((1280, 800), (800, 1280)))
      ImageUtil.jpegSize(RawFile.cameraPicture(TestRawFiles.raw(RawFormat.Nef, TestRawFiles.jpeg(width, height)))) shouldBe
        Some((width, height))
  }

  test("The Camera picture carries the raw file's orientation, capture date, camera and coordinates") {

    /**
     * Setup:
     *
     * A TIFF-based raw file and an RW2 whose metadata has a quarter turn, a capture date, a camera and a place in the south-west.
     * The JPEG inside has a color profile and an index of further images (MPF). The Camera picture of each is then put into a
     * RAF, which keeps its metadata in its JPEG.
     *
     * Assertions:
     *
     * The app reads the same date, camera and place from the Camera picture, and OpenCV decodes it upright. The color profile is
     * kept and the index is not. The RAF gives the same Camera picture. The EXIF of the Camera picture can be copied to an edited
     * export.
     *
     * Edge cases:
     *
     * A raw file whose metadata cannot be read still gives its Camera picture, with a normal orientation.
     */
    val details = Directory(
      TAG_MAKE -> "NIKON CORPORATION",
      TAG_MODEL -> "NIKON Df",
      TAG_ORIENTATION -> 6,
      TAG_EXIF_SUB_IFD_OFFSET -> List(
        Directory(TAG_DATETIME_ORIGINAL -> "2017:05:07 14:31:00", TAG_SUBSECOND_TIME_ORIGINAL -> "50")),
      TAG_GPS_INFO_OFFSET -> List(
        Directory(
          TAG_LATITUDE_REF -> "S",
          TAG_LATITUDE -> Rationals((34, 1), (60, 2), (0, 1)),
          TAG_LONGITUDE_REF -> "W",
          TAG_LONGITUDE -> Rationals((58, 1), (30, 1), (0, 1))
        ))
    )
    def segment(text: String) = Array[Byte](-1, 0xe2.toByte, 0, (text.length + 2).toByte) ++ text.getBytes
    val (profile, index) = (segment("ICC_PROFILE\u0000\u0001\u0001colors"), segment("MPF\u0000more"))
    val plain = TestRawFiles.jpeg(1600, 1200)
    val jpeg = plain.take(2) ++ profile ++ index ++ plain.drop(2)

    for (header <- List("II*\u0000\b\u0000\u0000\u0000", TestRawFiles.RW2_HEADER)) {
      val picture = RawFile.cameraPicture(TestRawFiles.tiff(details, Seq(jpeg), header))

      val metadata = fromFile(picture)(new MetadataExtractionService().extract)
      metadata.getFieldValues("Exif IFD0") should contain.allOf("Make" -> "NIKON CORPORATION", "Model" -> "NIKON Df")
      CaptureDateResolver.resolve(CaptureDateInputs(metadata, "a.jpg"), LocalDateTime.now).map(_.at) shouldBe
        Some(LocalDateTime.of(2017, 5, 7, 14, 31, 0, 500_000_000))
      GeoLocationResolver.resolve(metadata) shouldBe Some(GeoPoint(-34.5, -58.5))

      ImageUtil.exifOrientation(picture) shouldBe 6
      val upright = ImageUtil.matFromBytes(picture)
      (upright.width, upright.height) shouldBe (1200, 1600)

      picture.containsSlice(profile) shouldBe true
      picture.containsSlice(index) shouldBe false

      RawFile.cameraPicture(TestRawFiles.raw(RawFormat.Raf, picture)) shouldBe picture

      val exported = ExifCopy.withExif(plain, picture, 1600, 1200).get
      ImageUtil.exifOrientation(exported) shouldBe 1
      exported.containsSlice("2017:05:07 14:31:00".getBytes) shouldBe true
    }

    val bare = RawFile.cameraPicture("no metadata".getBytes ++ plain)
    ImageUtil.exifOrientation(bare) shouldBe 1
    ExifCopy.withExif(plain, bare, 1600, 1200).isSuccess shouldBe true
  }
}
