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

/** The HTTP server, on the host and port of the config. What answers its requests can change while it listens. */
class HttpServer(config: Config):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val host: String = Altitude.serverHostOf(config)
  private val port: Int = Altitude.serverPortOf(config)

  @volatile private var handler: HttpHandler = uninitialized

  cask.main.Main.silenceJboss()

  private val undertow: Undertow = Undertow.builder
    .addHttpListener(port, host)
    // By default the stop waits without limit for a request still held
    .setServerOption[Integer](UndertowOptions.SHUTDOWN_TIMEOUT, ServerShutdown.SERVER_STOP_TIMEOUT.toMillis.toInt)
    .setHandler(exchange => handler.handleRequest(exchange))
    .build

  // The server's URL. The server starts listening when this is first read.
  private lazy val address: String =
    // Undertow's own error does not name the address, and its message gives only the cause's class
    try undertow.start()
    catch
      case NonFatal(e) =>
        val cause = Iterator.iterate(e)(_.getCause).takeWhile(_ != null).toSeq.last
        throw IllegalStateException(s"The HTTP server cannot listen on $host, port $port: ${cause.getMessage}", e)
    // The port bound, which differs from `port` when that is 0
    val boundPort = undertow.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort
    // An IPv6 literal is bracketed in a URL
    val url = s"http://${if host.contains(":") then s"[$host]" else host}:$boundPort"
    logger.info(s"Altitude is listening on $url (environment: ${Environment.CURRENT})")
    url

  /**
   * Serves `newHandler` from now on, and answers the server's URL. The first call starts listening. A request under way is
   * finished by the handler that got it.
   */
  def serve(newHandler: HttpHandler): String =
    handler = newHandler
    address

  def stop(): Unit = undertow.stop()
