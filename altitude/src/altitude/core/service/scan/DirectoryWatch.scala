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

import scala.jdk.CollectionConverters.*

import altitude.core.util.IgnoredFiles

object DirectoryWatch:
  /** Makes the watch of a directory, which watches nothing until it is run */
  type Open = Path => DirectoryWatch

  /** Is told what a watch sees, on a thread of the watch's, which it is not to hold */
  trait Listener:
    /** Every directory is registered, and watched from now on or in a moment. What changed before that is not told of */
    def isWatching(): Unit

    /** Something changed in the directory, at the path if the system says where: for the log, as a scan is to find what there is */
    def changed(path: Option[Path]): Unit

    /** Something changed, and directories that came with it may not be watched; `failure` is the watch's, if one failed */
    def lost(failure: Option[Throwable]): Unit

    /**
     * A directory below the watched one cannot be watched, though it could be listed. Answers whether the watch is to go on
     * without it; otherwise it fails with the failure.
     */
    def goesOnWithout(failure: IOException): Boolean

  /** Whether the system lets the server have no more watches: by the JDK's words, as it has no class for what inotify refuses */
  def isAtLimit(failure: Throwable): Boolean = Option(failure.getMessage).exists(_.contains("User limit of inotify"))

/**
 * A watch of a directory on the server and all below it, which tells that something changed there. A file system may take a watch
 * and then tell nothing, as a network mount does of what another machine changes.
 */
trait DirectoryWatch:
  /**
   * Watches on the caller's thread, until the watch is closed, or the directory is no longer there. Whatever keeps it from
   * watching the directory is thrown, and so is what keeps it from one below that the listener does not let it go on without.
   * What it held is given back by then.
   */
  def run(listener: DirectoryWatch.Listener): Unit

  /** Ends the watch, from another thread. As what it asks of the directory's file system, it may hang where that does */
  def close(): Unit

  /**
   * The directories that came closed, or were so as the watch began: it could not look into them, as the walk of a scan cannot
   * (`DirectoryWalk.Walked.closed`, which has the same ones for as long as they are closed), and sees nothing of what is below
   * them, also once they are open. Only another watch does then. `cp -a` by another user makes such a directory, and so does a
   * `mv` from another file system: it is that user's alone until all is copied.
   */
  def unseen: Set[Path]

  /** Whether it sees what is in a volume mounted in the directory also once that was unmounted and mounted again */
  def followsMounts: Boolean

/**
 * The watch of the directory `root`, a real path, by the system's file events: FSEvents on macOS, inotify on Linux, where each
 * directory is registered for itself, and the JDK's own watch service on Windows.
 *
 * It lists directories and reads the attributes of their entries, and neither writes there nor opens a file: the library would
 * hash every file to tell one event from another, which is switched off here. As the scan's walk does, it follows no symbolic
 * link, and goes past a directory that it may not list ([[unseen]]) and what imports ignore, so a name of that kind (a
 * `.DS_Store`, a download still in progress) is no change. Nor is what reading a file does to its time of access.
 *
 * What it takes (measured once): on Linux an inotify instance and a watch for each directory. 20 directories with 10,000 below
 * each take 200,000 watches, 95 MB of the heap, some 30 MB of the kernel's memory, 40 threads and 1.4 s to register. On macOS it
 * is one FSEvents stream, and 28 MB of the heap and 1 s for each 100,000 files, as the library keeps every path to tell what was
 * deleted.
 */
