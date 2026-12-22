package altitude.core.routes

import org.slf4j.Logger
import org.slf4j.LoggerFactory

/** What cask reports itself in the app's log: a failure of a WebSocket's castor actor, often a send to a socket just closed */
object CaskLog extends cask.util.Logger:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def exception(t: Throwable): Unit = logger.warn("A WebSocket's actor failed", t)

  def debug(t: sourcecode.Text[Any])(implicit f: sourcecode.File, line: sourcecode.Line): Unit =
    logger.debug(s"${t.source}: ${t.value}")

  /** Drops what cask reports, for a failure that was logged already */
  object Silent extends cask.util.Logger:
    def exception(t: Throwable): Unit = ()
    def debug(t: sourcecode.Text[Any])(implicit f: sourcecode.File, line: sourcecode.Line): Unit = ()
