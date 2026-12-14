package altitude.core.service.scan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * Where a directory on the server is: `real`, its path with every symbolic link resolved, and what the file system knows it by
 * (`key`, its file key) and each directory `above` it. A directory has one key under however many real paths lead to it, as a
 * bind mount or a macOS firmlink gives it, so two places are told to be one, or one to be in the other, where their paths do not
 * say so. A key is good for the moment alone: another volume that is mounted later may have the same.
 *
 * Windows gives no key, so there places are told apart by their real paths alone. And no key tells of a directory that is mounted
 * on its own, apart from those it lies in, nor of one share that is mounted twice.
 */
case class Place(real: Path, key: Option[AnyRef] = None, above: Set[AnyRef] = Set.empty):
  /** Whether both are one directory */
  def isSameAs(other: Place): Boolean = real == other.real || key.exists(other.key.contains)

  /** Whether the directory is the other one, or lies in it */
  def isIn(other: Place): Boolean =
    real.startsWith(other.real) || other.key.exists(theirs => key.contains(theirs) || above.contains(theirs))

object Place:
  /** Where the directory is now. It asks the disk, so it may hang as the disk does */
  @throws[IOException]
  def of(directory: Path): Place =
    val real = directory.toRealPath()
    val above = Iterator.iterate(real.getParent)(_.getParent).takeWhile(_ != null)
    Place(real, keyOf(real), above.flatMap(keyOf).toSet)

  private def keyOf(directory: Path): Option[AnyRef] =
    Option(Files.readAttributes(directory, classOf[BasicFileAttributes]).fileKey)
