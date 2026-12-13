package altitude.core.service.scan

import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

object RealPaths:
  /**
   * How long the directories asked together may take to answer: far longer than any does whose disk and server are there, and
   * short enough for a scan and a form to wait
   */
  val LIMIT: FiniteDuration = 2.seconds

  // A directory being asked, until `deadline`; `isLate` once someone has gone on without its answer
  private class Attempt(val deadline: Deadline):
    val answer: CompletableFuture[Path] = CompletableFuture[Path]()
    val isLate: AtomicBoolean = AtomicBoolean(false)

/**
 * Where the directories in use really are, symbolic links resolved, for the check that another path overlaps none of them
 * ([[PathRules.overlap]]). A directory on a mount whose server is gone may never answer, and the call that asks it cannot be
 * interrupted (a hard NFS mount). So each is asked on a thread of this class's own, one call at a time however many ask, and
 * nobody waits for it past its limit, counted from when that call began: one that hangs holds one thread for as long as it does,
 * and those who ask it for the limit once, not once each time.
 *
 * Who does not wait takes the directory to be where it last answered it was, since the app started, or else where its path is
 * written. That is safe for the files of the path being checked, which are about to be read, or deleted. That path has just been
 * listed ([[PathRules.unreadable]]), so a directory that is the same one, or holds it, would have answered too: one that does not
 * answer cannot be the one whose files are read or deleted at the moment. One that hangs below the path checked is told by either
 * of the two, and nothing of it can be read while it hangs. What is left is a path that goes through a symbolic link on a mount
 * that hangs to a directory that does not: until its first answer since the app started, only its path as written is compared.
 * Every scan checks again.
 *
 * `resolve` is the call that may hang. There is one instance for the whole app (`Altitude.realPaths`).
 */
class RealPaths(resolve: Path => Path = _.toRealPath(), limit: FiniteDuration = RealPaths.LIMIT):
  import RealPaths.Attempt

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val underway = ConcurrentHashMap[Path, Attempt]()

  // Where each directory was the last time it answered
  private val known = ConcurrentHashMap[Path, Path]()

  // As many threads as there are directories being asked: with fewer, those that hang would keep the others from being asked.
  // Daemons, so one that hangs does not keep the server from stopping
  private val threads: ExecutorService = Executors.newCachedThreadPool {
    work =>
      val thread = Thread(work, "real-paths")
      thread.setDaemon(true)
      thread
  }

  /** Where each of the directories really is; one that is missing or cannot be read is as it is written */
  def of(directories: Iterable[Path]): Map[Path, Path] =
    // Every one is asked before the first is waited for, so one limit is the longest wait for them all
    val asked = directories.toList.distinct.map(directory => directory -> attemptAt(directory))
    asked.map((directory, attempt) => directory -> answerOf(directory, attempt)).toMap

  /**
   * Asks the directories in use ahead of the transaction that checks a path against them, so that one that hangs is waited for
   * here, with no transaction open: its limit has passed by the time the transaction asks, which then goes on at once
   */
  def askAhead(inUse: List[PathRules.InUse]): Unit = of(inUse.map(_.directory)): Unit

  // The call to the directory that is under way, or a new one
  private def attemptAt(directory: Path): Attempt =
    val attempt = Attempt(limit.fromNow)
    Option(underway.putIfAbsent(directory, attempt)).getOrElse {
      threads.execute(() => ask(directory, attempt))
      attempt
    }

  private def ask(directory: Path, attempt: Attempt): Unit =
    val answer =
      try
        val real = resolve(directory)
        known.put(directory, real): Unit
        real
      catch
        case NonFatal(failure) =>
          logger.debug(s"$directory is taken as it is written: $failure")
          PathRules.written(directory)

    // Before the answer is told, so whoever asks after it asks anew
    underway.remove(directory): Unit
    attempt.answer.complete(answer): Unit
    if attempt.isLate.get then logger.info(s"$directory answers again: it is at $answer")

  private def answerOf(directory: Path, attempt: Attempt): Path =
    try attempt.answer.get(attempt.deadline.timeLeft.toNanos.max(0), TimeUnit.NANOSECONDS)
    catch
      case _: TimeoutException =>
        val assumed = known.getOrDefault(directory, PathRules.written(directory))
        // Once for a call, however many go on without it
        if attempt.isLate.compareAndSet(false, true) then
          logger.warn(s"$directory did not answer within $limit, and is taken to be at $assumed until it does")
        assumed
