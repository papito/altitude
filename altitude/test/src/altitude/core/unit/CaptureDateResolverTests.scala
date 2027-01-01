package altitude.core.unit

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import altitude.test.TestFocus
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.models.{ CaptureDateSource, ExtractedMetadata }
import altitude.core.util.{ CaptureDate, CaptureDateInputs, CaptureDateResolver, JsonCodec, WallClockParser }

@DoNotDiscover class CaptureDateResolverTests extends AnyFunSuite with TestFocus {
  private val ceiling = LocalDateTime.of(2026, 9, 7, 12, 0)

  private def original(raw: String): CaptureDateInputs =
    CaptureDateInputs(ExtractedMetadata(Map("Exif SubIFD" -> Map("Date/Time Original" -> raw))), "image.jpg")

  private def inputs(fields: (String, String, String)*): CaptureDateInputs = {
    val metadata = ExtractedMetadata()
    fields.foreach { case (directory, tag, value) => metadata.addValue(directory, tag, value) }
    CaptureDateInputs(metadata, "image.jpg")
  }

  test("Each capture date source resolves on its own and preserves its wall-clock time") {

    /**
     * Setup:
     *
     * Metadata holding one date source at a time, each spelling 2024-07-04 08:09:10 its own way, some with offsets of +14:00 or
     * -12:00.
     *
     * Assertions:
     *
     * Each source alone resolves to that wall-clock time, recorded with that source; offsets are dropped, never converted.
     *
     * Edge cases:
     *
     * An IPTC date with no time resolves to midnight, while a GPS date stamp with no time stamp resolves to nothing. An XMP date
     * with no time resolves to midnight too, recorded as a date alone, and `xmp:ModifyDate` as a modification time: neither is
     * the camera's clock.
     */
    val expected = LocalDateTime.of(2024, 7, 4, 8, 9, 10)
    val examples = List(
      CaptureDateSource.ExifDigitized -> inputs(("Exif SubIFD", "Date/Time Digitized", "2024:07:04 08:09:10")),
      CaptureDateSource.ExifFileChange -> inputs(("Exif IFD0", "Date/Time", "2024:07:04 08:09:10")),
      CaptureDateSource.IptcCreated -> inputs(("IPTC", "Date Created", "2024:07:04"), ("IPTC", "Time Created", "08:09:10+1400")),
      CaptureDateSource.IptcCreated -> inputs(
        ("IPTC", "Digital Date Created", "2024:07:04"),
        ("IPTC", "Digital Time Created", "08:09:10-1200")),
      CaptureDateSource.PngModified -> inputs(("PNG-tIME", "Last Modification Time", "2024:07:04 08:09:10")),
      CaptureDateSource.GpsTimestamp -> inputs(
        ("GPS", "GPS Date Stamp", "2024:07:04"),
        ("GPS", "GPS Time-Stamp", "08:09:10.123 UTC"))
    ) ++
      List("xmp:CreateDate", "photoshop:DateCreated", "exif:DateTimeOriginal").map {
        key => CaptureDateSource.XmpCreateDate -> inputs(("XMP", key, "2024-07-04T08:09:10-12:00"))
      } ++ List(CaptureDateSource.XmpModifyDate -> inputs(("XMP", "xmp:ModifyDate", "2024-07-04T08:09:10-12:00"))) ++ List(
        "PNG-tEXt",
        "PNG-iTXt",
        "PNG-zTXt").map {
        directory => CaptureDateSource.PngCreationTime -> inputs((directory, "Creation Time", "Thu, 4 Jul 2024 08:09:10 GMT"))
      }
    examples.foreach {
      case (source, data) =>
        CaptureDateResolver.resolve(data, ceiling) shouldBe Some(CaptureDate(expected, source))
    }
    CaptureDateResolver.resolve(inputs(("IPTC", "Date Created", "2024:07:04")), ceiling).map(_.at) shouldBe
      Some(LocalDateTime.of(2024, 7, 4, 0, 0))
    CaptureDateResolver.resolve(inputs(("GPS", "GPS Date Stamp", "2024:07:04")), ceiling) shouldBe None
    List("xmp:CreateDate", "photoshop:DateCreated", "exif:DateTimeOriginal").foreach {
      key =>
        CaptureDateResolver.resolve(inputs(("XMP", key, "2024-07-04")), ceiling) shouldBe
          Some(CaptureDate(LocalDateTime.of(2024, 7, 4, 0, 0), CaptureDateSource.XmpDateOnly))
    }
  }