class TreeWatch(root: Path) extends DirectoryWatch:
  import TreeWatch.*

  @volatile private var isClosed = false
  @volatile private var watcher: Option[DirectoryWatcher] = None

  // The directories that it could not look into
  private val closed = ConcurrentHashMap.newKeySet[Path]()
  // Those that could be listed and that the system would not watch. Not for its limit, which has nothing to do with them
  private val refused = ConcurrentHashMap.newKeySet[Path]()

  override def unseen: Set[Path] = closed.asScala.toSet

  // Where each directory has a watch of its own, that ends with the volume that the directory is on
  override def followsMounts: Boolean = tellsOfTrees

  override def run(listener: DirectoryWatch.Listener): Unit =
    val opened = DirectoryWatcher
      .builder()
      .path(root)
      .fileHashing(false)
      .fileTreeVisitor(visitor(listener))
      .listener(told(listener))
      // It would log each event and each directory at DEBUG, by its path as it is
      .logger(NOPLogger.NOP_LOGGER)
      .build()
    watcher = Some(opened)
    try
      // It may have been closed before there was anything to close
      if !isClosed then
        // The directories are registered on this thread, and then the loop of the events is handed over, to run here too
        opened
          .watchAsync {
            events =>
              listener.isWatching()
              events.run()
          }
          .join(): Unit
    catch
      case ended: CompletionException =>
        // One that is closed may fail at whatever it was about to do
        if !isClosed then
          throw ended.getCause match
            case wrapped: UncheckedIOException => wrapped.getCause
            case failure => failure
    finally
      opened.close()
      // It remembers every directory, and on macOS every file, and whoever has this watch may have it for longer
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

    // An event that the library could not make sense of, as one of a directory that went meanwhile
    override def onException(failure: Exception): Unit = listener.lost(Some(failure))

  // What the event says of the directories that are not watched
  private def lookAt(event: DirectoryChangeEvent): Unit =
    val path = event.path
    event.eventType match
      case EventType.DELETE =>
        closed.remove(path)
        refused.remove(path): Unit
      // It may be another one by now to the system, as with other permissions or another label, so the next watch may have it
      case EventType.MODIFY => if refused.remove(path) then closed.add(path): Unit
      // The library takes for a file what it cannot read the attributes of, as a directory that came to one which is closed by now
      case EventType.CREATE if !event.isDirectory =>
        try Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS): Unit
        catch case failure: IOException => wentPast(path, failure)
      case _ =>

  // Remembers what could not be looked into by the directory that the walk of a scan has for it: one that cannot be listed by
  // itself, and any other entry by the directory it is in
  private def wentPast(path: Path, failure: IOException): Unit =
    if !tellsOfTrees && !failure.isInstanceOf[NoSuchFileException] && !isIgnored(path, root) then
      closed.add(if Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) then path else path.getParent): Unit

  // What the library lists the directories with, those that are registered and those that come later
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
              // It went since it was listed
              case _: NoSuchFileException | _: NotDirectoryException if directory != root => FileVisitResult.SKIP_SUBTREE
              case failure: IOException if directory != root && listener.goesOnWithout(failure) =>
                // No other is watched either at the limit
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

        // `failure` ended the listing midway
        override def postVisitDirectory(directory: Path, failure: IOException): FileVisitResult =
          if failure != null then wentPast(directory, failure)
          FileVisitResult.CONTINUE
    ): Unit

object TreeWatch:
  private val system = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
  private val isWindows: Boolean = system.startsWith("windows")

  /**
   * Whether the system watches a directory with all below it, as macOS and Windows do. Elsewhere each is registered as it comes,
   * so events that are lost may be of directories that nothing watches then.
   */
  private val tellsOfTrees: Boolean = isWindows || system.contains("mac")

  /**
   * Whether what the system tells of the watched directory `root` is a change to a scan: nothing that imports ignore is. On
   * Windows neither is that a directory changed, as it says so of the one in which a file was made, renamed or deleted, beside
   * the file, whatever imports make of that. Elsewhere it says so where somebody has set the permissions or the times of one.
   */
  def isChange(event: DirectoryChangeEvent, root: Path, isWindows: Boolean): Boolean =
    !isIgnored(event.path, root) && !(isWindows && event.isDirectory && event.eventType == EventType.MODIFY)

  private def isIgnored(path: Path, root: Path): Boolean =
    path.startsWith(root) && path != root &&
      root.relativize(path).iterator.asScala.exists(name => IgnoredFiles.ignores(name.toString))
