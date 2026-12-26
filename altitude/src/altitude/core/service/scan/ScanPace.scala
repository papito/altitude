package altitude.core.service.scan

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

object ScanPace:
  val QUIET: FiniteDuration = 2.seconds

  val LONGEST_WAIT: FiniteDuration = 1.minute

  val ASK_AGAIN: FiniteDuration = 1.minute

  val FIRST_GAP: FiniteDuration = 10.seconds
  val LONGEST_GAP: FiniteDuration = 2.minutes
  val CALM: FiniteDuration = 10.minutes

  val TIMES_ITS_COST = 30

class ScanPace:
  import ScanPace.*

  private var first: Option[Deadline] = None
  private var last: Option[Deadline] = None
  private var isWaitedFor = false
  private var started: Option[Deadline] = None
  private var gap: FiniteDuration = FIRST_GAP
  private var cost: FiniteDuration = Duration.Zero

  def heard(now: Deadline): Option[FiniteDuration] = synchronized {
    first = first.orElse(Some(now))
    last = Some(now)
    Option.when(!isWaitedFor) {
      isWaitedFor = true
      left(now)
    }
  }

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

  def costs(time: FiniteDuration): Unit = synchronized { cost = time }

  private def left(now: Deadline): FiniteDuration =
    val untilQuiet = last.map(_ + QUIET - now).getOrElse(Duration.Zero)
    val untilLongest = first.map(_ + LONGEST_WAIT - now).getOrElse(Duration.Zero)
    val untilAllowed = started.map(_ + (gap.max(cost * TIMES_ITS_COST)) - now).getOrElse(Duration.Zero)
    untilQuiet.min(untilLongest).max(untilAllowed).max(Duration.Zero).min(ASK_AGAIN)
