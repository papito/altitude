package altitude.core.service.scan

import java.nio.file.Path
import java.time.Duration
import java.time.Instant

import scala.annotation.tailrec
import scala.collection.concurrent.TrieMap
import scala.concurrent.duration.Duration.Zero
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.dao.ScannedDirectoryDao.Placed
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.Listings.Answer

object ShownFiles:
  private val GOOD_FOR = 1.minute
  private val GOOD_FOR_TIMES = 5

  private val TURNS = 5

  enum Verdict:
    case NotShown

    case Shown(directory: Path)

    case Unknown(directory: Path, reason: String)

  private case class Told(answer: Answer, shownBy: Set[String])

// No path, file key or mount list reliably shows that two paths lead to one directory (as with a share mounted twice). Comparing
// paths could let a Watch folder delete an External folder's file, so each directory is searched for the file itself.
class ShownFiles(app: Altitude, listings: Listings, goodFor: FiniteDuration = ShownFiles.GOOD_FOR):
  import ShownFiles.*

  private val told = TrieMap[Path, Told]()

  def verdictOn(file: Found, since: Instant, checksum: Option[String] = None): Verdict =
    listed(since) match
      case Left(unknown) => unknown
      case Right(listings) =>
        def doubts =
          listings.view.flatMap((directory, listing) => listing.doubtOn(file, checksum).map(Verdict.Unknown(directory, _)))
        listings
          .collectFirst { case (directory, listing) if listing.mayHave(file) => Verdict.Shown(directory) }
          .orElse(doubts.headOption)
          .getOrElse(Verdict.NotShown)

  def forgetOld(): Unit = told.filterInPlace((_, one) => one.answer.listing.isLeft || isGood(one.answer)): Unit

  @tailrec private def listed(since: Instant, turns: Int = TURNS): Either[Verdict.Unknown, Map[Path, Listing]] =
    val shownBy = app.service.externalFolder.everywhere().groupBy(folder => Path.of(folder.path))
    val answers = shownBy.flatMap {
      (directory, folders) => told.get(directory).filter(isEvidence(_, folders, since)).map(one => directory -> one.answer)
    }
    val due = shownBy -- answers.keys
    def unknown(reason: String): Either[Verdict.Unknown, Nothing] = Left(Verdict.Unknown(due.keys.head, reason))

    failureIn(answers) match
      case Some(failure) => Left(failure)
      case None if due.isEmpty =>
        Right(answers.flatMap((directory, answer) => answer.listing.toOption.map(directory -> _)))
      case None if since.isAfter(Instant.now()) => unknown(Const.ExternalFolder.FILE_TOO_NEW)
      case None if turns == 0 => unknown(Const.ExternalFolder.CHANGES_MEANWHILE)
      case None =>
        val failedLast = due.filter((directory, _) => told.get(directory).exists(_.answer.listing.isLeft))
        failureIn(list(if failedLast.isEmpty then due else failedLast)) match
          case Some(failure) => Left(failure)
          case None => listed(since, turns - 1)

  private def failureIn(answers: Map[Path, Answer]): Option[Verdict.Unknown] =
    answers.collectFirst { case (directory, Answer(Left(reason), _, _)) => Verdict.Unknown(directory, reason) }

  private def list(directories: Map[Path, List[Placed]]): Map[Path, Answer] =
    val answers = listings.of(directories.keySet)(directories(_).flatMap(app.service.externalFolder.remembered))
    answers.foreach((directory, answer) => told(directory) = Told(answer, directories(directory).map(_.id).toSet))
    answers

  private def isEvidence(one: Told, folders: List[Placed], since: Instant): Boolean =
    isGood(one.answer) && (one.answer.listing.isLeft ||
      (!one.answer.began.isBefore(since) && one.shownBy == folders.map(_.id).toSet))

  private def isGood(answer: Answer): Boolean =
    // Not a monotonic clock, which can stop while the computer sleeps and make an old listing look fresh.
    val age = Duration.between(answer.began, Instant.now()).toNanos.nanos
    val least = if answer.listing.isRight then goodFor else Zero
    age >= Zero && age < least.max(answer.took * GOOD_FOR_TIMES)
