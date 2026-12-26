package altitude.core.service.scan

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

object RealPaths:
  val LIMIT: FiniteDuration = 2.seconds

class RealPaths(resolve: Path => Place = Place.of, limit: FiniteDuration = RealPaths.LIMIT):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // Resolving a path on an unresponsive mount can hang, so no caller waits longer than `limit`.
  private val calls = DirectoryCalls[Place]("real-paths", limit)

  // Paths without their file keys: a volume mounted later can reuse a key, which would then match the wrong directory.
  private val known = ConcurrentHashMap[Path, Path]()

  def of(directories: Iterable[Path]): Map[Path, Place] =
    val asked = directories.toList.distinct.map(directory => directory -> calls.to(directory)(_ => ask(directory)))
    asked.map {
      (directory, call) => directory -> call.result.getOrElse(Place(known.getOrDefault(directory, PathRules.written(directory))))
    }.toMap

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
