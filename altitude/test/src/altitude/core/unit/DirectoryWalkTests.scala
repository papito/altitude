package altitude.core.unit

import java.nio.file.Files
import java.nio.file.FileSystems
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit.NANOSECONDS
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters.*

import altitude.core.Const
import altitude.core.service.scan.DirectoryWalk
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.service.scan.OwnDirectories

/**
 * The walk of a scanned directory: which of the paths it did not find it confirms are gone, and which it cannot tell about. Each
 * test walks a fresh directory of its own.
 */
@DoNotDiscover class DirectoryWalkTests extends AnyFunSuite {

  private def withDirectory(test: Path => Unit): Unit = {
    val dir = Files.createTempDirectory("altitude-walk").toRealPath()
    try test(dir)
    finally FileUtils.deleteDirectory(dir.toFile)
  }

  /** A file of a few bytes at the path under the directory, in directories made for it */
  private def file(dir: Path, relPath: String, bytes: Int = 4): Path = {
    val path = dir.resolve(relPath)
    Files.createDirectories(path.getParent)
    Files.write(path, Array.fill(bytes)(1.toByte))
  }

  /** The path of a new file, too long for a scan to remember; none where the file system refuses it */
  private def tooLongFile(dir: Path): Option[String] = {
    val relPath = (List.fill(14)("d" * 200) :+ "deep.png").mkString("/")
    try { file(dir, relPath); Some(relPath) }
    catch { case _: java.io.IOException => None }
  }

  private def walk(dir: Path, own: Path*): Walked = DirectoryWalk.walk(dir, OwnDirectories(own.toList))

  private def pathsOf(walked: Walked): List[String] = walked.files.map(_.relPath)

  private def gone(walked: Walked)(relPaths: String*): List[String] = relPaths.toList.filter(walked.isGone)

  private val posixPermissions: Boolean = FileSystems.getDefault.supportedFileAttributeViews.contains("posix")

  test("The directory walk marks only confirmed missing paths as gone") {

    /**
     * Setup:
     *
     * A directory with a file at its top and one in "Trips", an empty file, files and a directory under names that imports
     * ignore, and a file whose path is longer than a scan remembers.
     *
     * Assertions:
     *
     * The two files are found. A path that nothing stands at is gone, at the top, in Trips, and in a directory that is not there.
     * What stands at its path is not gone, whether it is a file found, the empty one, or one that imports ignore or that is too
     * long to remember, and neither is what is below an ignored directory.
     *
     * Edge cases:
     *
     * Where a directory now has a file's name, or a file that of a directory above a file, the file that was there is gone.
     */
    withDirectory {
      dir =>
        file(dir, "here.png")
        file(dir, "Trips/tram.png")
        file(dir, "empty.png", bytes = 0)
        file(dir, "Thumbs.db")
        file(dir, "half.png.part")
        file(dir, ".trash/old.png")
        val tooLong = tooLongFile(dir)

        val walked = walk(dir)
        pathsOf(walked) shouldBe List("Trips/tram.png", "here.png")
        (walked.isListed, walked.isEmpty) shouldBe (true, false)

        gone(walked)(
          "gone.png",
          "Trips/gone.png",
          "Gone/a.png",
          "Gone/deeper/a.png",
          "Trips",
          "here.png/a.png") should have size 6
        gone(walked)("here.png", "Trips/tram.png", "empty.png", "Thumbs.db", "half.png.part", ".trash/old.png") shouldBe Nil
        walked.tooLong shouldBe tooLong.toList
        gone(walked)(tooLong.toList*) shouldBe Nil
    }
  }

  test("The directory walk calls onFile once for each file it finds") {

    /**
     * Setup:
     *
     * A directory with a file at its top, one in "Trips" and one in "Trips/Lisbon". Beside them are an empty file, a file and a
     * directory under names that imports ignore, and a file whose path is longer than a scan remembers.
     *
     * Assertions:
     *
     * onFile is called three times, once for each file that the walk returns.
     */
    withDirectory {
      dir =>
        List("here.png", "Trips/tram.png", "Trips/Lisbon/hill.png").foreach(file(dir, _))
        file(dir, "empty.png", bytes = 0)
        file(dir, "Thumbs.db")
        file(dir, ".trash/old.png")
        tooLongFile(dir)
        var calls = 0

        val walked = DirectoryWalk.walk(dir, OwnDirectories(Nil), onFile = () => calls += 1)
        pathsOf(walked) shouldBe List("Trips/Lisbon/hill.png", "Trips/tram.png", "here.png")
        calls shouldBe 3
    }
  }

