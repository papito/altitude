package altitude.core.integration

import altitude.test.StandInWatch
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.*

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.WatchProblem
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ScanPace
import altitude.core.service.scan.ScanResult

/**
 * The External folders whose directories are watched, in a server whose rounds of scans a test drives, with stand-ins for the
 * system's watches and a time that the test lets pass. What a watch is told by the system is for `TreeWatchTests`, and what
 * becomes of one that fails or hangs for `ExternalWatchersTests`.
 */
@DoNotDiscover class ExternalFolderWatchTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  /** A server with its watches, the scans that it puts off, and the files it reads, each of which `reading` is told of first */
  private class Server(reading: Path => Unit = _ => ()) {
    private val watches = mutable.Buffer.empty[StandInWatch]
    private val began = Deadline.now
    private val passed = AtomicLong(0)

    /** Lets the time pass that changes wait by, and that a scan is told to have taken. None passes otherwise */
    def pass(time: FiniteDuration): Unit = passed.addAndGet(time.toNanos): Unit

    val (service, putOff) = scheduling(
      new ExternalFolderService(testApp) {
        override protected def now(): Deadline = began + passed.get.nanos
        override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
          reading(file.path)
          super.describe(externalFolder, file)
        }
      },
      watch = Some {
        root =>
          val watch = new StandInWatch(root)
          watches.synchronized(watches += watch): Unit
          watch
      }
    )

    /** The directories that are watched now, each as often as it is */
    def watched: List[Path] = watches.synchronized(watches.toList).filterNot(_.isClosed).map(_.root).sorted

    /** The one watch there is of the directory */
    def watchOf(dir: Path): StandInWatch = {
      val List(watch) = watches.synchronized(watches.toList).filter(watch => !watch.isClosed && watch.root == dir): @unchecked
      watch
    }

    /** One scan, up to its last file's offer, after which the directory is watched, or is not any more */
    def scanned(externalFolder: ExternalFolder): ScanResult = {
      val result = scan(externalFolder, service = service)
      settle(externalFolder)
      result
    }

    /** Lets the time pass that the one thing which is put off waits for, and does it */
    def next(): FiniteDuration = {
      eventually(putOff.synchronized(putOff should have size 1))
      val (after, work) = putOff.synchronized(putOff.remove(0))
      pass(after)
      testContext.letExternalFilesRest(java.time.Duration.ofMillis(after.toMillis))
      work()
      after
    }

    /** Waits until the scan that was started has ended */
    def scanEnds(externalFolder: ExternalFolder): Unit = eventually {
      service.statuses()(externalFolder.folderId) should not be ExternalFolderStatus.Scanning
      testContext.isExternalFolderWorking(externalFolder.persistedId) shouldBe false
    }

    /** The watch of the directory, once it has begun and the scan that its beginning asks for has ended. Nothing is put off then */
    def watching(externalFolder: ExternalFolder): StandInWatch = {
      val watch = watchOf(Path.of(externalFolder.path))
      eventually(watch.hasBegun shouldBe true)
      // That it takes long to begin, and that another has its turn then
      putOff.synchronized(putOff.clear())
      watch.begins()
      next() shouldBe ScanPace.QUIET
      scanEnds(externalFolder)
      watch
    }
  }

  test("A directory is watched from its first scan on for as long as the External folder is scanned and the directory is there") {

    /**
     * Setup:
     *
     * A server with three External folders, two of them of two Libraries on one directory, and a scan of each.
     *
     * Assertions:
     *
     * Nothing is watched before the first scan, and after it each of the three has a watch. Then, of one: a pause ends its watch,
     * and the scan that follows its resume begins another. An edit of the name leaves it, an edit of the path ends it, and the
     * next scan has the new directory watched. As that directory goes, the scan that finds it unavailable ends the watch, and the
     * one that finds it back begins one. Its removal ends it for good. The watch of the other Library's goes on all the while.
     *
     * Edge cases:
     *
     * A demotion of the owner pauses the External folders that are theirs, in every Library, and ends their watches. One whose
     * row went with its Library is let go of by the next round. A stop ends what is left, and nothing is watched after it.
     */
    val server = new Server()
    import server.*
    val (shared, own, moved) = (directory(), directory(), directory())
    val archive = external(shared)
    val scans = external(own, "Scans")
    val library = addLibrary()
    val twin = asAdmin(library)(external(shared))
    switchContextRepo(testContext.repository)
    watched shouldBe empty

    List(archive, scans).foreach(scanned)
    asAdmin(library)(Await.result(service.scan(twin.persistedId), 60.seconds): Unit)
    watched shouldBe List(shared, shared, own).sorted

    service.pause(archive.persistedId)
    eventually(watched shouldBe List(shared, own).sorted)
    service.resume(archive.persistedId)
    watched shouldBe List(shared, own).sorted
    scanned(archive)
    watched shouldBe List(shared, shared, own).sorted

    val watchBefore = watchOf(own)
    service.update(scans.persistedId, ExternalFolderSpec("Scans of 2026", own.toString))
    scanned(scans)
    watchOf(own) shouldBe watchBefore
    service.update(scans.persistedId, ExternalFolderSpec("Scans of 2026", moved.toString))
    eventually(watched shouldBe List(shared, shared))
    scanned(scans)
    watched shouldBe List(shared, shared, moved).sorted

    val aside = moved.resolveSibling(s"${moved.getFileName}-aside")
    Files.move(moved, aside)
    scanned(scans) shouldBe a[ScanResult.Blocked]
    eventually(watched shouldBe List(shared, shared))
    Files.move(aside, moved)
    scanned(scans)
    watched shouldBe List(shared, shared, moved).sorted
    service.remove(scans.persistedId)
    eventually(watched shouldBe List(shared, shared))

    val other = testContext.persistAdmin()
    val theirs = directory()
    RequestContext.account.withValue(Some(other))(external(theirs, "Theirs"))
    service.all().foreach(scanned)
    watched shouldBe List(shared, shared, theirs).sorted
    // As `UserService` does with the instance's own service in the transaction that writes the account
    testApp.txManager.withTransaction {
      service.pauseOwnedBy(other.persistedId, C.OWNER_DEMOTED)
      watched shouldBe List(shared, shared, theirs).sorted
    }
    eventually(watched shouldBe List(shared, shared))

    asAdmin(library)(testApp.txManager.withTransaction {
      update("UPDATE folder SET external_folder_id = NULL WHERE external_folder_id = ?", twin.persistedId)
      update("DELETE FROM external_folder WHERE id = ?", twin.persistedId)
    })
    service.scanAll()
    eventually(watched shouldBe List(shared))
    scanEnds(archive)
    service.stop()
    watched shouldBe empty
    service.scanAll()
    watched shouldBe empty
  }

  test("A change in the directory has its new files imported with nobody asking, and one during a scan starts another after it") {

    /**
     * Setup:
     *
     * A server with an empty External folder whose directory is watched, and the time that passes as the test lets it. A file is
     * copied into the directory. While the scan that reads it has not ended, another comes.
     *
     * Assertions:
     *
     * Two seconds after the change a scan finds the file, and the one that comes after its rest, a little over 5 seconds later,
     * starts to read it. The change that is told meanwhile is let wait for its turn, 10 seconds after the first. Its scan does
     * not start beside the one that runs, and starts as soon as that has ended: both files are assets in the end.
     *
     * Edge cases:
     *
     * Many changes that follow on one another put off one scan. The watch itself changes nothing in the directory: only the two
     * files that the test has written there are in it.
     */
    val (isReading, goOn) = (Semaphore(0), Semaphore(0))
    val dir = directory()
    val server = new Server(reading = {
      case path if path.startsWith(dir) =>
        isReading.release()
        goOn.tryAcquire(60, TimeUnit.SECONDS): Unit
      case _ =>
    })
    import server.*
    val archive = external(dir)
    scanned(archive)
    val watch = watching(archive)

    image(dir, "a.png")
    for (_ <- 1 to 500) watch.changed()
    next() shouldBe ScanPace.QUIET
    next() shouldBe (C.REST_SECONDS + 1).seconds
    isReading.tryAcquire(60, TimeUnit.SECONDS) shouldBe true

    image(dir, "b.png", size = 50)
    watch.changed()
    next() shouldBe (ScanPace.FIRST_GAP - (C.REST_SECONDS + 1).seconds)
    memory(archive).keySet shouldBe Set("a.png")

    goOn.release(1000)
    eventually(memory(archive).keySet shouldBe Set("a.png", "b.png"))
    next() shouldBe (C.REST_SECONDS + 1).seconds
    eventually(originalsOf(archive).values.toSet shouldBe Set("a.png", "b.png"))
    contentsOf(dir).keySet shouldBe Set("", "a.png", "b.png")
    service.stop()
  }

  test("An Admin is told where the directory cannot be watched, and its scans go on") {

    /**
     * Setup:
     *
     * A server with an External folder, whose directory cannot be watched as the system has no watches left for it.
     *
     * Assertions:
     *
     * What an Admin is told of it has the problem from then on, and it is available: a scan finds the file that came since, as
     * any does. Paused, it has none.
     *
     * Edge cases:
     *
     * Before the watch fails nothing is said of it, since nobody can tell whether it will notice a change.
     */
    val server = new Server()
    import server.*
    val dir = directory()
    val archive = external(dir)
    def told: Option[WatchProblem] = service.overview(archive.persistedId).watchProblem
    scanned(archive)
    told shouldBe None
    watchOf(dir).fail(new IOException("User limit of inotify watches reached"))
    eventually(told shouldBe Some(WatchProblem.AtLimit))

    image(dir, "a.png")
    scanned(archive)
    memory(archive).keySet shouldBe Set("a.png")
    (told, service.overview(archive.persistedId).status) shouldBe
      (Some(WatchProblem.AtLimit), ExternalFolderStatus.Available)
    service.pause(archive.persistedId)
    told shouldBe None
    service.stop()
  }

  test("A file that is read again and again keeps its changes from starting the next scan soon, and a new one does not") {

    /**
     * Setup:
     *
     * A server with two External folders that are watched, where each file takes half a second to read. One has a new file. The
     * file of the other, which no import takes, was first found days ago and is written to again, as a database is.
     *
     * Assertions:
     *
     * Once the scans have read them, the next change of either has to wait for its turn. After the new file that is what is left
     * of the 10 seconds after the scan before it. After the one that is read again it is what is left of 30 times the second that
     * its reading took, as a file which no import takes is read twice.
     */
    val (fresh, busy) = (directory(), directory())
    lazy val server: Server = new Server(reading = {
      case path if List(fresh, busy).exists(path.startsWith) => server.pass(500.millis)
      case _ =>
    })
    import server.*
    // Started before there is anything for its first round to scan
    watched shouldBe empty
    textFile(busy, "library.db")
    val (photos, database) = (external(fresh, "Photos"), external(busy, "Database"))
    // By the instance's own service, which the pipeline tells what became of the file
    for (_ <- 1 to 2) {
      scanAndSettle(database)
      testContext.letExternalFilesRest(java.time.Duration.ofDays(3))
    }
    memory(database)("library.db")._1 shouldBe State.Final

    /** How long the change waits that comes once the one before it has led to a scan, and that has read what there is */
    def turnOf(externalFolder: ExternalFolder)(write: => Unit): FiniteDuration = {
      scanned(externalFolder)
      val watch = watching(externalFolder)
      write
      watch.changed()
      next()
      scanEnds(externalFolder)
      next() shouldBe (C.REST_SECONDS + 1).seconds
      scanEnds(externalFolder)
      watch.changed()
      putOff.synchronized(putOff.head._1)
    }
    val sinceTheScan = (C.REST_SECONDS + 1).seconds
    turnOf(photos)(image(fresh, "a.png")) shouldBe (ScanPace.FIRST_GAP - sinceTheScan - 500.millis)
    turnOf(database)(textFile(busy, "library.db", "and more")) shouldBe
      (1.second * ScanPace.TIMES_ITS_COST - sinceTheScan - 1.second)
    service.stop()
  }
}
