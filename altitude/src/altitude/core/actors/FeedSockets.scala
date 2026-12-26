package altitude.core.actors

import org.slf4j.Logger

import scala.util.control.NonFatal

import altitude.core.service.AccountChanges

object FeedSockets:
  type Client = castor.Actor[cask.Ws.Event]

  final case class Socket[V](repositoryId: String, userId: String, client: Client, value: V)

  private val TRY_AGAIN_LATER = 1013
  private val POLICY_VIOLATION = 1008

// By name: Pekko's `context.log` sets the actor's MDC on each access, which a stored logger would skip.
final class FeedSockets[V](log: => Logger):
  import FeedSockets.*

  private val byRepository = collection.mutable.Map[String, List[Socket[V]]]()

  def of(repositoryId: String): List[Socket[V]] = byRepository.getOrElse(repositoryId, Nil)

  def all: List[Socket[V]] = byRepository.values.flatten.toList

  def add(repositoryId: String, userId: String, client: Client, value: V): Socket[V] =
    log.trace(s"Adding client $client of user $userId on repository $repositoryId")
    val socket = Socket(repositoryId, userId, client, value)
    byRepository.update(repositoryId, socket :: of(repositoryId))
    socket

  def remove(repositoryId: String, userId: String, client: Client): Unit =
    log.trace(s"Removing client $client of user $userId on repository $repositoryId")
    drop(repositoryId, client)

  def sendOrDrop(socket: Socket[V], event: cask.Ws.Event): Unit =
    try socket.client.send(event)
    catch
      case NonFatal(e) =>
        log.warn(
          s"Dropping client ${socket.client} of user ${socket.userId} on repository ${socket.repositoryId}: a send failed",
          e)
        drop(socket.repositoryId, socket.client)

  def closeAllFor(userId: String, change: AccountChanges.Change): Unit =
    val (code, reason) = change match
      case AccountChanges.Change.Changed => (TRY_AGAIN_LATER, "Account changed")
      case AccountChanges.Change.SignedOut => (POLICY_VIOLATION, "Signed out")
    for (repositoryId, ofRepository) <- byRepository.toList do
      val (closing, staying) = ofRepository.partition(_.userId == userId)
      closing.foreach {
        socket =>
          log.debug(s"Closing client ${socket.client} of user $userId: $reason")
          sendOrDrop(socket, cask.Ws.Close(code, reason))
      }
      keep(repositoryId, staying)

  private def drop(repositoryId: String, client: Client): Unit =
    keep(repositoryId, of(repositoryId).filterNot(_.client == client))

  private def keep(repositoryId: String, ofRepository: List[Socket[V]]): Unit =
    if ofRepository.isEmpty then byRepository.remove(repositoryId): Unit else byRepository.update(repositoryId, ofRepository)
