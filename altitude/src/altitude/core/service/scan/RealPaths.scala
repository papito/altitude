package altitude.core.service.scan

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

object RealPaths:
  /** Bounds how long a scan or form waits for paths on other mounts. */
  val LIMIT: FiniteDuration = 2.seconds

/**
 * Resolves directories for overlap checks. On timeout it uses the last resolved path, or the path as written when none is cached.
 * It discards the old file key because a different volume may reuse it.
 */
class RealPaths(resolve: Path => Place = Place.of, limit: FiniteDuration = RealPaths.LIMIT):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val calls = DirectoryCalls[Place]("real-paths", limit)

  private val known = ConcurrentHashMap[Path, Path]()

  def of(directories: Iterable[Path]): Map[Path, Place] =
    val asked = directories.toList.distinct.map(directory => directory -> calls.to(directory)(_ => ask(directory)))
    asked.map {
      (directory, call) => directory -> call.result.getOrElse(Place(known.getOrDefault(directory, PathRules.written(directory))))
    }.toMap

  /**
   * Spend the stall budget before opening the overlap-check transaction. A still-stalled call times out immediately when the
   * transaction asks again. `destination` is where the Backups go, which [[OwnDirectories.of]] asks.
   */
  def askAhead(inUse: List[PathRules.InUse], destination: Option[Path]): Unit =
    of(inUse.map(_.directory) ::: destination.toList): Unit

  private def ask(directory: Path): Place =
    try
      val place = resolve(directory)
      known.put(directory, place.real): Unit
      place
    catch
      case NonFatal(failure) =>
        logger.debug(s"$directory is taken as it is written: $failure")
        Place(PathRules.written(directory))
