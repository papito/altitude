package altitude.core.unit

import altitude.test.IntegrationTestUtil.webpWithExif
import altitude.test.TestFocus
import altitude.test.TestRawFiles
import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.exif.ExifThumbnailDirectory
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.bytedeco.javacpp.Loader
import org.bytedeco.opencv.opencv_java
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.models.Asset
import altitude.core.models.GeoPoint
import altitude.core.service.MetadataExtractionService
import altitude.core.util.ExifCopy
import altitude.core.util.GeoLocationResolver
import altitude.core.util.ImageUtil

@DoNotDiscover class ExifCopyTests extends AnyFunSuite with TestFocus {

  Loader.load(classOf[opencv_java])

  private def encoded(encode: Mat => Array[Byte]): Array[Byte] =
    val image = new Mat(3, 5, CvType.CV_8UC3, new Scalar(90, 120, 150))
    try encode(image)
    finally image.release()

  private val jpeg = encoded(ImageUtil.encodeJpeg(_, quality = 95))
  private val png = encoded(ImageUtil.encodePng)
  private val webp = encoded(ImageUtil.encodeWebp(_, quality = 90))

  private val PREAMBLE = "Exif\u0000\u0000".getBytes
  private val STRIP = "an uncompressed thumbnail".getBytes
  // A JPEG with a thumbnail of its own, which nothing in the block points to
  private val PREVIEW = Array(0xff, 0xd8, 0xff, 0xe0, 1, 0xff, 0xd8, 0xff, 0xdb, 2, 0xff, 0xd9, 3, 3, 3, 0xff, 0xd9).map(_.toByte)

  private val ASCII = 2
  private val SHORT = 3
  private val LONG = 4
  private val (ifd0, exifIfd, ifd1) = (8, 60, 104)

  /**
   * An EXIF block of 200 bytes: the camera "Cam", a turned image of 40 by 30 that is not sRGB, and a thumbnail and a preview of
   * it
   */
  private def block(order: ByteOrder, exifAt: Int = exifIfd, thumbnailIfdAt: Int = ifd1): Array[Byte] =
    val buffer = ByteBuffer.allocate(200).order(order)
    def directory(at: Int, next: Int, entries: (Int, Int, Int, Int)*): Unit =
      buffer.position(at).putShort(entries.size.toShort): Unit
      for ((tag, dataType, count, value) <- entries)
        buffer.putShort(tag.toShort).putShort(dataType.toShort).putInt(count): Unit
        if dataType == SHORT then buffer.putShort(value.toShort).putShort(0.toShort): Unit
        else buffer.putInt(value): Unit
      buffer.putInt(next): Unit

    buffer.put((if order == ByteOrder.LITTLE_ENDIAN then "II" else "MM").getBytes).putShort(42.toShort).putInt(ifd0): Unit
    directory(ifd0, thumbnailIfdAt, (0x0110, ASCII, 5, 50), (0x0112, SHORT, 1, 6), (0x8769, LONG, 1, exifAt))
    buffer.put(50, "Cam 1".getBytes): Unit
    directory(exifIfd, 0, (0xa001, SHORT, 1, 0xffff), (0xa002, SHORT, 1, 40), (0xa003, LONG, 1, 30))
    directory(ifd1, 0, (0x0111, LONG, 1, 140), (0x0117, SHORT, 1, STRIP.length))
    buffer.put(140, STRIP).put(170, PREVIEW).array

  private def bigEndian(number: Int, bytes: Int): Array[Byte] = ByteBuffer.allocate(4).putInt(number).array.takeRight(bytes)

  private def inJpeg(exif: Array[Byte]): Array[Byte] =
    val payload = PREAMBLE ++ exif
    jpeg.take(2) ++ Array(0xff, 0xe1).map(_.toByte) ++ bigEndian(payload.length + 2, bytes = 2) ++ payload ++ jpeg.drop(2)

  private def inPng(exif: Array[Byte]): Array[Byte] =
    val typed = "eXIf".getBytes ++ exif
    val crc = new CRC32
    crc.update(typed)
    // Last but for the 12 bytes of the IEND chunk
    png.dropRight(12) ++ bigEndian(exif.length, bytes = 4) ++ typed ++ bigEndian(crc.getValue.toInt, bytes = 4) ++
      png.takeRight(12)

  private def inWebp(exif: Array[Byte]): Array[Byte] = webpWithExif(webp, width = 5, height = 3, exif)

