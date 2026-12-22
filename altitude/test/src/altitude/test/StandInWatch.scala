package altitude.test

import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import altitude.core.service.scan.DirectoryWatch

/**
 * A watch of a directory in place of the system's, which tells what the test has it tell. It ends as the test says, or as it is
 * closed, unless it has begun and is hanging then: closing it returns only once it is let go. Linux' watches are none that
 * `followsMounts`. As it begins, `onBegin` is done first.
 */
class StandInWatch(
    val root: Path,
    isHanging: => Boolean = false,
    override val followsMounts: Boolean = true,
    onBegin: => Unit = ())
  extends DirectoryWatch {
  @volatile private var listener: Option[DirectoryWatch.Listener] = None
  @volatile private var closed = false
  @volatile private var failure: Option[Throwable] = None
  @volatile private var hidden = Set.empty[Path]
  private val ended = new CountDownLatch(1)

  override def run(listener: DirectoryWatch.Listener): Unit = {
    onBegin
    this.listener = Some(listener)
    ended.await(60, TimeUnit.SECONDS): Unit
    failure.foreach(throw _)
  }

  override def close(): Unit = {
    closed = true
    if (hasBegun && isHanging) ended.await(60, TimeUnit.SECONDS): Unit
    letGo()
  }

  override def unseen: Set[Path] = hidden

  /** Has the watch see into none of the directories, by their paths below the watched one */
  def hides(relPaths: String*): Unit = hidden = relPaths.map(root.resolve).toSet

  def isClosed: Boolean = closed

  def hasBegun: Boolean = listener.isDefined

  def hasEnded: Boolean = ended.getCount == 0

  /** Ends the watch, as that of a directory that went */
  def letGo(): Unit = ended.countDown()

  def fail(failure: Throwable): Unit = {
    this.failure = Some(failure)
    letGo()
  }

  /** Tells whoever watches, once they do, which is on a thread of their own; answers what they do */
  def tell[T](told: DirectoryWatch.Listener => T): T = {
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(5, Millis)))(
      listener should not be empty)
    told(listener.get)
  }

  /** Has the system refuse to watch a directory of it. Answers whether the watch is to go on without that */
  def refuses(failure: IOException): Boolean = tell(_.goesOnWithout(failure))

  def begins(): Unit = tell(_.isWatching())
  def changed(): Unit = tell(_.changed(Some(root.resolve("a.png"))))
}
