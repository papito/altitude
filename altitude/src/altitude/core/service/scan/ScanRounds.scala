package altitude.core.service.scan

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.actor.typed.ActorSystem
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

import altitude.core.util.Util

object ScanRounds:
  /** Puts a round off by a delay; what it answers cancels the round */
  type Schedule = (FiniteDuration, () => Unit) => Cancellable

  /** Rounds put off on the actor system's scheduler, to run on the given execution context */
  def onActorSystem(system: ActorSystem[?])(using ExecutionContext): Schedule =
    (delay, round) => system.scheduler.scheduleOnce(delay, () => round())

/**
 * When one feature's directories are scanned: a round of scans at the start, then one after each interval, and one scan of a
 * directory at a time. Each feature has an instance of its own, so their rounds run side by side and stop apart.
 *
 * `named` is what the log calls one of the directories, its plural made with an "s", and `setting` the Setting the interval is.
 * `interval` is read as each round is scheduled, so a Live Setting applies from the next one. `scanAll` starts a round's scans,
 * which run on, each through [[scan]].
 */
class ScanRounds(named: String, setting: String, interval: () => FiniteDuration, scanAll: () => Unit):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val underway = ConcurrentHashMap.newKeySet[String]()
  private val nextRound = AtomicReference[Option[Cancellable]](None)
  private val stopping = AtomicBoolean(false)

  /** The IDs being scanned: a live view, not a copy */
  val scanning: java.util.Set[String] = Collections.unmodifiableSet(underway)

  def isStopping: Boolean = stopping.get

  /**
   * Starts the rounds: one now, catching up on what changed while the server was down, then one after each interval, put off by
   * `schedule`
   */
  def start(schedule: ScanRounds.Schedule): Unit =
    logger.info(s"Scanning the ${named}s, now and then every ${Util.minutesText(interval().toMinutes.toInt)} ($setting)")
    tick(schedule)

  // One round, and the next one scheduled. A round that fails is logged, and the next one still comes
  private def tick(schedule: ScanRounds.Schedule): Unit =
    if !isStopping then
      try scanAll()
      catch case NonFatal(e) => logger.error(s"Scanning the ${named}s failed", e)

      nextRound.set(Some(schedule(interval(), () => tick(schedule))))

  /** No round and no scan starts from here on; a scan that runs asks [[isStopping]] and ends itself */
  def stop(): Unit =
    stopping.set(true)
    nextRound.getAndSet(None).foreach(_.cancel())

  /**
   * Starts the scan of the directory of this ID; none, and nothing started, while one of it runs or once the rounds are stopped.
   * The ID is free again by the time the future completes, however the scan ends, one that throws as it starts included.
   */
  def scan[A](id: String)(work: => Future[A])(using ExecutionContext): Option[Future[A]] =
    Option.when(!isStopping && underway.add(id)) {
      val started =
        try work
        catch case NonFatal(e) => Future.failed(e)
      started.andThen { case _ => underway.remove(id) }
    }

  /**
   * Does the work in the place of a scan of the directory of this ID, on the caller's thread; none, and nothing done, while one
   * of it runs or once the rounds are stopped
   */
  def inPlaceOfScan[A](id: String)(work: => A): Option[A] =
    Option.when(!isStopping && underway.add(id)) {
      try work
      finally underway.remove(id): Unit
    }
