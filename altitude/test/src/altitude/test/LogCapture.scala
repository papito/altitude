package altitude.test

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters.*

object LogCapture {

  /**
   * The block's result and what `source`'s logger recorded while it ran, at `level` and above. Test logging is off, so the level is
   * raised for the block, and its lines go to the capture alone.
   */
  def capturing[T](source: Class[?], level: Level = Level.DEBUG)(block: => T): (T, Seq[ILoggingEvent]) = {
    val logger = LoggerFactory.getLogger(source).asInstanceOf[Logger]
    val appender = ListAppender[ILoggingEvent]()
    val previousLevel = logger.getLevel
    val additive = logger.isAdditive
    appender.start()
    logger.addAppender(appender)
    logger.setLevel(level)
    logger.setAdditive(false)
    val result =
      try block
      finally {
        logger.detachAppender(appender)
        logger.setLevel(previousLevel)
        logger.setAdditive(additive)
      }
    (result, appender.list.asScala.toSeq)
  }
}
