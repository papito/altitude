package altitude.core.unit

import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.concurrent.duration.*

import altitude.core.service.scan.ScanPace

/**
 * When the changes of a directory start a scan of it, over a time of the test's own: nothing is waited for. Each test says its
 * times from the first change on.
 */
@DoNotDiscover class ScanPaceTests extends AnyFunSuite {
  private val start = Deadline.now

  /**
   * The times at which scans start of a directory that changes at each of the times given, by somebody who waits for as long as
   * the pace tells them to. Each scan costs `cost`.
   */
  private def scansOf(changes: Seq[FiniteDuration], cost: FiniteDuration = Duration.Zero): List[FiniteDuration] = {
    val pace = ScanPace()
    pace.costs(cost)
    val scans = mutable.ListBuffer[FiniteDuration]()
    // When whoever waits is to ask
    var asksAt = Option.empty[FiniteDuration]
    def askUntil(time: Option[FiniteDuration]): Unit =
      while (asksAt.exists(at => time.forall(at <= _))) {
        val at = asksAt.get
        asksAt = pace
          .isDue(start + at)
          .fold(
            longer => Some(at + longer),
            _ => {
              scans += at
              None
            })
      }

    for (at <- changes) {
      askUntil(Some(at))
      pace.heard(start + at).foreach(delay => asksAt = Some(at + delay))
    }
    askUntil(None)
    scans.toList
  }

  private def every(step: FiniteDuration, until: FiniteDuration): Seq[FiniteDuration] =
    Iterator.iterate(Duration.Zero: FiniteDuration)(_ + step).takeWhile(_ <= until).toSeq

  test("A change starts a scan once nothing has changed for 2 seconds, one for all that changed until then") {

    /**
     * Setup:
     *
     * A directory in which one file changes; one in which files are copied for 20 seconds, one each half second; and one that
     * changes twice, the second time 3 seconds after the first.
     *
     * Assertions:
     *
     * Each change that nothing follows starts a scan 2 seconds later, and the whole copy starts one, 2 seconds after its last
     * file.
     *
     * Edge cases:
     *
     * The second of the two changes comes after the scan of the first, whose files may have been passed by then. It starts one of
     * its own, 10 seconds after that.
     */
    scansOf(Seq(0.seconds)) shouldBe List(2.seconds)
    scansOf(every(500.millis, until = 20.seconds)) shouldBe List(22.seconds)
    scansOf(Seq(0.seconds, 3.seconds)) shouldBe List(2.seconds, 12.seconds)
  }

  test("A directory that is written to without end starts scans ever less often, and after a calm as soon as any") {

    /**
     * Setup:
     *
     * A directory in which something changes every second for two hours, and one that changes once each 5 seconds. Then one that
     * changes every second for 10 minutes, is left alone for 15, and changes once more.
     *
     * Assertions:
     *
     * While it never rests, a scan starts each minute first, and then 2 minutes after the one before it, and no sooner however
     * long that goes on. Where it rests between two changes, the first scans are 10, 20, 40 and 80 seconds apart, and the others
     * 2 minutes. So the two hours bring no more than 63 scans, and the hour no more than 34.
     *
     * Edge cases:
     *
     * After the calm the change starts a scan 2 seconds later, as the first one would.
     */
    def gaps(scans: List[FiniteDuration]): List[FiniteDuration] = scans.zip(scans.drop(1)).map((one, next) => next - one)

    val endless = scansOf(every(1.second, until = 2.hours))
    endless.head shouldBe 1.minute
    gaps(endless).take(5).forall(_ >= 1.minute) shouldBe true
    gaps(endless).drop(5).dropRight(1).toSet shouldBe Set(2.minutes)
    endless.size should be <= 63

    val resting = scansOf(every(5.seconds, until = 1.hour))
    resting.head shouldBe 2.seconds
    gaps(resting).take(6) shouldBe List(10.seconds, 20.seconds, 40.seconds, 80.seconds, 2.minutes, 2.minutes)
    resting.size should be <= 34

    val calmed = scansOf(every(1.second, until = 10.minutes) :+ 25.minutes)
    calmed.last shouldBe 25.minutes + 2.seconds
  }

  test("The longer a scan takes the less often changes start one, so that scans take a tenth of the time at most") {

    /**
     * Setup:
     *
     * Directories that change every 5 seconds for 5 hours, whose scans take a tenth of a second, as that of 10,000 files on a
     * local disk, 10 seconds, or a minute, as that of a large network share.
     *
     * Assertions:
     *
     * With each of the scans followed by two more, they take no more than a tenth of the time. The scans that take a minute start
     * half an hour apart.
     *
     * Edge cases:
     *
     * The first change starts one after 2 seconds, whatever it costs.
     */
    for (cost <- List(100.millis, 10.seconds, 1.minute)) withClue(s"$cost: ") {
      val scans = scansOf(every(5.seconds, until = 5.hours), cost)
      scans.head shouldBe 2.seconds
      (cost * 3 * (scans.size - 1)).toMillis should be <= (5.hours / 10).toMillis
    }
    val scans = scansOf(every(5.seconds, until = 5.hours), 1.minute)
    scans.take(3) shouldBe List(2.seconds, 30.minutes + 2.seconds, 1.hour + 2.seconds)
  }

  test("A scan that took long, once, keeps the changes from starting one only until another has shown that it does not") {

    /**
     * Setup:
     *
     * A directory whose last scan took 13 minutes, as one that has read 5,000 photos which a program has tagged. Something
     * changes there. Ten minutes later a round's scan of it takes a tenth of a second. Then one that takes as long with every
     * scan.
     *
     * Assertions:
     *
     * Whoever waits for the first asks at least once a minute, and so starts a scan within the minute after the short one, and
     * not six and a half hours later. For the second they ask as often, and start one after the six and a half hours.
     *
     * Edge cases:
     *
     * Asking does not start the wait anew, and does not make one who hears another change wait beside them.
     */
    def startsAfter(next: FiniteDuration => Option[FiniteDuration]): FiniteDuration = {
      val pace = ScanPace()
      def ask(at: FiniteDuration): Option[FiniteDuration] = pace.isDue(start + at).fold(Some(_), _ => None)
      pace.heard(start).foreach(wait => ask(wait) shouldBe None)
      pace.costs(13.minutes)

      var (at, wait) = (1.minute: FiniteDuration, pace.heard(start + 1.minute))
      while (wait.isDefined) {
        wait.get should be <= 1.minute
        at += wait.get
        pace.heard(start + at) shouldBe None
        next(at).foreach(pace.costs)
        // What was heard just now is to rest as well
        at += ScanPace.QUIET
        wait = ask(at)
      }
      at
    }

    startsAfter(at => Option.when(at >= 11.minutes)(100.millis)) should ((be >= 11.minutes).and(be <= 13.minutes))
    startsAfter(_ => None) should ((be >= 390.minutes).and(be <= 392.minutes))
  }
}
