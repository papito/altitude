package altitude.core.service.scan

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

object ScanPace:
  /** For how long nothing may have changed before a scan starts: a copy of many files is one change */
  val QUIET: FiniteDuration = 2.seconds

  /** For how long a scan waits for that at most, so that a copy that takes an hour shows before its end */
  val LONGEST_WAIT: FiniteDuration = 1.minute

  /**
   * How long somebody waits at most before they ask again, however far off the next scan is: what a scan costs is as the last one
   * found, and the rounds go on meanwhile. So one that took long, as one that had much to read, puts the next off for no longer
   * than until another has shown that a scan takes less. A program that writes tags into 5,000 photos of 24 megapixels has one
   * scan read them for some 13 minutes, and [[TIMES_ITS_COST]] times that would be six and a half hours.
   */
  val ASK_AGAIN: FiniteDuration = 1.minute

  /**
   * How long after the start of a scan the next one starts at the soonest: at first, and twice as long each time, up to the
   * longest. Once none has started for as long as [[CALM]] it is as at first again.
   */
  val FIRST_GAP: FiniteDuration = 10.seconds
  val LONGEST_GAP: FiniteDuration = 2.minutes
  val CALM: FiniteDuration = 10.minutes

  /**
   * How many times as long as a scan takes the next one is off at least. Each is followed by two more at most (a new file is read
   * by one that comes after its rest, and one that is gone is missed by two), so all of them take a tenth of the time.
   *
   * That has no bound by how often the rounds scan. Where it is longer than from one round to the next, these find what changed
   * first. A bound there would have such a directory scanned twice as often, for nothing.
   *
   * So a directory of 100,000 files on a local disk, whose scan takes about a second, is scanned once in [[LONGEST_GAP]] while it
   * never rests, and one on a share whose scan takes a minute each half hour.
   */
  val TIMES_ITS_COST = 30

/**
 * When the changes of one directory start a scan of it. They come as the directory is written to, which may be all the time (a
 * camera that copies for an hour, a database), so they only ask for a scan, and this says when one starts: soon after a change
 * where there was none for a while, and then ever less often, the more so the longer a scan takes.
 *
 * Whoever hears a change asks [[heard]], and waits for as long as that says before they ask [[isDue]], and again as long as that
 * says. At most one is waiting.
 */
class ScanPace:
  import ScanPace.*

  // The first change and the last since the last scan started
  private var first: Option[Deadline] = None
  private var last: Option[Deadline] = None
  private var isWaitedFor = false
  // When the last scan started, and how long after it the next one may, whatever it costs
  private var started: Option[Deadline] = None
  private var gap: FiniteDuration = FIRST_GAP
  private var cost: FiniteDuration = Duration.Zero

  /** Something changed: for how long to wait before [[isDue]] is asked, or none where somebody waits already */
  def heard(now: Deadline): Option[FiniteDuration] = synchronized {
    first = first.orElse(Some(now))
    last = Some(now)
    Option.when(!isWaitedFor) {
      isWaitedFor = true
      left(now)
    }
  }

  /** Whether a scan is to start now, which then counts as started, or how much longer to wait */
  def isDue(now: Deadline): Either[FiniteDuration, Unit] = synchronized {
    val longer = left(now)
    if longer > Duration.Zero then Left(longer)
    else
      gap = if started.exists(_ + CALM > now) then (gap * 2).min(LONGEST_GAP) else FIRST_GAP
      started = Some(now)
      first = None
      last = None
      isWaitedFor = false
      Right(())
  }

  /** What a scan of the directory costs, as the last one found */
  def costs(time: FiniteDuration): Unit = synchronized { cost = time }

  private def left(now: Deadline): FiniteDuration =
    val untilQuiet = last.map(_ + QUIET - now).getOrElse(Duration.Zero)
    val untilLongest = first.map(_ + LONGEST_WAIT - now).getOrElse(Duration.Zero)
    val untilAllowed = started.map(_ + (gap.max(cost * TIMES_ITS_COST)) - now).getOrElse(Duration.Zero)
    untilQuiet.min(untilLongest).max(untilAllowed).max(Duration.Zero).min(ASK_AGAIN)
