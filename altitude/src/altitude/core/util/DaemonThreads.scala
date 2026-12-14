package altitude.core.util

import java.util.concurrent.ThreadFactory

object DaemonThreads:
  /** Makes threads of the name that keep no server from stopping, for work that may hang where nothing can interrupt it */
  def named(name: String): ThreadFactory = work =>
    val thread = Thread(work, name)
    thread.setDaemon(true)
    thread
