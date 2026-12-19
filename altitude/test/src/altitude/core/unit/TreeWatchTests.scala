package altitude.core.unit

import io.methvin.watcher.DirectoryChangeEvent
import io.methvin.watcher.DirectoryChangeEvent.EventType
import java.io.IOException
import java.nio.file.Files
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.Try
import scala.util.Using

import altitude.core.service.scan.DirectoryWatch
import altitude.core.service.scan.TreeWatch

/**
 * The watch of a directory (`TreeWatch`) over real ones and the events of the system the test runs on. Nothing here waits for a
 * time to pass: a test that says that something is no change then makes a change, and the system tells of them in their order.
 */
@DoNotDiscover class TreeWatchTests extends AnyFunSuite {

  /** What a watch has told, and the thread it runs on */
  private class Heard(root: Path) extends DirectoryWatch.Listener {
    private val watches = new CountDownLatch(1)
    private val paths = new ConcurrentLinkedQueue[String]()
    val watch = new TreeWatch(root)
    private val ended = Promise[Unit]()
    val thread: Thread = new Thread(() => ended.complete(Try(watch.run(this))): Unit, "tree-watch-test")
    thread.setDaemon(true)
    thread.start()

    override def isWatching(): Unit = watches.countDown()
    override def changed(path: Option[Path]): Unit = path.foreach(at => paths.add(nameOf(at)): Unit)
    override def lost(): Unit = ()
    override def goesOnWithout(failure: IOException): Boolean = false

    /** The directories below the watched one that the watch does not see into, by their paths */
    def unseen: Set[String] = watch.unseen.map(nameOf)

    private def nameOf(path: Path): String = root.relativize(path).iterator.asScala.mkString("/")

    /** The end of the watch, as `run` ended */
    def end: Future[Unit] = ended.future

    /** Waits until everything is watched */
    def ready(): this.type = {
      withClue(s"${ended.future.value}: ")(watches.await(60, TimeUnit.SECONDS) shouldBe true)
      // FSEvents begins to tell a moment later than it is asked to, and may tell of what was done right before that
      eventually {
        Files.createTempFile(root, "mark-", "")
        paths.asScala.exists(_.startsWith("mark-")) shouldBe true
      }
      told
      this
    }

