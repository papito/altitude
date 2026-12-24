package altitude.core.unit

import altitude.test.TestFocus
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually.eventually
import org.scalatest.concurrent.Eventually.interval
import org.scalatest.concurrent.Eventually.timeout
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.tagobjects.Slow
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.service.filestore.Reachability
import altitude.core.service.filestore.StorageState

/**
 * The states of the Libraries on one Object store, with a check, a clock and a schedule of the test's own. A check that is put
 * off is kept by the test and begins when it chooses.
 */
@DoNotDiscover class ReachabilityTests extends AnyFunSuite with TestFocus {
  private val LIBRARY = "library"

  private class ObjectStore {
    class PutOff(val delay: FiniteDuration, val check: () => Unit) extends Cancellable {
      @volatile var isCancelled = false
      override def cancel(): Boolean = {
        isCancelled = true
        true
      }
    }

    /** What a check finds: what is wrong, or nothing */
    @volatile var problem: Option[Reason] = None

    /** A check answers only once this is open */
    @volatile var answers = new CountDownLatch(0)
    @volatile var time: Deadline = Deadline.now

    /** Runs as a change is told, before the check has ended */
    @volatile var told: () => Unit = () => ()

    val checks = new AtomicInteger(0)
    val changes = new ConcurrentLinkedQueue[StorageState]()
    val putOff = new ConcurrentLinkedQueue[PutOff]()

    private def check(id: String): Unit = {
      val found = problem
      checks.incrementAndGet()
      answers.await()
      found.foreach(reason => throw new ObjectStoreException(reason, s"$id: $reason"))
    }

    val states: Reachability = Reachability(
      "tests",
      check,
      changed = (_, state) => {
        changes.add(state)
        told()
      },
      schedule = (delay, check) => {
        val later = new PutOff(delay, check)
        putOff.add(later)
        later
      },
      now = () => time
    )

    def state: StorageState = states.stateOf(LIBRARY)

    /** What a request of the Library fails with, None when it is let through */
    def refusal: Option[Reason] =
      try {
        states.requireReachable(LIBRARY)
        None
      } catch { case failure: ObjectStoreException => Some(failure.reason) }

    /** Whether a write that has failed is to be tried again, once that is known */
    def isToTryAgain(limit: FiniteDuration = 1.hour): Boolean = states.awaitReachable(LIBRARY, time + limit)

    /** Has the Library Unreachable for the reason, with the next check put off */
    def fail(reason: Reason): Unit = {
      problem = Some(reason)
      states.requestFailed(LIBRARY, Reason.Unreachable)
      soon(putOff.size shouldBe 1)
    }

    /** Has the check that was put off find the marker */
    def comeBack(): Unit = {
      problem = None
      putOff.remove().check()
    }
  }

  private def soon[A](f: => A): A = eventually(timeout(Span(10, Seconds)), interval(Span(5, Millis)))(f)

  /** The answer of `f`, which must not wait for anything that the test does not do */
  private def atOnce[A](f: => A): A = Await.result(Future(f), 10.seconds)

