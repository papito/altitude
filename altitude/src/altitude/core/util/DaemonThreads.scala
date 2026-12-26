package altitude.core.util

import java.util.concurrent.ThreadFactory

object DaemonThreads:
  def named(name: String): ThreadFactory = work =>
    val thread = Thread(work, name)
    thread.setDaemon(true)
    thread
