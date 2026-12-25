package altitude.core.util

import java.lang.management.ManagementFactory
import javax.management.MBeanServer
import javax.management.ObjectName
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

object NativeMemory:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val COMMANDS = ObjectName("com.sun.management:type=DiagnosticCommand")

  // `jcmd <pid> System.trim_native_heap`, as the JVM names it for its MBean
  private val TRIM = "systemTrimNativeHeap"

  /**
   * Gives the memory that native code has freed back to the system; whether the JVM had a way to. glibc keeps most of it
   * otherwise and does not reuse it well either: measured on Linux, the Scene models closed and opened again without a trim take
   * their 1.1 GB twice. The JVM has the command on Linux alone, where one on musl answers that it cannot. macOS needs none, as it
   * takes the memory back by itself.
   */
  def trim(jvm: MBeanServer = ManagementFactory.getPlatformMBeanServer): Boolean =
    try
      val isAble = jvm.isRegistered(COMMANDS) && jvm.getMBeanInfo(COMMANDS).getOperations.exists(_.getName == TRIM)
      if isAble then logger.debug(s"${jvm.invoke(COMMANDS, TRIM, Array.empty, Array.empty)}".strip())
      isAble
    catch
      case NonFatal(e) =>
        logger.debug("The native memory cannot be trimmed", e)
        false
