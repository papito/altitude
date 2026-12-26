package altitude.core.util

import java.text.BreakIterator
import java.util.Locale

import scala.util.Try

object NumberedNames:

  def of(name: String)(valid: String => String): Iterator[String] = Iterator.from(2).map(numbered(name, _)(valid))

  private def numbered(name: String, n: Int)(valid: String => String): String =
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
    boundaries.setText(name)
    Iterator
      .iterate(boundaries.last())(_ => boundaries.previous())
      .takeWhile(_ != BreakIterator.DONE)
      .flatMap(end => Try(valid(name.substring(0, end) + s" ($n)")).toOption)
      .next()
