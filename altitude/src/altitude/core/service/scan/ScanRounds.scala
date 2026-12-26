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
  type Schedule = (FiniteDuration, () => Unit) => Cancellable

  def onActorSystem(system: ActorSystem[?])(using ExecutionContext): Schedule =
    (delay, round) => system.scheduler.scheduleOnce(delay, () => round())

class ScanRounds(named: String, setting: String, interval: () => FiniteDuration, scanAll: () => Unit):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val underway = ConcurrentHashMap.newKeySet[String]()
  private val waiting = ConcurrentHashMap[String, () => Unit]()
  private val nextRound = AtomicReference[Option[Cancellable]](None)
  private val scheduled = AtomicReference[Option[ScanRounds.Schedule]](None)
  private val stopping = AtomicBoolean(false)

  val scanning: java.util.Set[String] = Collections.unmodifiableSet(underway)

  def isStopping: Boolean = stopping.get

  def start(schedule: ScanRounds.Schedule): Unit =
    if !isStopping then
      scheduled.set(Some(schedule))
      logger.info(s"Scanning the ${named}s, now and then every ${Util.minutesText(interval().toMinutes.toInt)} ($setting)")
      tick(schedule)

  private def tick(schedule: ScanRounds.Schedule): Unit =
    if !isStopping then
      try scanAll()
      catch case NonFatal(e) => logger.error(s"Scanning the ${named}s failed", e)

      nextRound.set(Some(schedule(interval(), () => tick(schedule))))

  def stop(): Unit =
    stopping.set(true)
    nextRound.getAndSet(None).foreach(_.cancel())

  def between(delay: FiniteDuration)(work: => Unit): Unit =
    scheduled.get.foreach(schedule => schedule(delay, () => if !isStopping then work): Unit)

  def scan[A](id: String)(work: => Future[A])(using ExecutionContext): Option[Future[A]] =
    Option.when(!isStopping && underway.add(id)) {
      val started =
        try work
        catch case NonFatal(e) => Future.failed(e)
      started.andThen { case _ => free(id) }
    }

  def afterScan(id: String)(work: => Unit): Unit =
    waiting.put(id, () => work): Unit
    if !underway.contains(id) then doWaiting(id)

  private def free(id: String): Unit =
    underway.remove(id): Unit
    doWaiting(id)

  private def doWaiting(id: String): Unit = Option(waiting.remove(id)).filterNot(_ => isStopping).foreach(_())

  def inPlaceOfScan[A](id: String)(work: => A): Option[A] =
    Option.when(!isStopping && underway.add(id)) {
      try work
      finally free(id)
    }
