package altitude.core.service.scan

import java.nio.file.Path
import java.time.Instant

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

import altitude.core.Const
import altitude.core.models.ExternalFile
import altitude.core.service.scan.Listings.Answer

object Listings:
  /**
   * A stalled walk gets time for a sleeping disk or server to wake. A large walk can take longer while making progress.
   */
  val STALL: FiniteDuration = 1.minute

  /** A listing or failure, with the wall-clock request time and elapsed time. */
  case class Answer(listing: Either[String, Listing], began: Instant, took: FiniteDuration)

/**
 * Each visited entry renews the directory's stall deadline and calls `looking`.
 */
class Listings(stall: FiniteDuration = Listings.STALL, looking: Path => Unit = _ => ()):
  private val calls = DirectoryCalls[Answer]("listings", stall)

  /**
   * Requests listings concurrently. A walk from an earlier request is too old to answer this one, even if it just finished.
   */
  def of(directories: Set[Path])(remembered: Path => Iterable[ExternalFile]): Map[Path, Answer] =
    val (asked, askedAt) = (Deadline.now, Instant.now())
    val walks = directories.toList.map {
      directory =>
        directory -> calls.to(directory) {
          walk =>
            val listing =
              try
                Listing.of(
                  directory,
                  remembered(directory),
                  entry =>
                    walk.getOn()
                    looking(entry))
              catch case NonFatal(failure) => Left(Const.ExternalFolder.NOT_LISTED_WHOLE.format(failure))
            Answer(listing, askedAt, Deadline.now - asked)
        }
    }
    walks.map {
      (directory, walk) =>
        directory -> Option.when(walk.began >= asked)(walk).flatMap(_.result).getOrElse {
          Answer(Left(Const.ExternalFolder.NO_ANSWER), askedAt, Deadline.now - asked)
        }
    }.toMap
