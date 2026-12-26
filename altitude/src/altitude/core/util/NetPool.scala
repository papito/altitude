package altitude.core.util

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Semaphore

class NetPool[T](size: Int, factory: () => T):
  require(size > 0, s"A pool needs at least one element, got size $size")

  private val permits = new Semaphore(size, true)
  private val free = new ConcurrentLinkedQueue[T]()

  def borrow[A](use: T => A): A =
    permits.acquire()
    try
      val element = Option(free.poll()).getOrElse(factory())
      try use(element)
      finally free.add(element)
    finally permits.release()
