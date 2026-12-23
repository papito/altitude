package altitude.core.unit

import altitude.test.LoggedLine
import altitude.test.TestFocus
import ch.qos.logback.classic.Level
import java.util.concurrent.ConcurrentLinkedQueue
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.scalatest.BeforeAndAfterEach
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Failure

import altitude.core.models.Report
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState
import altitude.core.service.ProgressService
import altitude.core.service.TaskOf

/**
 * The progress service on an actor system whose clock the test moves, so a handle's timer fires on the test's thread as the time
 * passes. A listener keeps every report.
 */
@DoNotDiscover class ProgressServiceTests extends funsuite.AnyFunSuite with TestFocus with BeforeAndAfterEach {
  import ProgressService.REPORT_AFTER

  private val scan =
    TaskOf(TaskClass.WatchFolder, TaskPhase.Scanning, TaskScope.Library("library"), label = Some("Camera uploads"))

  private var system: ActorSystem[Nothing] = scala.compiletime.uninitialized
  private var progress: ProgressService = scala.compiletime.uninitialized
  private var reports: ConcurrentLinkedQueue[Report] = scala.compiletime.uninitialized

  override def beforeEach(): Unit = {
    system = ImportStatusWsActorTests.onManualClock(Behaviors.empty[Nothing], "progress-service-test")
    progress = ProgressService(system)
    reports = new ConcurrentLinkedQueue[Report]()
    progress.onReport(reports.add(_))
  }

  override def afterEach(): Unit = system.terminate()

  /** Every report sent that has not been taken yet, in the order sent */
  private def taken(): List[Report] = Iterator.continually(reports.poll()).takeWhile(_ != null).toList

  /** The counts and the state of each report not taken yet */
  private def told(): List[(Long, Option[Long], TaskState)] = taken().map(report => (report.done, report.total, report.state))

  private def after(duration: FiniteDuration): Unit = ImportStatusWsActorTests.timePasses(system, duration)

  test("Many advances make one report, and the last change is sent") {

    /**
     * Setup:
     *
     * A task that is started, expects 5,000 files, and is advanced 4,000 times in all by four threads at once. Later it is
     * advanced once more.
     *
     * Assertions:
     *
     * The task is reported as it starts, running, with nothing done and no total. The advances send nothing until the handle's
     * wait has passed, and then one report with all 4,000 and the total. The later advance is sent after another wait.
     *
     * Edge cases:
     *
     * The reports name one task of the class, phase, scope and label given, each with a higher `seq` than the one before. With no
     * further change nothing more is sent. A second task has another ID.
     */
    val handle = progress.start(scan)
    val started = taken()
    val first = started.head
    started shouldBe List(
      Report(first.id, scan.taskClass, scan.phase, scan.scope, scan.label, done = 0, None, TaskState.Running, first.seq))

    handle.expect(5000)
    val threads = (1 to 4).map(_ => Thread.ofPlatform().start(() => (1 to 1000).foreach(_ => handle.advance())))
    threads.foreach(_.join(10000))
    taken() shouldBe empty

    after(REPORT_AFTER)
    val counted = taken()
    counted.map(_.copy(seq = 0)) shouldBe List(first.copy(done = 4000, total = Some(5000), seq = 0))

    handle.advance(2)
    taken() shouldBe empty
    after(REPORT_AFTER)
    val last = taken()
    last.map(_.copy(seq = 0)) shouldBe List(first.copy(done = 4002, total = Some(5000), seq = 0))
    val seqs = (started ++ counted ++ last).map(_.seq)
    seqs shouldBe seqs.distinct.sorted

    after(REPORT_AFTER * 2)
    taken() shouldBe empty

    progress.start(scan)
    taken().map(_.id) should not contain first.id
  }