  test("Only EXIF original and digitized dates use the camera's subsecond tag") {

    /**
     * Setup:
     *
     * EXIF original and digitized dates with their subsecond tags spelled as cameras spell them, and an original date with a
     * blank, non-numeric or missing subsecond.
     *
     * Assertions:
     *
     * The digits are the fraction of the second ("7" is .7, "05" is .05), truncated to the microsecond. Each date reads only its
     * own subsecond tag, and none refines the file change date.
     *
     * Edge cases:
     *
     * A blank, non-numeric or absent subsecond leaves the whole second; a fraction in the date string itself is dropped.
     */
    val second = LocalDateTime.of(2024, 7, 4, 8, 9, 10)
    def originalWith(subsec: String): CaptureDateInputs =
      inputs(("Exif SubIFD", "Date/Time Original", "2024:07:04 08:09:10"), ("Exif SubIFD", "Sub-Sec Time Original", subsec))

    List("250" -> 250_000_000, "7" -> 700_000_000, "05" -> 50_000_000, "25 " -> 250_000_000, "1234567891" -> 123_456_000)
      .foreach {
        case (subsec, nanos) =>
          withClue(s"'$subsec': ") {
            CaptureDateResolver.resolve(originalWith(subsec), ceiling) shouldBe
              Some(CaptureDate(second.withNano(nanos), CaptureDateSource.ExifOriginal))
          }
      }
    List("", "  ", "abc", "1.5").foreach {
      subsec => CaptureDateResolver.resolve(originalWith(subsec), ceiling).map(_.at) shouldBe Some(second)
    }
    CaptureDateResolver.resolve(original("2024:07:04 08:09:10.999"), ceiling).map(_.at) shouldBe Some(second)

    val digitized = inputs(
      ("Exif SubIFD", "Date/Time Digitized", "2024:07:04 08:09:10"),
      ("Exif SubIFD", "Sub-Sec Time Digitized", "40"),
      ("Exif SubIFD", "Sub-Sec Time Original", "250")
    )
    CaptureDateResolver.resolve(digitized, ceiling) shouldBe
      Some(CaptureDate(second.withNano(400_000_000), CaptureDateSource.ExifDigitized))

    val fileChange = inputs(("Exif IFD0", "Date/Time", "2024:07:04 08:09:10"), ("Exif SubIFD", "Sub-Sec Time", "250"))
    CaptureDateResolver.resolve(fileChange, ceiling) shouldBe Some(CaptureDate(second, CaptureDateSource.ExifFileChange))
  }

  test("XMP keeps fractions of a second to microsecond precision while EXIF reads them from the subsecond tag") {

    /**
     * Setup:
     *
     * `xmp:CreateDate` with a fraction of .25, with seven fractional digits and with none, and an EXIF original date with a
     * fraction of .999 and no subsecond tag.
     *
     * Assertions:
     *
     * The XMP rung keeps its fraction, truncated to the microsecond; the EXIF rung reads its fraction from the subsecond tag
     * alone, so the one in the date string is dropped.
     */
    val second = LocalDateTime.of(2024, 7, 4, 8, 9, 10)
    def xmp(raw: String): CaptureDateInputs = inputs(("XMP", "xmp:CreateDate", raw))

    CaptureDateResolver.resolve(xmp("2024-07-04T08:09:10.25-12:00"), ceiling) shouldBe
      Some(CaptureDate(second.withNano(250_000_000), CaptureDateSource.XmpCreateDate))
    CaptureDateResolver.resolve(xmp("2024-07-04T08:09:10.1234567"), ceiling).map(_.at) shouldBe
      Some(second.withNano(123_456_000))
    CaptureDateResolver.resolve(xmp("2024-07-04T08:09:10"), ceiling).map(_.at) shouldBe Some(second)
    CaptureDateResolver.resolve(original("2024:07:04 08:09:10.999"), ceiling).map(_.at) shouldBe Some(second)
  }

