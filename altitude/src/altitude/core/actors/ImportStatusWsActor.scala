package altitude.core.actors

import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.SupervisorStrategy
import org.apache.pekko.actor.typed.scaladsl.AbstractBehavior
import org.apache.pekko.actor.typed.scaladsl.ActorContext
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.actor.typed.scaladsl.TimerScheduler

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

import altitude.core.AltitudeActorSystem
import altitude.core.Api
import altitude.core.Const
import altitude.core.models.Import
import altitude.core.service.AccountChanges

object ImportStatusWsActor:
  sealed trait Command

  final case class AddClient(repositoryId: String, userId: String, client: FeedSockets.Client)
    extends AltitudeActorSystem.Command
    with Command

  final case class RemoveClient(repositoryId: String, userId: String, client: FeedSockets.Client)
    extends AltitudeActorSystem.Command
    with Command

  final case class ImportChanged(repositoryId: String, anImport: Import) extends AltitudeActorSystem.Command with Command

  final case class WatchFoldersChanged(repositoryId: String) extends AltitudeActorSystem.Command with Command

  final case class CloseAllFor(userId: String, change: AccountChanges.Change) extends AltitudeActorSystem.Command with Command

  final private case class PushDue(importId: String) extends Command

  final private case class Forget(importId: String) extends Command

  val PUSH_INTERVAL: FiniteDuration = 1.second

  private val FORGET_AFTER: FiniteDuration = 1.minute

  val CONNECTED: String = ujson.write(ujson.Obj(Api.Field.ImportStatus.CONNECTED -> true))

  val WATCH_FOLDERS_CHANGED: String = ujson.write(ujson.Obj(Api.Field.ImportStatus.WATCH_FOLDERS -> true))

  def statusMessage(anImport: Import): String =
    ujson.write(
      ujson.Obj(
        Api.Field.ImportStatus.TARGET -> s"#${Const.ImportHistory.statusId(anImport.persistedId)}",
        Api.Field.ImportStatus.SWAP -> "outerHTML",
        Api.Field.ImportStatus.CONTENT -> includes.html.import_status(anImport, isPushed = true).body,
        Api.Field.ImportStatus.IMPORT_ID -> anImport.persistedId,
        Api.Field.ImportStatus.IS_CLOSED -> !anImport.isInProgress
      ))

  def apply(render: Import => String = statusMessage, pushInterval: FiniteDuration = PUSH_INTERVAL): Behavior[Command] =
    Behaviors
      .supervise(
        Behaviors.setup[Command](
          context => Behaviors.withTimers(timers => new ImportStatusWsActor(context, timers, render, pushInterval))))
      .onFailure[Exception](SupervisorStrategy.resume)

class ImportStatusWsActor(
    context: ActorContext[ImportStatusWsActor.Command],
    timers: TimerScheduler[ImportStatusWsActor.Command],
    render: Import => String,
    pushInterval: FiniteDuration)
  extends AbstractBehavior[ImportStatusWsActor.Command](context):

  import ImportStatusWsActor.*

  final private class Feed(val repositoryId: String, var latest: Import, var isWaiting: Boolean, var isUnsent: Boolean)

  private val sockets = FeedSockets[Unit](context.log)

  private val feeds = collection.mutable.Map[String, Feed]()

  override def onMessage(msg: ImportStatusWsActor.Command): Behavior[ImportStatusWsActor.Command] =
    msg match
      case AddClient(repositoryId, userId, client) =>
        sockets.sendOrDrop(sockets.add(repositoryId, userId, client, ()), cask.Ws.Text(CONNECTED))

      case ImportChanged(repositoryId, anImport) =>
        importChanged(repositoryId, anImport)

      case WatchFoldersChanged(repositoryId) =>
        sendAll(repositoryId, cask.Ws.Text(WATCH_FOLDERS_CHANGED))

      case PushDue(importId) =>
        feeds.get(importId).foreach {
          feed =>
            if feed.isUnsent then
              push(feed)
              timers.startSingleTimer(importId, PushDue(importId), pushInterval)
            else feed.isWaiting = false
        }

      case Forget(importId) =>
        feeds.remove(importId): Unit

      case CloseAllFor(userId, change) =>
        sockets.closeAllFor(userId, change)

      case RemoveClient(repositoryId, userId, client) =>
        sockets.remove(repositoryId, userId, client)
    Behaviors.same

  private def sendAll(repositoryId: String, event: cask.Ws.Event): Unit =
    sockets.of(repositoryId).foreach(sockets.sendOrDrop(_, event))

  private def importChanged(repositoryId: String, anImport: Import): Unit =
    val importId = anImport.persistedId
    val feed = feeds.get(importId) match
      case Some(known) if anImport.progress <= known.latest.progress =>
        context.log.trace(s"Import $importId was told no further along than it is known to be")
        return
      case Some(known) =>
        known.latest = anImport
        known
      case None =>
        val added = Feed(repositoryId, anImport, isWaiting = false, isUnsent = false)
        feeds.update(importId, added)
        added

    if !anImport.isInProgress then
      push(feed)
      timers.startSingleTimer(importId, Forget(importId), FORGET_AFTER)
    else if feed.isWaiting then feed.isUnsent = true
    else
      push(feed)
      feed.isWaiting = true
      timers.startSingleTimer(importId, PushDue(importId), pushInterval)

  private def push(feed: Feed): Unit =
    feed.isUnsent = false
    val clients = sockets.of(feed.repositoryId)
    if clients.nonEmpty then
      try
        val message = cask.Ws.Text(render(feed.latest))
        context.log.trace(s"Pushing Import ${feed.latest.persistedId} to ${clients.size} clients of ${feed.repositoryId}")
        sendAll(feed.repositoryId, message)
      catch case NonFatal(e) => context.log.warn(s"Could not push the status of Import ${feed.latest.persistedId}", e)
