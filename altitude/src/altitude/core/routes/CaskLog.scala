package altitude.core.routes

import org.slf4j.Logger
import org.slf4j.LoggerFactory

/** What cask reports itself, such as a failure of its castor actors (the WebSocket sends), in the app's log */
object CaskLog extends cask.util.Logger:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def exception(t: Throwable): Unit = logger.error("cask reported a failure", t)

  def debug(t: sourcecode.Text[Any])(implicit f: sourcecode.File, line: sourcecode.Line): Unit =
    logger.debug(s"${t.source}: ${t.value}")

  /** Drops what cask reports, for a failure that was logged already */
  object Silent extends cask.util.Logger:
    def exception(t: Throwable): Unit = ()
    def debug(t: sourcecode.Text[Any])(implicit f: sourcecode.File, line: sourcecode.Line): Unit = ()
