package altitude.core.util

import java.util.concurrent.locks.ReentrantReadWriteLock

import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration

/**
 * Something too costly to hold while nobody uses it, such as a model in native memory. Its first use opens it, all threads share
 * it, and [[closeIfIdle]] closes it for the next use to open again. One that fails to open fails that use, and the next tries
 * again. [[close]] is for good: every use after it is refused.
 *
 * A use holds the read lock, and an open and a close the write lock, so nothing is closed under a use. A model closed so would
 * have its memory freed at once, and the pass still reading it would kill the JVM.
 */
class OnDemand[T](open: () => T, release: T => Unit, refusal: () => Throwable, now: () => Long = () => System.nanoTime()):
  private val lifecycle = ReentrantReadWriteLock()
  private val reading = lifecycle.readLock()
  private val writing = lifecycle.writeLock()

  // Both written under the write lock
  private var held: Option[T] = None
  @volatile private var closed = false

  @volatile private var lastUsed = 0L

  def isClosed: Boolean = closed

  def use[A](work: T => A): A =
    val element = readLocked()
    try work(element)
    finally
      lastUsed = now()
      reading.unlock()

  /** The open element, with the read lock held */
  private def readLocked(): T =
    reading.lock()
    held.getOrElse {
      reading.unlock()
      writing.lock()
      try
        if closed then throw refusal()
        val element = held.getOrElse {
          val opened = open()
          held = Some(opened)
          opened
        }
        // Taken while the write lock is held, so that no close comes between the open and the use
        reading.lock()
        element
      finally writing.unlock()
    }

  /** Closes it where nobody has used it for this long; whether it did. It waits for nobody, as one in use is not idle. */
  def closeIfIdle(idle: FiniteDuration): Boolean =
    writing.tryLock() && {
      try held.isDefined && (now() - lastUsed).nanos >= idle && releaseHeld()
      finally writing.unlock()
    }

  /** Waits for the uses under way. A second close does nothing. */
  def close(): Unit =
    writing.lock()
    try
      closed = true
      releaseHeld(): Unit
    finally writing.unlock()

  private def releaseHeld(): Boolean =
    val element = held
    held = None
    element.foreach(release)
    element.isDefined
