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
 * External folders whose directories are watched, in a server whose scan rounds the test drives, with stand-ins for the system's
 * watches and time that the test lets pass. `TreeWatchTests` covers what the system tells a watch, and `ExternalWatchersTests` a
 * watch that fails or hangs.
 */
@DoNotDiscover class ExternalFolderWatchTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  /** A server with its watches, the scans that it puts off, and the files it reads, each announced to `reading` first */
  private class Server(reading: Path => Unit = _ => ()) {
    private val watches = mutable.Buffer.empty[StandInWatch]
    private val began = Deadline.now
    private val passed = AtomicLong(0)

    /** Advances the clock that times the wait of changes and the length of scans. It does not advance otherwise */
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

    /** The directories that are watched now, each listed once per watch */
    def watched: List[Path] = watches.synchronized(watches.toList).filterNot(_.isClosed).map(_.root).sorted

    /** The one watch there is of the directory */
    def watchOf(dir: Path): StandInWatch = {
      val List(watch) = watches.synchronized(watches.toList).filter(watch => !watch.isClosed && watch.root == dir): @unchecked
      watch
    }

    /** One scan, until its last file is offered, after which the directory is watched, or no longer is */
    def scanned(externalFolder: ExternalFolder): ScanResult = {
      val result = scan(externalFolder, service = service)
      settle(externalFolder)
      result
    }

    /** Lets the wait of the one task that is put off pass, and runs it */
    def next(): FiniteDuration = {
      eventually(putOff.synchronized(putOff should have size 1))
      val (after, work) = putOff.synchronized(putOff.remove(0))
      pass(after)
      testContext.letExternalFilesRest(java.time.Duration.ofMillis(after.toMillis))
      work()
      after
    }

    def scanEnds(externalFolder: ExternalFolder): Unit = eventually {
      service.statuses()(externalFolder.folderId) should not be ExternalFolderStatus.Scanning
      testContext.isExternalFolderWorking(externalFolder.persistedId) shouldBe false
    }

    /** The watch of the directory, once it has begun and the scan its start requests has ended. Nothing is then put off */
    def watching(externalFolder: ExternalFolder): StandInWatch = {
      val watch = watchOf(Path.of(externalFolder.path))
      eventually(watch.hasBegun shouldBe true)
      // Drops the time limit on beginning, after which another watch has its turn
      putOff.synchronized(putOff.clear())
      watch.begins()
      next() shouldBe ScanPace.QUIET
      scanEnds(externalFolder)
      watch
    }
  }

  test("Watching starts at the first scan and persists while the External folder is scanned and its path is available") {

    /**
     * Setup:
     *
     * A server with three External folders, two of them of two Libraries on one directory, and a scan of each.
     *
     * Assertions:
     *
     * Nothing is watched before the first scan, and after it each of the three has a watch. Then, for one of them: a pause ends
     * its watch, and the scan that follows its resume begins another. An edit of the name leaves it, an edit of the path ends it,
     * and the next scan has the new directory watched. When that directory goes, the scan that finds it unavailable ends the
     * watch, and the one that finds it back begins one. Its removal ends it for good. The watch of the other Library's External
     * folder goes on throughout.
     *
     * Edge cases:
     *
     * A demotion of the owner pauses the External folders that are theirs, in every Library, and ends their watches. The next
     * round ends the watch of one whose row was deleted with its Library. A stop ends the rest, and nothing is watched after it.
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
      service.pauseOwnedBy(other, C.OWNER_DEMOTED, admin)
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

  test("File changes trigger imports automatically, and a change during a scan triggers a follow-up scan") {

    /**
     * Setup:
     *
     * A server with an empty External folder whose directory is watched, and a clock that the test advances. A file is copied
     * into the directory. While the scan that reads it is running, another comes.
     *
     * Assertions:
     *
     * Two seconds after the change a scan finds the file, and the one after the file's rest, a little over 5 seconds later,
     * starts to read it. The change reported meanwhile waits for its turn, 10 seconds after the first. Its scan does not start
     * beside the running one, but as soon as that has ended: both files are assets in the end.
     *
     * Edge cases:
     *
     * Many changes in a row put off one scan. The watch itself changes nothing in the directory: only the two files that the test
     * has written there are in it.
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

  test("An unwatched directory is reported to the Admin and remains eligible for scans") {

    /**
     * Setup:
     *
     * A server with an External folder whose directory cannot be watched, as the system has no watches left.
     *
     * Assertions:
     *
     * From then on its status for the Admin includes the problem, and it stays available: a scan still finds a new file. Paused,
     * it shows no problem.
     *
     * Edge cases:
     *
     * Before the watch fails no problem is shown, since nobody can tell whether it will notice a change.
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

  test("Repeatedly read files trigger a longer rescan delay than new files") {

    /**
     * Setup:
     *
     * A server with two External folders that are watched, where each file takes half a second to read. One has a new file. The
     * file of the other, which no import accepts, was first found days ago and is written to again, as a database is.
     *
     * Assertions:
     *
     * Once the scans have read them, the next change of either has to wait for its turn. After the new file, that is the rest of
     * the 10 seconds since the scan before it. After the file that is read again, it is the rest of 30 times the one second that
     * reading it took, as a file that no import accepts is read twice.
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

    /** How long a change waits when it comes after the scan for the previous one has read everything */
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
