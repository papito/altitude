package altitude.core.actors

import java.time.Instant
import org.apache.pekko.Done
import org.apache.pekko.actor.typed.ActorRef
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.SupervisorStrategy
import org.apache.pekko.actor.typed.scaladsl.AbstractBehavior
import org.apache.pekko.actor.typed.scaladsl.ActorContext
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.actor.typed.scaladsl.TimerScheduler

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import altitude.core.models.MigrationStatus

object MigrationWsActor:
  sealed trait Command

  trait Client:
    def send(text: String)(whenSent: Boolean => Unit): Unit

    def close(): Unit

  final case class AddClient(client: Client) extends Command

  final case class RemoveClient(client: Client) extends Command

  final case class Changed(change: (MigrationStatus, Instant) => MigrationStatus) extends Command

  final case class CloseAll(replyTo: ActorRef[Done]) extends Command

  final private case class Sent(client: Client, isSent: Boolean) extends Command

  private case object PushDue extends Command

  val PUSH_AFTER: FiniteDuration = 1.second

  def apply(status: MigrationStatus, now: () => Instant = () => Instant.now): Behavior[Command] =
    Behaviors
      .supervise(
        Behaviors.setup[Command](context => Behaviors.withTimers(timers => new MigrationWsActor(context, timers, status, now))))
      .onFailure[Exception](SupervisorStrategy.resume)

class MigrationWsActor(
    context: ActorContext[MigrationWsActor.Command],
    timers: TimerScheduler[MigrationWsActor.Command],
    initial: MigrationStatus,
    now: () => Instant)
  extends AbstractBehavior[MigrationWsActor.Command](context):

  import MigrationWsActor.*

  final private class Socket(val client: Client):
    var isSending = false
    var isBehind = false

    def isDue: Boolean = isBehind && !isSending

  private var status = initial

  private val sockets = collection.mutable.LinkedHashMap[Client, Socket]()

  override def onMessage(msg: MigrationWsActor.Command): Behavior[MigrationWsActor.Command] =
    msg match
      case AddClient(client) =>
        context.log.trace(s"Adding client $client")
        val socket = Socket(client)
        sockets.update(client, socket)
        send(socket, message)

      case RemoveClient(client) =>
        context.log.trace(s"Removing client $client")
        sockets.remove(client): Unit

      case Changed(change) =>
        status = change(status, now())
        sockets.values.foreach(_.isBehind = true)
        pushLater()

      case Sent(client, true) =>
        sockets.get(client).foreach(_.isSending = false)
        pushLater()

      case Sent(client, false) =>
        context.log.debug(s"Dropping client $client: a send failed")
        sockets.remove(client): Unit
        client.close()

      case PushDue =>
        val due = sockets.values.filter(_.isDue).toList
        context.log.trace(s"Pushing the status to ${due.size} clients")
        val latest = message
        due.foreach(send(_, latest))

      case CloseAll(replyTo) =>
        val last = message
        for client <- sockets.keys do
          client.send(last)(_ => ())
          client.close()
        sockets.clear()
        replyTo ! Done
    Behaviors.same

  private def message: String = ujson.write(status.toJson(now()))

  private def pushLater(): Unit =
    if !timers.isTimerActive(PushDue) && sockets.values.exists(_.isDue) then timers.startSingleTimer(PushDue, PUSH_AFTER)

  private def send(socket: Socket, text: String): Unit =
    socket.isSending = true
    socket.isBehind = false
    socket.client.send(text)(isSent => context.self ! Sent(socket.client, isSent))
