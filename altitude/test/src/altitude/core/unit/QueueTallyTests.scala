package altitude.core.unit

import altitude.test.TestFocus
import java.util.concurrent.ConcurrentLinkedQueue
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.scalatest.BeforeAndAfterEach
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.FiniteDuration

import altitude.core.models.Report
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState
import altitude.core.pipeline.QueueTally
import altitude.core.service.ProgressService

/**
 * A tally of the `Refreshing` phase over a progress service whose clock the test moves, as in [[ProgressServiceTests]]. A
 * listener keeps every report.
 */
@DoNotDiscover class QueueTallyTests extends funsuite.AnyFunSuite with TestFocus with BeforeAndAfterEach {
  import ProgressService.REPORT_AFTER

  private val library = TaskScope.Library("library")

  private var system: ActorSystem[Nothing] = scala.compiletime.uninitialized
  private var tally: QueueTally = scala.compiletime.uninitialized
  private var reports: ConcurrentLinkedQueue[Report] = scala.compiletime.uninitialized

  override def beforeEach(): Unit = {
    system = ImportStatusWsActorTests.onManualClock(Behaviors.empty[Nothing], "queue-tally-test")
    val progress = ProgressService(system)
    reports = new ConcurrentLinkedQueue[Report]()
    progress.onReport(reports.add(_))
    tally = QueueTally(progress, TaskClass.ExternalFolder, TaskPhase.Refreshing)
  }

  override def afterEach(): Unit = system.terminate()

  /** Every report sent since the last call, in the order sent */
  private def sent(): List[Report] = Iterator.continually(reports.poll()).takeWhile(_ != null).toList

  /** The counts and the state of each report sent since the last call */
  private def told(): List[(Long, Option[Long], TaskState)] = sent().map(report => (report.done, report.total, report.state))

  private def after(duration: FiniteDuration): Unit = ImportStatusWsActorTests.timePasses(system, duration)

  test("A key's items are one task from the first taken to the last settled, and the next item taken starts another") {

    /**
     * Setup:
     *
     * A tally that is handed 3 items of a key and then 2 more. 4 of them settle, then the last. Later 1 more item of the key is
     * taken and settles.
     *
     * Assertions:
     *
     * The first items start one task of the tally's class and phase, with the scope and the label given. It expects all 5, is
     * still running with 4 done, and ends as finished with 5 of 5 as the last settles. The item taken afterwards is another task,
     * which ends as it settles.
     *
     * Edge cases:
     *
     * Taking no items starts no task.
     */
    tally.taken("folder", library, Some("Archive"), items = 0)
    sent() shouldBe empty

    tally.taken("folder", library, Some("Archive"), items = 3)
    val started = sent()
    val first = started.head
    started shouldBe List(
      Report(
        first.id,
        TaskClass.ExternalFolder,
        TaskPhase.Refreshing,
        library,
        Some("Archive"),
        done = 0,
        total = None,
        TaskState.Running,
        first.seq))

    tally.taken("folder", library, Some("Archive"), items = 2)
    tally.settled("folder", items = 4)
    after(REPORT_AFTER)
    val counted = sent()
    counted.map(report => (report.id, report.done, report.total, report.state)) shouldBe
      List((first.id, 4, Some(5), TaskState.Running))

    tally.settled("folder")
    val ended = sent()
    ended.map(report => (report.id, report.done, report.total, report.state)) shouldBe
      List((first.id, 5, Some(5), TaskState.Finished))

    tally.taken("folder", library, Some("Archive"), items = 1)
    tally.settled("folder")
    val next = sent()
    next.map(_.id).distinct should have size 1
    next.head.id should not be first.id
    next.map(report => (report.done, report.total, report.state)) shouldBe
      List((0, None, TaskState.Running), (1, Some(1), TaskState.Finished))
  }

  test("Two keys at once are two tasks, each ending with its own last item") {

    /**
     * Setup:
     *
     * A tally that is handed 2 items of one key and 1 of another, each with its own scope and label. The second key's item
     * settles, and then the first key's two.
     *
     * Assertions:
     *
     * Each key starts a task with its own scope and label. The second key's task ends as finished with 1 of 1 while the first is
     * still running, and the first ends with 2 of 2 only once its own items have settled.
     */
    val other = TaskScope.Library("other library")
    tally.taken("folder", library, Some("Archive"), items = 2)
    tally.taken("other folder", other, Some("Scans"), items = 1)
    val started = sent()
    started.map(report => (report.scope, report.label, report.state)) shouldBe
      List((library, Some("Archive"), TaskState.Running), (other, Some("Scans"), TaskState.Running))
    val List(first, second) = started.map(_.id)
    first should not be second

    tally.settled("other folder")
    sent().map(report => (report.id, report.done, report.total, report.state)) shouldBe
      List((second, 1, Some(1), TaskState.Finished))

    tally.settled("folder", items = 2)
    sent().map(report => (report.id, report.done, report.total, report.state)) shouldBe
      List((first, 2, Some(2), TaskState.Finished))
  }

