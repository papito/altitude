package altitude.core.util

import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object LockFile:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // A file lock belongs to the process: a second thread locking the same file gets an `OverlappingFileLockException`
  // instead of waiting
  private val processLocks = ConcurrentHashMap[Path, ReentrantLock]()

  def locked[A](lockFile: Path, doing: String)(body: => A): A =
    val key = lockFile.getParent.toRealPath().resolve(lockFile.getFileName)
    val processLock = processLocks.computeIfAbsent(key, _ => ReentrantLock())
    if !processLock.tryLock() then
      logger.info(s"Another thread is $doing: waiting for it to finish ($key)")
      processLock.lock()
    try
      val channel = FileChannel.open(key, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
      try
        val fileLock = Option(channel.tryLock()).getOrElse {
          logger.info(s"Another process is $doing: waiting for it to finish ($key)")
          channel.lock()
        }
        try body
        finally fileLock.release()
      finally channel.close()
    finally processLock.unlock()
