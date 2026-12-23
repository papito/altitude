package altitude.core.service

import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.apache.pekko.actor.typed.ActorSystem
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.NotGiven
import scala.util.control.NonFatal

import altitude.core.models.Report
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState

/** What stays the same about a Background task while it lasts. `label` is a user's text, never a path on the server. */
final case class TaskOf(taskClass: TaskClass, phase: TaskPhase, scope: TaskScope, label: Option[String])

/**
 * Counts one Background task and reports it (**How a process reports**, `docs/progress.md`). Every method may be called from any
 * thread and never throws. Once the task has ended, a call does nothing.
 */
sealed trait TaskHandle:
  /** Adds to the items done */
  def advance(items: Long = 1): Unit

  /** Adds to the total. A task has none until the first call. */
  def expect(items: Long): Unit

  /** Reports the counts and `state` at once, as the task's last report */
  def end(state: TaskState = TaskState.Finished): Unit

object TaskHandle:
  /** Counts and reports nothing, for work that nobody asked for */
  val none: TaskHandle = new TaskHandle:
    def advance(items: Long): Unit = ()
    def expect(items: Long): Unit = ()
    def end(state: TaskState): Unit = ()

object ProgressService:
  /** The wait from a task's first unreported change to its report, so a hot loop sends at most 4 a second */
  val REPORT_AFTER: FiniteDuration = 250.millis

/** Makes the handles through which a process reports its Background tasks. Their timers run on `actorSystem`'s scheduler. */
class ProgressService(actorSystem: ActorSystem[?]):
  import ProgressService.REPORT_AFTER

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val listeners = CopyOnWriteArrayList[Report => Unit]()

  /**
   * Runs `work` as a task that ends when it does: finished if it returns, failed if it throws or a `boundary.break` leaves it.
   * Unless `isReported`, there is no task: `work` runs with [[TaskHandle.none]]. Work that answers a `Future` does not compile,
   * as its task would end too soon: use [[trackAsync]]. Work of type `Nothing` compiles only with `A` given.
   */
  def track[A](of: TaskOf, isReported: Boolean = true)(work: TaskHandle => A)(using NotGiven[A <:< Future[?]]): A =
    val handle = if isReported then start(of) else TaskHandle.none
    val result = failing(handle)(work(handle))
    handle.end()
    result

  /** Like [[track]], but the task ends when the future of `work` does: failed if the future fails or `work` itself throws */
  def trackAsync[A](of: TaskOf)(work: TaskHandle => Future[A])(using ExecutionContext): Future[A] =
    val handle = start(of)
    failing(handle)(work(handle))
      .andThen(outcome => handle.end(if outcome.isSuccess then TaskState.Finished else TaskState.Failed))

  /** Starts a task that its caller ends. It is reported at once, as running with nothing done and no total. */
  def start(of: TaskOf): TaskHandle =
    val handle = Reporting(of)
    handle.report()
    handle

  /**
   * Sends `listener` every report from now on. It runs under the handle's lock, on the thread of the work or of the handle's
   * timer, so it must not block. If it throws, that is logged and the other listeners still run.
   */
  def onReport(listener: Report => Unit): Unit = listeners.add(listener): Unit

  private def failing[A](handle: TaskHandle)(work: => A): A =
    try work
    catch
      case failure: Throwable =>
        handle.end(TaskState.Failed)
        throw failure

  private def tell(report: Report): Unit =
    listeners.forEach {
      listener =>
        try listener(report)
        catch case NonFatal(e) => logger.warn(s"A listener failed on a report of task ${report.id}", e)
    }

  /** Its lock keeps the counts consistent and the reports in the order of their `seq` */
  final private class Reporting(of: TaskOf) extends TaskHandle:
    private val id = UUID.randomUUID.toString
    private var done = 0L
    private var total = Option.empty[Long]
    private var state = TaskState.Running
    private var seq = 0L
    private var isArmed = false

    def advance(items: Long): Unit = changed(done += items)

    def expect(items: Long): Unit = changed { total = Some(total.getOrElse(0L) + items) }

    def end(state: TaskState): Unit = synchronized {
      if isRunning then
        this.state = state
        report()
    }

    def report(): Unit = synchronized {
      seq += 1
      tell(Report(id, of.taskClass, of.phase, of.scope, of.label, done, total, state, seq))
    }

    private def isRunning: Boolean = state == TaskState.Running

    private def changed(change: => Unit): Unit = synchronized {
      if isRunning then
        change
        if !isArmed then
          // Stays armed if the scheduler refuses, as a stopped one does: the end still reports the counts
          isArmed = true
          try actorSystem.scheduler.scheduleOnce(REPORT_AFTER, () => fired())(actorSystem.executionContext): Unit
          catch case NonFatal(e) => logger.warn(s"Task $id will not report again until it ends: its timer was refused", e)
    }

    private def fired(): Unit = synchronized {
      isArmed = false
      if isRunning then report()
    }
