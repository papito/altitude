package altitude.core.unit

import altitude.test.TestFocus
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*

import altitude.core.util.OnDemand

/** What is opened on demand is open for every use of it, whatever closes it meanwhile */
@DoNotDiscover class OnDemandTests extends AnyFunSuite with TestFocus {

  private val IDLE = 5.minutes

  private class Element {
    val isOpen = AtomicBoolean(true)
  }

  private class Refused extends Exception("closed for good")

  /** Something opened on demand, which counts how often it was opened, on a clock that the test moves */
  private class Counted(whileClosing: () => Unit = () => ()) {
    val opened = AtomicInteger()
    @volatile var failure: Option[Exception] = None
    @volatile var time: FiniteDuration = Duration.Zero

    val onDemand: OnDemand[Element] = OnDemand[Element](
      open = () => {
        failure.foreach(throw _)
        opened.incrementAndGet()
        Element()
      },
      release = element => {
        whileClosing()
        element.isOpen.set(false)
      },
      refusal = () => Refused(),
      now = () => time.toNanos
    )

    def isOpenInUse: Boolean = onDemand.use(_.isOpen.get)
  }

  private def withThreads[A](count: Int)(work: ExecutionContext ?=> A): A = {
    val pool = Executors.newFixedThreadPool(count)
    try work(using ExecutionContext.fromExecutor(pool))
    finally pool.shutdownNow(): Unit
  }

  private def ended[A](future: Future[A]): A = Await.result(future, 30.seconds)

  test("The first use opens it, once for all threads, and an idle one is closed for the next use to open again") {

    /**
     * Setup:
     *
     * Eight threads that use it at the same moment, then a clock that is moved on.
     *
     * Assertions:
     *
     * Nothing is opened before the first use, and the eight threads share one. It is not closed a moment before it has been idle
     * for the time asked, and it is closed at that time. The next use opens another one.
     *
     * Edge cases:
     *
     * One that is closed is not closed again.
     */
    val counted = Counted()
    counted.opened.get shouldBe 0
    counted.onDemand.closeIfIdle(Duration.Zero) shouldBe false

    withThreads(8) {
      val together = CountDownLatch(8)
      val uses = (1 to 8).map {
        _ =>
          Future {
            together.countDown()
            together.await(30, TimeUnit.SECONDS)
            counted.isOpenInUse
          }
      }
      uses.map(ended) should contain only true
    }
    counted.opened.get shouldBe 1

    counted.time = IDLE - 1.nano
    counted.onDemand.closeIfIdle(IDLE) shouldBe false
    counted.time = IDLE
    counted.onDemand.closeIfIdle(IDLE) shouldBe true
    counted.onDemand.closeIfIdle(IDLE) shouldBe false

    counted.isOpenInUse shouldBe true
    counted.opened.get shouldBe 2
  }

  test("A use that begins while it is being closed waits, and opens it again") {

    /**
     * Setup:
     *
     * An idle one whose close is held up halfway, and a use that begins then.
     *
     * Assertions:
     *
     * The use gets one that is open, not the one being closed.
     */
    val closing = CountDownLatch(1)
    val mayClose = CountDownLatch(1)
    val counted = Counted(whileClosing = () => {
      closing.countDown()
      mayClose.await(30, TimeUnit.SECONDS): Unit
    })
    counted.isOpenInUse shouldBe true

    withThreads(2) {
      val closed = Future(counted.onDemand.closeIfIdle(Duration.Zero))
      closing.await(30, TimeUnit.SECONDS) shouldBe true
      val use = Future(counted.isOpenInUse)
      // Long enough for a use that does not wait to have ended
      Thread.sleep(100)
      use.isCompleted shouldBe false
      mayClose.countDown()

      ended(closed) shouldBe true
      ended(use) shouldBe true
    }
    counted.opened.get shouldBe 2
  }

  test("Nothing in use is closed, however often it is asked for") {

    /**
     * Setup:
     *
     * Four threads that use it over and over, and a fifth that all the while closes it wherever nobody is using it. On a busy
     * machine the fifth may have no turn until the others are done, so it goes on until it has closed it once.
     *
     * Assertions:
     *
     * Each use finds it open from its beginning to its end, though it is closed and opened again between them.
     */
    val counted = Counted()
    val closed = AtomicInteger()
    val found = ConcurrentLinkedQueue[Boolean]()

    withThreads(5) {
      val working = AtomicBoolean(true)
      val closer = Future {
        while working.get || closed.get == 0 do if counted.onDemand.closeIfIdle(Duration.Zero) then closed.incrementAndGet(): Unit
      }
      val users = (1 to 4).map {
        _ =>
          Future {
            for (_ <- 1 to 500) counted.onDemand.use {
              element =>
                val before = element.isOpen.get
                Thread.onSpinWait()
                found.add(before && element.isOpen.get): Unit
            }
          }
      }
      users.foreach(ended)
      working.set(false)
      ended(closer)
    }

    found should have size 2000
    found should not contain false
    counted.opened.get should be <= closed.get + 1
  }

  test("Once closed for good it refuses every use, after those under way") {

    /**
     * Setup:
     *
     * One in use as it is closed for good, and one that nobody has used yet.
     *
     * Assertions:
     *
     * The use under way ends with it open, and the close waits for that. Every later use is refused, and nothing is opened again.
     *
     * Edge cases:
     *
     * A second close does nothing.
     */
    val counted = Counted()
    withThreads(2) {
      val using = CountDownLatch(1)
      val mayEnd = CountDownLatch(1)
      val use = Future(counted.onDemand.use {
        element =>
          using.countDown()
          mayEnd.await(30, TimeUnit.SECONDS)
          element.isOpen.get
      })
      using.await(30, TimeUnit.SECONDS) shouldBe true
      val close = Future(counted.onDemand.close())
      Thread.sleep(100)
      close.isCompleted shouldBe false
      mayEnd.countDown()
      ended(use) shouldBe true
      ended(close)
    }
    counted.onDemand.close()
    a[Refused] should be thrownBy counted.isOpenInUse
    counted.opened.get shouldBe 1

    val unused = Counted()
    unused.onDemand.close()
    a[Refused] should be thrownBy unused.isOpenInUse
    unused.opened.get shouldBe 0
  }

  test("One that fails to open fails that use, and the next use tries again") {

    /**
     * Setup:
     *
     * One that cannot be opened at first.
     *
     * Assertions:
     *
     * The use fails with what the open failed with. The next one, once it can be opened, succeeds.
     */
    val counted = Counted()
    counted.failure = Some(IllegalStateException("broken file"))
    (the[IllegalStateException] thrownBy counted.isOpenInUse should have).message("broken file")

    counted.failure = None
    counted.isOpenInUse shouldBe true
    counted.opened.get shouldBe 1
  }
}