  test("Video dates use the phone's local creation date when present and fall back to the container's UTC creation time") {

    /**
     * Setup:
     *
     * The phone's local QuickTime creation date with a +02:00 offset, and the container's UTC creation time in the MP4 and
     * QuickTime directories, described with numeric offsets and with zone names.
     *
     * Assertions:
     *
     * The local date resolves to its own wall clock, and every description of the container's instant to the same UTC wall clock.
     * An EXIF original date outranks the phone's local date, which outranks the container's instant, which outranks GPS.
     *
     * Edge cases:
     *
     * The container epoch, 1904-01-01 UTC, is a sentinel that resolves to nothing, even described in a zone where it falls in
     * 1903.
     */
    val expected = LocalDateTime.of(2024, 7, 4, 8, 9, 10)
    val local = ("QuickTime Metadata", "Creation Date", "2024-07-04T08:09:10+0200")
    CaptureDateResolver.resolve(inputs(local), ceiling) shouldBe Some(
      CaptureDate(expected, CaptureDateSource.QuickTimeCreationDate))

    // metadata-extractor describes the container's UTC instant in the JVM's zone; the stored value is the UTC wall clock
    List(
      ("MP4 Video", "Thu Jul 04 04:09:10 -04:00 2024"),
      ("QuickTime Video", "Thu Jul 04 10:09:10 +02:00 2024"),
      ("MP4", "Thu Jul 04 04:09:10 EDT 2024"),
      ("QuickTime", "Thu Jul 04 17:09:10 JST 2024"),
      ("MP4", "Thu Jul 04 08:09:10 UTC 2024")
    ).foreach {
      case (directory, raw) =>
        withClue(s"$directory: $raw") {
          CaptureDateResolver.resolve(inputs((directory, "Creation Time", raw)), ceiling) shouldBe
            Some(CaptureDate(expected, CaptureDateSource.ContainerCreationTime))
        }
    }

    val container = ("MP4", "Creation Time", "Thu Jul 04 04:09:10 EDT 2024")
    CaptureDateResolver.resolve(inputs(local, container), ceiling).map(_.source) shouldBe Some(
      CaptureDateSource.QuickTimeCreationDate)
    val gps = List(("GPS", "GPS Date Stamp", "2024:07:05"), ("GPS", "GPS Time-Stamp", "01:00:00 UTC"))
    CaptureDateResolver.resolve(inputs(container :: gps*), ceiling).map(_.source) shouldBe Some(
      CaptureDateSource.ContainerCreationTime)
    CaptureDateResolver
      .resolve(inputs(("Exif SubIFD", "Date/Time Original", "2024:01:01 01:00:00"), local), ceiling)
      .map(_.source) shouldBe
      Some(CaptureDateSource.ExifOriginal)

    CaptureDateResolver.resolve(inputs(("MP4", "Creation Time", "Fri Jan 01 00:00:00 UTC 1904")), ceiling) shouldBe None
    CaptureDateResolver.resolve(inputs(("MP4 Video", "Creation Time", "Thu Dec 31 19:00:00 -05:00 1903")), ceiling) shouldBe None
  }

