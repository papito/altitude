package altitude.core.service.scan

import io.methvin.watcher.DirectoryChangeEvent
import io.methvin.watcher.DirectoryChangeEvent.EventType
import io.methvin.watcher.DirectoryChangeListener
import io.methvin.watcher.DirectoryWatcher
import io.methvin.watcher.visitor.FileTreeVisitor
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.helpers.NOPLogger

import scala.jdk.CollectionConverters._

import altitude.core.util.IgnoredFiles

object DirectoryWatch:
  type Open = Path => DirectoryWatch

  trait Listener:
    def isWatching(): Unit

    def changed(path: Option[Path]): Unit

    def lost(failure: Option[Throwable]): Unit

    def goesOnWithout(failure: IOException): Boolean

  // The JDK throws a plain IOException at the inotify limits, so only its message tells.
  def isAtLimit(failure: Throwable): Boolean = Option(failure.getMessage).exists(_.contains("User limit of inotify"))

trait DirectoryWatch:
  def run(listener: DirectoryWatch.Listener): Unit

  def close(): Unit

  def unseen: Set[Path]

  def followsMounts: Boolean

class TreeWatch(root: Path) extends DirectoryWatch:
  import TreeWatch.*

  @volatile private var isClosed = false
  @volatile private var watcher: Option[DirectoryWatcher] = None

  private val closed = ConcurrentHashMap.newKeySet[Path]()
  private val refused = ConcurrentHashMap.newKeySet[Path]()

  override def unseen: Set[Path] = closed.asScala.toSet

  override def followsMounts: Boolean = tellsOfTrees

  override def run(listener: DirectoryWatch.Listener): Unit =
    val opened = DirectoryWatcher
      .builder()
      .path(root)
      // By default the library reads every file in full to hash it.
      .fileHashing(false)
      .fileTreeVisitor(visitor(listener))
      .listener(told(listener))
      // The library logs every event and directory at DEBUG, with control characters in names unescaped.
      .logger(NOPLogger.NOP_LOGGER)
      .build()
    watcher = Some(opened)
    try
      if !isClosed then
        // The library calls this executor only once every directory is registered, which its watch() does not tell.
        opened
          .watchAsync {
            events =>
              listener.isWatching()
              events.run()
          }
          .join(): Unit
    catch
      case ended: CompletionException =>
        if !isClosed then
          throw ended.getCause match
            case wrapped: UncheckedIOException => wrapped.getCause
            case failure => failure
    finally
      opened.close()
      watcher = None

  override def close(): Unit =
    isClosed = true
    watcher.foreach(_.close())

  private def told(listener: DirectoryWatch.Listener): DirectoryChangeListener = new DirectoryChangeListener:
    override def onEvent(event: DirectoryChangeEvent): Unit =
      event.eventType match
        case EventType.OVERFLOW => if tellsOfTrees then listener.changed(None) else listener.lost(None)
        case _ =>
          if isChange(event, root, isWindows) then
            if !tellsOfTrees then lookAt(event)
            listener.changed(Some(event.path))

    override def onException(failure: Exception): Unit = listener.lost(Some(failure))

  private def lookAt(event: DirectoryChangeEvent): Unit =
    val path = event.path
    event.eventType match
      case EventType.DELETE =>
        closed.remove(path)
        refused.remove(path): Unit
      case EventType.MODIFY => if refused.remove(path) then closed.add(path): Unit
      // The library reports a directory whose attributes it cannot read as a file, and does not watch it.
      case EventType.CREATE if !event.isDirectory =>
        try Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS): Unit
        catch case failure: IOException => wentPast(path, failure)
      case _ =>

  private def wentPast(path: Path, failure: IOException): Unit =
    if !tellsOfTrees && !failure.isInstanceOf[NoSuchFileException] && !isIgnored(path, root) then
      closed.add(if Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) then path else path.getParent): Unit

  private def visitor(listener: DirectoryWatch.Listener): FileTreeVisitor = (start, onDirectory, onFile) =>
    Files.walkFileTree(
      start,
      new SimpleFileVisitor[Path]:
        override def preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult =
          if isClosed then FileVisitResult.TERMINATE
          else if isIgnored(directory, root) then FileVisitResult.SKIP_SUBTREE
          else
            try
              onDirectory.call(directory)
              FileVisitResult.CONTINUE
            catch
              case _: NoSuchFileException | _: NotDirectoryException if directory != root => FileVisitResult.SKIP_SUBTREE
              case failure: IOException if directory != root && listener.goesOnWithout(failure) =>
                if DirectoryWatch.isAtLimit(failure) then FileVisitResult.TERMINATE
                else
                  refused.add(directory)
                  FileVisitResult.SKIP_SUBTREE

        override def visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult =
          if !isIgnored(file, root) then onFile.call(file)
          if isClosed then FileVisitResult.TERMINATE else FileVisitResult.CONTINUE

        override def visitFileFailed(file: Path, failure: IOException): FileVisitResult =
          if file == root then throw failure
          wentPast(file, failure)
          FileVisitResult.CONTINUE

        override def postVisitDirectory(directory: Path, failure: IOException): FileVisitResult =
          if failure != null then wentPast(directory, failure)
          FileVisitResult.CONTINUE
    ): Unit

object TreeWatch:
  private val system = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
  private val isWindows: Boolean = system.startsWith("windows")

  private val tellsOfTrees: Boolean = isWindows || system.contains("mac")

  // Windows also reports the directory of a changed file as modified, even where the file is an ignored one.
  def isChange(event: DirectoryChangeEvent, root: Path, isWindows: Boolean): Boolean =
    !isIgnored(event.path, root) && !(isWindows && event.isDirectory && event.eventType == EventType.MODIFY)

  private def isIgnored(path: Path, root: Path): Boolean =
    path.startsWith(root) && path != root &&
      root.relativize(path).iterator.asScala.exists(name => IgnoredFiles.ignores(name.toString))
