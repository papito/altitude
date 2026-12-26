package altitude.core

import com.typesafe.config.Config
import io.undertow.Undertow
import io.undertow.UndertowOptions
import io.undertow.server.HttpHandler
import java.net.InetSocketAddress
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.compiletime.uninitialized
import scala.util.control.NonFatal

// Not cask's own server: its `main` adds a JVM shutdown hook that would stop the server before the queues drain.
class HttpServer(config: Config):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val host: String = Altitude.serverHostOf(config)
  private val port: Int = Altitude.serverPortOf(config)

  @volatile private var handler: HttpHandler = uninitialized

  cask.main.Main.silenceJboss()

  private val undertow: Undertow = Undertow.builder
    .addHttpListener(port, host)
    // Without a timeout Undertow's stop waits forever for a request still held.
    .setServerOption[Integer](UndertowOptions.SHUTDOWN_TIMEOUT, ServerShutdown.SERVER_STOP_TIMEOUT.toMillis.toInt)
    .setHandler(exchange => handler.handleRequest(exchange))
    .build

  private lazy val address: String =
    try undertow.start()
    catch
      case NonFatal(e) =>
        val cause = Iterator.iterate(e)(_.getCause).takeWhile(_ != null).toSeq.last
        throw IllegalStateException(s"The HTTP server cannot listen on $host, port $port: ${cause.getMessage}", e)
    val boundPort = undertow.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort
    val url = s"http://${if host.contains(":") then s"[$host]" else host}:$boundPort"
    logger.info(s"Altitude is listening on $url (environment: ${Environment.CURRENT})")
    url

  def serve(newHandler: HttpHandler): String =
    handler = newHandler
    address

  def stop(): Unit = undertow.stop()