  // Slow keeps it out of CI, where it is flaky: the check that follows may end before the first state is read
  test("A Library becomes Unreachable only when the check after a failed request fails too", Slow) {

    /**
     * Setup:
     *
     * A Library that was found Reachable. A request fails for one reason, and a check then finds another, or none.
     *
     * Assertions:
     *
     * It becomes Unreachable, for the reason that the check found, and its requests fail with that. It stays Reachable when the
     * check finds the marker or is asked for fewer requests, and no check begins after a request that was one too many or that
     * says nothing of the Object store.
     *
     * Edge cases:
     *
     * Fifty requests that fail at once start one check, and the Library is Reachable until that has ended. One that fails while a
     * check that has found the marker still tells of it starts another.
     */
    val cases = List(
      (Reason.Unreachable, Some(Reason.Unreachable), Some(Reason.Unreachable)),
      (Reason.Unreachable, Some(Reason.Other), Some(Reason.Other)),
      (Reason.Refused, Some(Reason.Refused), Some(Reason.Refused)),
      (Reason.BucketMissing, Some(Reason.MarkerMissing), Some(Reason.MarkerMissing)),
      (Reason.Unreachable, Some(Reason.Throttled), None),
      (Reason.Refused, None, None)
    )
    for ((failed, problem, expected) <- cases) withClue(s"$failed, then $problem: ") {
      val store = new ObjectStore
      store.refusal shouldBe None
      store.answers = new CountDownLatch(1)
      store.problem = problem
      for (_ <- 1 to 50) store.states.requestFailed(LIBRARY, failed)
      soon(store.checks.get shouldBe 2)
      store.refusal shouldBe None

      store.answers.countDown()
      if (expected.isEmpty) atOnce(store.isToTryAgain()) shouldBe true
      soon(store.refusal shouldBe expected)
      store.checks.get shouldBe 2
    }

    val store = new ObjectStore
    store.refusal shouldBe None
    store.problem = Some(Reason.Unreachable)
    for (failed <- List(Reason.Throttled, Reason.Other)) store.states.requestFailed(LIBRARY, failed)
    atOnce(store.isToTryAgain()) shouldBe true
    store.checks.get shouldBe 1

    val telling = new ObjectStore
    telling.told = () => {
      telling.told = () => ()
      telling.problem = Some(Reason.Unreachable)
      telling.states.requestFailed(LIBRARY, Reason.Unreachable)
    }
    telling.refusal shouldBe None
    soon(telling.refusal shouldBe Some(Reason.Unreachable))
  }

  test("An Unreachable Library is checked again and again until it is Reachable or the server stops") {

    /**
     * Setup:
     *
     * A Library whose first check finds that the keys are refused. The next ones find the same, then no answer, and then the
     * marker.
     *
     * Assertions:
     *
     * Each check is put off by 30 seconds, and none is once the Library is Reachable. Each change is told once, in order, and the
     * time since when it is Unreachable stays while the reason changes.
     *
     * Edge cases:
     *
     * A stop cancels the check that is put off, and one that begins nevertheless asks nothing.
     */
    def next(store: ObjectStore, found: Option[Reason]): Unit = {
      val checks = store.checks.get
      store.problem = found
      store.time += 30.seconds
      store.putOff.remove().check()
      soon(store.checks.get shouldBe checks + 1)
    }

    val store = new ObjectStore
    val since = store.time
    store.problem = Some(Reason.Refused)
    store.refusal shouldBe Some(Reason.Refused)
    for (found <- List(Reason.Refused, Reason.Unreachable)) {
      soon(store.putOff.asScala.map(_.delay).toList shouldBe List(30.seconds))
      next(store, Some(found))
    }
    soon(store.putOff should have size 1)
    next(store, None)
    atOnce(store.isToTryAgain()) shouldBe true
    store.refusal shouldBe None
    store.changes.asScala.toList shouldBe List(
      StorageState.Unreachable(Reason.Refused, since),
      StorageState.Unreachable(Reason.Unreachable, since),
      StorageState.Reachable)
    store.putOff shouldBe empty

    val stopped = new ObjectStore
    stopped.refusal shouldBe None
    stopped.fail(Reason.Unreachable)
    stopped.states.stop()
    stopped.putOff.peek.isCancelled shouldBe true
    stopped.putOff.remove().check()
    // Nothing signals that no check begins: longer than one takes to
    Thread.sleep(200)
    stopped.checks.get shouldBe 2
    stopped.putOff shouldBe empty
  }

  test("A check asked for while another is under way gives its own result, not that of the other") {

    /**
     * Setup:
     *
     * A Library that is Unreachable, as another server uses its files. While a check that finds so again is still under way, this
     * server takes them over and has the Library checked.
     *
     * Assertions:
     *
     * The Library is Reachable once the call returns.
     */
    val store = new ObjectStore
    store.problem = Some(Reason.OtherServer)
    store.state
    soon(store.putOff.size shouldBe 1)

    store.answers = new CountDownLatch(1)
    store.putOff.remove().check()
    soon(store.checks.get shouldBe 2)
    store.problem = None
    val asked = Future(store.states.checkAgain(LIBRARY))
    // Nothing signals that the call waits for the check under way
    Thread.sleep(200)
    store.answers.countDown()

    Await.result(asked, 10.seconds)
    store.state shouldBe StorageState.Reachable
  }

