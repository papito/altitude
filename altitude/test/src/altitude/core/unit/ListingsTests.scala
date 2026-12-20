package altitude.core.unit

import altitude.test.IntegrationTestUtil.symbolicLink
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.tagobjects.Slow
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import altitude.core.Const
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.service.scan.DirectoryCalls
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.Listing
import altitude.core.service.scan.Listings
import altitude.core.util.DaemonThreads

/**
 * What tells whether a file may be one of a directory's: the listing of that directory, when there is none to be had, and the
 * threads on which directories are listed that may hang. Each test lists fresh directories of its own.
 */
@DoNotDiscover class ListingsTests extends AnyFunSuite {
  private val C = Const.ExternalFolder
  private val modified = FileTime.fromMillis(1_700_000_000_000L)
  private val (firstScan, secondScan, thirdScan) =
    (LocalDateTime.of(2026, 1, 1, 10, 0), LocalDateTime.of(2026, 1, 1, 10, 10), LocalDateTime.of(2026, 1, 1, 10, 20))

  private def withDirectory(test: Path => Unit): Unit = {
    val dir = Files.createTempDirectory("altitude-listing").toRealPath()
    try test(dir)
    finally FileUtils.deleteDirectory(dir.toFile)
  }

  /** A file of so many bytes at the path under the directory, in directories made for it */
  private def file(dir: Path, relPath: String, bytes: Int): Path = {
    val path = dir.resolve(relPath)
    Files.createDirectories(path.getParent)
    Files.setLastModifiedTime(Files.write(path, new Array[Byte](bytes)), modified)
  }

  /** What an External folder remembers of a file of so many bytes, as a scan of it found the file first at that time */
  private def remembered(relPath: String, bytes: Int, foundAt: LocalDateTime = firstScan): ExternalFile =
    ExternalFile(
      externalFolderId = "archive",
      relPath = relPath,
      sizeBytes = bytes,
      modifiedAt = modified.toMillis,
      foundAt = Some(foundAt))

  /** A file of that name, size and modified time, found by another path */
  private def found(name: String, bytes: Long, modifiedAt: Long = modified.toMillis): Found =
    Found(name, Path.of(name), bytes, FileTime.fromMillis(modifiedAt))

  /** Whether the directory that is listed may have the file */
  private def mayHave(listing: Listing)(name: String, bytes: Long, modifiedAt: Long): Boolean =
    listing.mayHave(found(name, bytes, modifiedAt))

