package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestRawFiles
import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.util.Try

import altitude.core.Altitude
import altitude.core.UnreadableFileException
import altitude.core.models.AssetType
import altitude.core.models.CaptureDateSource
import altitude.core.models.ExtractedMetadata
import altitude.core.service.MetadataExtractionService
import altitude.core.util.{ CaptureDateInputs, CaptureDateResolver, GeoLocationResolver, JsonCodec }

@DoNotDiscover class MetadataParserTests(override val testApp: Altitude) extends IntegrationTestCore {

  test("PNG files are detected as images with the image/png media type") {

    /**
     * Setup:
     *
     * The `images/3.png` file on disk.
     *
     * Assertions:
     *
     * Its type is detected as image, png, image/png.
     */
    val importAsset = IntegrationTestUtil.getImportAsset("images/3.png")
    val assetType: AssetType = testApp.service.metadataExtractor.detectAssetType(importAsset.path)
    assetType.mediaType should be("image")
    assetType.mediaSubtype should be("png")
    assetType.mime should be("image/png")
  }

  test("MP4 files are told apart from QuickTime files by their major brand") {

    /**
     * Setup:
     *
     * Small files that start with a file type box of one major brand each, and one that starts with its media data, as old
     * QuickTime files do.
     *
     * Assertions:
     *
     * Every brand but QuickTime's own is an MP4, except those that have a type of their own. QuickTime's brand and the file with
     * no file type box are QuickTime.
     *
     * Edge cases:
     *
     * A QuickTime file that names an MP4 brand as a compatible one stays QuickTime. A file cut off inside its major brand is
     * QuickTime, and does not fail.
     */
    def ofBrands(brands: String) = TestRawFiles.box("ftyp", brands.getBytes) ++ TestRawFiles.box("mdat", new Array[Byte](8))
    def ofBrand(major: String) = ofBrands(s"$major\u0000\u0000\u0002\u0000$major")

    for (
      (name, content, expected) <- List(
        ("isom", ofBrand("isom"), "video/mp4"),
        ("iso5", ofBrand("iso5"), "video/mp4"),
        ("iso6", ofBrand("iso6"), "video/mp4"),
        ("avc1", ofBrand("avc1"), "video/mp4"),
        ("mp42", ofBrand("mp42"), "video/mp4"),
        ("M4V", ofBrand("M4V "), "video/x-m4v"),
        ("3gp4", ofBrand("3gp4"), "video/3gpp"),
        ("qt", ofBrand("qt  "), "video/quicktime"),
        ("qt, compatible with isom", ofBrands("qt  \u0000\u0000\u0002\u0000isom"), "video/quicktime"),
        ("no file type box", TestRawFiles.box("mdat", new Array[Byte](8)), "video/quicktime"),
        ("cut off", ofBrand("isom").take(10), "video/quicktime")
      )
    )
      withClue(s"$name: ") {
        TestRawFiles.fromFile(content)(testApp.service.metadataExtractor.detectAssetType).mime shouldBe expected
      }
  }

  test("Extracted JPEG metadata includes JFIF and EXIF tag descriptions") {

    /**
     * Setup:
     *
     * The `images/cactus.jpg` file, a Nikon JPEG with JFIF and EXIF directories.
     *
     * Assertions:
     *
     * Extraction stores tag descriptions by directory: the JFIF resolution unit and the EXIF camera make read back.
     */
    val importAsset = IntegrationTestUtil.getImportAsset("images/cactus.jpg")
    val metadata: ExtractedMetadata = testApp.service.metadataExtractor.extract(importAsset.path)
    metadata.getFieldValues("JFIF").get("Resolution Units") should be(Some("inch"))
    metadata.getFieldValues("Exif IFD0").get("Make") should be(Some("NIKON CORPORATION"))
  }

