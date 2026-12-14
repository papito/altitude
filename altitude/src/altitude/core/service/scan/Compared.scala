package altitude.core.service.scan

import altitude.core.models.ScannedFile
import altitude.core.service.scan.DirectoryWalk.Found

/**
 * The files that a walk found beside what is remembered of the directory, each in path order: the `fresh` ones, of which nothing
 * is; the `changed` ones, of another size or modified time than is remembered; and those that are the `same`, by both
 */
case class Compared[File <: ScannedFile](fresh: List[Found], changed: List[(Found, File)], same: List[(Found, File)])

object Compared:
  def of[File <: ScannedFile](found: List[Found], remembered: Map[String, File]): Compared[File] =
    val (known, fresh) = found.partitionMap(file => remembered.get(file.relPath).map(file -> _).toLeft(file))
    val (same, changed) = known.partition((file, known) => file.isAs(known))
    Compared(fresh, changed, same)