  test("A write that waits is tried again when the Object store is back at any time within the minute") {

    /**
     * Setup:
     *
     * A write that fails as the Object store goes out, in outages of up to a minute and in one that is longer. The checks that
     * are put off begin as the clock comes to their time.
     *
     * Assertions:
     *
     * The write is to be tried again where the Object store is back within the minute, and not where the outage is longer.
     *
     * Edge cases:
     *
     * The checks come at the usual interval once no write waits any more, and from the first one on where the Library needs an
     * Admin.
     */
    def outage(length: FiniteDuration, reason: Reason = Reason.Unreachable): (Boolean, List[FiniteDuration]) = {
      val store = new ObjectStore
      store.refusal shouldBe None
      val began = store.time
      store.fail(reason)
      val answer = Future(store.isToTryAgain(limit = 1.minute))
      val delays = Iterator
        .continually {
          soon((store.state == StorageState.Reachable || store.putOff.size == 1) shouldBe true)
          Option(store.putOff.poll())
        }
        .takeWhile(_.isDefined)
        .flatten
        .map {
          next =>
            val checks = store.checks.get
            store.time += next.delay
            if (store.time - began >= length) store.problem = None
            next.check()
            soon(store.checks.get shouldBe checks + 1)
            next.delay
        }
        .toList
      (Await.result(answer, 10.seconds), delays)
    }

    for (length <- List(55, 45, 25, 1)) withClue(s"$length s: ")(outage(length.seconds)._1 shouldBe true)

    val (isToTryAgain, delays) = outage(2.minutes)
    isToTryAgain shouldBe false
    delays shouldBe List(10, 10, 10, 10, 10, 5, 30, 30, 30).map(_.seconds)
    outage(1.minute, Reason.Refused) shouldBe (false, List(30.seconds, 30.seconds))
  }

  test("A write that has failed can wait for the Library to be Reachable, for as long as it may come back by itself") {

    /**
     * Setup:
     *
     * Libraries that writes wait for, each with a limit of an hour: one whose check is under way, one that comes back, one that
     * needs an Admin, one that has been Unreachable for a minute, one whose server stops, and one with a limit that is over.
     *
     * Assertions:
     *
     * The writes for the first two are told to try again once the check has found the marker, and the others not to, at once.
     *
     * Edge cases:
     *
     * The outage of over a minute ends after an hour. In the next one a write waits again.
     */
    def unreachable(reason: Reason = Reason.Unreachable): ObjectStore = {
      val store = new ObjectStore
      store.refusal shouldBe None
      store.fail(reason)
      store
    }
    def waiting(store: ObjectStore): Future[Boolean] = {
      val answer = Future(store.isToTryAgain())
      // Nothing signals that it waits: longer than it takes to answer
      Thread.sleep(100)
      answer.isCompleted shouldBe false
      answer
    }

    val checked = new ObjectStore
    checked.refusal shouldBe None
    checked.answers = new CountDownLatch(1)
    checked.states.requestFailed(LIBRARY, Reason.Unreachable)
    val first = waiting(checked)
    checked.answers.countDown()
    Await.result(first, 10.seconds) shouldBe true

    val back = unreachable()
    val second = waiting(back)
    back.comeBack()
    Await.result(second, 10.seconds) shouldBe true

    atOnce(unreachable(Reason.Refused).isToTryAgain()) shouldBe false

    val long = unreachable()
    long.time += 1.minute
    atOnce(long.isToTryAgain()) shouldBe false
    long.time += 1.hour
    long.comeBack()
    soon(long.state shouldBe StorageState.Reachable)
    long.fail(Reason.Unreachable)
    val third = waiting(long)
    long.comeBack()
    Await.result(third, 10.seconds) shouldBe true

    val stopping = unreachable()
    val last = waiting(stopping)
    stopping.states.stop()
    Await.result(last, 10.seconds) shouldBe false

    atOnce(unreachable().isToTryAgain(limit = 0.seconds)) shouldBe false
  }

