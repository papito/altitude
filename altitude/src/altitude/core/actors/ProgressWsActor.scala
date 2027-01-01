package altitude.core.actors

import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.SupervisorStrategy
import org.apache.pekko.actor.typed.scaladsl.AbstractBehavior
import org.apache.pekko.actor.typed.scaladsl.ActorContext
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.actor.typed.scaladsl.TimerScheduler

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import altitude.core.AltitudeActorSystem
import altitude.core.models.Progress
import altitude.core.models.Report
import altitude.core.models.TaskClass
import altitude.core.models.TaskScope
import altitude.core.service.AccountChanges
import altitude.core.service.filestore.StorageState

object ProgressWsActor:
  sealed trait Command

  final case class AddClient(
      repositoryId: String,
      userId: String,
      client: FeedSockets.Client,
      viewer: Progress.Viewer,
      files: StorageState)
    extends AltitudeActorSystem.Command
    with Command

  final case class FilesChanged(repositoryId: String, files: StorageState) extends AltitudeActorSystem.Command with Command

  final case class RemoveClient(repositoryId: String, userId: String, client: FeedSockets.Client)
    extends AltitudeActorSystem.Command
    with Command

  final case class Reported(report: Report) extends AltitudeActorSystem.Command with Command

  final case class CloseAllFor(userId: String, change: AccountChanges.Change) extends AltitudeActorSystem.Command with Command

  final private case class Show(taskId: String) extends Command

  final private case class Stalled(taskId: String) extends Command

  final private case class Drop(taskId: String) extends Command

  final private case class Unlist(taskId: String) extends Command

  final private case class Idle(scope: TaskScope) extends Command

  private case object PushDue extends Command

  val SHOWN_AFTER: FiniteDuration = 1.second

  val PUSH_AFTER: FiniteDuration = 1.second

  val LISTED_FOR: FiniteDuration = 1.minute

  val STALLED_AFTER: FiniteDuration = 2.minutes

  val DROPPED_AFTER: FiniteDuration = 1.hour

  def apply(): Behavior[Command] =
    Behaviors
      .supervise(Behaviors.setup[Command](context => Behaviors.withTimers(timers => new ProgressWsActor(context, timers))))
      .onFailure[Exception](SupervisorStrategy.resume)

