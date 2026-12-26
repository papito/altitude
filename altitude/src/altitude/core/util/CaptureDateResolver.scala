package altitude.core.util

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit
import java.util.Locale

import scala.util.Try
import scala.util.matching.Regex

import altitude.core.models.CaptureDateSource
import altitude.core.models.ExtractedMetadata

case class CaptureDate(at: LocalDateTime, source: CaptureDateSource)

case class CaptureDateInputs(extractedMetadata: ExtractedMetadata, fileName: String)

object CaptureDateResolver:
  val EarliestPlausible: LocalDateTime = LocalDateTime.of(1826, 1, 1, 0, 0)

  val FutureTolerance: Duration = Duration.ofDays(2)
  val Sentinels: Set[LocalDateTime] = Set(1970, 1904, 1980).map(LocalDateTime.of(_, 1, 1, 0, 0))

  def resolve(inputs: CaptureDateInputs, notLaterThan: LocalDateTime): Option[CaptureDate] =
    candidates(inputs).find {
      candidate =>
        !candidate.at.isBefore(EarliestPlausible) && !candidate.at.isAfter(notLaterThan.plus(FutureTolerance)) &&
        // A camera can add a subsecond to the date of an unset clock.
        !Sentinels.contains(candidate.at.withNano(0))
    }

  private[core] def candidates(inputs: CaptureDateInputs): List[CaptureDate] =
    import CaptureDateSource.*
    def field(directory: String, key: String): Option[String] = inputs.extractedMetadata.getFieldValues(directory).get(key)
    def parsed(raw: Option[String], source: CaptureDateSource, keepFraction: Boolean = false): List[CaptureDate] =
      raw.flatMap(WallClockParser.parse(_, keepFraction)).map(CaptureDate(_, source)).toList
    def tag(directory: String, key: String, source: CaptureDateSource): List[CaptureDate] = parsed(field(directory, key), source)
    def iptc(date: String, time: String): List[CaptureDate] =
      parsed(field("IPTC", date).map(d => d + field("IPTC", time).map(" " + _).getOrElse("")), IptcCreated)

    def exif(key: String, subSecondKey: String, source: CaptureDateSource): List[CaptureDate] =
      val fraction = field("Exif SubIFD", subSecondKey).flatMap(WallClockParser.parseSubSecond)
      tag("Exif SubIFD", key, source).map(
        candidate => fraction.fold(candidate)(nanos => candidate.copy(at = candidate.at.withNano(nanos))))

    val (timedXmp, xmpDatesAlone) = List("xmp:CreateDate", "photoshop:DateCreated", "exif:DateTimeOriginal")
      .flatMap(xmpCreation(field))
      .partition(_.source == XmpCreateDate)

    exif("Date/Time Original", "Sub-Sec Time Original", ExifOriginal) ++
      exif("Date/Time Digitized", "Sub-Sec Time Digitized", ExifDigitized) ++
      tag("Exif IFD0", "Date/Time", ExifFileChange) ++
      timedXmp ++
      iptc("Date Created", "Time Created") ++ iptc("Digital Date Created", "Digital Time Created") ++
      List("PNG-tEXt", "PNG-iTXt", "PNG-zTXt").flatMap(tag(_, "Creation Time", PngCreationTime)) ++
      tag("QuickTime Metadata", "Creation Date", QuickTimeCreationDate) ++
      tag("PNG-tIME", "Last Modification Time", PngModified) ++
      containerCreationTime(field) ++
      parsed(
        for
          date <- field("GPS", "GPS Date Stamp")
          time <- field("GPS", "GPS Time-Stamp")
        yield s"$date ${time.trim.stripSuffix(" UTC")}",
        GpsTimestamp) ++ filenameCandidates(inputs.fileName) ++
      xmpDatesAlone ++ parsed(field("XMP", "xmp:ModifyDate"), XmpModifyDate, keepFraction = true)

  private def xmpCreation(field: (String, String) => Option[String])(key: String): List[CaptureDate] =
    field("XMP", key).toList.flatMap {
      raw =>
        WallClockParser.parseTimed(raw, keepFraction = true).map {
          (at, timed) => CaptureDate(at, if timed then CaptureDateSource.XmpCreateDate else CaptureDateSource.XmpDateOnly)
        }
    }

  private def containerCreationTime(field: (String, String) => Option[String]): List[CaptureDate] =
    List("MP4 Video", "QuickTime Video", "MP4", "QuickTime").flatMap {
      directory =>
        field(directory, "Creation Time")
          .flatMap(WallClockParser.parseUtcInstant)
          .map(CaptureDate(_, CaptureDateSource.ContainerCreationTime))
    }

  private case class NameShape(pattern: Regex, wallClock: Regex.Match => Option[String])

  private val CompactTimestamp = """(\d{4})(\d{2})(\d{2})[_T -](\d{2})(\d{2})(\d{2})"""
  private val Boundary = """(?=$|[._ ~(-])"""
  private val Months = List("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

  // Since Ventura, macOS puts a narrow no-break space (U+202F) before AM or PM in screenshot names.
  private val Meridiem = """[ \u202F](AM|PM)"""

  private def iso(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): String =
    f"$year%04d-$month%02d-$day%02dT$hour%02d:$minute%02d:$second%02d"

  private def hourOfDay(hour: Int, meridiem: Option[String]): Option[Int] =
    meridiem match
      case None => Some(hour)
      case Some(_) if hour < 1 || hour > 12 => None
      case Some(m) => Some(hour % 12 + (if m.equalsIgnoreCase("PM") then 12 else 0))

  private def compactWallClock(m: Regex.Match): Option[String] =
    Some(iso(m.group(1).toInt, m.group(2).toInt, m.group(3).toInt, m.group(4).toInt, m.group(5).toInt, m.group(6).toInt))

  private val nameShapes: List[NameShape] = List(
    NameShape(s"""(?i)^(?:(?:IMG|VID|MVIMG|Screenshot|signal|photo)[_ -]?)?$CompactTimestamp$Boundary""".r, compactWallClock),
    NameShape(s"""(?i)^PXL[_ -]?$CompactTimestamp(?:\\d{3})?$Boundary""".r, compactWallClock),
    NameShape(
      s"""(?i)^(?:(?:Screenshot|Screen Shot|WhatsApp Image|photo|Image)[_ -]?)?(\\d{4})-(\\d{2})-(\\d{2})(?: at |[ _T-])(\\d{1,2})[-.:](\\d{2})[-.:](\\d{2})(?:$Meridiem)?$Boundary""".r,
      m =>
        hourOfDay(m.group(4).toInt, Option(m.group(7))).map(
          hour => iso(m.group(1).toInt, m.group(2).toInt, m.group(3).toInt, hour, m.group(5).toInt, m.group(6).toInt))
    ),
    NameShape(
      s"""(?i)^(?:Photo|Image|Video) (${Months.mkString("|")}) (\\d{1,2}) (\\d{4}), (\\d{1,2}) (\\d{2}) (\\d{2})$Meridiem$Boundary""".r,
      m =>
        hourOfDay(m.group(4).toInt, Some(m.group(7))).map(
          hour =>
            iso(
              m.group(3).toInt,
              Months.indexOf(m.group(1).toLowerCase(Locale.ENGLISH)) + 1,
              m.group(2).toInt,
              hour,
              m.group(5).toInt,
              m.group(6).toInt))
    ),
    NameShape(
      s"""^FB_IMG_(\\d{13}|\\d{10})$Boundary""".r,
      m =>
        val digits = m.group(1)
        val seconds = if digits.length == 13 then digits.toLong / 1000 else digits.toLong
        val at = LocalDateTime.ofEpochSecond(seconds, 0, ZoneOffset.UTC)
        Some(iso(at.getYear, at.getMonthValue, at.getDayOfMonth, at.getHour, at.getMinute, at.getSecond))
    )
  )

  private def filenameCandidates(fileName: String): List[CaptureDate] =
    nameShapes.flatMap {
      shape =>
        shape.pattern
          .findFirstMatchIn(fileName)
          .flatMap(shape.wallClock)
          .flatMap(WallClockParser.parse(_))
          .map(CaptureDate(_, CaptureDateSource.FileName))
    }

private[core] object WallClockParser:
  private def dateBuilder(separator: Char): DateTimeFormatterBuilder =
    new DateTimeFormatterBuilder()
      .parseCaseInsensitive()
      .appendValue(ChronoField.YEAR, 4)
      .appendLiteral(separator)
      .appendValue(ChronoField.MONTH_OF_YEAR, 2)
      .appendLiteral(separator)
      .appendValue(ChronoField.DAY_OF_MONTH, 2)

  private def strict(builder: DateTimeFormatterBuilder): DateTimeFormatter =
    builder.toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)

  private val formats: List[DateTimeFormatter] =
    (for
      (dateSeparator, timeSeparator) <- List((':', ' '), ('-', 'T'), ('-', ' '))
      offset <- List("+HH:MM", "+HHMM")
    yield strict(
      dateBuilder(dateSeparator)
        .appendLiteral(timeSeparator)
        .appendPattern("HH:mm[:ss]")
        .optionalStart()
        .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
        .optionalEnd()
        .optionalStart()
        .appendOffset(offset, "Z")
        .optionalEnd())) ++
      List(
        strict(dateBuilder(':')),
        strict(dateBuilder('-')),
        DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)
      )

  // metadata-extractor writes some dates in the JVM's default locale, with an offset, and others always in English, with a
  // zone name.
  private val instantWithOffset: List[DateTimeFormatter] =
    List(Locale.getDefault(Locale.Category.FORMAT), Locale.ENGLISH).distinct.map {
      locale => DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss xxx yyyy", locale)
    }
  private val instantWithZoneName: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss zzz yyyy", Locale.ENGLISH)

  def parseUtcInstant(raw: String): Option[LocalDateTime] =
    Option(raw).flatMap {
      value =>
        val trimmed = value.trim.replaceAll("\\s+", " ")
        (instantWithOffset :+ instantWithZoneName).iterator
          .flatMap(formatter => Try(ZonedDateTime.parse(trimmed, formatter)).toOption)
          .map(_.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime.truncatedTo(ChronoUnit.SECONDS))
          .nextOption()
    }

  def parseSubSecond(raw: String): Option[Int] =
    Option(raw).map(_.trim).filter(digits => digits.nonEmpty && digits.forall(_.isDigit)).map {
      // A PostgreSQL TIMESTAMP keeps only microseconds, so finer digits would differ from what SQLite stores.
      digits => digits.take(6).padTo(6, '0').toInt * 1000
    }

  def parse(raw: String, keepFraction: Boolean = false): Option[LocalDateTime] = parseTimed(raw, keepFraction).map(_._1)

  def parseTimed(raw: String, keepFraction: Boolean = false): Option[(LocalDateTime, Boolean)] =
    Option(raw).flatMap {
      value =>
        val trimmed = value.trim.replaceAll("\\s+", " ")
        formats.iterator
          .flatMap {
            formatter =>
              Try {
                val parsed = formatter.parse(trimmed)
                val timed = parsed.isSupported(ChronoField.HOUR_OF_DAY)
                val local = if timed then LocalDateTime.from(parsed) else LocalDate.from(parsed).atStartOfDay()
                // A PostgreSQL TIMESTAMP keeps only microseconds, so finer digits would differ from what SQLite stores.
                (local.truncatedTo(if keepFraction then ChronoUnit.MICROS else ChronoUnit.SECONDS), timed)
              }.toOption
          }
          .nextOption()
    }