  test("`track` ends the task as finished when the work returns, and as failed when it throws") {

    /**
     * Setup:
     *
     * Tracked work that advances its task and returns a value, then tracked work that expects 8 files, advances by 2 and throws.
     *
     * Assertions:
     *
     * The first call answers the work's value, and its task ends as finished with what it counted. The second throws the work's
     * own exception, and its task ends as failed with the counts as the work left them.
     *
     * Edge cases:
     *
     * Each end is reported at once. Work tracked with `isReported = false` still answers its value, and nothing is reported of
     * it, at once or after the handle's wait.
     */
    progress.track(scan) {
      handle =>
        handle.advance(3)
        "found"
    } shouldBe "found"
    told() shouldBe List((0, None, TaskState.Running), (3, None, TaskState.Finished))

    val failure = new IllegalStateException("The directory is gone")
    val thrown = the[IllegalStateException] thrownBy progress.track[Unit](scan) {
      handle =>
        handle.expect(8)
        handle.advance(2)
        throw failure
    }
    (thrown should be).theSameInstanceAs(failure)
    told() shouldBe List((0, None, TaskState.Running), (2, Some(8), TaskState.Failed))

    progress.track(scan, isReported = false) {
      handle =>
        handle.advance(3)
        "found"
    } shouldBe "found"
    after(REPORT_AFTER)
    taken() shouldBe empty
  }

  test("`trackAsync` ends the task when the work's future does, as failed if the future fails") {

    /**
     * Setup:
     *
     * Tracked work that advances its task and answers an incomplete future, which later fails. Then tracked work whose future
     * succeeds.
     *
     * Assertions:
     *
     * The first task is still running once the work has answered its future. When the future fails, the task ends as failed, and
     * the tracked future fails with the same exception. The second task ends as finished, and its future has the work's value.
     *
     * Edge cases:
     *
     * `track` compiles for work that answers a plain value, but not a future.
     */
    given ExecutionContext = ExecutionContext.parasitic
    val work = Promise[String]()
    val tracked = progress.trackAsync(scan) {
      handle =>
        handle.advance()
        work.future
    }
    told() shouldBe List((0, None, TaskState.Running))

    val failure = new IllegalStateException("The directory is gone")
    work.failure(failure)
    Await.ready(tracked, 10.seconds).value shouldBe Some(Failure(failure))
    told() shouldBe List((1, None, TaskState.Failed))

    Await.result(progress.trackAsync(scan)(_ => Future.successful("moved")), 10.seconds) shouldBe "moved"
    told() shouldBe List((0, None, TaskState.Running), (0, None, TaskState.Finished))

    assertCompiles("progress.track(scan)(_ => 1)")
    assertDoesNotCompile("progress.track(scan)(_ => Future.successful(1))")
  }

  test("Nothing is sent after the end") {

    /**
     * Setup:
     *
     * A started task that is advanced and then ended before its handle's wait has passed. It is then advanced, given a total and
     * ended again, as failed.
     *
     * Assertions:
     *
     * The end is reported at once with what was counted. Nothing follows it: neither the report that the first advance was
     * waiting for, nor any later call to the handle.
     */
    val handle = progress.start(scan)
    handle.advance(4)
    handle.end()
    told() shouldBe List((0, None, TaskState.Running), (4, None, TaskState.Finished))

    handle.advance()
    handle.expect(9)
    handle.end(TaskState.Failed)
    after(REPORT_AFTER * 2)
    taken() shouldBe empty
  }

  test("A listener's exception does not reach the work") {

    /**
     * Setup:
     *
     * A listener that throws on every report, registered before another that keeps them. Tracked work advances its task, lets the
     * handle's wait pass and returns a value.
     *
     * Assertions:
     *
     * The call answers the work's value: no listener's exception reaches the work, whether the report is sent at the start, by
     * the timer or at the end.
     *
     * Edge cases:
     *
     * The listener registered after the failing one is still sent all three reports, and each failure is logged as a warning.
     */
    val later = new ConcurrentLinkedQueue[Report]()
    progress.onReport(_ => throw new IllegalStateException("The listener is broken"))
    progress.onReport(later.add(_))

    val lines = LoggedLine.during {
      progress.track(scan) {
        handle =>
          handle.advance()
          after(REPORT_AFTER)
          "done"
      } shouldBe "done"
    }

    later.asScala.toList shouldBe taken()
    later.asScala.map(_.state).toList shouldBe List(TaskState.Running, TaskState.Running, TaskState.Finished)
    lines.count(_.level == Level.WARN) shouldBe 3
  }
}
