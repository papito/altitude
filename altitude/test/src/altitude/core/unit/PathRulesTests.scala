package altitude.core.unit

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.tagobjects.Slow

import scala.concurrent.duration.*

import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.PathRules
import altitude.core.service.scan.PathRules.InUse
import altitude.core.service.scan.PathRules.OverlapWords
import altitude.core.service.scan.Place
import altitude.core.service.scan.RealPaths

/**
 * Which directory in use a path overlaps where the paths alone do not tell. The path that is checked is on the disk; what the one
 * in use answers is the test's to say, so that a directory with two real paths, a mount that hangs and one that is gone need no
 * root.
 */
@DoNotDiscover class PathRulesTests extends AnyFunSuite {

  /** The path of the directory in use, which no test has on the disk */
  private val shown: Path = Path.of("/").toAbsolutePath.resolve("shown-under-another-path")

  /** A directory "watched/album/2026" in a fresh one */
  private def withDirectories(test: Path => Unit): Unit = {
    val dir = Files.createTempDirectory("altitude-rules").toRealPath()
    try {
      Files.createDirectories(dir.resolve("watched/album/2026"))
      test(dir)
    } finally FileUtils.deleteDirectory(dir.toFile)
  }

  /** The directory in use as a file system of the test's own answers for it: where it is, or that it fails or hangs */
  private class Disk {
    @volatile var place: Option[Place] = None
    @volatile var isHanging = false
    private val release = new CountDownLatch(1)

    val realPaths: RealPaths = RealPaths(
      _ => {
        if (isHanging) release.await(60, TimeUnit.SECONDS): Unit
        place.getOrElse(throw new IOException("No such directory"))
      },
      limit = 100.millis
    )

    def letGo(): Unit = release.countDown()
  }

  private def withDisk(test: Disk => Unit): Unit = {
    val disk = new Disk
    try test(disk)
    finally disk.letGo()
  }

  /** How each of the paths overlaps the directory in use, if it does */
  private def overlaps(disk: Disk, paths: List[Path]): List[Option[String]] = {
    val words = OverlapWords(same = "same", inside = "inside", contains = "contains", reason = "overlaps")
    val inUse = List(InUse(shown.toString, "Archive", None, words))
    paths.map(PathRules.overlap(_, OwnDirectories(Nil), inUse, disk.realPaths).map(_.error))
  }

  /** The directory as it is under a second path, with the same file keys, if the file system has such a thing */
  private def again(directory: Path): Place = {
    val place = Place.of(directory)
    // Windows' has none
    assume(place.key.isDefined)
    place.copy(real = shown)
  }

  // Slow keeps it out of CI, where it is flaky: an answer later than the 100 ms limit is taken as the path as written
  test("A second path to a directory is told by what the file system knows it by, at, above and below", Slow) {

    /**
     * Setup:
     *
     * A directory "watched/album/2026", and an External folder's directory under a path that has nothing in common with it, which
     * is, by its file key and those of the directories above it, one of these directories or another.
     *
     * Assertions:
     *
     * With the External folder's directory being "album", a path to "album" is the same, "2026" is inside it and "watched"
     * contains it.
     *
     * Edge cases:
     *
     * Being a directory beside "watched", it overlaps nothing.
     */
    withDirectories {
      dir =>
        val paths @ List(album, _, _) = List("watched/album", "watched/album/2026", "watched").map(dir.resolve): @unchecked
        withDisk {
          disk =>
            disk.place = Some(again(album))
            overlaps(disk, paths) shouldBe List(Some("same"), Some("inside"), Some("contains"))

            disk.place = Some(again(Files.createDirectory(dir.resolve("beside"))))
            overlaps(disk, paths) shouldBe List(None, None, None)
        }
    }
  }

  // Slow keeps it out of CI, where it is flaky: an answer later than the 100 ms limit is taken as the path as written
  test(
    "A directory that does not answer is compared by its path alone, not by what its file system knew it by",
    Slow) {

    /**
     * Setup:
     *
     * A directory "watched/album/2026", and an External folder's directory that was last known to the file system as "album" is
     * now. It then hangs, as on a mount whose server is gone, or fails, as one whose drive was taken out: the next drive, a
     * camera's card, may be known by the very same.
     *
     * Assertions:
     *
     * Neither "album" nor a directory in it or above it overlaps it while it does not answer.
     *
     * Edge cases:
     *
     * A directory that hangs keeps the real path it last had: where that was "album", as a symbolic link led there, the three
     * overlap it still. One that fails has no files there, and keeps its path as written alone.
     */
    withDirectories {
      dir =>
        val paths @ List(album, _, _) = List("watched/album", "watched/album/2026", "watched").map(dir.resolve): @unchecked
        def lastAt(place: Place)(goAway: Disk => Unit): List[Option[String]] = {
          val disk = new Disk
          try {
            disk.place = Some(place)
            overlaps(disk, paths).flatten should have size 3
            disk.place = None
            goAway(disk)
            overlaps(disk, paths)
          } finally disk.letGo()
        }

        lastAt(again(album))(_.isHanging = true) shouldBe List(None, None, None)
        lastAt(again(album))(_ => ()) shouldBe List(None, None, None)

        lastAt(Place.of(album))(_.isHanging = true) shouldBe List(Some("same"), Some("inside"), Some("contains"))
        lastAt(Place.of(album))(_ => ()) shouldBe List(None, None, None)
    }
  }
}