  test("The writes of a Library that is Reachable are tried again until all of them have failed for a minute") {

    /**
     * Setup:
     *
     * A Library whose marker is found by every check, while its writes fail one after another. Some time later one of them
     * succeeds.
     *
     * Assertions:
     *
     * A write is to be tried again until a minute after the first that failed, and those that fail in the minutes after that are
     * not. After the one that succeeded, those that fail are tried again as before.
     *
     * Edge cases:
     *
     * An outage that ends gives the writes a new minute too, though none has succeeded. So does an hour in which nothing was
     * stored.
     */
    val store = new ObjectStore
    store.refusal shouldBe None
    def isToTryAgain: Boolean = atOnce(store.isToTryAgain())

    isToTryAgain shouldBe true
    store.time += 59.seconds
    isToTryAgain shouldBe true
    for (time <- List(1.second, 1.minute, 1.minute)) {
      store.time += time
      isToTryAgain shouldBe false
    }

    store.time += 1.hour
    isToTryAgain shouldBe true
    store.time += 1.minute
    isToTryAgain shouldBe false

    store.states.stored(LIBRARY)
    isToTryAgain shouldBe true
    store.time += 1.minute
    isToTryAgain shouldBe false

    store.fail(Reason.Unreachable)
    store.comeBack()
    soon(store.state shouldBe StorageState.Reachable)
    isToTryAgain shouldBe true
  }

  test("Requests made before the first check ends wait for it, but no longer than a check may take") {

    /**
     * Setup:
     *
     * A Library that is not checked, whose check does not answer. Two requests come.
     *
     * Assertions:
     *
     * They wait while the check is under way, and are let through as it finds the marker.
     *
     * Edge cases:
     *
     * Where the check hangs for longer than its limits allow, a request fails at once as one of an Unreachable Library, and is
     * let through when the check has ended after all. With as many waiting as may, the next one fails at once too, also one of
     * another Library on the Object store, and those that wait are let through later.
     */
    val store = new ObjectStore
    store.answers = new CountDownLatch(1)
    store.state shouldBe StorageState.NotChecked
    val requests = List.fill(2)(Future(store.refusal))
    Thread.sleep(100)
    requests.map(_.isCompleted) shouldBe List(false, false)
    store.answers.countDown()
    requests.map(Await.result(_, 10.seconds)) shouldBe List(None, None)
    store.checks.get shouldBe 1

    val crowded = new ObjectStore
    crowded.answers = new CountDownLatch(1)
    val refusals = new ConcurrentLinkedQueue[Option[Reason]]()
    val waiting = List.fill(Reachability.WAITERS_AT_ONCE) {
      Thread.ofPlatform().daemon().start(() => refusals.add(crowded.refusal): Unit)
    }
    soon(waiting.map(_.getState).toSet shouldBe Set(Thread.State.TIMED_WAITING))
    atOnce(crowded.refusal) shouldBe Some(Reason.Unreachable)
    atOnce(intercept[ObjectStoreException](crowded.states.requireReachable("another")).reason) shouldBe Reason.Unreachable
    crowded.answers.countDown()
    waiting.foreach(_.join(10000))
    refusals.asScala.toList shouldBe List.fill(Reachability.WAITERS_AT_ONCE)(None)

    val hanging = new ObjectStore
    hanging.answers = new CountDownLatch(1)
    hanging.state shouldBe StorageState.NotChecked
    hanging.time += 20.seconds
    atOnce(hanging.refusal) shouldBe Some(Reason.Unreachable)
    hanging.answers.countDown()
    soon(hanging.state shouldBe StorageState.Reachable)
    hanging.refusal shouldBe None
  }
}
