package altitude.core.util

import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

object NameKey:

  def normalized(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC)

  def of(name: String): String =
    val compatible = Normalizer.normalize(name, Normalizer.Form.NFKC)
    // Only upper-casing folds "ß" to "SS", and "ẞ" must be lower-cased to "ß" first
    val caseFolded = compatible.toLowerCase(Locale.ROOT).toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT)
    // A case mapping can decompose a letter, as upper-casing "ǰ" does
    Normalizer.normalize(caseFolded, Normalizer.Form.NFKC)

  // PostgreSQL's btree refuses an index row over 2704 bytes, and a unique index holds up to two IDs beside the key
  val MAX_KEY_BYTES = 2000

  def keyFits(name: String): Boolean = of(name).getBytes(StandardCharsets.UTF_8).length <= MAX_KEY_BYTES
