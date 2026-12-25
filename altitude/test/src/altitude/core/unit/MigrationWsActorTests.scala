package altitude.core.unit

import altitude.test.TestFocus
import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.apache.pekko.actor.typed.ActorSystem
import org.scalatest.BeforeAndAfterEach
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

import altitude.core.actors.MigrationFeed
import altitude.core.actors.MigrationWsActor
import altitude.core.models.MigrationState
import altitude.core.models.MigrationStatus
import altitude.core.models.StepMessage
import altitude.core.models.StepState
import altitude.core.models.StepStatus
import altitude.core.service.ProgressService.REPORT_AFTER

/**
 * The actor of the migration feed, told of the steps through `MigrationFeed`, on an actor system whose clock the test moves, with
 * pages that keep what they are sent
 */
@DoNotDiscover class MigrationWsActorTests extends funsuite.AnyFunSuite with TestFocus with BeforeAndAfterEach {
  import MigrationWsActor.PUSH_AFTER

  private val START = Instant.parse("2026-12-24T14:02:00Z")

  // A build that is two versions ahead, on SQLite
  private val plan = MigrationStatus(
    MigrationState.Waiting,
    snapshot = None,
    steps = List(
      StepStatus("snapshot", None, StepMessage("Save a copy of the database")),
      StepStatus("move-captions", Some(3), StepMessage("Move captions", Some("This step reads every photo."))),
      StepStatus("add-ratings", Some(4), StepMessage("Add ratings"))
    )
  )

  // The time that the actor reads
  @volatile private var now = START

  private var system: ActorSystem[MigrationWsActor.Command] = scala.compiletime.uninitialized
  private var feed: MigrationFeed = scala.compiletime.uninitialized

  override def beforeEach(): Unit = {
    now = START
    startWith(plan)
  }

  override def afterEach(): Unit = system.terminate()

  private def startWith(status: MigrationStatus): Unit = {
    system = ImportStatusWsActorTests.onManualClock(MigrationWsActor(status, () => now), "migration-test")
    feed = MigrationFeed(system)
  }

  /** A page's socket. A message is on its way to it until [[take]], unless it takes each one at once. */
  private class Page(takesAtOnce: Boolean = true) extends MigrationWsActor.Client {
    private val sent = new LinkedBlockingQueue[(String, Boolean => Unit)]()
    @volatile var isClosed = false

    override def send(text: String)(whenSent: Boolean => Unit): Unit = {
      sent.add((text, whenSent))
      if (takesAtOnce) whenSent(true)
    }

    override def close(): Unit = isClosed = true

    /** Takes the next message, and tells the actor whether it was sent. Fails if none comes. */
    def take(isSent: Boolean = true): ujson.Value = {
      val (text, whenSent) =
        Option(sent.poll(10, TimeUnit.SECONDS)).getOrElse(throw new AssertionError("The page was sent nothing"))
      if (!takesAtOnce) whenSent(isSent)
      ujson.read(text)
    }

    /** How many messages the page was sent and has not taken */
    def waiting: Int = sent.size

    /** Every message not taken yet */
    def taken(): List[ujson.Value] = {
      val messages = new java.util.ArrayList[(String, Boolean => Unit)]()
      sent.drainTo(messages)
      messages.asScala.toList.map((text, _) => ujson.read(text))
    }
  }

  private def opened(page: Page = Page()): Page = {
    system ! MigrationWsActor.AddClient(page)
    page
  }

  /** What a page is sent as it opens, once the actor has handled everything told so far */
  private def told: ujson.Value = opened().take()

  /** Lets `duration` pass, which fires the timers due by then. The actor has handled everything before and after that. */
  private def after(duration: FiniteDuration): Unit = {
    told: Unit
    now = now.plusMillis(duration.toMillis)
    ImportStatusWsActorTests.timePasses(system, duration)
    told: Unit
  }

  private def in(state: MigrationState): Unit = system ! MigrationWsActor.Changed((status, _) => status.in(state))

  /** The fields of the step at `index` */
  private def step(message: ujson.Value, index: Int): ujson.Obj = message("steps")(index).obj

  test("A new socket is sent the whole plan at once, with the steps that have not begun") {

    /**
     * Setup:
     *
     * A Migration of two versions that a stop cut off in a step of the first, after 2 of its 5 items. A page opens before the
     * Migration goes on, and another once it has saved one item more, half a minute later.
     *
     * Assertions:
     *
     * The first page is sent every step with its message, also the last one, and nothing is under way. The second is sent the
     * step under way with its counts, the time it first began, and when and from where it went on. Each count and time is a
     * number.
     *
     * Edge cases:
     *
     * The copy of the database, made before the stop, belongs to no version and has no times.
     */
    val began = START.minusSeconds(3600)
    val copy = "altitude-v2-2026-12-24-1302.db"
    startWith(
      plan.copy(
        snapshot = Some(copy),
        steps = List(
          plan.steps(0).copy(state = StepState.Finished),
          plan.steps(1).copy(done = 2, total = Some(5), startedAt = Some(began)),
          plan.steps(2))
      ))

    def message(state: String, at: Instant, captions: String): ujson.Value = ujson.read(s"""{
      "state": "$state", "now": ${at.toEpochMilli}, "snapshot": "$copy",
      "steps": [
        { "key": "snapshot", "version": null, "state": "finished",
          "message": { "title": "Save a copy of the database", "detail": null },
          "done": 0, "total": null,
          "started_at": null, "ended_at": null, "resumed_at": null, "resumed_from": null },
        { "key": "move-captions", "version": 3,
          "message": { "title": "Move captions", "detail": "This step reads every photo." },
          "total": 5, "started_at": ${began.toEpochMilli}, "ended_at": null, $captions },
        { "key": "add-ratings", "version": 4, "state": "waiting",
          "message": { "title": "Add ratings", "detail": null },
          "done": 0, "total": null,
          "started_at": null, "ended_at": null, "resumed_at": null, "resumed_from": null }
      ] }""")

    told shouldBe message("waiting", START, """"state": "waiting", "done": 2, "resumed_at": null, "resumed_from": null""")

    in(MigrationState.Running)
    feed.step(3, "move-captions") {
      counts =>
        counts.advance(2)
        counts.expect(5)
        counts.advance()
        after(30.seconds)
        told shouldBe message(
          "running",
          START.plusSeconds(30),
          s""""state": "running", "done": 3, "resumed_at": ${START.toEpochMilli}, "resumed_from": 2""")
    }
  }

