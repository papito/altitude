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

final case class TaskOf(taskClass: TaskClass, phase: TaskPhase, scope: TaskScope, label: Option[String])

sealed trait TaskHandle:
  def advance(items: Long = 1): Unit

  def expect(items: Long): Unit

  def end(state: TaskState = TaskState.Finished): Unit

object TaskHandle:
  val none: TaskHandle = new TaskHandle:
    def advance(items: Long): Unit = ()
    def expect(items: Long): Unit = ()
    def end(state: TaskState): Unit = ()

object ProgressService:
  val REPORT_AFTER: FiniteDuration = 250.millis

class ProgressService(actorSystem: ActorSystem[?]):
  import ProgressService.REPORT_AFTER

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val listeners = CopyOnWriteArrayList[Report => Unit]()

  def track[A](of: TaskOf, isReported: Boolean = true)(work: TaskHandle => A)(using NotGiven[A <:< Future[?]]): A =
    val handle = if isReported then start(of) else TaskHandle.none
    val result = failing(handle)(work(handle))
    handle.end()
    result

  def trackAsync[A](of: TaskOf)(work: TaskHandle => Future[A])(using ExecutionContext): Future[A] =
    val handle = start(of)
    failing(handle)(work(handle))
      .andThen(outcome => handle.end(if outcome.isSuccess then TaskState.Finished else TaskState.Failed))

  def start(of: TaskOf): TaskHandle =
    val handle = Reporting(of)
    handle.report()
    handle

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
          isArmed = true
          try actorSystem.scheduler.scheduleOnce(REPORT_AFTER, () => fired())(actorSystem.executionContext): Unit
          catch case NonFatal(e) => logger.warn(s"Task $id will not report again until it ends: its timer was refused", e)
    }

    private def fired(): Unit = synchronized {
      isArmed = false
      if isRunning then report()
    }
