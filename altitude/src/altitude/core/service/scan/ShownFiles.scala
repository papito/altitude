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
  // For how long a listing is good, so that what is mounted or linked anew is seen soon: so long at least, and so many times as
  // long as the listing took, so that those of a large directory take a small part of the time. One that failed has no least time
  private val GOOD_FOR = 1.minute
  private val GOOD_FOR_TIMES = 5

  // How many times in a row directories are listed for one file, while others are added or their listings get old
  private val TURNS = 5

  /** Whether a file is in the directory of an External folder */
  enum Verdict:
    /** It is in none */
    case NotShown

    /** It may be in this one */
    case Shown(directory: Path)

    /** It cannot be told whether it is in this one, for the reason */
    case Unknown(directory: Path, reason: String)

  // What a directory was last told to have, for the External folders that showed it then, by their IDs
  private case class Told(answer: Answer, shownBy: Set[String])

/**
 * Tells whether a file that a Watch folder is to delete is in an External folder's directory, where nothing may be deleted. The
 * two may reach it by paths that have nothing in common: a share mounted twice, by two protocols or under two names, a volume or
 * a directory mounted at two places. Nothing that the server can ask of two paths says reliably that they lead to one directory.
 * So the directory is asked for the file itself: if the file is in it, under whatever path, then a walk of it that begins once
 * the file is there comes to a file that looks like it ([[Listing]]).
 *
 * There is one instance for all Watch folders, as a listing serves every file that was there by the time it began, whichever of
 * them found it. It is asked by one thread at a time, which waits for the directories as [[Listings]] does.
 *
 * On a local SSD the listing of a directory of 10,000 files, all remembered, takes 85 ms, half of it the walk, and 100 files are
 * then judged in 2 ms.
 */
class ShownFiles(app: Altitude, listings: Listings, goodFor: FiniteDuration = ShownFiles.GOOD_FOR):
  import ShownFiles.*

  private val told = TrieMap[Path, Told]()

  /**
   * Whether the file is one that an External folder has, of any Library, be it paused, unavailable or not scanned yet. `since` is
   * the moment from which on a listing is evidence for the file: none that began before it is used, so until it has come nothing
   * can be told. `checksum` is that of the file's content, where it is known.
   */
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

  /** Lets go of the listings that are good no more: each holds the names of all the files of its directory, 11 MB for 100,000 */
  def forgetOld(): Unit = told.filterInPlace((_, one) => one.answer.listing.isLeft || isGood(one.answer)): Unit

  /**
   * What each directory of an External folder has, by path, or one that cannot say what it has.
   *
   * Which there are is read each time, so one that was added since is listed, and one that is gone counts no more. Listing them
   * takes a while, in which another may be added, or moved to another directory, and a quick listing may get old before a slow
   * one ends. So it is all asked again after each, until every directory there is has a good listing at once. While one cannot
   * say what it has, the others need not be asked, so those that could not the last time are asked before them.
   */
  @tailrec private def listed(since: Instant, turns: Int = TURNS): Either[Verdict.Unknown, Map[Path, Listing]] =
    // Two Libraries may show one directory, which is listed once, with what both remember of it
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

  // Whether the answer holds now for a file that is there since then. One that failed tells the same of every file
  private def isEvidence(one: Told, folders: List[Placed], since: Instant): Boolean =
    isGood(one.answer) && (one.answer.listing.isLeft ||
      (!one.answer.began.isBefore(since) && one.shownBy == folders.map(_.id).toSet))

  // By the time of day, which goes on while a computer sleeps. Set back meanwhile, it makes the answer one of later, and so old
  private def isGood(answer: Answer): Boolean =
    val age = Duration.between(answer.began, Instant.now()).toNanos.nanos
    val least = if answer.listing.isRight then goodFor else Zero
    age >= Zero && age < least.max(answer.took * GOOD_FOR_TIMES)