  test("The directory walk reports the volume that contains each file") {

    /**
     * Setup:
     *
     * A directory with "usb" on another device, as a mounted volume is. In "usb" are "usb/sub", on the same device, and
     * "usb/card", on a third. "local" is on the directory's own device, and that of "unknown" cannot be told. The devices are the
     * test's own, since no test can mount a volume everywhere.
     *
     * Assertions:
     *
     * A file at the top, of "local" and of "unknown" is on the directory's own volume. Those of "usb" and "usb/sub" are on the
     * one mounted at "usb", and that of "usb/card" on the one mounted there. A path where nothing is gets the same answer.
     *
     * Edge cases:
     *
     * Where the system reports no device at all, as Windows does, every file is on the directory's own.
     */
    withDirectory {
      dir =>
        val paths = List("a.png", "local/a.png", "unknown/a.png", "usb/a.png", "usb/card/a.png", "usb/sub/a.png")
        paths.foreach(file(dir, _))
        val devices = Map("" -> 1L, "local" -> 1L, "usb" -> 2L, "usb/sub" -> 2L, "usb/card" -> 3L)
        def nameOf(directory: Path) = dir.relativize(directory).iterator.asScala.mkString("/")
        val walked = DirectoryWalk.walk(dir, OwnDirectories(Nil), device = directory => devices.get(nameOf(directory)))

        walked.files.map(_.volume) shouldBe List(None, None, None, Some("usb"), Some("usb/card"), Some("usb"))
        List("gone.png", "local/gone.png", "usb/Trips/gone.png", "usb/card/gone.png").map(walked.volumeOf) shouldBe
          List(None, None, Some("usb"), Some("usb/card"))
        DirectoryWalk.walk(dir, OwnDirectories(Nil), device = _ => None).files.map(_.volume).distinct shouldBe List(None)
        walk(dir).files.map(_.volume).distinct shouldBe List(None)
    }
  }

  test("The directory walk leaves paths at or below symbolic links unconfirmed") {

    /**
     * Setup:
     *
     * A directory in which a file and a directory were each replaced by a symbolic link to where they were moved. A third link
     * leads nowhere.
     *
     * Assertions:
     *
     * Nothing is found, and none of the paths at and below the links is gone. One beside them is. A system that makes no links
     * cancels the test.
     */
    withDirectory {
      dir =>
        val shown = Files.createDirectories(dir.resolve("shown"))
        file(dir, "elsewhere/moved.png")
        val links = Map("photo.png" -> "elsewhere/moved.png", "Trips" -> "elsewhere", "dangling.png" -> "nowhere.png")
        try links.foreach((name, target) => Files.createSymbolicLink(shown.resolve(name), dir.resolve(target)))
        catch { case _: java.io.IOException => cancel("This system makes no symbolic links") }

        val walked = walk(shown)
        pathsOf(walked) shouldBe Nil
        walked.isEmpty shouldBe false
        gone(walked)("photo.png", "Trips/moved.png", "Trips/Lisbon/tram.png", "dangling.png", "gone.png") shouldBe List(
          "gone.png")
    }
  }

  test("The directory walk marks no files as gone when it cannot list or read their directory") {

    /**
     * Setup:
     *
     * A directory with a file in each of three others: "open"; "locked", which the server may not list; and "named", whose names
     * the server may list but nothing more.
     *
     * Assertions:
     *
     * The file of "open" is found. What is remembered in "locked" and in "named", and in directories below them, is not gone,
     * while what is missing from "open" is. The note of a Watch folder names "locked" alone; the full one counts "named" too.
     */
    assume(posixPermissions)
    withDirectory {
      dir =>
        List("open", "locked", "named").foreach(name => file(dir, s"$name/photo.png"))
        val List(locked, named) = List("locked", "named").map(dir.resolve): @unchecked
        try {
          Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
          Files.setPosixFilePermissions(named, PosixFilePermissions.fromString("r--r--r--"))
          // Root reads whatever the permissions say
          assume(!Files.isReadable(locked))

          val walked = walk(dir)
          pathsOf(walked) shouldBe List("open/photo.png")
          gone(walked)(
            "locked/photo.png",
            "locked/deeper/photo.png",
            "named/photo.png",
            "named/photo.png/deeper.png",
            "open/gone.png") shouldBe List("open/gone.png")

          val R = Const.ScannedDirectory
          walked.problem shouldBe Some(R.DIRECTORY_UNREADABLE.format(locked))
          walked.fullProblem shouldBe Some(R.DIRECTORIES_UNREADABLE.format(2, locked))
        } finally List(locked, named).foreach(Files.setPosixFilePermissions(_, PosixFilePermissions.fromString("rwxr-xr-x")))
    }
  }

