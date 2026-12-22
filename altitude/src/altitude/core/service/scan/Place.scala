package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * A directory's resolved path and the file keys of the directory and its ancestors. The keys can reveal aliases such as bind
 * mounts and macOS firmlinks. A later mount can reuse a key, so it is only evidence for the current comparison.
 */
case class Place(real: Path, key: Option[AnyRef] = None, above: Set[AnyRef] = Set.empty):
  def isSameAs(other: Place): Boolean = real == other.real || key.exists(other.key.contains)

  def isIn(other: Place): Boolean =
    real.startsWith(other.real) || other.key.exists(theirs => key.contains(theirs) || above.contains(theirs))

object Place:
  /** Resolving the directory and its ancestors can hang on an unresponsive mount. */
  @throws[IOException]
  def of(directory: Path): Place =
    val real = directory.toRealPath()
    val above = Iterator.iterate(real.getParent)(_.getParent).takeWhile(_ != null)
    Place(real, keyOf(real), above.flatMap(keyOf).toSet)

  private def keyOf(directory: Path): Option[AnyRef] =
    Option(Files.readAttributes(directory, classOf[BasicFileAttributes]).fileKey)
