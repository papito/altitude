package altitude.core.util

import com.ibm.icu.lang.UCharacter
import com.ibm.icu.lang.UProperty
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

import altitude.core.Const

object Util:

  /**
   * The current moment in UTC to the microsecond, the precision PostgreSQL keeps, so a stamp bound on either engine is the moment
   * a later read gives back
   */
  def utcNow: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS)

  /**
   * A set of IDs as a log line names it: how many and one of them, never the whole set, which a Trash emptied of tens of
   * thousands of assets would make a line of megabytes, built even with the level off
   */
  def inBrief(ids: Iterable[String]): String = ids.headOption.fold("none")(one => s"${ids.size} ([$one] among them)")

  /** The instant a model's `LocalDateTime` of an instant column stands for: its UTC wall clock, on both engines */
  def instantOf(utc: LocalDateTime): Instant = utc.toInstant(ZoneOffset.UTC)

  /** The instant as a model holds one, which [[instantOf]] reads back */
  def utcClockOf(instant: Instant): LocalDateTime = LocalDateTime.ofInstant(instant, ZoneOffset.UTC)

  /**
   * A model's instant as the server zone's wall clock: the zone a Date Imported range cuts its days in
   * (`SearchQueries.importedFilter`), so an import time is shown on the day a search by its date finds it. Every other moment a
   * page shows is a `<time>` in the viewer's zone (`includes/local_time`).
   */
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

  private val utcDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ENGLISH).withZone(ZoneOffset.UTC)
  private val utcDateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC)

  /**
   * A moment in UTC, "2026-11-11" or "2026-11-11 22:12 UTC": a `<time>` element's text until local-time.js shows it in the
   * viewer's zone, and without script
   */
  def utcText(instant: Instant, withTime: Boolean): String =
    (if withTime then utcDateTimeFormatter else utcDateFormatter).format(instant)

  /** A number of minutes as "10 min", "2 h" or "1 h 30 min" */
  def minutesText(minutes: Int): String =
    val (hours, rest) = (minutes / 60, minutes % 60)
    if hours == 0 then s"$rest min"
    else if rest == 0 then s"$hours h"
    else s"$hours h $rest min"

  private val dateFormatter = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH)

  /** A calendar day as "Sunday, September 6, 2026"; no zone is involved */
  def humanReadableDate(date: LocalDate): String = date.format(dateFormatter)

  private val shortDateFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

  /** A calendar day as "12 Mar 2026"; no zone is involved */
  def humanReadableShortDate(date: LocalDate): String = date.format(shortDateFormatter)

  /** A count with its thousands grouped, "1,234", in `Locale.ROOT`: the server's locale never changes what a page shows */
  def count(n: Long): String = String.format(Locale.ROOT, "%,d", n)

  /** A count with what it counts, "1 asset", "1,234 assets": the noun with an "s" for any count but one */
  def counted(n: Long, one: String): String = counted(n, one, s"${one}s")

  /** The same with its own plural, which may go on with the verb: "1 named person is", "3 named people are" */
  def counted(n: Long, one: String, several: String): String = if n == 1 then s"1 $one" else s"${count(n)} $several"

  private val dayAndMonthFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

  /** A calendar day without its year, "12 Mar" */
  def humanReadableDayAndMonth(date: LocalDate): String = date.format(dayAndMonthFormatter)

  private val timeFormatter = DateTimeFormatter.ofPattern("h:mm:ss a", Locale.ENGLISH)

  /**
   * A moment as "Sunday, September 6, 2026, 10:00:05 AM": the seconds tell apart bursts within one minute. The camera's wall
   * clock, so no zone is involved.
   */
  def humanReadableDayAndTime(dateTime: LocalDateTime): String =
    s"${humanReadableDate(dateTime.toLocalDate)}, ${dateTime.format(timeFormatter)}"

  /** A date group's count as "(3 items)". `itemCountText` in js/search-results/date-groups.js builds the same text. */
  def humanReadableItemCount(count: Int): String = if count == 1 then "(1 item)" else s"($count items)"

  /** A Video's length as "m:ss", or "h:mm:ss" from an hour, rounded to the second */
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

  private val ZERO_WIDTH_NON_JOINER = 0x200c
  private val ZERO_WIDTH_JOINER = 0x200d

  /**
   * ISO controls, unpaired surrogates and invisible format characters (Unicode `Cf`: zero-width space, bidi overrides and
   * isolates, BOM, soft hyphen), which would let two look-alike names differ, reorder the text around a name, or, a NUL, fail
   * PostgreSQL's text. The two join controls are spelling and stay allowed: ZWJ joins emoji sequences, ZWNJ is part of words in
   * Persian and the Indic scripts.
   */
  def isControlCharacter(codePoint: Int): Boolean =
    val kind = Character.getType(codePoint)
    Character.isISOControl(codePoint) || kind == Character.SURROGATE ||
    (kind == Character.FORMAT && codePoint != ZERO_WIDTH_NON_JOINER && codePoint != ZERO_WIDTH_JOINER)

  def holdsControlCharacter(text: String): Boolean = text.codePoints.anyMatch(isControlCharacter)

  /** U+2028 and U+2029, which end a line although they are not control characters */
  def isLineSeparator(codePoint: Int): Boolean =
    val kind = Character.getType(codePoint)
    kind == Character.LINE_SEPARATOR || kind == Character.PARAGRAPH_SEPARATOR

  /**
   * Characters that show as nothing or as a space, although Unicode does not count them as spaces: the zero-width space, the word
   * joiner, the BOM, the blank Braille cell and the two Hangul fillers. The other invisible characters can carry meaning at the
   * end of a text: a joiner shapes the letter before it, a variation selector styles an emoji, and a direction mark places the
   * punctuation.
   */
  private val INVISIBLE_BLANKS = "\u200b\u2060\ufeff\u2800\u3164\uffa0"

  private def isBlank(codePoint: Int): Boolean =
    Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || Character.isISOControl(codePoint) ||
      INVISIBLE_BLANKS.indexOf(codePoint) >= 0

  /**
   * The text without the spaces of any script, the control characters and the [[INVISIBLE_BLANKS]] around it. Those inside it
   * stay. Empty where nothing in the text is visible.
   */
  def withoutBlanksAround(text: String): String =
    def isVisible(codePoint: Int) =
      !isBlank(codePoint) && !UCharacter.hasBinaryProperty(codePoint, UProperty.DEFAULT_IGNORABLE_CODE_POINT)

    if text.codePoints.noneMatch(isVisible) then ""
    else text.substring(text.indexWhere(!isBlank(_)), text.lastIndexWhere(!isBlank(_)) + 1)

  /** A name as received, shown with each control character ([[isControlCharacter]]) replaced by U+FFFD */
  def withControlCharactersReplaced(text: String): String =
    text.codePoints
      .map(codePoint => if isControlCharacter(codePoint) then 0xfffd else codePoint)
      .collect(() => java.lang.StringBuilder(), _.appendCodePoint(_), _.append(_))
      .toString

  /**
   * Client-typed text made safe for a log line, an audit record or a record shown as text: each control character
   * ([[isControlCharacter]]) and the line and paragraph separators escaped as `\uXXXX`, so a CR, LF, U+2028 or U+2029 cannot
   * start a line, a bidi override cannot reorder what follows, and a NUL cannot reach PostgreSQL, which refuses it; cut to
   * `maxLength` characters
   */
  def printable(text: String, maxLength: Int): String =
    val escaped = StringBuilder()
    text.codePoints.forEach {
      codePoint =>
        if isControlCharacter(codePoint) || isLineSeparator(codePoint) then
          Character.toChars(codePoint).foreach(c => escaped ++= f"\\u${c.toInt}%04x")
        else escaped ++= String(Character.toChars(codePoint))
    }
    escaped.take(maxLength).toString

  /** A failure as a log line has it: its message may name a file as the disk does */
  def printable(failure: Throwable): String = printable(failure.toString, Const.ScannedDirectory.MAX_PATH_BYTES)

  def randomStr(size: Int = 10): String = scala.util.Random.alphanumeric.take(size).mkString
