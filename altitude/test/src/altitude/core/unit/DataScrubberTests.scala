package altitude.core.unit

import altitude.test.TestFocus
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.DataScrubber

@DoNotDiscover class DataScrubberTests extends funsuite.AnyFunSuite with TestFocus {

  test("Bulk scrubbing trims both fields and lowercases only the configured field") {

    /**
     * Setup:
     *
     * A JSON object with two padded, mixed-case strings.
     *
     * Assertions:
     *
     * The trim-only field keeps its case, and the other field is trimmed and lowercased.
     */
    val dataScrubber = DataScrubber(
      trim = List("toTrim", "toTrimAndLower"),
      lower = List("toTrimAndLower")
    )

    val jsonIn = ujson.Obj(
      "toTrim" -> "  what a mess   ",
      "toTrimAndLower" -> "  tyPe beTTEr "
    )

    val scrubbedJson = dataScrubber.scrub(jsonIn)
    scrubbedJson("toTrim").str shouldBe "what a mess"
    scrubbedJson("toTrimAndLower").str shouldBe "type better"
  }
}
