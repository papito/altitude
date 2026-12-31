package altitude.core.controller

import java.net.HttpCookie
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Opens a feed's WebSocket as a page does */
trait WebSockets {

  /** An open WebSocket: the messages it was sent, in order, and the status code it closes with */
  final case class OpenSocket(socket: WebSocket, messages: LinkedBlockingQueue[String], closedWith: CompletableFuture[Int]) {

    /** The next message, waiting up to a minute for it */
    def next(): String =
      Option(messages.poll(60, TimeUnit.SECONDS)).getOrElse(throw new AssertionError("The socket was sent no message"))
  }

  /** The value of the `Cookie` header that sends the cookies */
  def cookieHeader(cookies: Map[String, HttpCookie]): String =
    cookies.values.map(cookie => s"${cookie.getName}=${cookie.getValue}").mkString("; ")

  /** Opens the WebSocket at `path` with `cookies` and an optional Origin: the open socket, or the response refusing it */
  def openSocket(
      host: String,
      cookies: Map[String, HttpCookie],
      path: String,
      origin: Option[String] = None): Either[HttpResponse[?], OpenSocket] = {
    val messages = new LinkedBlockingQueue[String]()
    val closedWith = new CompletableFuture[Int]()
    val listener = new WebSocket.Listener {
      // A message can come in parts
      private val parts = new StringBuilder

      override def onText(socket: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] = {
        parts.append(data)
        if (last) {
          messages.add(parts.toString)
          parts.clear()
        }
        // A WebSocket client receives one message per request, the closing one included
        socket.request(1)
        null
      }

      override def onClose(socket: WebSocket, statusCode: Int, reason: String): CompletionStage[?] = {
        closedWith.complete(statusCode)
        null
      }
    }
    val builder = HttpClient.newHttpClient().newWebSocketBuilder()
    if (cookies.nonEmpty) builder.header("Cookie", cookieHeader(cookies))
    origin.foreach(builder.header("Origin", _))

    try {
      val socket = builder.buildAsync(URI.create(s"${host.replace("http://", "ws://")}$path"), listener).get(10, TimeUnit.SECONDS)
      Right(OpenSocket(socket, messages, closedWith))
    } catch {
      case e: ExecutionException =>
        e.getCause match {
          case refused: WebSocketHandshakeException => Left(refused.getResponse)
          case other => throw other
        }
    }
  }
}
