package altitude.core.unit

import com.typesafe.config.ConfigFactory
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.testkit.ExplicitlyTriggeredScheduler
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Failure
import scala.util.Success

import altitude.core.service.scan.ScanRounds

/**
 * The rounds of scans of one feature's directories, with an interval and scans of the test's own. A round put off is kept by the
 * test and run when it chooses, and whatever follows a scan runs on the thread that ends it, so nothing is waited for.
 */
@DoNotDiscover class ScanRoundsTests extends AnyFunSuite {

  private given ExecutionContext = ExecutionContext.parasitic

  /** Keeps the rounds put off, each with its delay, and whether it was cancelled */
  private class Waiting {
    class Round(val delay: FiniteDuration, val run: () => Unit) extends Cancellable {
      override def cancel(): Boolean = {
        isCancelled = true
        true
      }
      var isCancelled = false
    }

    val rounds: mutable.ListBuffer[Round] = mutable.ListBuffer[Round]()

    def schedule(delay: FiniteDuration, round: () => Unit): Cancellable = {
      val putOff = new Round(delay, round)
      rounds += putOff
      putOff
    }
  }

  private def scanRounds(interval: () => FiniteDuration = () => 10.minutes, scanAll: () => Unit = () => ()): ScanRounds =
    ScanRounds("Test folder", "a.setting", interval, scanAll)

  test("The interval is read as each round is scheduled, and a round that throws is followed by the next") {

    /**
     * Setup:
     *
     * Rounds whose interval starts at 10 minutes, and whose every round after the first throws.
     *
     * Assertions:
     *
     * The start runs one round at once and puts the next off by 10 minutes. With the interval then set to 90 minutes, the round
     * that waits keeps its delay, and the one it schedules is 90 minutes on although it threw.
     */
    val waiting = new Waiting
    var interval = 10.minutes
    var run = 0
    val rounds = scanRounds(
      () => interval,
      () => {
        run += 1
        if (run > 1) throw new IllegalStateException("A round that fails")
      })

    rounds.start(waiting.schedule)
    run shouldBe 1
    waiting.rounds.map(_.delay).toList shouldBe List(10.minutes)

    interval = 90.minutes
    waiting.rounds.last.run()
    run shouldBe 2
    waiting.rounds.map(_.delay).toList shouldBe List(10.minutes, 90.minutes)
  }

  test("A round put off on an actor system runs once its delay has passed") {

    /**
     * Setup:
     *
     * An actor system whose clock the test moves (`ExplicitlyTriggeredScheduler`), and rounds of a 10-minute interval started on
     * it.
     *
     * Assertions:
     *
     * The first round runs at once, the second when 10 minutes have passed and no sooner, the third 10 minutes after it.
     *
     * Edge cases:
     *
     * Once the rounds are stopped none runs, however much time passes.
     */
    val system = ActorSystem[Nothing](
      Behaviors.empty[Nothing],
      "scan-rounds-test",
      ConfigFactory
        .parseString("""pekko.scheduler.implementation = "org.apache.pekko.testkit.ExplicitlyTriggeredScheduler"""")
        .withFallback(ConfigFactory.load())
    )
    def after(duration: FiniteDuration): Unit =
      system.classicSystem.scheduler.asInstanceOf[ExplicitlyTriggeredScheduler].timePasses(duration)

    try {
      var run = 0
      val rounds = scanRounds(scanAll = () => run += 1)

      rounds.start(ScanRounds.onActorSystem(system))
      run shouldBe 1
      after(9.minutes)
      run shouldBe 1
      after(1.minute)
      run shouldBe 2
      after(10.minutes)
      run shouldBe 3

      rounds.stop()
      after(1.hour)
      run shouldBe 3
    } finally system.terminate()
  }

  test("One scan of an ID runs at a time, and its ID is free again however the scan ends") {

    /**
     * Setup:
     *
     * Scans of two IDs, each held open by a promise, then one that fails and one that throws before it has anything to wait for.
     *
     * Assertions:
     *
     * While the first ID's scan runs, another of it is refused without being started and one of the second ID runs. The IDs being
     * scanned are told as they are. Once the first scan ends, its future has its result and its ID can be scanned again.
     *
     * Edge cases:
     *
     * A scan that fails and one that throws as it starts are both a failed future, and leave their ID free.
     */
    val rounds = scanRounds()
    val (first, second) = (Promise[Int](), Promise[Int]())

    val running = rounds.scan("first")(first.future).get
    rounds.scan("first")(fail("The scan of an ID being scanned is started")) shouldBe None
    val beside = rounds.scan("second")(second.future).get
    (rounds.scanning.contains("first"), rounds.scanning.contains("second")) shouldBe (true, true)

    first.success(1)
    running.value shouldBe Some(Success(1))
    (rounds.scanning.contains("first"), rounds.scanning.contains("second")) shouldBe (false, true)
    second.success(2)
    beside.value shouldBe Some(Success(2))

    val failure = new IllegalStateException("A scan that fails")
    rounds.scan("first")(Future.failed[Int](failure)).get.value shouldBe Some(Failure(failure))
    rounds.scan[Int]("first")(throw failure).get.value shouldBe Some(Failure(failure))
    rounds.scanning.isEmpty shouldBe true
    rounds.scan("first")(Future.successful(3)).get.value shouldBe Some(Success(3))
  }

  test("Two features' rounds run side by side, and one is stopped without the other") {

    /**
     * Setup:
     *
     * Two instances, both started, each with a round waiting and a scan of the same ID running.
     *
     * Assertions:
     *
     * The ID is scanned by both at once. A stop of the first cancels its waiting round alone, and the first starts no scan from
     * then on, while the second runs its round, schedules the next and scans another ID.
     *
     * Edge cases:
     *
     * The stop leaves the first's running scan to end by itself, and its waiting round, run although it was cancelled, starts
     * nothing and schedules none.
     */
    val (firstWaiting, secondWaiting) = (new Waiting, new Waiting)
    var (firstRun, secondRun) = (0, 0)
    val first = scanRounds(scanAll = () => firstRun += 1)
    val second = scanRounds(scanAll = () => secondRun += 1)
    first.start(firstWaiting.schedule)
    second.start(secondWaiting.schedule)

    val ending = Promise[Int]()
    val firstScan = first.scan("shared")(ending.future).get
    second.scan("shared")(ending.future) should not be empty

    first.stop()
    (first.isStopping, second.isStopping) shouldBe (true, false)
    (firstWaiting.rounds.last.isCancelled, secondWaiting.rounds.last.isCancelled) shouldBe (true, false)

    first.scan("other")(Future.successful(1)) shouldBe None
    second.scan("other")(Future.successful(1)) should not be empty

    firstWaiting.rounds.last.run()
    secondWaiting.rounds.last.run()
    (firstRun, firstWaiting.rounds.size) shouldBe (1, 1)
    (secondRun, secondWaiting.rounds.size) shouldBe (2, 2)

    firstScan.isCompleted shouldBe false
    ending.success(1)
    firstScan.value shouldBe Some(Success(1))
    first.scanning.isEmpty shouldBe true
  }
}