  test("The directory walk identifies unreadable directories and detects changes to them") {

    /**
     * Setup:
     *
     * A directory with three others: "open"; "locked", which the server may not list; and "named", whose names the server may
     * list but nothing more. It is walked twice, and again once a file was moved into "locked" and one into "named".
     *
     * Assertions:
     *
     * "locked" and "named" are closed, each with the same look until a file is moved into it, and then with another.
     */
    assume(posixPermissions)
    withDirectory {
      dir =>
        List("open/1.png", "open/2.png", "locked/photo.png", "named/photo.png").foreach(file(dir, _))
        val List(locked, named) = List("locked", "named").map(dir.resolve): @unchecked
        def set(directory: Path, permissions: String): Unit =
          Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString(permissions)): Unit
        def close(): Unit = { set(locked, "---------"); set(named, "r--r--r--") }
        def open(): Unit = List(locked, named).foreach(set(_, "rwxr-xr-x"))
        // A file system stamps times by a clock that may move once every few milliseconds: a change within the same tick as the
        // directory's last one would leave its look as it was
        def waitPastTimesOf(directory: Path): Unit = {
          def nanos(attribute: String) =
            Files.getAttribute(directory, attribute, LinkOption.NOFOLLOW_LINKS).asInstanceOf[FileTime].to(NANOSECONDS)
          val last = nanos("lastModifiedTime").max(nanos("unix:ctime"))
          val probe = dir.resolve("probe")
          while ({ Files.write(probe, Array[Byte](1)); Files.getLastModifiedTime(probe).to(NANOSECONDS) <= last }) ()
          Files.delete(probe)
        }
        try {
          close()
          assume(!Files.isReadable(locked))
          val closed = walk(dir).closed
          closed.keySet shouldBe Set("locked", "named")
          walk(dir).closed shouldBe closed
          waitPastTimesOf(locked)

          set(locked, "-wx------")
          Files.move(dir.resolve("open/1.png"), locked.resolve("1.png"))
          set(named, "rwxr-xr-x")
          Files.move(dir.resolve("open/2.png"), named.resolve("2.png"))
          close()
          val after = walk(dir).closed
          after.keySet shouldBe closed.keySet
          after.keySet.filter(name => after(name) == closed(name)) shouldBe Set.empty

          open()
          walk(dir).closed shouldBe Map.empty
        } finally open()
    }
  }

  test("Symbolic links and empty files cover their paths and all descendants") {

    /**
     * Setup:
     *
     * A directory with a symbolic link "Trips" to one elsewhere, an empty file and a file.
     *
     * Assertions:
     *
     * What was at the link, below it or at the empty file is covered. The file is not, and neither is a path where nothing is.
     */
    withDirectory {
      dir =>
        val shown = Files.createDirectories(dir.resolve("shown"))
        file(dir, "elsewhere/moved.png")
        file(shown, "empty.png", bytes = 0)
        file(shown, "photo.png")
        try Files.createSymbolicLink(shown.resolve("Trips"), dir.resolve("elsewhere")): Unit
        catch { case _: java.io.IOException => cancel("This system makes no symbolic links") }

        val walked = walk(shown)
        List("Trips", "Trips/moved.png", "Trips/Lisbon/tram.png", "empty.png", "photo.png", "gone.png")
          .filter(walked.isCovered) shouldBe List("Trips", "Trips/moved.png", "Trips/Lisbon/tram.png", "empty.png")
    }
  }

  test("The directory walk distinguishes missing, empty, and nonempty directories") {

    /**
     * Setup:
     *
     * A directory that is missing, as one whose volume went away as its walk began; an empty one; and one that holds nothing but
     * a file that imports ignore.
     *
     * Assertions:
     *
     * The walk of the missing one was not listed, is not said to be empty, and vouches for nothing. The empty one was listed, is
     * empty, and every path is gone from it. The third is listed and not empty, and every other path is gone from it.
     */
    withDirectory {
      dir =>
        val missing = walk(dir.resolve("missing"))
        (missing.files, missing.isListed, missing.isEmpty, missing.isGone("a.png")) shouldBe (Nil, false, false, false)

        val empty = walk(Files.createDirectories(dir.resolve("empty")))
        (empty.files, empty.isListed, empty.isEmpty, empty.isGone("Trips/a.png")) shouldBe (Nil, true, true, true)

        val ignored = walk(file(dir, "ignored/.DS_Store").getParent)
        (ignored.files, ignored.isListed, ignored.isEmpty, ignored.isGone("a.png")) shouldBe (Nil, true, false, true)
    }
  }

  test("The directory walk marks no files as gone under a directory it skips because Altitude owns it") {

    /**
     * Setup:
     *
     * A directory with a file at its top and one of the app's own directories below it.
     *
     * Assertions:
     *
     * The walk names the own directory and vouches for nothing, as it did not see the rest.
     */
    withDirectory {
      dir =>
        file(dir, "photo.png")
        val own = file(dir, "store/a.png").getParent

        val walked = walk(dir, own)
        walked.own shouldBe Some(own)
        walked.isGone("gone.png") shouldBe false
    }
  }

  test("A case-only rename marks the original path gone and finds the matching file at its new path") {

    /**
     * Setup:
     *
     * A directory with "Trips/Café.png", which is then renamed to "trips", and the file in it to "CAFÉ.PNG" with the accent as a
     * character of its own. Beside it are a file of another name, and one of the file's new name elsewhere.
     *
     * Assertions:
     *
     * The path the file had is gone, and the one file found like it is the renamed one, though a file system that ignores the
     * case and the spelling of an accent still opens it by the old path. The file it was renamed to is like itself.
     *
     * Edge cases:
     *
     * Nothing is like a path that differs in more than that. Where the file system tells the two names apart, both may be there:
     * then the old path is not gone, and both are like it.
     */
    withDirectory {
      dir =>
        val (before, after) = ("Trips/Café.png", "trips/CAFE\u0301.PNG")
        val old = file(dir, before)
        file(dir, "trips.png")
        file(dir, "elsewhere/CAFE\u0301.PNG")
        val ignoresCase = Files.exists(dir.resolve("TRIPS"))
        // In two steps, since the two names of a step may be one to the file system
        Files.move(old, dir.resolve("aside.png"))
        Files.move(dir.resolve("Trips"), dir.resolve("aside"))
        Files.move(dir.resolve("aside"), dir.resolve("trips"))
        Files.move(dir.resolve("aside.png"), dir.resolve(after))

        val walked = walk(dir)
        val List(renamed) = pathsOf(walked).filter(_.startsWith("trips/")): @unchecked
        gone(walked)(before, renamed) shouldBe List(before)
        for (path <- List(before, after)) walked.foundLike(path).map(_.relPath) shouldBe List(renamed)
        walked.foundLike("Trip/Café.png") shouldBe Nil
        walked.foundLike("Trips/Cafe.png") shouldBe Nil
        if (System.getProperty("os.name").startsWith("Mac") && ignoresCase) Files.exists(dir.resolve(before)) shouldBe true

        if (!ignoresCase) {
          file(dir, before)
          val both = walk(dir)
          both.isGone(before) shouldBe false
          both.foundLike(before) should have size 2
        }
    }
  }

  test("Missing-path checks stay fast even with thousands of undecodable filenames") {

    /**
     * Setup:
     *
     * What a walk could not tell about a directory of 20,000 entries with undecodable names, and 20,000 remembered files, half of
     * which may be among those entries.
     *
     * Assertions:
     *
     * Those are not gone, and the others are, and it takes less than five seconds: names compared each with each would take
     * minutes.
     */
    val count = 20000
    val unread = (0 until count).map(n => DirectoryWalk.keyOf(s"Caf\uFFFD $n.png")).toSet
    val unsure = DirectoryWalk.Unsure(passedOver = Set.empty, unread = Nil, unreadNames = Map("Trips" -> unread))
    val walked = Walked(Nil, Nil, Nil, Nil, own = None, isEmpty = false, unsure)

    val started = System.nanoTime
    val remembered = (0 until count).map(n => s"Trips/Café ${n + count / 2}.png")
    remembered.filter(walked.isGone) shouldBe remembered.drop(count / 2)
    (System.nanoTime - started) / 1000000 should be < 5000L
  }

  test("An undecodable filename prevents the directory walk from treating a possible match as gone") {

    /**
     * Setup:
     *
     * A directory with a file and a directory whose names hold U+FFFD in the place of two characters, as a JVM reads the bytes of
     * "Café.png" and "Été" under the C locale.
     *
     * Assertions:
     *
     * "Café.png", and a file in "Été", may be those entries and are not gone. Names that differ from them in the characters that
     * did decode are gone, whether ASCII or not, and so is "Café.png" in another directory.
     *
     * Edge cases:
     *
     * A third name reads as "É" and a U+FFFD, as under UTF-8, where one of its bytes is invalid. The name remembered for it under
     * Latin-1, where each byte is a character, has nothing in common with that, yet is not gone.
     */
    withDirectory {
      dir =>
        file(dir, "Caf��.png")
        file(dir, "��t��/lac.png")
        file(dir, "É\uFFFD.png")

        val walked = walk(dir)
        gone(walked)("Café.png", "Été/lac.png", "Été/deeper/lac.png", "Ã\u0089ÿ.png") shouldBe Nil
        val others = List("Cafeteria.png", "Café.jpg", "Plage d'été.png", "Trips/Café.png")
        gone(walked)(others*) shouldBe others
    }
  }
}