  test("The first plausible date source wins and diagnostics retain implausible dates") {

    /**
     * Setup:
     *
     * Metadata with a date in every metadata source, each on a different day of January 2024 but the three XMP ones (a time, a
     * date alone and a modification time) on the 4th; and a second set with an EXIF original at the 1970 epoch sentinel, an XMP
     * create date three days past the ceiling, and a plausible Photoshop date with no time.
     *
     * Assertions:
     *
     * The candidates come back in priority order, one for every source in the metadata, an XMP date alone and the XMP
     * modification time last, and dropping the sources one at a time from the top lets the next one win. Implausible values,
     * though ranked higher, stay among the candidates while resolution skips them for the first plausible one.
     */
    // The fields of each source, in its priority order
    val bySource = List(
      List(("Exif SubIFD", "Date/Time Original", "2024:01:01 01:00:00")),
      List(("Exif SubIFD", "Date/Time Digitized", "2024:01:02 01:00:00")),
      List(("Exif IFD0", "Date/Time", "2024:01:03 01:00:00")),
      List(("XMP", "xmp:CreateDate", "2024-01-04T01:00:00Z")),
      List(("IPTC", "Date Created", "2024:01:05")),
      List(("PNG-tEXt", "Creation Time", "2024:01:06")),
      List(("QuickTime Metadata", "Creation Date", "2024-01-07T01:00:00+0100")),
      List(("PNG-tIME", "Last Modification Time", "2024:01:08 01:00:00")),
      List(("MP4", "Creation Time", "Tue Jan 09 01:00:00 UTC 2024")),
      List(("GPS", "GPS Date Stamp", "2024:01:10"), ("GPS", "GPS Time-Stamp", "01:00:00 UTC")),
      List(("XMP", "photoshop:DateCreated", "2024-01-04")),
      List(("XMP", "xmp:ModifyDate", "2024-01-04T02:00:00Z"))
    )
    val expectedSources = CaptureDateSource.values.toList.diff(
      List(CaptureDateSource.FileName, CaptureDateSource.Shifted, CaptureDateSource.Manual, CaptureDateSource.ManualDateOnly))
    CaptureDateResolver.candidates(inputs(bySource.flatten*)).map(_.source) shouldBe expectedSources
    expectedSources.indices.foreach {
      n => CaptureDateResolver.resolve(inputs(bySource.drop(n).flatten*), ceiling).map(_.source) shouldBe Some(expectedSources(n))
    }
    val fallback = inputs(
      ("Exif SubIFD", "Date/Time Original", "1970:01:01 00:00:00"),
      ("XMP", "xmp:CreateDate", ceiling.plusDays(3).toString),
      ("XMP", "photoshop:DateCreated", "2024-07-04")
    )
    CaptureDateResolver.candidates(fallback).size shouldBe 3
    CaptureDateResolver.resolve(fallback, ceiling) shouldBe
      Some(CaptureDate(LocalDateTime.of(2024, 7, 4, 0, 0), CaptureDateSource.XmpDateOnly))
  }

  test("A capture time with a time of day takes priority over a date-only XMP value or XMP modification time") {

    /**
     * Setup:
     *
     * A date-only `photoshop:DateCreated` beside, in turn, a timed XMP `exif:DateTimeOriginal`, an IPTC date with its time, and a
     * file name that spells a time; then an `xmp:ModifyDate` beside the same file name, and the date-only and modification dates
     * together with nothing else.
     *
     * Assertions:
     *
     * The timed capture wins each time, however low its rung: midnight of a date alone, or the time an export saved the file,
     * would otherwise date the frame and hide the time it was taken. With nothing timed, the date alone wins over the
     * modification time, as a creation date names the day the photo was taken.
     */
    val dateAlone = ("XMP", "photoshop:DateCreated", "2024-07-04")
    val modified = ("XMP", "xmp:ModifyDate", "2024-07-09T10:00:00Z")
    val taken = LocalDateTime.of(2024, 7, 4, 8, 9, 10)
    def named(fileName: String, fields: (String, String, String)*): CaptureDateInputs =
      inputs(fields*).copy(fileName = fileName)

    CaptureDateResolver.resolve(inputs(dateAlone, ("XMP", "exif:DateTimeOriginal", "2024-07-04T08:09:10")), ceiling) shouldBe
      Some(CaptureDate(taken, CaptureDateSource.XmpCreateDate))
    CaptureDateResolver.resolve(
      inputs(dateAlone, ("IPTC", "Date Created", "2024:07:04"), ("IPTC", "Time Created", "08:09:10")),
      ceiling) shouldBe Some(CaptureDate(taken, CaptureDateSource.IptcCreated))
    CaptureDateResolver.resolve(named("IMG_20240704_080910.jpg", dateAlone), ceiling) shouldBe
      Some(CaptureDate(taken, CaptureDateSource.FileName))
    CaptureDateResolver.resolve(named("IMG_20240704_080910.jpg", modified), ceiling) shouldBe
      Some(CaptureDate(taken, CaptureDateSource.FileName))
    CaptureDateResolver.resolve(inputs(modified, dateAlone), ceiling) shouldBe
      Some(CaptureDate(LocalDateTime.of(2024, 7, 4, 0, 0), CaptureDateSource.XmpDateOnly))
  }

