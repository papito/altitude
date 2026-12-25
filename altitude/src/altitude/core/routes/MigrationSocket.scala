package altitude.core.routes

import cask.endpoints.WebsocketResult
import io.undertow.websockets.core.AbstractReceiveListener
import io.undertow.websockets.core.WebSocketCallback
import io.undertow.websockets.core.WebSocketChannel
import io.undertow.websockets.core.WebSockets

import altitude.core.actors.MigrationWsActor

object MigrationSocket:
  private val SERVICE_RESTART = 1012

  /** The most bytes that a message from a page may have. A page sends no messages, but Undertow treats 0 as no limit. */
  private val MAX_RECEIVED = 1L

  /**
   * Accepts a handshake that anyone can make. cask's own `WsHandler` would keep a message of any length in memory, and hold one
   * of its few threads while a page does not read what it is sent.
   */
  def accept(opened: MigrationSocket => Unit, closed: MigrationSocket => Unit): WebsocketResult =
    WebsocketResult.Listener {
      (_, channel) =>
        val socket = MigrationSocket(channel)
        channel.getReceiveSetter.set(new AbstractReceiveListener:
          override def getMaxTextBufferSize: Long = MAX_RECEIVED
          override def getMaxBinaryBufferSize: Long = MAX_RECEIVED)
        channel.resumeReceives()
        opened(socket)
        channel.addCloseTask(_ => closed(socket))
    }

/** The server's side of a migration page's WebSocket. Sending makes no thread wait for the page. */
final class MigrationSocket private (channel: WebSocketChannel) extends MigrationWsActor.Client:
  override def send(text: String)(whenSent: Boolean => Unit): Unit =
    WebSockets.sendText(
      text,
      channel,
      new WebSocketCallback[Void]:
        override def complete(channel: WebSocketChannel, context: Void): Unit = whenSent(true)
        override def onError(channel: WebSocketChannel, context: Void, failure: Throwable): Unit = whenSent(false)
    )

  override def close(): Unit = WebSockets.sendClose(MigrationSocket.SERVICE_RESTART, "", channel, null)
