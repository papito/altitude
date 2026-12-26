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

/**
 * A range of whole calendar days that narrows a search by Date Taken or by Date Imported: both ends are included, and either may
 * be left open. Which calendar a day belongs to is the filter's to say: the camera's wall clock for Date Taken, and for a stored
 * instant such as Date Imported the zone given to [[boundsIn]], the server's.
 */
case class DateRange(from: Option[LocalDate], to: Option[LocalDate]):

  if from.isEmpty && to.isEmpty then throw IllegalArgumentException("A date range needs a first or a last day")
  if from.zip(to).exists((first, last) => first.isAfter(last)) then
    throw IllegalArgumentException("A date range's first day must not be after its last")

  /**
   * The instants that bound the range's days in `zone`, so a day the clocks change is as long as the zone makes it: the one its
   * first day begins at, which an instant of the range is at or after, and the one the day after its last begins at, which an
   * instant of the range is before. An open end has no bound.
   *
   * A range ending on the last day of year 9999 is open at that end too: the next day begins in a five-digit year, which SQLite's
   * text writes with a sign and so orders before every other, and no stored instant is that late.
   */
  def boundsIn(zone: ZoneId): (Option[OffsetDateTime], Option[OffsetDateTime]) =
    def startOf(day: LocalDate): OffsetDateTime = day.atStartOfDay(zone).toOffsetDateTime
    val afterLast = to
      .map(last => startOf(last.plusDays(1)))
      .filter(_.withOffsetSameInstant(ZoneOffset.UTC).getYear <= DateRange.MAX_STORED_YEAR)

    (from.map(startOf), afterLast)

  /**
   * The range as the results title shows it (`1 Jun – 30 Jun 2024`, `28 Dec 2023 – 3 Jan 2024`, `from 8 Jun 2024`). It must agree
   * with `rangeLabel` in `js/alpine/components/date-range.js`, which spells months from its own English table, so neither side
   * depends on a locale's abbreviations.
   */
  def label: String = (from, to) match
    case (Some(first), None) => s"from ${Util.humanReadableShortDate(first)}"
    case (None, Some(last)) => s"until ${Util.humanReadableShortDate(last)}"
    case (Some(first), Some(last)) if first == last => Util.humanReadableShortDate(first)
    case (Some(first), Some(last)) =>
      val firstDay =
        if first.getYear == last.getYear then Util.humanReadableDayAndMonth(first) else Util.humanReadableShortDate(first)
      s"$firstDay – ${Util.humanReadableShortDate(last)}"
    // The constructor refuses a range with neither end
    case (None, None) => ""

object DateRange:

  // The last year an instant is stored in on both engines in one form: four digits
  private val MAX_STORED_YEAR = 9999

  /**
   * Exactly `2024-06-01`, a day the calendar has. `LocalDate.parse` would also read a longer, signed year (`+10000-01-01`), whose
   * instants SQLite's text does not order with the others.
   */
  val ISO_DAY: DateTimeFormatter = new DateTimeFormatterBuilder()
    .appendValue(ChronoField.YEAR, 4)
    .appendLiteral('-')
    .appendValue(ChronoField.MONTH_OF_YEAR, 2)
    .appendLiteral('-')
    .appendValue(ChronoField.DAY_OF_MONTH, 2)
    .toFormatter
    .withChronology(IsoChronology.INSTANCE)
    .withResolverStyle(ResolverStyle.STRICT)

  /**
   * The range a request's two day parameters give, named `fromName` and `toName` as the request spells them. None when both are
   * left out; a bad day or a reversed range is a 400's message naming the parameters.
   */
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