  test("Capture metadata preserves wall-clock time across offsets, precisions, and separators") {

    /**
     * Setup:
     *
     * One wall-clock time spelled the ways metadata spells it, plus spellings without seconds and dates without a time.
     *
     * Assertions:
     *
     * Each parses to its wall clock with the offset and the fraction dropped; missing seconds are zero, and a missing time of day
     * is midnight.
     */
    val expected = Some(LocalDateTime.of(2024, 7, 4, 8, 9, 10))
    List(
      "2024:07:04 08:09:10",
      " 2024:07:04   08:09:10.123456789+14:00 ",
      "2024-07-04T08:09:10-12:00",
      "2024-07-04 08:09:10Z",
      "2024:07:04 08:09:10+1400",
      "Thu, 4 Jul 2024 08:09:10 GMT"
    ).foreach(raw => WallClockParser.parse(raw) shouldBe expected)
    List("2024:07:04 08:09", "2024-07-04T08:09").foreach {
      raw => WallClockParser.parse(raw) shouldBe Some(LocalDateTime.of(2024, 7, 4, 8, 9))
    }
    List("2024:07:04", "2024-07-04").foreach(raw => WallClockParser.parse(raw) shouldBe Some(LocalDateTime.of(2024, 7, 4, 0, 0)))
  }

  test("Strict parsing rejects invalid calendar dates and zero metadata") {

    /**
     * Setup:
     *
     * An all-zero EXIF date, impossible dates and hours, an empty string and text that is not a date.
     *
     * Assertions:
     *
     * None of them parses.
     */
    List("0000:00:00 00:00:00", "2024:02:30", "2023-02-29", "2024:07:04 25:00:00", "", "not a date")
      .foreach(raw => WallClockParser.parse(raw) shouldBe None)
  }

  test("Resolution records provenance and does not invent a date") {

    /**
     * Setup:
     *
     * EXIF original dates around the plausibility limits (the earliest year, the 1970, 1904 and 1980 sentinels, some with a
     * subsecond, the future ceiling), and metadata with no date at all.
     *
     * Assertions:
     *
     * A plausible date resolves with its EXIF-original provenance, and nothing is resolved from missing metadata or from an
     * implausible date.
     *
     * Edge cases:
     *
     * The last second before 1826 is rejected; two days past the ceiling is tolerated but three are not. A sentinel is rejected
     * only at its exact second, whatever subsecond the camera adds to it.
     */
    CaptureDateResolver.resolve(original("1899:06:01 12:00:00"), ceiling) shouldBe
      Some(CaptureDate(LocalDateTime.of(1899, 6, 1, 12, 0), CaptureDateSource.ExifOriginal))
    CaptureDateResolver.resolve(CaptureDateInputs(ExtractedMetadata(), "image.jpg"), ceiling) shouldBe None
    List("1825:12:31 23:59:59", "1970:01:01 00:00:00", "1904:01:01 00:00:00", "1980:01:01 00:00:00", ceiling.plusDays(3).toString)
      .foreach(raw => CaptureDateResolver.resolve(original(raw), ceiling) shouldBe None)
    List("1970:01:01 00:00:00", "1980:01:01 00:00:00").foreach {
      raw =>
        val unsetClock =
          inputs(("Exif SubIFD", "Date/Time Original", raw), ("Exif SubIFD", "Sub-Sec Time Original", "250"))
        CaptureDateResolver.resolve(unsetClock, ceiling) shouldBe None
    }
    CaptureDateResolver.resolve(original(ceiling.plusDays(2).toString), ceiling).map(_.at) shouldBe Some(ceiling.plusDays(2))
    CaptureDateResolver.resolve(original("1970:01:01 00:00:01"), ceiling).isDefined shouldBe true
  }

