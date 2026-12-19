package altitude.core.unit

import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import altitude.core.service.scan.Place
import altitude.core.service.scan.RealPaths

/**
 * Where the directories of other Watch folders and External folders really are, asked of a file system of the test's own, in
 * which a directory answers, fails or hangs as the test says. No path here is on the disk.
 */
@DoNotDiscover class RealPathsTests extends AnyFunSuite {

  /** A path from the root of the file system, in the names given */
  private def path(names: String*): Path = Path.of("/").toAbsolutePath.resolve(Path.of(names.head, names.tail*))

  /** A file system that leads each directory of `links` somewhere else, fails the `missing` and hangs at those in `hanging` */
  private class Disk {
    val links = ConcurrentHashMap[Path, Path]()
    val missing: java.util.Set[Path] = ConcurrentHashMap.newKeySet[Path]()
    private val hanging = ConcurrentHashMap[Path, CountDownLatch]()

    /** Every directory asked for, with the thread that asked, in order */
    val asked = ConcurrentLinkedQueue[(Path, Thread)]()

    def timesAsked(directory: Path): Int = asked.asScala.count(_._1 == directory)

    def hang(directory: Path): Unit = hanging.put(directory, new CountDownLatch(1)): Unit

    /** Lets a directory that hangs answer, what was asked of it already too */
    def answer(directory: Path): Unit = hanging.remove(directory).countDown()

    def resolve(directory: Path): Place = {
      asked.add((directory, Thread.currentThread)): Unit
      // A test that fails before it lets go leaves the thread to end by itself
      Option(hanging.get(directory)).foreach(_.await(60, TimeUnit.SECONDS))
      if (missing.contains(directory)) throw new IOException("No such directory")
      Place(links.getOrDefault(directory, directory), key = Some(directory))
    }
  }

  /** The directory as it is told of while it answers, with what its file system knows it by, as this one does by its path */
  private def there(directory: Path, at: Path): (Path, Place) = directory -> Place(at, key = Some(directory))

  /** The directory as it is told of while it does not answer: by a path alone */
  private def assumed(directory: Path, at: Path): (Path, Place) = directory -> Place(at)

  private def elapsed(work: => Any): FiniteDuration = {
    val started = System.nanoTime
    work: Unit
    (System.nanoTime - started).nanos
  }

  test("Each directory is asked anew for its real path, off the caller's thread, and a missing one is as it is written") {

    /**
     * Setup:
     *
     * A directory that answers as itself, a symbolic link, and a directory that is missing, whose path has a ".." in it.
     *
     * Assertions:
     *
     * Asked together, the first is itself, the link where it leads, and the missing one its path as written, without the "..".
     * Once the link leads elsewhere, it is there the next time it is asked.
     *
     * Edge cases:
     *
     * The caller's thread asks none of them, and the threads that do keep no server from stopping. Of no directory there is no
     * answer.
     */
    val disk = new Disk
    val (photos, link, missing) = (path("photos"), path("link"), path("volume", "..", "gone"))
    disk.links.put(link, path("volume", "scans"))
    disk.missing.add(missing)
    val realPaths = RealPaths(disk.resolve)

    realPaths.of(List(photos, link, missing)) shouldBe
      Map(there(photos, photos), there(link, path("volume", "scans")), assumed(missing, path("gone")))
    disk.links.put(link, path("other"))
    realPaths.of(List(link)) shouldBe Map(there(link, path("other")))

    disk.asked.asScala.map(_._2) should not contain Thread.currentThread
    disk.asked.asScala.forall(_._2.isDaemon) shouldBe true
    realPaths.of(Nil) shouldBe empty
  }

  test("Directories that hang are asked once however many ask, and hold each of them for one limit together, and only once") {

    /**
     * Setup:
     *
     * Thirty directories that hang, one that answers, and a limit of half a second.
     *
     * Assertions:
     *
     * Eight threads ask for all of them at once. Each has every answer well before thirty limits have passed, as it would not
     * where it waited for one after another: the directory that answers where it really is, and the others as they are written.
     * Each directory that hangs was asked once.
     *
     * Edge cases:
     *
     * Asked forty times more, one that hangs answers at once, without its limit again, and is not asked again.
     */
    val disk = new Disk
    val hung = (1 to 30).map(n => path("mount", s"dir$n"))
    val link = path("link")
    disk.links.put(link, path("photos"))
    hung.foreach(disk.hang)
    val limit = 500.millis
    val realPaths = RealPaths(disk.resolve, limit)
    val answers = ConcurrentLinkedQueue[(Map[Path, Place], FiniteDuration)]()

    try {
      val threads = List.fill(8)(
        new Thread(
          () => {
            var answer = Map.empty[Path, Place]
            val took = elapsed { answer = realPaths.of(hung :+ link) }
            answers.add((answer, took)): Unit
          }))
      threads.foreach(_.start())
      threads.foreach(_.join(60000))

      answers.size shouldBe 8
      for ((answer, took) <- answers.asScala) {
        answer shouldBe (hung.map(directory => assumed(directory, directory)) :+ there(link, path("photos"))).toMap
        took should be < limit * 20
      }
      hung.map(disk.timesAsked).toSet shouldBe Set(1)

      elapsed(for (_ <- 1 to 40) realPaths.of(List(hung.head)) shouldBe Map(assumed(hung.head, hung.head))) should be < limit * 20
      disk.timesAsked(hung.head) shouldBe 1
    } finally hung.foreach(disk.answer)
  }

  test("A directory that hangs is taken to be at the path it last was at, until it answers again") {

    /**
     * Setup:
     *
     * A symbolic link that leads to "photos" as it is first asked, and then hangs; meanwhile it is made to lead to "scans".
     *
     * Assertions:
     *
     * While it hangs it is at "photos", by that path alone: nothing is told of what the file system knew it by, which may be
     * another directory's by then. Once it answers, it is at "scans".
     *
     * Edge cases:
     *
     * Missing for a while in between, it is as it is written, and where it last was once it hangs again.
     */
    val disk = new Disk
    val link = path("link")
    disk.links.put(link, path("photos"))
    val realPaths = RealPaths(disk.resolve, 50.millis)
    def now: (Path, Place) = link -> realPaths.of(List(link))(link)
    def eventually(expected: (Path, Place)): Unit =
      Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis)))(now shouldBe expected)

    eventually(there(link, path("photos")))
    disk.hang(link)
    disk.links.put(link, path("scans"))
    now shouldBe assumed(link, path("photos"))
    disk.answer(link)
    eventually(there(link, path("scans")))

    disk.missing.add(link)
    eventually(assumed(link, link))
    disk.hang(link)
    now shouldBe assumed(link, path("scans"))
    disk.answer(link)
  }
}
