package altitude.core.util

import com.ibm.icu.lang.UCharacter
import com.ibm.icu.lang.UProperty
import com.ibm.icu.text.BreakIterator
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

import scala.util.Try

import altitude.core.Const
import altitude.core.models.CaptureDateSource

object Util:

  // PostgreSQL keeps microseconds: a finer stamp would not equal the one read back
  def utcNow: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)

  def inBrief(ids: Iterable[String]): String = ids.headOption.fold("none")(one => s"${ids.size} ([$one] among them)")

  def instantOf(utc: LocalDateTime): Instant = utc.toInstant(ZoneOffset.UTC)

  def utcClockOf(instant: Instant): LocalDateTime = LocalDateTime.ofInstant(instant, ZoneOffset.UTC)

  def inServerZone(utc: LocalDateTime): LocalDateTime = instantOf(utc).atZone(ZoneId.systemDefault).toLocalDateTime

  def localDateTimeToString(dt: Option[LocalDateTime]): String =
    if dt.isDefined then
      val formatter = DateTimeFormatter.ISO_DATE_TIME
      dt.get.format(formatter)
    else ""

  def stringToLocalDateTime(str: String): Option[LocalDateTime] =
    if str.isEmpty then None
    else
      val formatter = DateTimeFormatter.ISO_DATE_TIME
      Some(LocalDateTime.parse(str, formatter))

  private val outputFormatter = DateTimeFormatter.ofPattern("MMM d yyyy, h:mma", Locale.ENGLISH)

  def humanReadableDateTime(dateTime: Option[LocalDateTime]): String =
    if dateTime.isEmpty then return "N/A"
    dateTime.get.format(outputFormatter)

  private val outputDateFormatter = DateTimeFormatter.ofPattern("MMM d yyyy", Locale.ENGLISH)

  def humanReadableDateTaken(at: LocalDateTime, source: Option[CaptureDateSource]): String =
    at.format(if source.forall(_.hasTime) then outputFormatter else outputDateFormatter)

  private val utcDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ENGLISH).withZone(ZoneOffset.UTC)
  private val utcDateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC)

  def utcText(instant: Instant, withTime: Boolean): String =
    (if withTime then utcDateTimeFormatter else utcDateFormatter).format(instant)

  // The default resolver reads 24:00 as 00:00
  private val hourAndMinute = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT)

  def parseHourAndMinute(text: String): Option[LocalTime] = Try(LocalTime.parse(text, hourAndMinute)).toOption

  def minutesText(minutes: Int): String =
    val (hours, rest) = (minutes / 60, minutes % 60)
    if hours == 0 then s"$rest min"
    else if rest == 0 then s"$hours h"
    else s"$hours h $rest min"

  private val dateFormatter = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH)

  def humanReadableDate(date: LocalDate): String = date.format(dateFormatter)

  private val shortDateFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

  def humanReadableShortDate(date: LocalDate): String = date.format(shortDateFormatter)

  def count(n: Long): String = String.format(Locale.ROOT, "%,d", n)

  def counted(n: Long, one: String): String = counted(n, one, s"${one}s")

  def counted(n: Long, one: String, several: String): String = if n == 1 then s"1 $one" else s"${count(n)} $several"

  private val dayAndMonthFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

  def humanReadableDayAndMonth(date: LocalDate): String = date.format(dayAndMonthFormatter)

  private val timeFormatter = DateTimeFormatter.ofPattern("h:mm:ss a", Locale.ENGLISH)

  def humanReadableDayAndTime(dateTime: LocalDateTime): String =
    s"${humanReadableDate(dateTime.toLocalDate)}, ${dateTime.format(timeFormatter)}"

  def humanReadableItemCount(count: Int): String = if count == 1 then "(1 item)" else s"($count items)"

  def humanReadableDuration(durationMs: Long): String =
    val totalSeconds = Math.round(Math.max(0L, durationMs) / 1000.0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    if hours > 0 then f"$hours:$minutes%02d:$seconds%02d" else f"$minutes:$seconds%02d"

  def humanReadableByteCount(bytes: Long): String =
    if bytes <= 0 then return "0 B"

    val unit = 1024
    if bytes < unit then s"$bytes B"
    else
      val exp = (Math.log(bytes.toDouble) / Math.log(unit)).toInt
      val pre = ("KMGTPE").charAt(exp - 1)
      f"${bytes / Math.pow(unit, exp)}%.1f ${pre}B"

  // Both are part of spelling: emoji sequences need the joiner, and words in Persian and Indic scripts the non-joiner
  private val ZERO_WIDTH_NON_JOINER = 0x200c
  private val ZERO_WIDTH_JOINER = 0x200d

  def isControlCharacter(codePoint: Int): Boolean =
    val kind = Character.getType(codePoint)
    Character.isISOControl(codePoint) || kind == Character.SURROGATE ||
    (kind == Character.FORMAT && codePoint != ZERO_WIDTH_NON_JOINER && codePoint != ZERO_WIDTH_JOINER)

  def holdsControlCharacter(text: String): Boolean = text.codePoints.anyMatch(isControlCharacter)

  def isLineSeparator(codePoint: Int): Boolean =
    val kind = Character.getType(codePoint)
    kind == Character.LINE_SEPARATOR || kind == Character.PARAGRAPH_SEPARATOR

  // Characters that look blank although Unicode does not count them as spaces
  private val INVISIBLE_BLANKS = "\u200b\u2060\ufeff\u2800\u3164\uffa0"

  private def isBlank(codePoint: Int): Boolean =
    Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || Character.isISOControl(codePoint) ||
      INVISIBLE_BLANKS.indexOf(codePoint) >= 0

  def withoutBlanksAround(text: String): String =
    def isVisible(codePoint: Int) =
      !isBlank(codePoint) && !UCharacter.hasBinaryProperty(codePoint, UProperty.DEFAULT_IGNORABLE_CODE_POINT)

    if text.codePoints.noneMatch(isVisible) then ""
    else text.substring(text.indexWhere(!isBlank(_)), text.lastIndexWhere(!isBlank(_)) + 1)

  def splitBeforeTail(text: String, tailLength: Int): (String, String) =
    val characters = BreakIterator.getCharacterInstance(Locale.ROOT)
    characters.setText(text)
    characters.last()
    text.splitAt(characters.next(-tailLength).max(0))

  def withControlCharactersReplaced(text: String): String =
    text.codePoints
      .map(codePoint => if isControlCharacter(codePoint) then 0xfffd else codePoint)
      .collect(() => java.lang.StringBuilder(), _.appendCodePoint(_), _.append(_))
      .toString

  def printable(text: String, maxLength: Int): String =
    val escaped = StringBuilder()
    text.codePoints.forEach {
      codePoint =>
        if isControlCharacter(codePoint) || isLineSeparator(codePoint) then
          Character.toChars(codePoint).foreach(c => escaped ++= f"\\u${c.toInt}%04x")
        else escaped ++= String(Character.toChars(codePoint))
    }
    escaped.take(maxLength).toString

  def printable(failure: Throwable): String = printable(failure.toString, Const.ScannedDirectory.MAX_PATH_BYTES)

  def shortened(text: String, maxCharacters: Int): String =
    if text.codePointCount(0, text.length) <= maxCharacters then text
    else text.substring(0, text.offsetByCodePoints(0, maxCharacters)) + "…"

  def randomStr(size: Int = 10): String = scala.util.Random.alphanumeric.take(size).mkString