  test("Many reports become at most one message a second, and the last state is always sent") {

    /**
     * Setup:
     *
     * Two open pages, one of which does not take its messages. A step reports its counts four times a second for five seconds,
     * and finishes. Then the Migration is done.
     *
     * Assertions:
     *
     * The first page is sent at most one message a second while the step counts, and then the last state. With no further change
     * it is sent nothing more.
     *
     * Edge cases:
     *
     * The slow page holds up neither the step nor the other page. No message is added to the one on its way to it. Once it takes
     * that one, the only other that it is sent is the last state.
     */
    val page = opened()
    page.take()
    val slow = opened(Page(takesAtOnce = false))

    in(MigrationState.Running)
    feed.step(3, "move-captions") {
      counts =>
        counts.expect(20)
        for (_ <- 1 to 20) {
          counts.advance()
          after(REPORT_AFTER)
        }
    }
    val whileCounting = page.taken()
    whileCounting.size should ((be >= 3).and(be <= 5))
    whileCounting.map(step(_, 1)("done").num) shouldBe sorted

    in(MigrationState.Starting)
    after(PUSH_AFTER)
    val last = page.taken().last
    last("state").str shouldBe "starting"
    step(last, 1)("state").str shouldBe "finished"
    step(last, 1)("done").num shouldBe 20
    step(last, 1)("ended_at").num shouldBe START.plusSeconds(5).toEpochMilli

    slow.waiting shouldBe 1
    slow.take()("state").str shouldBe "waiting"
    after(PUSH_AFTER)
    slow.take()("steps") shouldBe last("steps")
    after(PUSH_AFTER * 2)
    slow.waiting shouldBe 0
    page.waiting shouldBe 0
  }

  test("A step silent for hours still shows as running, and a failed one gives no reason") {

    /**
     * Setup:
     *
     * An open page. A step saves 3 of its 5 items, says nothing for three hours, and fails. A minute later an Admin tries again.
     *
     * Assertions:
     *
     * The step shows as running throughout the silence. Then the Migration and that step show as failed, with the 3 items, and
     * the next step still waits. No message holds the text of the failure.
     *
     * Edge cases:
     *
     * The second try goes on from the 3 items, so its speed can be measured from its own start. A copy of the database that fails
     * shows as failed too, and has no name.
     */
    val page = opened()
    in(MigrationState.Running)
    val reason = "No space left on /data"

    val thrown = intercept[RuntimeException](feed.step(3, "move-captions") {
      counts =>
        counts.expect(5)
        counts.advance(3)
        after(REPORT_AFTER)
        after(3.hours)
        step(told, 1)("state").str shouldBe "running"
        throw new RuntimeException(reason)
    })
    thrown.getMessage shouldBe reason
    in(MigrationState.Failed)
    after(PUSH_AFTER)

    val failed = page.taken()
    failed.last("state").str shouldBe "failed"
    failed.last("steps").arr.map(_("state").str) shouldBe List("waiting", "failed", "waiting")
    step(failed.last, 1)("done").num shouldBe 3
    failed.mkString shouldNot include(reason)

    after(1.minute)
    in(MigrationState.Running)
    feed.step(3, "move-captions") {
      _ =>
        val again = step(told, 1)
        again("state").str shouldBe "running"
        again("started_at").num shouldBe START.toEpochMilli
        again("resumed_at").num shouldBe now.toEpochMilli
        again("resumed_from").num shouldBe 3
    }

    intercept[RuntimeException](feed.snapshot(throw new RuntimeException(reason)))
    in(MigrationState.Failed)
    step(told, 0)("state").str shouldBe "failed"
    told("snapshot") shouldBe ujson.Null
  }

  test("A page whose socket fails is dropped, and the others go on") {

    /**
     * Setup:
     *
     * Two open pages. The socket of one breaks while a message is on its way to it.
     *
     * Assertions:
     *
     * That socket is closed and is sent nothing more. The other page is sent the next change.
     */
    val broken = opened(Page(takesAtOnce = false))
    val page = opened()
    page.take()

    broken.take(isSent = false)
    in(MigrationState.Running)
    after(PUSH_AFTER)

    broken.isClosed shouldBe true
    broken.waiting shouldBe 0
    page.take()("state").str shouldBe "running"
  }
}
