package altitude.core.util

import java.util.Locale

object ReadingFormat:
  private val MAX_EXTRA_DECIMALS = 3

  def pair(value: Double, other: Double, minDecimals: Int = 0): (String, String) =
    val places = fewestPlaces(minDecimals) {
      places =>
        val (text, otherText) = (fixed(value, places), fixed(other, places))
        (value == other || text != otherText) && !readsAsZero(value, text) && !readsAsZero(other, otherText)
    }
    (fixed(value, places), fixed(other, places))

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
              Math.signum(text.toDouble - limitText.toDouble) == Math.signum(value - limitValue) && !readsAsZero(value, text)
          }
        )
    (s"$valueText%", s"$limitText%")

  def percentsOf(fraction: Double, other: Double): (String, String) =
    val (value, otherText) = pair(fraction * 100, other * 100)
    (s"$value%", s"$otherText%")

  private def fewestPlaces(minDecimals: Int)(reads: Int => Boolean): Int =
    (minDecimals to minDecimals + MAX_EXTRA_DECIMALS).find(reads).getOrElse(minDecimals + MAX_EXTRA_DECIMALS)

  private def fixed(number: Double, places: Int): String = String.format(Locale.ROOT, s"%.${places}f", number)

  private def readsAsZero(number: Double, text: String): Boolean = number != 0 && text.toDouble == 0

  // A fraction times 100 is not exact in binary: 0.07 * 100 is 7.000000000000001
  private def readsAs(text: String, number: Double): Boolean = Math.abs(text.toDouble - number) < 1e-9 * Math.max(1, number.abs)