  test("Extracted XMP metadata includes properties and the value count") {

    /**
     * Setup:
     *
     * A random PNG carrying, in an international text chunk, an XMP packet with `exif:DateTimeOriginal`. The packet is generated
     * because the Fuji JPEG fixture's XMP has duplicate `exif:Orientation` fields, which the library rejects.
     *
     * Assertions:
     *
     * The XMP directory holds the property under its path, read from XMP's property map, alongside the ordinary XMP Value Count
     * tag.
     */
    val packet = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
      <rdf:Description rdf:about="" xmlns:exif="http://ns.adobe.com/exif/1.0/">
        <exif:DateTimeOriginal>2008:04:17 11:12:02</exif:DateTimeOriginal>
      </rdf:Description></rdf:RDF></x:xmpmeta>"""
    val png = IntegrationTestUtil.pngWithInternationalTextChunk(
      IntegrationTestUtil.generateRandomImagBytesBgr(),
      "XML:com.adobe.xmp",
      packet)
    val metadata = testApp.service.metadataExtractor.extract(testApp.service.staging.stage(png))
    metadata.getFieldValues("XMP").get("exif:DateTimeOriginal") should be(Some("2008:04:17 11:12:02"))
    metadata.getFieldValues("XMP").contains("XMP Value Count") should be(true)
  }

  test("PNG text extraction retains keys from every chunk") {

    /**
     * Setup:
     *
     * A random PNG with two text chunks, Creation Time and Comment.
     *
     * Assertions:
     *
     * Each chunk's keyword becomes its own key in the PNG-tEXt directory, so the second chunk does not overwrite the first and no
     * generic Textual Data tag is stored.
     */
    val png = IntegrationTestUtil.generateRandomImagBytesBgr()
    val dated = IntegrationTestUtil.pngWithTextChunk(png, "Creation Time", "Thu, 4 Jul 2024 08:09:10 GMT")
    val annotated = IntegrationTestUtil.pngWithTextChunk(dated, "Comment", "A cactus")
    val metadata = testApp.service.metadataExtractor.extract(testApp.service.staging.stage(annotated))
    metadata.getFieldValues("PNG-tEXt").get("Creation Time") should be(Some("Thu, 4 Jul 2024 08:09:10 GMT"))
    metadata.getFieldValues("PNG-tEXt").get("Comment") should be(Some("A cactus"))
    metadata.getFieldValues("PNG-tEXt").contains("Textual Data") should be(false)
  }

  test("Resolve GPS coordinates from real extracted metadata") {

    /**
     * Setup:
     *
     * Tiny EXIF JPEG fixtures under `images/exif/`: coordinates north-east, south-west and just west of Greenwich, one without
     * ref tags, and one at 0/0.
     *
     * Assertions:
     *
     * Each located fixture resolves to its signed latitude and longitude, within 1e-4 degrees, the hemisphere taken from the ref
     * tags.
     *
     * Edge cases:
     *
     * A longitude between -1 and 0, whose sign only the W ref carries; coordinates without refs and 0/0 resolve to nothing.
     */
    def resolved(fixture: String): Option[(Double, Double)] = {
      val imported = IntegrationTestUtil.getImportAsset(s"images/exif/$fixture.jpg")
      GeoLocationResolver.resolve(testApp.service.metadataExtractor.extract(imported.path)).map(p => (p.latitude, p.longitude))
    }
    for (
      (fixture, (latitude, longitude)) <- List(
        "gps-north-east" -> (33.857, 151.2152),
        "gps-south-west" -> (-33.857, -151.2152),
        // The DMS description of -0.1276 reads "0° 7' 39.36\"": only the W ref carries the sign
        "gps-sub-degree-west" -> (51.5007, -0.1276)
      )
    ) {
      val point = resolved(fixture).getOrElse(fail(s"$fixture resolved to nothing"))
      point._1 should be(latitude +- 1e-4)
      point._2 should be(longitude +- 1e-4)
    }
    resolved("gps-no-ref") should be(None)
    resolved("gps-zero") should be(None)
  }

  test("A missing file fails extraction, and unrecognized content yields no metadata") {

    /**
     * Setup:
     *
     * A path to a missing file, and staged files: an empty one, text, and a JPEG and a PNG cut off in the middle of their
     * metadata.
     *
     * Assertions:
     *
     * Extracting the missing one is an IOException, and each other one yields no metadata, so its import goes on.
     */
    val metadata = testApp.service.metadataExtractor
    val staging = testApp.service.staging
    an[IOException] should be thrownBy metadata.extract(staging.dir.resolve("missing"))

    val List(jpeg, png) = List("images/cactus.jpg", "images/3.png").map(IntegrationTestUtil.getImportAsset(_).bytes): @unchecked
    for (bytes <- List(Array.emptyByteArray, "no image".getBytes, jpeg.take(3000), png.take(30)))
      metadata.extract(staging.stage(bytes)).data should be(empty)
  }

  test("A read failure yields either complete metadata or an extraction error") {

    /**
     * Setup:
     *
     * A JPEG, a PNG and a GIF, each read from a disk that fails after a number of its bytes: at its start and at each tenth of
     * it.
     *
     * Assertions:
     *
     * An extraction that reaches the failure fails as for an unreadable file, and one that finishes before it has the file's
     * whole metadata, never a part of it.
     *
     * Edge cases:
     *
     * The GIF's reader goes on past the failure and would return what it had by then.
     */
    for (name <- List("images/cactus.jpg", "images/3.png", "images/2.gif")) {
      val file = testApp.service.staging.stage(IntegrationTestUtil.getImportAsset(name).bytes)
      val whole = testApp.service.metadataExtractor.extract(file)
      val size = Files.size(file)

      val failures = for (tenth <- 0 to 9) yield {
        val failingAt = tenth * size / 10
        var hasFailed = false
        val failing = new MetadataExtractionService {
          override protected def open(path: Path): InputStream =
            new FilterInputStream(super.open(path)) {
              private var left = failingAt
              private def upTo[A](read: => A): A =
                if (left > 0) read
                else {
                  hasFailed = true
                  throw new IOException("Input/output error")
                }
              override def read(): Int = upTo { left -= 1; super.read() }
              override def read(bytes: Array[Byte], offset: Int, length: Int): Int = upTo {
                val count = super.read(bytes, offset, length.toLong.min(left).toInt)
                left -= count.max(0)
                count
              }
              override def skip(count: Long): Long = upTo {
                val skipped = super.skip(count.min(left))
                left -= skipped
                skipped
              }
            }
        }
        withClue(s"$name at $failingAt of $size: ") {
          val extracted = Try(failing.extract(file))
          if (hasFailed) extracted.failed.get shouldBe an[UnreadableFileException] else extracted.get shouldBe whole
        }
        hasFailed
      }
      failures.head should be(true)
    }
  }

  test("A GPS coordinate with no direction reference is omitted") {

    /**
     * Setup:
     *
     * The `images/exif/gps-no-ref.jpg` fixture, whose GPS coordinates have no ref tags.
     *
     * Assertions:
     *
     * The coordinates, having no description, are skipped: nothing is stored under GPS, no value anywhere is null, and the
     * metadata survives a JSON round trip with its other tags, such as the FUJIFILM make.
     */
    val imported = IntegrationTestUtil.getImportAsset("images/exif/gps-no-ref.jpg")
    val metadata = testApp.service.metadataExtractor.extract(imported.path)
    metadata.getFieldValues("GPS") should be(Map())
    metadata.data.values.flatMap(_.values).exists(_ == null) should be(false)
    JsonCodec.read[ExtractedMetadata](metadata.toJson).getFieldValues("Exif IFD0").get("Make") should be(Some("FUJIFILM"))
  }
}
