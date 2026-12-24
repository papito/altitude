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
import altitude.core.models.TaskScope
import altitude.core.service.AccountVersions
import altitude.core.service.filestore.StorageState

/**
 * The progress feed: the latest report of every Background task, the state of each Library's files, and every page's socket, by
 * Library and account. A socket is sent a frame as it opens and after each change to what it shows: its Library's tasks and files
 * and, for an Admin, the server's tasks. A frame is everything the socket's viewer may see, so a missed one loses nothing.
 */
object ProgressWsActor:
  sealed trait Command

  /** `viewer` is what the account may see, and `files` the state of the Library's files, each as read when the socket opened */
  final case class AddClient(
      repositoryId: String,
      userId: String,
      client: FeedSockets.Client,
      viewer: Progress.Viewer,
      files: StorageState)
    extends AltitudeActorSystem.Command
    with Command

  /** The Library's files have another state than before */
  final case class FilesChanged(repositoryId: String, files: StorageState) extends AltitudeActorSystem.Command with Command

  final case class RemoveClient(repositoryId: String, userId: String, client: FeedSockets.Client)
    extends AltitudeActorSystem.Command
    with Command

  final case class Reported(report: Report) extends AltitudeActorSystem.Command with Command

  /** Closes and forgets the account's sockets in every Library: its versions changed, so its viewers may be out of date */
  final case class CloseAllFor(userId: String, change: AccountVersions.Change) extends AltitudeActorSystem.Command with Command

  final private case class Show(taskId: String) extends Command

  final private case class Stalled(taskId: String) extends Command

  final private case class Drop(taskId: String) extends Command

  final private case class Unlist(taskId: String) extends Command

  // The scope has been idle for `LISTED_FOR`
  final private case class Idle(scope: TaskScope) extends Command

  private case object PushDue extends Command

  /** A task younger than this is not shown, and one that ends sooner never is */
  val SHOWN_AFTER: FiniteDuration = 1.second

  /** The wait from the first unpushed change to the push */
  val PUSH_AFTER: FiniteDuration = 1.second

  /** How long an ended task is listed, and remembered, so that a late report does not bring it back */
  val LISTED_FOR: FiniteDuration = 1.minute

  /** A task that has not reported for this long is told as stalled */
  val STALLED_AFTER: FiniteDuration = 2.minutes

  /** A task that has not reported for this long is dropped */
  val DROPPED_AFTER: FiniteDuration = 1.hour

  /** A failure no handler expects is logged and its message dropped: a restart would forget every socket and task */
  def apply(): Behavior[Command] =
    Behaviors
      .supervise(Behaviors.setup[Command](context => Behaviors.withTimers(timers => new ProgressWsActor(context, timers))))
      .onFailure[Exception](SupervisorStrategy.resume)

class ProgressWsActor(context: ActorContext[ProgressWsActor.Command], timers: TimerScheduler[ProgressWsActor.Command])
  extends AbstractBehavior[ProgressWsActor.Command](context):

  import ProgressWsActor.*

  /** A task as last reported. One not shown is too young, or ended too young and is only remembered. */
  final private class Known(var task: Progress.Task):
    var isShown = false
    def scope: TaskScope = task.report.scope

  private val sockets = FeedSockets[Progress.Viewer](context.log)

  // By ID, in the order of their first reports, which is the order a frame lists them in
  private val tasks = collection.mutable.LinkedHashMap[String, Known]()

  // The state of each Library's files, by its ID, of those that had a socket or a change
  private val files = collection.mutable.Map[String, StorageState]()

  // The scopes whose frames changed since the last push. A push is due while this is not empty.
  private val changed = collection.mutable.Set[TaskScope]()

  override def onMessage(msg: ProgressWsActor.Command): Behavior[ProgressWsActor.Command] =
    msg match
      case FilesChanged(repositoryId, state) =>
        // The frame has no reason, so a change of that alone changes no frame
        if !files.put(repositoryId, state).exists(_.apiValue == state.apiValue) then changedIn(TaskScope.Library(repositoryId))

      case AddClient(repositoryId, userId, client, viewer, state) =>
        // A change told already is newer than what was read as the socket opened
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
            // Under the task's key, so that its next report replaces this timer too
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

  /**
   * Reports can arrive out of order, so one no later than the last is dropped, and so is any report of a task that has ended.
   * Each report kept restarts the task's timer: to stall it while it is under way, to unlist it once it has ended.
   */
  private def reported(report: Report): Unit =
    val known = tasks.get(report.id) match
      case Some(known) if !known.task.isUnderWay || report.seq <= known.task.report.seq =>
        context.log.trace(s"Dropped a report of task ${report.id}: it is out of date, or the task has ended")
        return
      case Some(known) =>
        // Its scope is no longer idle, so the sums keep what they hold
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
      // Not summed, so that `Unlist` forgets it
      else known.task = known.task.copy(isSummed = false)
    if known.isShown then changedIn(known.scope)

  /** Ignores stalled tasks: one would otherwise hold the sums until it is dropped */
  private def isIdle(scope: TaskScope): Boolean =
    !tasks.values.exists(known => known.isShown && known.task.isUnderWay && !known.task.isStalled && known.scope == scope)

  private def endedOrStalledIn(scope: TaskScope): Unit =
    if isIdle(scope) then timers.startSingleTimer(Idle(scope), LISTED_FOR)

  /** Takes the scope's ended tasks out of its sums, and forgets those no longer listed */
  private def clearSums(scope: TaskScope): Unit =
    for (taskId, known) <- tasks.toList if known.scope == scope && !known.task.isUnderWay do
      if known.task.isListed then known.task = known.task.copy(isSummed = false) else tasks.remove(taskId): Unit

  private def changedIn(scope: TaskScope): Unit =
    if changed.isEmpty then timers.startSingleTimer(PushDue, PUSH_AFTER)
    changed += scope

  /** A Library's change goes to its sockets, and the server's to the Admins' sockets on every Library */
  private def push(): Unit =
    val told = sockets.all.filter(
      socket => changed(TaskScope.Library(socket.repositoryId)) || changed(TaskScope.Server) && socket.value.isAdmin)
    changed.clear()
    context.log.trace(s"Pushing progress to ${told.size} clients")
    for ((repositoryId, viewer), alike) <- told.groupBy(socket => (socket.repositoryId, socket.value)) do
      val message = frame(repositoryId, viewer)
      alike.foreach(sockets.sendOrDrop(_, message))

  private def frame(repositoryId: String, viewer: Progress.Viewer): cask.Ws.Text =
    val scopes = Set(TaskScope.Library(repositoryId), TaskScope.Server)
    val shown = tasks.values.filter(known => known.isShown && scopes(known.scope)).map(_.task)
    cask.Ws.Text(ujson.write(Progress.frame(shown, viewer, files(repositoryId))))
