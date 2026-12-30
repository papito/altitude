package altitude.core.unit

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import altitude.test.TestFocus
import java.time.LocalDate
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.shouldEqual

import altitude.core.util.Util

@DoNotDiscover class UtilTests extends funsuite.AnyFunSuite with TestFocus {

  test("A stored instant displays on the same local day used by Date Imported ranges") {

    /**
     * Setup:
     *
     * The JVM's zone set to America/New_York, and two stored moments (their UTC wall clocks): 03:30 UTC on 2 November 2026, and
     * 05:30 UTC on 1 November 2026, the first 01:30 of that night's repeated hour.
     *
     * Assertions:
     *
     * The first shows as 22:30 on 1 November, the day a Date Imported range cuts in that zone; the second as 01:30.
     */
    withJvmTimeZone("America/New_York") {
      Util.inServerZone(LocalDateTime.parse("2026-11-02T03:30:00")) shouldEqual LocalDateTime.parse("2026-11-01T22:30:00")
      Util.inServerZone(LocalDateTime.parse("2026-11-01T05:30:00")) shouldEqual LocalDateTime.parse("2026-11-01T01:30:00")
    }
  }

  test("A calendar day displays the weekday, month, day, and year without zero padding") {

    /**
     * Setup:
     *
     * Three calendar days, two of them with single-digit days.
     *
     * Assertions:
     *
     * Each day reads as the full English weekday and month, the day without zero padding and the four-digit year.
     */
    Util.humanReadableDate(LocalDate.parse("2026-09-06")) shouldEqual "Sunday, September 6, 2026"
    Util.humanReadableDate(LocalDate.parse("2025-01-02")) shouldEqual "Thursday, January 2, 2025"
    Util.humanReadableDate(LocalDate.parse("2024-12-25")) shouldEqual "Wednesday, December 25, 2024"
  }

  test("Durations under an hour show only minutes and longer durations show hours and remaining minutes") {

    /**
     * Setup:
     *
     * Numbers of minutes from 2 up to 6 hours, as the Watch folder scan interval takes them.
     *
     * Assertions:
     *
     * Under an hour it reads as "10 min", whole hours as "2 h", and anything else as "1 h 30 min".
     */
    Util.minutesText(2) shouldEqual "2 min"
    Util.minutesText(10) shouldEqual "10 min"
    Util.minutesText(59) shouldEqual "59 min"
    Util.minutesText(60) shouldEqual "1 h"
    Util.minutesText(90) shouldEqual "1 h 30 min"
    Util.minutesText(120) shouldEqual "2 h"
    Util.minutesText(125) shouldEqual "2 h 5 min"
    Util.minutesText(360) shouldEqual "6 h"
  }

  test("Durations show minutes and seconds and add hours when the duration reaches an hour") {

    /**
     * Setup:
     *
     * Durations in milliseconds from zero up to just over two hours.
     *
     * Assertions:
     *
     * A duration under an hour reads as m:ss and one from an hour on as h:mm:ss, rounded to the nearest second.
     *
     * Edge cases:
     *
     * Zero, the half-second rounding boundary, and the last second before an hour against the hour itself.
     */
    Util.humanReadableDuration(0) shouldEqual "0:00"
    Util.humanReadableDuration(2_499) shouldEqual "0:02"
    Util.humanReadableDuration(2_500) shouldEqual "0:03"
    Util.humanReadableDuration(65_000) shouldEqual "1:05"
    Util.humanReadableDuration(59 * 60_000 + 59_000) shouldEqual "59:59"
    Util.humanReadableDuration(3_600_000) shouldEqual "1:00:00"
    Util.humanReadableDuration(2 * 3_600_000 + 5 * 60_000 + 7_000) shouldEqual "2:05:07"
  }

  test("A Date Group shows its item count in parentheses and uses the singular for one item") {

    /**
     * Setup:
     *
     * Item counts of 0, 1, 2 and 342.
     *
     * Assertions:
     *
     * Each count reads in parentheses, with "item" singular for exactly one and plural otherwise, zero included.
     */
    Util.humanReadableItemCount(0) shouldEqual "(0 items)"
    Util.humanReadableItemCount(1) shouldEqual "(1 item)"
    Util.humanReadableItemCount(2) shouldEqual "(2 items)"
    Util.humanReadableItemCount(342) shouldEqual "(342 items)"
  }

  test("Counts use thousands separators and the singular label for exactly one") {

    /**
     * Setup:
     *
     * Counts of 0, 1, 2 and 1,234 assets and files, and of named people with the verb that follows them.
     *
     * Assertions:
     *
     * One reads in the singular and every other count in the plural, zero included: by default the noun with an "s", or the
     * plural given. The thousands are grouped.
     */
    Util.counted(0, "asset") shouldEqual "0 assets"
    Util.counted(1, "asset") shouldEqual "1 asset"
    Util.counted(2, "file") shouldEqual "2 files"
    Util.counted(1234, "asset") shouldEqual "1,234 assets"
    Util.counted(1, "named person is", "named people are") shouldEqual "1 named person is"
    Util.counted(3, "named person is", "named people are") shouldEqual "3 named people are"
  }

  test("A name is split before its last characters without cutting one apart") {

    /**
     * Setup:
     *
     * A long file name, a name as short as its tail, a shorter and an empty one, and a name whose tail opens with an emoji of
     * several code points.
     *
     * Assertions:
     *
     * The tail holds the number of characters asked for as a reader counts them, and the two parts make up the name.
     *
     * Edge cases:
     *
     * A name no longer than the tail is all tail.
     */
    Util.splitBeforeTail("Wedding-of-Charlotte_0412.jpg", 9) shouldEqual ("Wedding-of-Charlotte", "_0412.jpg")
    Util.splitBeforeTail("_0412.jpg", 9) shouldEqual ("", "_0412.jpg")
    Util.splitBeforeTail("a.jpg", 9) shouldEqual ("", "a.jpg")
    Util.splitBeforeTail("", 9) shouldEqual ("", "")

    val family = "\uD83D\uDC69\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
    Util.splitBeforeTail(s"Beach$family.jpg", 5) shouldEqual ("Beach", s"$family.jpg")
  }
}
