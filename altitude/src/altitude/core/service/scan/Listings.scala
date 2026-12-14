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
   * How long a walk may get no further before nobody waits for it: longer than a sleeping disk or server takes to wake up. How
   * long it takes in all has no limit, since a large directory on a slow share takes its time.
   */
  val STALL: FiniteDuration = 1.minute

  /**
   * What became of the walk of a directory that began no earlier than `began`, by the time of day, and was waited for so long:
   * its files, or why they cannot be told
   */
  case class Answer(listing: Either[String, Listing], began: Instant, took: FiniteDuration)

/**
 * Lists directories of External folders ([[Listing.of]]). Any may hang, so each is walked as [[DirectoryCalls]] does. `looking`
 * is called by a walk with each entry it comes to.
 */
class Listings(stall: FiniteDuration = Listings.STALL, looking: Path => Unit = _ => ()):
  private val calls = DirectoryCalls[Answer]("listings", stall)

  /**
   * The files that each of the directories has now; `remembered` reads what is remembered of one. All are walked at once, each
   * from its start: one that an earlier walk still hangs in is said not to answer, and that walk's answer is not taken.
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