  test("Capture source JSON uses stable database values and rejects unknown names") {

    /**
     * Setup:
     *
     * Every capture-date source, and an unknown name.
     *
     * Assertions:
     *
     * Each source is written to JSON as its database value and read back both from the JSON and from that value, and the unknown
     * name is rejected on both paths.
     */
    CaptureDateSource.values.foreach {
      source =>
        JsonCodec.write(source) shouldBe s"\"${source.dbValue}\""
        JsonCodec.read[CaptureDateSource](JsonCodec.write(source)) shouldBe source
        CaptureDateSource.fromDbValue(source.dbValue) shouldBe Some(source)
    }
    CaptureDateSource.fromDbValue("future_source") shouldBe None
    intercept[Exception](JsonCodec.read[CaptureDateSource]("\"future_source\""))
  }

  private def named(name: String): CaptureDateInputs = CaptureDateInputs(ExtractedMetadata(), name)

  test("Supported filename dates are the last fallback and have no fractional seconds") {

    /**
     * Setup:
     *
     * File names with no metadata spelling 2024-07-04 08:09:10 in every supported shape: compact camera timestamps under their
     * prefixes and duplicate suffixes, dashed timestamps (screenshots and messenger exports, 12-hour clocks after a plain or a
     * narrow no-break space), Apple export names, and Facebook's epoch names in milliseconds and in seconds.
     *
     * Assertions:
     *
     * Each name resolves to that time, to the whole second, with the filename as its source. With metadata present, a plausible
     * EXIF date wins over a name of every shape, while an implausible one falls through to the name.
     *
     * Edge cases:
     *
     * The Pixel milliseconds are dropped, not read as a fraction.
     */
    val expected = Some(CaptureDate(LocalDateTime.of(2024, 7, 4, 8, 9, 10), CaptureDateSource.FileName))
    val names = List(
      "IMG_20240704_080910.jpg",
      "VID20240704_080910.mp4",
      "PXL_20240704_080910.123.MP.jpg",
      "PXL_20240704_080910123.jpg",
      "PXL_20240704_080910123~2.jpg",
      "IMG_20240704_080910(1).jpg",
      "MVIMG_20240704_080910.jpg",
      "Screenshot 20240704 080910.png",
      "Screenshot_20240704-080910.png",
      "signal-20240704-080910.png",
      "photo_20240704_080910.jpg",
      "20240704T080910.png",
      "2024-07-04 08.09.10.png",
      "2024-07-04_08-09-10.png",
      "Screenshot 2024-07-04 at 08.09.10.png",
      "Screen Shot 2024-07-04 at 8.09.10 AM.png",
      "Screenshot 2024-07-04 at 8.09.10\u202FAM.png",
      "Screenshot_2024-07-04-08-09-10.png",
      "photo_2024-07-04_08-09-10.jpg",
      "WhatsApp Image 2024-07-04 at 08.09.10.jpeg",
      "Image 2024-07-04 at 08.09.10.jpeg",
      "Photo Jul 4 2024, 8 09 10 AM.jpg",
      "Image JUL 04 2024, 8 09 10 am.jpg",
      "Video Jul 4 2024, 8 09 10 AM.mov",
      "Photo Jul 4 2024, 8 09 10\u202FAM.jpg",
      "FB_IMG_1720080550123.jpg",
      "FB_IMG_1720080550.jpg"
    )
    names.foreach {
      name =>
        withClue(s"'$name': ") {
          val resolved = CaptureDateResolver.resolve(named(name), ceiling)
          resolved shouldBe expected
          resolved.map(_.at.getNano) shouldBe Some(0)
          CaptureDateResolver.resolve(original("2020:01:01 12:00:00").copy(fileName = name), ceiling).map(_.source) shouldBe
            Some(CaptureDateSource.ExifOriginal)
        }
    }
    CaptureDateResolver.resolve(original("1970:01:01 00:00:00").copy(fileName = names.head), ceiling) shouldBe expected
  }

