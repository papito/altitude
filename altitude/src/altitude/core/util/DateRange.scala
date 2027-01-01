package altitude.core.util

import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField

import scala.util.Try

case class DateRange(from: Option[LocalDate], to: Option[LocalDate]):

  if from.isEmpty && to.isEmpty then throw IllegalArgumentException("A date range needs a first or a last day")
  if from.zip(to).exists((first, last) => first.isAfter(last)) then
    throw IllegalArgumentException("A date range's first day must not be after its last")

  def boundsIn(zone: ZoneId): (Option[OffsetDateTime], Option[OffsetDateTime]) =
    def startOf(day: LocalDate): OffsetDateTime = day.atStartOfDay(zone).toOffsetDateTime
    val afterLast = to
      .map(last => startOf(last.plusDays(1)))
      .filter(_.withOffsetSameInstant(ZoneOffset.UTC).getYear <= DateRange.MAX_STORED_YEAR)

    (from.map(startOf), afterLast)

  def label: String = (from, to) match
    case (Some(first), None) => s"from ${Util.humanReadableShortDate(first)}"
    case (None, Some(last)) => s"until ${Util.humanReadableShortDate(last)}"
    case (Some(first), Some(last)) if first == last => Util.humanReadableShortDate(first)
    case (Some(first), Some(last)) =>
      val firstDay =
        if first.getYear == last.getYear then Util.humanReadableDayAndMonth(first) else Util.humanReadableShortDate(first)
      s"$firstDay – ${Util.humanReadableShortDate(last)}"
    case (None, None) => ""

object DateRange:

  // A five-digit year is written with a sign, which SQLite's text comparison orders before every other date.
  private val MAX_STORED_YEAR = 9999

  // `LocalDate.parse` alone would also accept longer, signed years (`+10000-01-01`).
  val ISO_DAY: DateTimeFormatter = new DateTimeFormatterBuilder()
    .appendValue(ChronoField.YEAR, 4)
    .appendLiteral('-')
    .appendValue(ChronoField.MONTH_OF_YEAR, 2)
    .appendLiteral('-')
    .appendValue(ChronoField.DAY_OF_MONTH, 2)
    .toFormatter
    .withChronology(IsoChronology.INSTANCE)
    .withResolverStyle(ResolverStyle.STRICT)

  def parseDay(text: String): Option[LocalDate] = Try(LocalDate.parse(text, ISO_DAY)).toOption.filter(_.getYear > 0)

  def parse(fromName: String, from: Option[String], toName: String, to: Option[String]): Either[String, Option[DateRange]] =
    def day(name: String, value: Option[String]): Either[String, Option[LocalDate]] =
      try Right(value.map(LocalDate.parse(_, ISO_DAY)))
      catch case _: DateTimeParseException => Left(s"$name must be a date, as 2024-06-01")

    for
      first <- day(fromName, from)
      last <- day(toName, to)
      range <-
        try Right(Option.when(first.isDefined || last.isDefined)(DateRange(first, last)))
        catch case ex: IllegalArgumentException => Left(s"Invalid $fromName and $toName: ${ex.getMessage}")
    yield range
