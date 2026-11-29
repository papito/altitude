package altitude.core.unit

import java.util.Locale
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.util.ReadingFormat
import altitude.core.util.Util

/** How a Curation reason writes a reading beside what it is compared with */
@DoNotDiscover class ReadingFormatTests extends AnyFunSuite {

  test("A reading takes the fewest decimals that tell it from its limit, and a limit reads as set") {

    /**
     * Setup:
     *
     * Luminance readings against the dark limit of 15%: 5%, 14.6%, 14.96% and 15% itself; a limit of 15.5%; readings either side
     * of a limit of 15.25%; a reading that whole percents would round to 0.
     *
     * Assertions:
     *
     * The limit reads as set, with the decimals it needs and no more. The reading is in whole percents when they tell it from the
     * limit, and takes one or two decimals when rounding would make it read as the limit; a nonzero reading never reads as 0%.
     * Equal numbers read alike.
     */
    ReadingFormat.percentPair(0.05, 0.15) shouldBe ("5%", "15%")
    ReadingFormat.percentPair(0.146, 0.15) shouldBe ("14.6%", "15%")
    ReadingFormat.percentPair(0.1496, 0.15) shouldBe ("14.96%", "15%")
    ReadingFormat.percentPair(0.15, 0.15) shouldBe ("15%", "15%")
    ReadingFormat.percentPair(0.14, 0.155) shouldBe ("14%", "15.5%")
    // Whole percents would put 15.3 under a limit of 15.25; 15.2 reads 15, on its side
    ReadingFormat.percentPair(0.153, 0.1525) shouldBe ("15.3%", "15.25%")
    ReadingFormat.percentPair(0.152, 0.1525) shouldBe ("15%", "15.25%")
    ReadingFormat.percentPair(0.004, 0.05) shouldBe ("0.4%", "5%")
  }

  test("Two measurements read apart, never both as 0, from the least decimals asked") {

    /**
     * Setup:
     *
     * Sharpness 10 against 100, 0.4 against 0.9 and 0.04 against 0.06, and Face quality 15 against 20 and 20.01 against 20.04.
     *
     * Assertions:
     *
     * Whole numbers when they differ so, and decimals when they would read as 0 or alike; Face quality keeps its one decimal at
     * least. The closest pairs stop at three decimals past the least.
     */
    ReadingFormat.pair(10, 100) shouldBe ("10", "100")
    ReadingFormat.pair(0.4, 0.9) shouldBe ("0.4", "0.9")
    ReadingFormat.pair(0.04, 0.06) shouldBe ("0.04", "0.06")
    ReadingFormat.pair(15, 20, minDecimals = 1) shouldBe ("15.0", "20.0")
    ReadingFormat.pair(20.01, 20.04, minDecimals = 1) shouldBe ("20.01", "20.04")
    ReadingFormat.pair(1.00001, 1.00002) shouldBe ("1.000", "1.000")
  }

  test("The JVM's locale changes no decimal point and no thousands separator") {

    /**
     * Setup:
     *
     * The JVM's default locale set to German, which writes "14,6" and "1.234", for the length of the test.
     *
     * Assertions:
     *
     * A reading, a measurement and a count (`Util.count`, every template's) are written with a point and a comma as in English.
     */
    val before = Locale.getDefault
    Locale.setDefault(Locale.GERMANY)
    try
      ReadingFormat.percentPair(0.146, 0.15) shouldBe ("14.6%", "15%")
      ReadingFormat.pair(0.4, 0.9) shouldBe ("0.4", "0.9")
      Util.count(1234) shouldBe "1,234"
    finally Locale.setDefault(before)
  }
}