  test("The EXIF of an original goes into the edited photo, upright, as sRGB, with its new size and no thumbnail") {

    /**
     * Setup:
     *
     * An EXIF block in either byte order, in a JPEG, a PNG and a WebP. It names a camera, an orientation that turns the image, a
     * color space other than sRGB and the size of the original. It has a thumbnail that is no JPEG, and a JPEG preview that no
     * entry points to.
     *
     * Assertions:
     *
     * An edited JPEG and an edited PNG get the camera, an upright orientation, the color space sRGB and their own size. They have
     * neither the thumbnail nor any byte of either picture, and still decode.
     *
     * Edge cases:
     *
     * An original with no EXIF leaves the edited photo as it is. The block of a WebP can begin as one in a JPEG does.
     */
    for {
      order <- List(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)
      exif = block(order)
      (container, original) <- List(
        "JPEG" -> inJpeg(exif),
        "PNG" -> inPng(exif),
        "WebP" -> inWebp(exif),
        "WebP with the preamble of a JPEG" -> inWebp(PREAMBLE ++ exif))
      (format, edited) <- List("JPEG" -> jpeg, "PNG" -> png)
    } withClue(s"$order, $container to $format: ") {
      val copied = ExifCopy.withExif(edited, original, width = 5, height = 3).get

      val metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(copied))
      val main = metadata.getFirstDirectoryOfType(classOf[ExifIFD0Directory])
      main.getString(ExifDirectoryBase.TAG_MODEL) shouldBe "Cam 1"
      main.getInt(ExifDirectoryBase.TAG_ORIENTATION) shouldBe 1
      val sub = metadata.getFirstDirectoryOfType(classOf[ExifSubIFDDirectory])
      sub.getInt(ExifDirectoryBase.TAG_COLOR_SPACE) shouldBe 1
      sub.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH) shouldBe 5
      sub.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT) shouldBe 3

      metadata.containsDirectoryOfType(classOf[ExifThumbnailDirectory]) shouldBe false
      copied.containsSlice(STRIP) shouldBe false
      copied.containsSlice(PREVIEW.drop(5)) shouldBe false
      copied.containsSlice(PREVIEW.drop(12)) shouldBe false

      val image = ImageUtil.decodeUnchanged(copied)
      (image.width, image.height) shouldBe (5, 3)
      image.release()
    }

    List(jpeg, png, webp).foreach(ExifCopy.withExif(jpeg, _, width = 5, height = 3).get shouldBe jpeg)
  }

  test("The camera details, date and place of a TIFF go into the edited photo, upright") {

    /**
     * Setup:
     *
     * TIFFs in either byte order that hold a camera with its exposure, a date, a place and an orientation that turns the image.
     *
     * Assertions:
     *
     * An edited JPEG and an edited PNG show the same details and the same place, and are upright.
     *
     * Edge cases:
     *
     * The first directory of a little-endian TIFF is at offset 8 or further on, which metadata-extractor takes for two formats.
     */
    for {
      header <- List("II*\u0000\b\u0000\u0000\u0000", "II*\u0000\u0010".padTo(16, '\u0000'), "MM\u0000*\u0000\u0000\u0000\b")
      (format, edited) <- List("JPEG" -> jpeg, "PNG" -> png)
    } withClue(s"${header.toSeq} to $format: ") {
      val tiff = TestRawFiles.tiff(TestRawFiles.DETAILS, header = header)

      val copied = ExifCopy.withExif(edited, tiff, width = 5, height = 3).get

      val metadata = TestRawFiles.fromFile(copied)(new MetadataExtractionService().extract(_))
      Asset.getPublicMetadata(metadata) shouldBe TestRawFiles.SHOWN_DETAILS
      GeoLocationResolver.resolve(metadata) shouldBe Some(GeoPoint(-34.5, -58.5))
      ImageUtil.exifOrientation(copied) shouldBe 1
    }
  }

  test("An EXIF block that cannot be read safely, or does not fit, is refused") {

    /**
     * Setup:
     *
     * EXIF blocks that end inside a directory, point outside themselves, point back to a directory already read or have no valid
     * header. Another is larger than a segment of a JPEG can be. One original is a TIFF that is cut off inside its header.
     *
     * Assertions:
     *
     * Each is a failure that is handed back, not thrown.
     *
     * Edge cases:
     *
     * The large block fits in a PNG.
     */
    val order = ByteOrder.BIG_ENDIAN
    val large = block(order) ++ new Array[Byte](0xffff)

    val refused = List(
      "cut inside the first directory" -> inJpeg(block(order).take(30)),
      "cut inside the Exif directory" -> inJpeg(block(order).take(80)),
      "a directory past the end" -> inJpeg(block(order, exifAt = 5000)),
      "a negative offset" -> inJpeg(block(order, exifAt = -1)),
      "a first directory that is its own next" -> inJpeg(block(order, thumbnailIfdAt = ifd0)),
      "an Exif directory that is the first" -> inJpeg(block(order, exifAt = ifd0)),
      "no header" -> inJpeg("neither byte order".getBytes),
      "larger than a segment" -> inPng(large),
      "a cut-off TIFF" -> block(order).take(6)
    )
    for ((what, original) <- refused) withClue(s"$what: ") {
      ExifCopy.withExif(jpeg, original, width = 5, height = 3).isFailure shouldBe true
    }

    ExifCopy.withExif(png, inPng(large), width = 5, height = 3).isSuccess shouldBe true
  }
}