  private def listed(dir: Path): Listing = Listing.of(dir).toOption.get

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis)))(f)

  test("A listing has every file, also where no scan looks, and none that only a link leads to") {

    /**
     * Setup:
     *
     * A directory with a file of 10 bytes at its top, others of 20, 21, 22 and 23 in a directory, in one that imports ignore,
     * under a name that imports ignore, and at a path longer than a scan remembers. Beside it a directory with a file of 24
     * bytes, to which a symbolic link in the first leads.
     *
     * Assertions:
     *
     * The listing has each of them, and may have a file of the size and the time under any name, and not the one behind the link.
     *
     * Edge cases:
     *
     * Of a file with the name of the link, but for case, or of an empty file in the directory, it cannot be told.
     */
    withDirectory {
      root =>
        val dir = root.resolve("shown")
        file(dir, "top.png", bytes = 10)
        file(dir, "Trips/tram.png", bytes = 20)
        file(dir, ".incoming/hidden.png", bytes = 21)
        file(dir, "half.png.part", bytes = 22)
        file(dir, "begun.png", bytes = 0)
        val tooLong = (List.fill(14)("d" * 200) :+ "deep.png").mkString("/")
        val isDeep =
          try { file(dir, tooLong, bytes = 23); true }
          catch { case _: IOException => false }
        file(root, "beside/linked.png", bytes = 24)
        symbolicLink(dir.resolve("Link.png"), root.resolve("beside/linked.png"))

        val listing = listed(dir)

        def has(bytes: Int): Boolean = mayHave(listing)("any.png", bytes.toLong, modified.toMillis)
        List(10, 20, 21, 22, 23, 24).map(has) shouldBe List(true, true, true, true, isDeep, false)
        List("link.png", "begun.png", "linked.png").map(name => listing.doubtOn(found(name, 24), None)) shouldBe
          List(Some(C.ENTRY_CLOSED), Some(C.ENTRY_CLOSED), None)
    }
  }

  test("A file may be a listed one by its size with its name, but for case and accents, or with its time, to two seconds") {

    /**
     * Setup:
     *
     * The listing of a directory with "Café.png" of 20 bytes.
     *
     * Assertions:
     *
     * A file of 20 bytes may be it by the name in another case, or with the accent spelled another way, whatever its time; and by
     * its time, up to two seconds off, whatever its name.
     *
     * Edge cases:
     *
     * Neither the name and the time with another size do, nor the size alone.
     */
    withDirectory {
      dir =>
        file(dir, "Café.png", bytes = 20)
        val listing = listed(dir)
        val (at, anHour) = (modified.toMillis, 3600 * 1000L)

        List(
          ("CAFÉ.PNG", 20L, at - anHour),
          ("Café.png", 20L, at + anHour),
          ("CAF~1.PNG", 20L, at - 2000),
          ("CAF~1.PNG", 20L, at + 2000)
        ).map(mayHave(listing)) shouldBe List(true, true, true, true)
        List(("Café.png", 21L, at), ("Cafe.png", 20L, at + 2001), ("CAF~1.PNG", 20L, at - anHour)).map(mayHave(listing)) shouldBe
          List(false, false, false)
    }
  }

  test("What the server may not read is passed over, and of a file like one remembered that is not there it cannot be told") {

    /**
     * Setup:
     *
     * The walk of a directory with "a.png", told that "private.png" cannot be read, as the file system tells it: in each of the
     * two ways in which it denies it, as gone since its directory was listed, and as failed on the disk or the network. Then that
     * the listing of a directory broke off midway. Remembered are "a.png", and of other sizes "b.png" and "privateer.png".
     *
     * Assertions:
     *
     * Denied in either way, the listing has "a.png". Whether it has a file like one of the other two cannot be told, be it by the
     * name, by the time or by the content. One that went leaves a walk that may have missed a file. The other failures end the
     * walk.
     *
     * Edge cases:
     *
     * Of a file of another size and content than these it can be told, unless it has the name of what cannot be read.
     */
    withDirectory {
      dir =>
        val top = file(dir, "a.png", bytes = 20)
        val entry = dir.resolve("private.png")
        val memory =
          List(remembered("a.png", 20), remembered("b.png", 21), remembered("privateer.png", 22).copy(checksum = Some("c")))
        def walk: Listing.Walk = new Listing.Walk(dir, memory)
        for (
          denied <- List(
            new AccessDeniedException(s"$entry"),
            new FileSystemException(s"$entry", null, "Operation not permitted"))
        ) {
          val walking = walk
          walking.visitFile(top, Files.readAttributes(top, classOf[BasicFileAttributes]))
          walking.visitFileFailed(entry, denied) shouldBe FileVisitResult.CONTINUE
          walking.hasMissed shouldBe false
          val listing = walking.listing.toOption.get
          def told(file: Found, checksum: Option[String] = None): (Boolean, Option[String]) =
            (listing.mayHave(file), listing.doubtOn(file, checksum))

          told(found("a.png", 20)) shouldBe (true, None)
          for (file <- List(found("b.png", 21, 0), found("B~1.PNG", 21), found("privateer.png", 22, 0)))
            told(file) shouldBe (false, Some(C.FILE_LOST))
          told(found("any.png", 99, 0), checksum = Some("c")) shouldBe (false, Some(C.FILE_LOST))
          told(found("b.png", 99), checksum = Some("other")) shouldBe (false, None)
          told(found("Private.PNG", 99)) shouldBe (false, Some(C.ENTRY_CLOSED))
        }

        val failure = new FileSystemException(s"$entry", null, "Input/output error")
        intercept[FileSystemException](walk.visitFileFailed(entry, failure)) shouldBe failure
        intercept[FileSystemException](walk.postVisitDirectory(entry, failure)) shouldBe failure
        val missing = walk
        missing.visitFileFailed(entry, new NoSuchFileException(s"$entry")) shouldBe FileVisitResult.CONTINUE
        missing.hasMissed shouldBe true
    }
  }

  test("A directory has no listing if it, or one in it, has no file left of those it had, as another volume may be at its path") {

    /**
     * Setup:
     *
     * A directory with "a.png" and "b.png" at its top, "Trips/c.png", and "volume/stray.txt", each of another size.
     *
     * Assertions:
     *
     * It has a listing where nothing is remembered of it, or all that is remembered is there; and where files are gone, however
     * many, from a directory that still has one that was found by the time they were, at any depth.
     *
     * It has none where a directory has no such file: all that it had are gone; or only files are there that were found later, as
     * those of another volume that was scanned since are, or "stray.txt", written while the volume was away; or they are there
     * with another size or modified time, as on another camera's card.
     *
     * Edge cases:
     *
     * A file that a scan found changed counts as gone, with the files that were found before the change as evidence, and not
     * those of the same scan. A file that another directory has come to have since, by its size and time, was moved there; one
     * that was there all along is a copy of it. One below a symbolic link says nothing.
     */
    withDirectory {
      dir =>
        file(dir, "a.png", bytes = 20)
        file(dir, "b.png", bytes = 21)
        file(dir, "Trips/c.png", bytes = 22)
        file(dir, "volume/stray.txt", bytes = 23)
        symbolicLink(dir.resolve("link"), dir.resolve("Trips"))
        val List(a, b, c, stray) =
          List("a.png" -> 20, "b.png" -> 21, "Trips/c.png" -> 22, "volume/stray.txt" -> 23).map(remembered(_, _)): @unchecked
        val gone = (1 to 9).toList.map(n => remembered(s"gone-$n.png", 30 + n))
        val away = List(remembered("volume/d.png", 40), remembered("volume/deep/e.png", 41))
        def later(file: ExternalFile): ExternalFile = file.copy(foundAt = Some(secondScan))
        def changed(file: ExternalFile): ExternalFile = later(file).copy(state = ExternalFileState.Changed)
        def isListed(files: ExternalFile*): Boolean = Listing.of(dir, files) match {
          case Left(reason) =>
            reason shouldBe C.FILES_LOST
            false
          case Right(_) => true
        }

        isListed() shouldBe true
        isListed(a, b, c, stray) shouldBe true
        isListed(a :: gone*) shouldBe true
        isListed(c :: gone*) shouldBe true
        isListed(later(a) :: gone.map(later)*) shouldBe true

        isListed(gone*) shouldBe false
        isListed(later(a) :: gone*) shouldBe false
        isListed(a :: away*) shouldBe false
        isListed(a, later(stray), away.head) shouldBe false
        isListed(a, stray, away.head) shouldBe true
        isListed(a.copy(sizeBytes = 99), b.copy(modifiedAt = 0)) shouldBe false

        isListed(changed(a), b) shouldBe true
        isListed(changed(a), later(b)) shouldBe false
        isListed(changed(c), a) shouldBe false
        isListed(a, remembered("volume/moved.png", 22)) shouldBe true
        isListed(a, later(c), remembered("volume/moved.png", 22)) shouldBe true
        isListed(a, c, remembered("volume/moved.png", 22)) shouldBe false
        isListed(a, remembered("link/f.png", 40)) shouldBe true
        isListed(a, b.copy(foundAt = Some(thirdScan)), changed(c)) shouldBe false
    }
  }

  test("A directory that changes while it is listed is listed once more, and has no listing if it changes again") {

    /**
     * Setup:
     *
     * A directory with four files. As a walk of it comes to the first, all are renamed, so that the others are gone as the walk
     * looks at them: in the first walk alone, or in each. And a symbolic link to a directory, which is led to another one the
     * same way.
     *
     * Assertions:
     *
     * Where it is the first walk alone, the listing has every file as a second walk finds it, and none of the directory that the
     * link led to at first. Where it is in each, there is none.
     */
    withDirectory {
      root =>
        for (isEachTime <- List(false, true)) withClue(s"each time: $isEachTime: ") {
          val dir = root.resolve(s"shown-$isEachTime")
          for (n <- 1 to 4) file(dir, s"0-$n.png", bytes = 20 + n)
          val beyond = List("first", "second").map(name => file(root, s"$isEachTime-$name/$name.png", bytes = 30).getParent)
          val link = symbolicLink(root.resolve(s"link-$isEachTime"), beyond.head)
          var (walks, isMet) = (0, false)

          def once(entry: Path)(change: => Unit): Unit =
            if (!Files.isRegularFile(entry)) isMet = false
            else if (!isMet) {
              isMet = true
              walks += 1
              if (walks == 1 || isEachTime) change
            }
          def renameOthers(entry: Path): Unit = once(entry) {
            for (n <- 1 to 4; from = dir.resolve(s"${walks - 1}-$n.png"))
              Files.move(from, from.resolveSibling(s"$walks-$n.png")): Unit
          }
          def leadElsewhere(entry: Path): Unit = once(entry) {
            Files.delete(link)
            symbolicLink(link, beyond(walks % 2)): Unit
          }

          val listing = Listing.of(dir, looking = renameOthers)
          walks shouldBe 2
          walks = 0
          val linked = Listing.of(link, looking = leadElsewhere)
          walks shouldBe 2
          if (isEachTime)
            (listing.left.toOption, linked.left.toOption) shouldBe (Some(C.CHANGES_MEANWHILE), Some(C.CHANGES_MEANWHILE))
          else {
            (1 to 4).map(n => mayHave(listing.toOption.get)(s"1-$n.png", 20 + n, 0)) shouldBe List.fill(4)(true)
            List("first.png", "second.png").map(mayHave(linked.toOption.get)(_, 30, 0)) shouldBe List(false, true)
          }
        }
    }
  }

  test("A directory that is missing, is a file, fails, or has no file that a scan reads has no listing, and says why") {

    /**
     * Setup:
     *
     * A path with nothing at it, a file, an empty directory, one with files alone that imports ignore, an empty file among them,
     * and one whose walk fails at its file.
     *
     * Assertions:
     *
     * None has a listing, for the reason that each has.
     */
    withDirectory {
      root =>
        val (failing, ignored) = (root.resolve("failing"), root.resolve("ignored"))
        val photo = file(failing, "a.png", bytes = 20)
        file(ignored, ".Trashes/a.png", bytes = 20)
        file(ignored, ".DS_Store", bytes = 20)
        file(ignored, "empty.png", bytes = 0)
        val listings = new Listings(looking = at => if (at == photo) throw new IOException("It broke"))
        def reason(dir: Path): String = listings.of(Set(dir))(_ => Nil)(dir).listing.left.toOption.get

        reason(root.resolve("missing")) shouldBe C.PATH_MISSING
        reason(photo) shouldBe C.PATH_NOT_DIRECTORY
        reason(Files.createDirectory(root.resolve("empty"))) shouldBe C.NO_FILES
        reason(ignored) shouldBe C.NO_FILES
        reason(failing) shouldBe C.NOT_LISTED_WHOLE.format("java.io.IOException: It broke")
    }
  }

  test("A walk that gets no further is waited for once, and the directory is walked again once it ends") {

    /**
     * Setup:
     *
     * Two directories with a file each; the walk of the first hangs at its file, until it is let go. A walk may get no further
     * for 300 milliseconds.
     *
     * Assertions:
     *
     * Asked for together, the first does not answer, and the second has its listing. Both were walked at once, off the caller's
     * thread, on threads that keep no server from stopping.
     *
     * While the first hangs it is said not to answer at once, forty times, and no other walk of it begins. Once it is let go, it
     * is walked anew and listed.
     */
    withDirectory {
      root =>
        val (hung, free) = (root.resolve("hung"), root.resolve("free"))
        val photo = file(hung, "a.png", bytes = 20)
        file(free, "b.png", bytes = 20)
        val release = new CountDownLatch(1)
        val looked = new ConcurrentLinkedQueue[(Path, Thread)]()
        val listings = new Listings(
          stall = 300.millis,
          looking = at => {
            looked.add((at, Thread.currentThread))
            if (at == photo) release.await(60, TimeUnit.SECONDS): Unit
          })
        def timesWalked: Int = looked.asScala.count(_._1 == photo)

        try {
          val answers = listings.of(Set(hung, free))(_ => Nil)
          answers(hung).listing shouldBe Left(C.NO_ANSWER)
          answers(hung).took should be >= 300.millis
          answers(free).listing.map(mayHave(_)("b.png", 20L, 0L)) shouldBe Right(true)
          looked.asScala.map(_._2).filter(_ == Thread.currentThread) shouldBe empty
          looked.asScala.forall(_._2.isDaemon) shouldBe true

          val started = Deadline.now
          for (_ <- 1 to 40) listings.of(Set(hung))(_ => Nil)(hung).listing shouldBe Left(C.NO_ANSWER)
          (Deadline.now - started) should be < 300.millis * 20
          timesWalked shouldBe 1
        } finally release.countDown()

        eventually(listings.of(Set(hung))(_ => Nil)(hung).listing.map(mayHave(_)("a.png", 20L, 0L)) shouldBe Right(true))
        timesWalked should be >= 2
    }
  }

  test("A walk that takes long is waited for as long as it gets on") {

    /**
     * Setup:
     *
     * A directory with ten files, whose walk takes 100 milliseconds for each. A walk may get no further for 300 milliseconds.
     *
     * Assertions:
     *
     * It is listed whole, though it takes three times as long, and the answer says how long it took.
     */
    withDirectory {
      dir =>
        for (n <- 1 to 10) file(dir, s"$n.png", bytes = 20 + n)
        val listings = new Listings(stall = 300.millis, looking = _ => Thread.sleep(100))

        val answer = listings.of(Set(dir))(_ => Nil)(dir)

        answer.listing.map(listing => (21L to 30L).count(mayHave(listing)("any.png", _, modified.toMillis))) shouldBe Right(10)
        answer.took should be > 900.millis
    }
  }

  test("A walk that dies, or that has no thread to run on, does not answer, and the directory is walked anew when next asked") {

    /**
     * Setup:
     *
     * A directory with a file, whose first walk runs out of memory. Calls to a directory for the first of which no thread can be
     * started. Either may get no further for a minute.
     *
     * Assertions:
     *
     * The first has no answer, with no wait for that minute, and the next is answered.
     */
    withDirectory {
      dir =>
        file(dir, "a.png", bytes = 20)
        val (isFirstWalk, isFirstThread) = (new AtomicBoolean(true), new AtomicBoolean(true))
        val listings =
          new Listings(looking = _ => if (isFirstWalk.compareAndSet(true, false)) throw new OutOfMemoryError("Of the test"))
        val started = Deadline.now

        listings.of(Set(dir))(_ => Nil)(dir).listing shouldBe Left(C.NO_ANSWER)
        listings.of(Set(dir))(_ => Nil)(dir).listing.map(mayHave(_)("a.png", 20L, 0L)) shouldBe Right(true)

        val calls = new DirectoryCalls[Int](
          "test-calls",
          limit = 1.minute,
          Some(
            work =>
              if (isFirstThread.compareAndSet(true, false)) throw new OutOfMemoryError("Of the test")
              else DaemonThreads.named("test-calls").newThread(work))
        )
        calls.to(dir)(_ => 1).result shouldBe None
        calls.to(dir)(_ => 2).result shouldBe Some(2)
        (Deadline.now - started) should be < 30.seconds
    }
  }

  // Slow keeps it out of CI, where it is flaky: the call that answers must end within the 50 ms limit
  test("The calls that nobody waits for any more are told as hanging until they answer", Slow) {

    /**
     * Setup:
     *
     * Calls to three paths below a directory, with a limit of 50 milliseconds. Two of them hang, and one of these is waited for.
     *
     * Assertions:
     *
     * Before anybody has waited for the limit none hangs. Then the one that was given up does, and the one that answered does
     * not. The other that does not answer is not told of, as nobody has asked what it answered. Once it answers, the first does
     * not hang any more.
     */
    val release = CountDownLatch(1)
    val calls = DirectoryCalls[Boolean]("test-calls", 50.millis)
    val List(givenUp, unasked, answering) = List("a", "b", "c").map(Path.of("directory").resolve): @unchecked

    val first = calls.to(givenUp)(_ => release.await(60, TimeUnit.SECONDS))
    calls.to(unasked)(_ => release.await(60, TimeUnit.SECONDS)): Unit
    calls.hanging shouldBe empty
    calls.to(answering)(_ => true).result shouldBe Some(true)
    first.result shouldBe None
    calls.hanging shouldBe Set(givenUp)

    release.countDown()
    eventually(calls.hanging shouldBe empty)
    calls.to(givenUp)(_ => true).result shouldBe Some(true)
  }
}