  test("Filenames accept only hours 1 to 12 with AM or PM and treat 12 AM as midnight and 12 PM as noon") {

    /**
     * Setup:
     *
     * Apple export names on 2023-12-24 at 12 AM, 12 PM, 1 PM and 2:55:06 PM, macOS screenshots at 12 AM and 1 PM, and the same
     * shapes with a 13-hour PM and a 0-hour AM.
     *
     * Assertions:
     *
     * 12 AM is 00:00:00, 12 PM is 12:00:00 and 1 PM is 13:00:00, in both shapes; an hour outside 1 to 12 resolves to nothing.
     */
    val day = LocalDateTime.of(2023, 12, 24, 0, 0)
    List(
      "Photo Dec 24 2023, 12 00 00 AM.jpg" -> day,
      "Photo Dec 24 2023, 12 00 00 PM.jpg" -> day.withHour(12),
      "Photo Dec 24 2023, 1 00 00 PM.jpg" -> day.withHour(13),
      "Photo Dec 24 2023, 2 55 06 PM.jpg" -> day.withHour(14).withMinute(55).withSecond(6),
      "Screen Shot 2023-12-24 at 12.00.00 AM.png" -> day,
      "Screen Shot 2023-12-24 at 1.00.00 PM.png" -> day.withHour(13)
    ).foreach {
      case (name, at) =>
        withClue(s"'$name': ") {
          CaptureDateResolver.resolve(named(name), ceiling) shouldBe Some(CaptureDate(at, CaptureDateSource.FileName))
        }
    }
    List(
      "Photo Dec 24 2023, 13 00 00 PM.jpg",
      "Photo Dec 24 2023, 0 00 00 AM.jpg",
      "Screen Shot 2023-12-24 at 13.00.00 PM.png",
      "Screen Shot 2023-12-24 at 0.00.00 AM.png"
    ).foreach(name => withClue(s"'$name': ")(CaptureDateResolver.resolve(named(name), ceiling) shouldBe None))
  }

  test("An epoch in a filename resolves to UTC regardless of the JVM's time zone") {

    /**
     * Setup:
     *
     * Facebook's epoch names for 2023-12-24 14:55:06 UTC, in milliseconds and in seconds, resolved with the JVM's zone at UTC+14
     * and then at UTC-11.
     *
     * Assertions:
     *
     * Both resolve to 14:55:06 under either zone, to the whole second.
     *
     * Edge cases:
     *
     * Milliseconds that round up to the next second are truncated, not rounded.
     */
    val expected = Some(CaptureDate(LocalDateTime.of(2023, 12, 24, 14, 55, 6), CaptureDateSource.FileName))
    val names = List("FB_IMG_1703429706123.jpg", "FB_IMG_1703429706999.jpg", "FB_IMG_1703429706.jpg")
    List("Pacific/Kiritimati", "Pacific/Pago_Pago").foreach {
      id =>
        withJvmTimeZone(id) {
          names.foreach(name => withClue(s"$id, '$name': ")(CaptureDateResolver.resolve(named(name), ceiling) shouldBe expected))
        }
    }
  }

  test("Filename date parsing rejects incidental digit runs, malformed dates, sentinels, and future dates") {

    /**
     * Setup:
     *
     * File names whose digits are not a capture time: unknown prefixes, missing separators, extra digits, impossible dates, the
     * 1970 epoch, a future date, and names that spell a date with no time.
     *
     * Assertions:
     *
     * None of them resolves to a capture time.
     */
    List(
      "order20240704_080910.jpg",
      "20240704080910.jpg",
      "20240704.jpg",
      "12345678.png",
      "IMG_20240704_08091099.jpg",
      "IMG_20240704_080910123.jpg",
      "PXL_20240704_08091012.jpg",
      "PXL_20240704_0809101234.jpg",
      "IMG_20240230_010203.jpg",
      "Photo Feb 30 2023, 1 00 00 PM.jpg",
      "IMG_19700101_000000.jpg",
      "FB_IMG_0000000000.jpg",
      "FB_IMG_0.jpg",
      "FB_IMG_17034297061.jpg",
      "IMG_20990101_000000.jpg",
      "IMG-20240704-WA0001.jpg",
      "Photo Dec 24 2023.jpg"
    )
      .foreach(name => withClue(s"'$name': ")(CaptureDateResolver.resolve(named(name), ceiling) shouldBe None))
  }
}