    /** What was told since the last time this was asked, up to a change that is made now */
    def told: Set[String] = {
      val mark = Files.createTempFile(root, "mark-", "").getFileName.toString
      eventually(paths.asScala should contain(mark))
      val all = paths.asScala.toList
      paths.clear()
      all.filterNot(_.startsWith("mark-")).toSet
    }
  }

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(20, Millis)))(f)

  /** A fresh directory, and one beside it, both deleted after the work; and whatever is watched in it, which ends with it */
  private def withDirectory(work: (Path, Path => Heard) => Unit): Unit = {
    val root = Files.createTempDirectory("tree-watch-test").toRealPath()
    var watched = List.empty[Heard]
    try
      work(
        Files.createDirectory(root.resolve("shown")),
        directory => {
          watched = new Heard(directory) :: watched
          watched.head.ready()
        })
    finally {
      watched.foreach(_.watch.close())
      FileUtils.deleteDirectory(root.toFile)
    }
  }

  /** Whether the system tells of each directory by itself, so that one which could not be looked into is not watched after that */
  private val isLinux: Boolean = System.getProperty("os.name").startsWith("Linux")

  private val posixPermissions: Boolean = FileSystems.getDefault.supportedFileAttributeViews.contains("posix")

  private def allow(permissions: String, path: Path): Unit =
    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions)): Unit

  /** The threads of the JDK's and the library's watches */
  private def watchThreads: Set[Thread] = Thread.getAllStackTraces.asScala.collect {
    case (thread, stack) if stack.exists(_.getClassName.matches(".*(WatchService|inotify).*")) => thread
  }.toSet

  test("What is made, rewritten, renamed, moved or deleted is told, at any depth and in a directory that came since") {

    /**
     * Setup:
     *
     * A watched directory with a file in it and one two directories below.
     *
     * Assertions:
     *
     * Each of these is told by its path: a new file, the file below rewritten, then renamed, then deleted; a directory moved in
     * from elsewhere, and then a file made in a directory below that one, and one in a directory made since.
     *
     * Edge cases:
     *
     * A file whose modified time alone was set is told, as a scan takes it for another.
     */
    withDirectory {
      (shown, watch) =>
        val deep = Files.createDirectories(shown.resolve("2026/May"))
        Files.writeString(shown.resolve("a.png"), "a")
        Files.writeString(deep.resolve("b.png"), "b")
        val heard = watch(shown)

        Files.writeString(shown.resolve("new.png"), "new")
        heard.told should contain("new.png")
        Files.writeString(deep.resolve("b.png"), "b, edited")
        heard.told should contain("2026/May/b.png")
        Files.setLastModifiedTime(shown.resolve("a.png"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")))
        heard.told should contain("a.png")
        Files.move(deep.resolve("b.png"), deep.resolve("c.png"))
        heard.told should contain("2026/May/c.png")
        Files.delete(deep.resolve("c.png"))
        heard.told should contain("2026/May/c.png")

        val card = Files.createDirectories(shown.resolveSibling("Card/DCIM/100"))
        Files.writeString(card.resolve("1.png"), "1")
        Files.move(shown.resolveSibling("Card"), shown.resolve("Card"))
        heard.told.exists(_.startsWith("Card")) shouldBe true
        Files.writeString(shown.resolve("Card/DCIM/100/2.png"), "2")
        heard.told should contain("Card/DCIM/100/2.png")
        Files.createDirectory(shown.resolve("June"))
        heard.told should contain("June")
        Files.writeString(shown.resolve("June/3.png"), "3")
        heard.told should contain("June/3.png")
    }
  }

  test("What a scan does in the directory is no change, nor is what it goes past, and the watch changes nothing there") {

    /**
     * Setup:
     *
     * A directory with two files, a directory with one that imports ignore and one with a file, and a symbolic link to a
     * directory elsewhere, all of an hour ago. It is listed, the attributes of its files are read, and the files whole, before it
     * is watched and after. Then files are written that imports ignore, by their names or by that of a directory above them, and
     * one in the directory that the link leads to.
     *
     * Assertions:
     *
     * Nothing of it is told. The files are those that were there, with the bytes and the times they had, and so are the
     * directories, until the test itself writes to them.
     *
     * Edge cases:
     *
     * A download that comes to its end, and so is renamed to a name that is not ignored, is told.
     */
    withDirectory {
      (shown, watch) =>
        val elsewhere = Files.createDirectory(shown.resolveSibling("elsewhere"))
        val below = Files.createDirectory(shown.resolve("below"))
        val ignored = Files.createDirectory(shown.resolve("@eaDir"))
        val files = List(shown.resolve("a.png"), shown.resolve("b.txt"), below.resolve("c.png"), ignored.resolve("thumb.png"))
        files.foreach(file => Files.writeString(file, s"content of $file"))
        val isLinked = Try(Files.createSymbolicLink(shown.resolve("link"), elsewhere)).isSuccess
        val anHourAgo = FileTime.from(Instant.now().minusSeconds(3600))
        (files ::: List(below, ignored, shown)).foreach(Files.setLastModifiedTime(_, anHourAgo))

        def look(): Map[String, (FileTime, String)] = Using.resource(Files.walk(shown)) {
          _.iterator.asScala
            .filterNot(Files.isSymbolicLink)
            .map {
              path =>
                val content = if (Files.isRegularFile(path)) Files.readString(path) else ""
                path.toString -> (Files.getLastModifiedTime(path), content)
            }
            .toMap
        }
        val before = look()
        val heard = new Heard(shown)
        try {
          eventually(watchThreads should not be empty)
          look() shouldBe before

          heard.ready()
          look()
          heard.told shouldBe empty

          Files.writeString(shown.resolve(".DS_Store"), "a view")
          Files.writeString(below.resolve("d.png.part"), "half of d")
          Files.writeString(ignored.resolve("other.png"), "a thumbnail")
          Files.createDirectory(shown.resolve(".thumbnails"))
          heard.told shouldBe empty
          Files.writeString(shown.resolve(".thumbnails/e.png"), "a thumbnail")
          if (isLinked) Files.writeString(elsewhere.resolve("f.png"), "not in the directory")
          heard.told shouldBe empty

          Files.move(below.resolve("d.png.part"), below.resolve("d.png"))
          heard.told shouldBe Set("below/d.png")
        } finally heard.watch.close()
    }
  }

  test(
    "A file that the server may not read is watched as any, as none is opened, and so is the rest where a directory is closed") {

    /**
     * Setup:
     *
     * A directory with a file that its owner may write to and nobody may read, and a directory that nobody may list, on a file
     * system that has permissions.
     *
     * Assertions:
     *
     * It is watched whole. That something was added to the file is told, which a watch that tells events apart by what the files
     * have would not: it could not read it.
     *
     * Edge cases:
     *
     * A new file beside the closed directory is told.
     */
    assume(posixPermissions)
    withDirectory {
      (shown, watch) =>
        val secret = Files.writeString(shown.resolve("secret.png"), "for nobody")
        val closed = Files.createDirectory(shown.resolve("lost+found"))
        try {
          allow("-w-------", secret)
          allow("---------", closed)
          // Root reads whatever the permissions say
          assume(!Files.isReadable(secret))
          val heard = watch(shown)
          Files.writeString(secret, " at all", StandardOpenOption.APPEND)
          heard.told should contain("secret.png")
          Files.writeString(shown.resolve("a.png"), "a")
          heard.told should contain("a.png")
        } finally List(secret, closed).foreach(allow("rwxr-xr-x", _))
    }
  }

  test("A directory that comes closed, as while another user copies it there, is one that the watch says it does not see into") {

    /**
     * Setup:
     *
     * A watched directory with one in it that nobody may list. Another one comes that nobody may list either, with a file and a
     * directory in it, and one that can be listed, with a closed one in it. Then each of the three can be listed, as once a copy
     * that another user makes is at its end.
     *
     * Assertions:
     *
     * That a directory can be listed is told as a change of it, so that a scan comes. On Linux, where the watch sees nothing that
     * is below a directory it could not list, it names each of the three, the one that was there from the start among them, so
     * that the scan can have the directory watched anew. Elsewhere it names none, and tells of a new file in each.
     *
     * Edge cases:
     *
     * A closed directory that is ignored is not named, and neither is one that was deleted again.
     */
    assume(posixPermissions)
    withDirectory {
      (shown, watch) =>
        val away = Files.createDirectory(shown.resolveSibling("away"))
        def closed(path: String): Unit = {
          val directory = Files.createDirectories(away.resolve(path))
          Files.createDirectory(directory.resolve("below"))
          Files.writeString(directory.resolve("a.png"), "a")
          allow("-wx------", directory)
        }
        def come(name: String): Path = Files.move(away.resolve(name), shown.resolve(name))
        def unseen(names: String*): Set[String] = if (isLinux) names.toSet else Set.empty

        val all = List("System", "Card", "Trip/Raw", "Gone", ".thumbnails")
        all.foreach(closed)
        try {
          val system = come("System")
          // Root lists whatever the permissions say
          assume(!Files.isReadable(system))
          val heard = watch(shown)
          heard.unseen shouldBe unseen("System")

          val (card, trip, gone) = (come("Card"), come("Trip"), come("Gone"))
          come(".thumbnails")
          heard.told
          heard.unseen shouldBe unseen("System", "Card", "Trip/Raw", "Gone")
          allow("rwx------", gone)
          FileUtils.deleteDirectory(gone.toFile)
          heard.told
          heard.unseen shouldBe unseen("System", "Card", "Trip/Raw")

          for (directory <- List(card, trip.resolve("Raw"), system)) {
            val path = shown.relativize(directory).toString
            allow("rwx------", directory)
            if (isLinux) heard.told shouldBe Set(path)
            else {
              Files.writeString(directory.resolve("b.png"), "b")
              heard.told should contain(s"$path/b.png")
            }
          }
        } finally
          for (path <- all; directory <- List(away, shown).map(_.resolve(path)) if Files.exists(directory))
            allow("rwx------", directory)
    }
  }

  test("That something changed in a directory is told by what did, and not by the directory itself where the system says both") {

    /**
     * Setup:
     *
     * Events in place of the system's, as Windows gives them: a file is made, written to and deleted in a directory, and for each
     * of these the directory has another time of change. The same with a file that imports ignore, and in a directory that they
     * ignore.
     *
     * Assertions:
     *
     * For Windows the events of the file are changes, and none of the directory is, so nothing starts a scan for an ignored file.
     * That a directory was made or deleted is a change as ever. For Linux an event of the directory itself is one, as it is told
     * there where its permissions or its times were set, and not for what happens in it.
     *
     * Edge cases:
     *
     * The watched directory itself may be one whose name is ignored: the rest is told all the same.
     */
    for (root <- List("Photos", ".Photos").map(name => Path.of(name).toAbsolutePath)) {
      def isChange(kind: EventType, relPath: String, isDirectory: Boolean, isWindows: Boolean): Boolean =
        TreeWatch.isChange(new DirectoryChangeEvent(kind, isDirectory, root.resolve(relPath), null, 1, root), root, isWindows)

      for (isWindows <- List(true, false); kind <- List(EventType.CREATE, EventType.MODIFY, EventType.DELETE))
        withClue(s"$root, Windows: $isWindows, $kind: ") {
          isChange(kind, "2026/a.png", isDirectory = false, isWindows) shouldBe true
          isChange(kind, "2026/.DS_Store", isDirectory = false, isWindows) shouldBe false
          isChange(kind, "@eaDir/a.png", isDirectory = false, isWindows) shouldBe false
          isChange(kind, "@eaDir", isDirectory = true, isWindows) shouldBe false
          isChange(kind, "2026", isDirectory = true, isWindows) shouldBe (!isWindows || kind != EventType.MODIFY)
        }
    }
  }

  test(
    "A watch ends as it is closed, or as its directory goes, and leaves no thread behind; a directory that is not there fails") {

    /**
     * Setup:
     *
     * Two watched directories, of which one is watched twice, as by two Libraries. Then a path where nothing is.
     *
     * Assertions:
     *
     * The first watch of the one directory ends as it is closed from another thread, and the second goes on. It ends once it is
     * closed too. That of the other ends by itself as its directory is deleted. No thread of any is left then. The path that is
     * not there fails at once, with no thread left either.
     *
     * Edge cases:
     *
     * One that is closed before it runs does not watch, and closing it once more does nothing.
     */
    val before = watchThreads
    withDirectory {
      (shown, watch) =>
        val gone = Files.createDirectory(shown.resolveSibling("gone"))
        Files.writeString(gone.resolve("a.png"), "a")
        val (first, second, third) = (watch(shown), watch(shown), watch(gone))

        first.watch.close()
        Await.result(first.end, 60.seconds)
        Files.writeString(shown.resolve("a.png"), "a")
        second.told should contain("a.png")

        FileUtils.deleteDirectory(gone.toFile)
        Await.result(third.end, 60.seconds)
        second.watch.close()
        Await.result(second.end, 60.seconds)

        an[IOException] should be thrownBy Await.result(new Heard(shown.resolve("nothing")).end, 60.seconds)

        val closed = new TreeWatch(shown)
        closed.close()
        closed.run(first)
        closed.close()
        eventually(watchThreads.diff(before) shouldBe empty)
    }
  }
}
