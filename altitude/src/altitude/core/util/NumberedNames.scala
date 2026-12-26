package altitude.core.util

import java.text.BreakIterator
import java.util.Locale

import scala.util.Try

/** The names under which a folder, an album or a Location comes back where its own is taken by now */
object NumberedNames:

  /** "`name` (2)", "`name` (3)" and so on, each passed through `valid`, which cleans a name or throws */
  def of(name: String)(valid: String => String): Iterator[String] = Iterator.from(2).map(numbered(name, _)(valid))

  /**
   * `name` followed by " (n)", the name shortened by whole characters (grapheme clusters, so a combining mark never loses its
   * base) until `valid` accepts it: the number can take a long name past its length or its key past `NameKey.MAX_KEY_BYTES`
   */
  private def numbered(name: String, n: Int)(valid: String => String): String =
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
    boundaries.setText(name)
    // Always finds one: the number alone passes
    Iterator
      .iterate(boundaries.last())(_ => boundaries.previous())
      .takeWhile(_ != BreakIterator.DONE)
      .flatMap(end => Try(valid(name.substring(0, end) + s" ($n)")).toOption)
      .next()
