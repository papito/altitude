package altitude.core.service.scan

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

object RealPaths:
  /**
   * How long the directories asked together may take to answer: far longer than any does whose disk and server are there, and
   * short enough for a scan and a form to wait
   */
  val LIMIT: FiniteDuration = 2.seconds

/**
 * Where the directories in use really are, for the check that another path overlaps none of them ([[PathRules.overlap]]). Any may
 * hang, so each is asked as [[DirectoryCalls]] does.
 *
 * Who does not wait takes the directory to be at the real path it last answered with, since the app started, or else where its
 * path is written, and by that path alone: what its file system knew it by is not told of it, as the next volume mounted there or
 * elsewhere may be known by the same.
 *
 * `resolve` is the call that may hang, a failure of it an `IOException`. There is one instance for the whole app
 * (`Altitude.realPaths`).
 */
class RealPaths(resolve: Path => Place = Place.of, limit: FiniteDuration = RealPaths.LIMIT):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val calls = DirectoryCalls[Place]("real-paths", limit)

  // Where each directory was the last time it answered
  private val known = ConcurrentHashMap[Path, Path]()

  /** Where each of the directories really is; one that is missing or cannot be read is as it is written */
  def of(directories: Iterable[Path]): Map[Path, Place] =
    val asked = directories.toList.distinct.map(directory => directory -> calls.to(directory)(_ => ask(directory)))
    asked.map {
      (directory, call) => directory -> call.result.getOrElse(Place(known.getOrDefault(directory, PathRules.written(directory))))
    }.toMap

  /**
   * Asks the directories in use ahead of the transaction that checks a path against them, so that one that hangs is waited for
   * here, with no transaction open: its limit has passed by the time the transaction asks, which then goes on at once
   */
  def askAhead(inUse: List[PathRules.InUse]): Unit = of(inUse.map(_.directory)): Unit

  private def ask(directory: Path): Place =
    try
      val place = resolve(directory)
      known.put(directory, place.real): Unit
      place
    catch
      case NonFatal(failure) =>
        logger.debug(s"$directory is taken as it is written: $failure")
        Place(PathRules.written(directory))
