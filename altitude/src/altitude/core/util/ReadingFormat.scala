package altitude.core.util

import java.util.Locale

/**
 * The two numbers a reason sets side by side (a reading and its limit, a Face's sharpness and that Person's best), written in
 * `Locale.ROOT`, so the server's locale never changes a decimal point. Each takes the fewest decimals, from `minDecimals` to
 * [[MAX_EXTRA_DECIMALS]] more, at which a nonzero number does not read as 0 and two different numbers read differently. A limit
 * reads as it is set, and its reading then needs only to read on the side of it the reading is: "Luminance 14.6%, under 15%", not
 * "15%, under 15%", and "15.3%" over a limit of 15.25%, not "15%", and "Sharpness 0.4 against 0.9", not "0 against 1".
 */
object ReadingFormat:
  private val MAX_EXTRA_DECIMALS = 3

  /** Two measurements, on as many decimals each */
  def pair(value: Double, other: Double, minDecimals: Int = 0): (String, String) =
    val places = fewestPlaces(minDecimals) {
      places =>
        val (text, otherText) = (fixed(value, places), fixed(other, places))
        (value == other || text != otherText) && !readsAsZero(value, text) && !readsAsZero(other, otherText)
    }
    (fixed(value, places), fixed(other, places))

  /** A fraction against its limit, as percentages */
  def percentPair(fraction: Double, limit: Double): (String, String) =
    val (value, limitValue) = (fraction * 100, limit * 100)
    val limitText = fixed(limitValue, fewestPlaces(0)(places => readsAs(fixed(limitValue, places), limitValue)))
    val valueText =
      if value == limitValue then limitText
      else
        fixed(
          value,
          fewestPlaces(0) {
            places =>
              val text = fixed(value, places)
              // On the limit's side as the reading is: 15.3 against 15.25 must not read 15
              Math.signum(text.toDouble - limitText.toDouble) == Math.signum(value - limitValue) && !readsAsZero(value, text)
          }
        )
    (s"$valueText%", s"$limitText%")

  /** Two fractions as percentages, neither a limit */
  def percentsOf(fraction: Double, other: Double): (String, String) =
    val (value, otherText) = pair(fraction * 100, other * 100)
    (s"$value%", s"$otherText%")

  private def fewestPlaces(minDecimals: Int)(reads: Int => Boolean): Int =
    (minDecimals to minDecimals + MAX_EXTRA_DECIMALS).find(reads).getOrElse(minDecimals + MAX_EXTRA_DECIMALS)

  private def fixed(number: Double, places: Int): String = String.format(Locale.ROOT, s"%.${places}f", number)

  private def readsAsZero(number: Double, text: String): Boolean = number != 0 && text.toDouble == 0

  // A percentage of a fraction is not exact in binary (0.15 * 100 is 15.000000000000002)
  private def readsAs(text: String, number: Double): Boolean = Math.abs(text.toDouble - number) < 1e-9 * Math.max(1, number.abs)