  test("Lost items lower the total and can end the task") {

    /**
     * Setup:
     *
     * A tally that is handed 5 items of a key. 1 settles, 2 are lost, 1 more settles, and the last is lost. Then 3 items of
     * another key are taken, and all 3 are lost.
     *
     * Assertions:
     *
     * The first losses lower the task's total to 3 while it runs. The last loss ends it as finished, with 2 of 2. A task whose
     * items are all lost ends as finished with 0 of 0.
     */
    tally.taken("folder", library, Some("Archive"), items = 5)
    tally.settled("folder")
    tally.lost("folder", items = 2)
    tally.settled("folder")
    after(REPORT_AFTER)
    told() shouldBe List((0, None, TaskState.Running), (2, Some(3), TaskState.Running))

    tally.lost("folder", items = 1)
    told() shouldBe List((2, Some(2), TaskState.Finished))

    tally.taken("other folder", library, None, items = 3)
    tally.lost("other folder", items = 3)
    told() shouldBe List((0, None, TaskState.Running), (0, Some(0), TaskState.Finished))
  }

  test("`failAll` ends every task as failed, and a call for a key with no task does nothing") {

    /**
     * Setup:
     *
     * A tally that is handed 3 items of one key, of which 1 settles, and 2 of another. All tasks are then failed. Afterwards
     * items of one key settle and the other's are lost, items of a key that was never taken settle and are lost, and `failAll` is
     * called again.
     *
     * Assertions:
     *
     * Both tasks end as failed at once, with the counts they had. The later calls report nothing, at once or after the handle's
     * wait, and none throws. An item taken after the failure starts a new task.
     *
     * Edge cases:
     *
     * When more items settle than were taken, the task ends as finished at its total, and a later settle is not counted.
     */
    tally.taken("folder", library, Some("Archive"), items = 3)
    tally.settled("folder")
    tally.taken("other folder", library, Some("Scans"), items = 2)
    val started = sent().map(_.id)

    tally.failAll()
    sent().map(report => (report.id, report.done, report.total, report.state)) shouldBe
      List((started(0), 1, Some(3), TaskState.Failed), (started(1), 0, Some(2), TaskState.Failed))

    tally.settled("folder", items = 2)
    tally.lost("other folder", items = 2)
    tally.settled("unknown folder")
    tally.lost("unknown folder", items = 4)
    tally.failAll()
    after(REPORT_AFTER * 2)
    sent() shouldBe empty

    tally.taken("folder", library, Some("Archive"), items = 2)
    tally.settled("folder", items = 5)
    val restarted = sent()
    restarted.map(_.id) should contain noElementsOf started
    restarted.map(report => (report.done, report.total, report.state)) shouldBe
      List((0, None, TaskState.Running), (2, Some(2), TaskState.Finished))
    tally.settled("folder")
    sent() shouldBe empty
  }

  test("Items taken and settled by several threads at once are each counted once") {

    /**
     * Setup:
     *
     * Four threads that each take one item of the same key and settle it, 1,000 times over.
     *
     * Assertions:
     *
     * Every task that was started has ended as finished with all of its total done, and together the tasks count all 4,000 items:
     * no task ended while an item just taken was still to settle.
     */
    val threads = (1 to 4).map {
      _ =>
        Thread.ofPlatform().start {
          () =>
            (1 to 1000).foreach {
              _ =>
                tally.taken("folder", library, Some("Archive"), items = 1)
                tally.settled("folder")
            }
        }
    }
    threads.foreach(_.join(10000))

    val last = sent().groupBy(_.id).values.map(_.maxBy(_.seq)).toList
    all(last.map(_.state)) shouldBe TaskState.Finished
    all(last.map(report => report.total.map(_ - report.done))) shouldBe Some(0)
    last.map(_.done).sum shouldBe 4000
  }
}