class ProgressWsActor(context: ActorContext[ProgressWsActor.Command], timers: TimerScheduler[ProgressWsActor.Command])
  extends AbstractBehavior[ProgressWsActor.Command](context):

  import ProgressWsActor.*

  final private class Known(var task: Progress.Task):
    var isShown = false
    def scope: TaskScope = task.report.scope

  private val sockets = FeedSockets[Progress.Viewer](context.log)

  private val tasks = collection.mutable.LinkedHashMap[String, Known]()

  private val files = collection.mutable.Map[String, StorageState]()

  private val duplicateChecks = collection.mutable.Map[TaskScope, String]()

  private val changed = collection.mutable.Set[TaskScope]()

  override def onMessage(msg: ProgressWsActor.Command): Behavior[ProgressWsActor.Command] =
    msg match
      case FilesChanged(repositoryId, state) =>
        if !files.put(repositoryId, state).exists(_.apiValue == state.apiValue) then changedIn(TaskScope.Library(repositoryId))

      case AddClient(repositoryId, userId, client, viewer, state) =>
        files.getOrElseUpdate(repositoryId, state): Unit
        sockets.sendOrDrop(sockets.add(repositoryId, userId, client, viewer), frame(repositoryId, viewer))

      case Reported(report) =>
        reported(report)

      case Show(taskId) =>
        tasks.get(taskId).filter(_.task.isUnderWay).foreach {
          known =>
            if isIdle(known.scope) then
              timers.cancel(Idle(known.scope))
              clearSums(known.scope)
            known.isShown = true
            changedIn(known.scope)
        }

      case Stalled(taskId) =>
        tasks.get(taskId).foreach {
          known =>
            context.log.debug(s"Task $taskId has not reported for $STALLED_AFTER")
            known.task = known.task.copy(isStalled = true)
            timers.startSingleTimer(taskId, Drop(taskId), DROPPED_AFTER - STALLED_AFTER)
            endedOrStalledIn(known.scope)
            changedIn(known.scope)
        }

      case Drop(taskId) =>
        tasks.remove(taskId).foreach {
          known =>
            val report = known.task.report
            context.log.warn(
              s"Dropping the ${report.taskClass} task $taskId of ${known.scope}: it has not reported for $DROPPED_AFTER")
            changedIn(known.scope)
        }

      case Unlist(taskId) =>
        tasks.get(taskId).foreach {
          known =>
            if known.task.isSummed then known.task = known.task.copy(isListed = false) else tasks.remove(taskId): Unit
            if known.isShown then changedIn(known.scope)
        }

      case Idle(scope) =>
        clearSums(scope)
        changedIn(scope)

      case PushDue =>
        push()

      case CloseAllFor(userId, change) =>
        sockets.closeAllFor(userId, change)

      case RemoveClient(repositoryId, userId, client) =>
        sockets.remove(repositoryId, userId, client)
    Behaviors.same

  private def reported(report: Report): Unit =
    val known = tasks.get(report.id) match
      case Some(known) if !known.task.isUnderWay || report.seq <= known.task.report.seq =>
        context.log.trace(s"Dropped a report of task ${report.id}: it is out of date, or the task has ended")
        return
      case Some(known) =>
        if known.task.isStalled then timers.cancel(Idle(known.scope))
        known.task = known.task.copy(report = report, isStalled = false)
        known
      case None =>
        context.log.debug(s"The ${report.taskClass} task ${report.id} of ${report.scope} began")
        val added = Known(Progress.Task(report))
        tasks.update(report.id, added)
        timers.startSingleTimer(Show(report.id), SHOWN_AFTER)
        added

    if known.task.isUnderWay then timers.startSingleTimer(report.id, Stalled(report.id), STALLED_AFTER)
    else
      context.log.debug(s"Task ${report.id} ended as ${report.state}")
      timers.startSingleTimer(report.id, Unlist(report.id), LISTED_FOR)
      if known.isShown then endedOrStalledIn(known.scope)
      else known.task = known.task.copy(isSummed = false)
      if report.taskClass == TaskClass.NearDuplicate then
        duplicateChecks.update(known.scope, report.id)
        changedIn(known.scope)
    if known.isShown then changedIn(known.scope)

  private def isIdle(scope: TaskScope): Boolean =
    !tasks.values.exists(known => known.isShown && known.task.isUnderWay && !known.task.isStalled && known.scope == scope)

  private def endedOrStalledIn(scope: TaskScope): Unit =
    if isIdle(scope) then timers.startSingleTimer(Idle(scope), LISTED_FOR)

  private def clearSums(scope: TaskScope): Unit =
    for (taskId, known) <- tasks.toList if known.scope == scope && !known.task.isUnderWay do
      if known.task.isListed then known.task = known.task.copy(isSummed = false) else tasks.remove(taskId): Unit

  private def changedIn(scope: TaskScope): Unit =
    if changed.isEmpty then timers.startSingleTimer(PushDue, PUSH_AFTER)
    changed += scope

  private def push(): Unit =
    val told = sockets.all.filter(
      socket => changed(TaskScope.Library(socket.repositoryId)) || changed(TaskScope.Server) && socket.value.isAdmin)
    changed.clear()
    context.log.trace(s"Pushing progress to ${told.size} clients")
    for ((repositoryId, viewer), alike) <- told.groupBy(socket => (socket.repositoryId, socket.value)) do
      val message = frame(repositoryId, viewer)
      alike.foreach(sockets.sendOrDrop(_, message))

  private def frame(repositoryId: String, viewer: Progress.Viewer): cask.Ws.Text =
    val library = TaskScope.Library(repositoryId)
    val scopes = Set(library, TaskScope.Server)
    val shown = tasks.values.filter(known => known.isShown && scopes(known.scope)).map(_.task)
    cask.Ws.Text(ujson.write(Progress.frame(shown, viewer, files(repositoryId), duplicateChecks.get(library))))
