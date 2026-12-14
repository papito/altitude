package altitude.core.integration

import altitude.test.StatementCall
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import altitude.core.Altitude
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.AssetWork
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.HoldReason
import altitude.core.models.Settings
import altitude.core.models.UnreadableOriginals
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ScanResult

/**
 * What an Admin is told of an External folder and asks of its scans: the counts of its files, what a Removal hold and a removal
 * take along, the retry of the failed files, and the scans that follow the one that was asked for. And what everybody is told of
 * its assets: which of their originals cannot be read.
 */
@DoNotDiscover class ExternalFolderOverviewTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def countsOf(archive: ExternalFolder): List[Int] = {
    val files = externalFolders.overview(archive.persistedId).files
    List(files.indexed, files.changed, files.unread, files.inLibrary, files.unsupported, files.failed, files.gone)
  }

  test("The files of an External folder are counted by what became of each, and those that failed are read again when asked") {

    /**
     * Setup:
     *
     * An External folder with four assets, a copy of one, a text file and an image that the server may not read, which three
     * scans have tried. One asset's original is then overwritten with text and read so. Last, another's is deleted and a new
     * image arrives, and one scan finds that.
     *
     * Assertions:
     *
     * Before the changes there are four originals, one copy, one file of no type that an import takes and one that failed. After
     * them two originals are as they were, the overwritten one has failed, the deleted one is gone and the new image waits to be
     * read. A retry has the text file, the image and the overwritten original read again, as never tried, and nothing else. Once
     * the server may read the image, the next scan imports it, and the other two fail as before.
     *
     * Edge cases:
     *
     * The overwritten original stays its asset's. A second retry right after finds nothing that failed.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 4))
    Files.copy(dir.resolve("1.png"), dir.resolve("copy.png"))
    textFile(dir, "notes.txt")
    val locked = image(dir, "locked.png", size = 60)
    withPermissions("---------", locked) {
      scanTwice(archive)
      for (_ <- 1 to 2) scanAndSettle(archive)
      memory(archive)("locked.png") shouldBe (State.Parked, C.MAX_ATTEMPTS)
      countsOf(archive) shouldBe List(4, 0, 0, 1, 1, 1, 0)

      val overwritten = assetAt(archive, "2.png")
      textFile(dir, "2.png")
      scanTwice(archive)
      Files.delete(dir.resolve("3.png"))
      image(dir, "new.png", size = 70)
      scanAndSettle(archive)
      countsOf(archive) shouldBe List(2, 0, 1, 1, 1, 2, 1)

      externalFolders.retryFailed(archive.persistedId) shouldBe 3
      memory(archive) shouldBe Map(
        "1.png" -> (State.Indexed, 0),
        "2.png" -> (State.Changed, 0),
        "3.png" -> (State.Indexed, 0),
        "4.png" -> (State.Indexed, 0),
        "copy.png" -> (State.Duplicate, 0),
        "locked.png" -> (State.Seen, 0),
        "new.png" -> (State.Seen, 0),
        "notes.txt" -> (State.Seen, 0)
      )
      assetAt(archive, "2.png").id shouldBe overwritten.id
      externalFolders.retryFailed(archive.persistedId) shouldBe 0
    }

    scanAndSettle(archive)
    memory(archive)("locked.png") shouldBe (State.Indexed, 0)
    memory(archive)("notes.txt") shouldBe (State.Final, 0)
    memory(archive)("2.png") shouldBe (State.Changed, C.MAX_ATTEMPTS)
  }

  test("An Admin is told what is on a Removal hold, why, and what people have made of it") {

    /**
     * Setup:
     *
     * An External folder with six assets and a directory that the server may not read, with a removal limit of 3. Three assets
     * have their files deleted, two of them worked on: each is in an album and at a Location, has an Edit and the Faces of a
     * named and an unnamed Person. A fourth, worked on too, has its file overwritten with another picture.
     *
     * Assertions:
     *
     * Before the scans miss the files the overview names the External folder, its owner, its status and the directory that could
     * not be read, with no hold. After them it has the hold: the three files, the one that is another picture, that so many are
     * lost at once is why, and the limit. Of the three assets two are in an album, at a Location and edited, with two named
     * people on them, and the fourth asset's work is told apart. A removal of the External folder would take all three of them.
     *
     * Edge cases:
     *
     * Of an External folder whose assets nobody has touched, a removal takes the assets and nothing beside them.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "3") {
      val dir = directory()
      val closed = Files.createDirectory(dir.resolve("Private"))
      val archive = withImages(dir, numbered(1 to 6))
      withPermissions("---------", closed) {
        for (path <- List("1.png", "2.png", "4.png")) workOn(assetAt(archive, path))
        for (path <- numbered(1 to 3)) Files.delete(dir.resolve(path))
        scanAndSettle(archive)

        val before = externalFolders.overview(archive.persistedId)
        (before.name, before.owner, before.status, before.unreadable, before.hold) shouldBe
          (nameOf(archive), admin.name, ExternalFolderStatus.Available, List("Private"), None)

        image(dir, "4.png", size = 80)
        scanAndSettle(archive)
        for (_ <- 1 to 2) scanAndSettle(archive)
        val held = externalFolders.overview(archive.persistedId)
        held.status shouldBe ExternalFolderStatus.OnHold
        val detail = held.hold.get
        detail.hold shouldBe externalFolders.removalHold(archive.persistedId).get
        (detail.hold.assets, detail.hold.firstGone, detail.hold.changed, detail.hold.firstChanged) shouldBe
          (3, numbered(1 to 3).toList, 1, List("4.png"))
        (detail.reasons, detail.limit) shouldBe (List(HoldReason.AtLimit(removedLately = 0)), 3)
        detail.goneWork shouldBe AssetWork(assets = 3, inAlbums = 2, atLocations = 2, edited = 2, people = 2)
        detail.changedWork shouldBe AssetWork(assets = 1, inAlbums = 1, atLocations = 1, edited = 1, people = 1)
        externalFolders.workOf(archive.persistedId) shouldBe
          AssetWork(assets = 6, inAlbums = 3, atLocations = 3, edited = 3, people = 3)
      }

      val untouched = externalFolders.workOf(withImages(directory(), List("a.png")).persistedId)
      (untouched, untouched.isNone) shouldBe (AssetWork(1, 0, 0, 0, 0), true)
    }
  }

  test("An Admin is told why a hold is as the scans have judged it, and what is not known after a restart is not claimed") {

    /**
     * Setup:
     *
     * An External folder with ten assets and a removal limit of 3. One has its file deleted, while a program writes another
     * picture into the files of two before every scan, so that none reads them, for a day. Then the program rests, and the scans
     * read the two. Last, the Admin accepts those. At each point a server that was started anew is asked too, which is another
     * instance of the service that has scanned nothing.
     *
     * Assertions:
     *
     * The one is on hold after the day, since with the two it may be as many as the limit. Once these are read the three are
     * that. After the acceptance and the next scan nothing is left that the scans would ask of. Before that scan this is not
     * known, and no reason is given.
     *
     * Edge cases:
     *
     * The server that was started anew says the same of the first two, as what is remembered tells them. It does not say that the
     * scans would not ask any more: no scan of it has looked whether a drive is mounted over the file.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "3") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 10))
      def reasons(service: ExternalFolderService = externalFolders): List[HoldReason] =
        service.holdInDetail(archive.persistedId).toList.flatMap(_.reasons)
      def afterRestart: List[HoldReason] = reasons(new ExternalFolderService(testApp))

      Files.delete(dir.resolve("1.png"))
      var size = 80
      def scanWhileWritten(): Unit = {
        for (path <- List("2.png", "3.png")) {
          image(dir, path, size = size)
          size += 1
        }
        scanAndSettle(archive)
      }
      for (_ <- 1 to 3) scanWhileWritten()
      externalFolders.overview(archive.persistedId).hold shouldBe None
      testContext.letExternalFilesRest(java.time.Duration.ofDays(1))
      scanWhileWritten()
      (reasons(), afterRestart) shouldBe (List(HoldReason.MayBeMany(2)), List(HoldReason.MayBeMany(2)))

      for (_ <- 1 to 2) scanAndSettle(archive)
      (reasons(), afterRestart) shouldBe (List(HoldReason.AtLimit(0)), List(HoldReason.AtLimit(0)))

      externalFolders.acceptChanges(archive.persistedId, externalFolders.removalHold(archive.persistedId).get.bound)
      (reasons(), afterRestart) shouldBe (List(HoldReason.Unknown), List(HoldReason.Unknown))
      scanAndSettle(archive)
      (reasons(), afterRestart) shouldBe (List(HoldReason.Undecided), List(HoldReason.Unknown))
    }
  }

  test("The originals of assets that cannot be read are told in one statement, and in none where no asset is an External one") {

    /**
     * Setup:
     *
     * Three External folders, with eight assets, two and one, and an asset of the Library's own. One file of the first is
     * deleted, and the directory of the second is moved away, and a scan of each finds that. Then five more files of the first
     * are deleted, which puts it on a Removal hold. Last, all of them are put back.
     *
     * Assertions:
     *
     * At first every original can be read. After the one scan that of the deleted file cannot, though its asset is not on hold
     * yet, nor can either of the second External folder, whose directory is away. On the hold the six of the first cannot. Once
     * the files and the directory are back and a scan has found them, all can. One statement reads it for all the assets, and
     * none for the asset of the Library's own alone.
     *
     * Edge cases:
     *
     * An asset that is not asked for is not named, though its file is gone. The second External folder, paused while its
     * directory is away, is not said to be unavailable, as its status is not. Asked in another Library, nothing is told of these.
     */
    val (dir, driveDir) = (directory(), directory("drive"))
    val archive = withImages(dir, numbered(1 to 8))
    val drive = withImages(driveDir, numbered(1 to 2), size = 60)
    val other = withImages(directory(), numbered(1 to 1), size = 80)
    val own = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    val inArchive = numbered(1 to 8).map(assetAt(archive, _))
    val onDrive = numbered(1 to 2).map(assetAt(drive, _))
    val all = own +: assetAt(other, "1.png") +: (inArchive ++ onDrive)

    def told(asked: Seq[Asset] = all): UnreadableOriginals = externalFolders.unreadable(asked)
    def ids(assets: Seq[Asset]): Set[String] = assets.map(_.persistedId).toSet
    def unreadableOf(asked: Seq[Asset]): Set[String] = ids(asked.filter(told(asked).has))
    def statements(asked: Seq[Asset]): Int =
      testApp.txManager.asReadOnly(StatementCall.during(told(asked))).count(_.isRun)
    told() shouldBe UnreadableOriginals()

    val aside = dir.resolveSibling(s"${dir.getFileName}-aside")
    Files.createDirectory(aside)
    def delete(range: Range): Unit = numbered(range).foreach(path => Files.move(dir.resolve(path), aside.resolve(path)))
    val unmounted = driveDir.resolveSibling(s"${driveDir.getFileName}-unmounted")
    delete(1 to 1)
    Files.move(driveDir, unmounted)
    List(archive, drive).foreach(scanAndSettle)

    memory(archive)("1.png")._1 shouldBe State.Indexed
    told() shouldBe UnreadableOriginals(gone = ids(inArchive.take(1)), unavailable = Set(drive.persistedId))
    unreadableOf(all) shouldBe ids(inArchive.head +: onDrive)
    unreadableOf(inArchive.drop(1) :+ own) shouldBe empty
    statements(all) shouldBe 1
    statements(Seq(own)) shouldBe 0
    statements(Nil) shouldBe 0
    asAdmin(addLibrary())(told()) shouldBe UnreadableOriginals()
    switchContextRepo(testContext.repository)

    delete(2 to 6)
    for (_ <- 1 to 2) scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    unreadableOf(all) shouldBe ids(inArchive.take(6) ++ onDrive)

    externalFolders.pause(drive.persistedId)
    unreadableOf(all) shouldBe ids(inArchive.take(6))
    externalFolders.resume(drive.persistedId)

    numbered(1 to 6).foreach(path => Files.move(aside.resolve(path), dir.resolve(path)))
    Files.move(unmounted, driveDir)
    List(archive, drive).foreach(scanAndSettle)
    told() shouldBe UnreadableOriginals()
  }

  test("A scan that was asked for is followed by those that a new file and one that is gone wait for") {

    /**
     * Setup:
     *
     * An External folder on a directory with five images, in a server whose rounds of scans a test drives. An Admin asks for a
     * scan. Then they delete one of the files and add another, and ask again.
     *
     * Assertions:
     *
     * The first scan remembers the files and reads none, as each has yet to rest. A second is put off until they have, a little
     * over 5 seconds, and imports all of them. Nothing follows that one. The scan after the changes is followed by one for the
     * new file and then, over 90 seconds later, by one that takes the missing file for gone and removes its asset.
     *
     * Edge cases:
     *
     * A scan that nobody asked for puts off none, nor does one that finds everything as it was. Once the scans are stopped, what
     * was put off does nothing.
     */
    val dir = directory()
    for ((path, n) <- numbered(1 to 5).zipWithIndex) image(dir, path, size = 30 + n)
    val (service, putOff) = scheduling()
    val archive = external(dir)
    val (aRest, aGoneRest) = ((C.REST_SECONDS + 1).seconds, (C.GONE_REST_SECONDS + 1).seconds)

    // The pipeline tells the instance's own service what became of the files, not this one
    def settled(): Unit = eventually {
      service.statuses()(archive.folderId) shouldBe ExternalFolderStatus.Available
      testContext.isExternalFolderWorking(archive.persistedId) shouldBe false
    }
    def ask(): Unit = {
      Await.result(service.scanNow(archive.persistedId), 60.seconds) shouldBe a[ScanResult.Scanned]
      settled()
    }
    // Lets the time pass that the next scan was put off by, the only one that was, and runs it to its end
    def follow(after: FiniteDuration): Unit = {
      eventually(putOff.map(_._1) shouldBe List(after))
      val work = putOff.remove(0)._2
      testContext.letExternalFilesRest(java.time.Duration.ofMillis(after.toMillis))
      val before = stored(archive).lastScanAt
      work()
      eventually(stored(archive).lastScanAt should not be before)
      settled()
    }

    scan(archive, service = service) shouldBe ScanResult.Scanned(0)
    putOff shouldBe empty
    ask()
    originalsOf(archive) shouldBe empty
    follow(aRest)
    eventually(originalsOf(archive) should have size 5)
    putOff shouldBe empty

    val gone = assetAt(archive, "1.png")
    Files.delete(dir.resolve("1.png"))
    image(dir, "6.png", size = 90)
    ask()
    follow(aRest)
    eventually(originalsOf(archive).values should contain("6.png"))
    liveAssets should contain(gone.persistedId)
    follow(aGoneRest)
    liveAssets should not contain gone.persistedId
    putOff shouldBe empty

    ask()
    putOff shouldBe empty
    image(dir, "7.png", size = 95)
    ask()
    eventually(putOff.map(_._1) shouldBe List(aRest))
    val lastScan = stored(archive).lastScanAt
    service.stop()
    putOff.remove(0)._2()
    stored(archive).lastScanAt shouldBe lastScan
  }

  test("A scan that is asked for while another runs starts as soon as that one has ended, once for all who asked") {

    /**
     * Setup:
     *
     * An External folder with the path of a wrong directory, which has an image, in a server whose rounds of scans a test drives.
     * An Admin has asked for a scan, which has put off another. Then a scan reads the image and does not get on. Meanwhile an
     * Admin edits the path to the right directory and asks for a scan twice, and then the one that was put off is due.
     *
     * Assertions:
     *
     * None of the three starts beside the one that runs. Once that has ended, one scan of the right directory starts with nobody
     * asking any more, and finds the image that is there. It is followed by the scan that reads that image, as any that is asked
     * for.
     *
     * Edge cases:
     *
     * The scan that was put off had one of its own to come, for a file that is gone: what it waits with does not take the place
     * of what the edit needs. One that is asked for as the server stops does not start.
     */
    val (wrong, right) = (directory("wrong"), directory("right"))
    image(wrong, "b.png")
    image(right, "a.png", size = 40)
    val (isReading, goOn) = (Semaphore(0), Semaphore(0))
    val (service, putOff) = scheduling(new ExternalFolderService(testApp) {
      // The start of its rounds scans what other tests have left, too
      override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
        if (List(wrong, right).map(_.toString).contains(externalFolder.path)) {
          isReading.release()
          goOn.tryAcquire(60, TimeUnit.SECONDS): Unit
        }
        super.describe(externalFolder, file)
      }
    })
    val archive = external(wrong)
    val id = archive.persistedId
    def paths: Set[String] = memory(archive).keySet
    def isReadingOne(): Unit = isReading.tryAcquire(60, TimeUnit.SECONDS) shouldBe true
    def scansNoMore(): Unit =
      eventually(service.statuses()(archive.folderId) should not be ExternalFolderStatus.Scanning)
    val aRest = (C.REST_SECONDS + 1).seconds

    Await.result(service.scanNow(id), 60.seconds) shouldBe ScanResult.Scanned(0)
    eventually(putOff.map(_._1) shouldBe List(aRest))
    val due = putOff.remove(0)._2
    testContext.letExternalFilesRest()

    val running = service.scan(id)
    isReadingOne()
    editTo(archive, right)
    for (_ <- 1 to 2) Await.result(service.scanNow(id), 10.seconds) shouldBe ScanResult.NotStarted
    due()
    paths shouldBe Set("b.png")

    goOn.release()
    Await.ready(running, 60.seconds)
    eventually(paths should contain("a.png"))
    eventually(putOff.map(_._1) shouldBe List(aRest))
    scansNoMore()

    testContext.letExternalFilesRest()
    putOff.remove(0)._2()
    isReadingOne()
    Await.result(service.scanNow(id), 10.seconds) shouldBe ScanResult.NotStarted
    service.stop()
    val lastScan = stored(archive).lastScanAt
    goOn.release()
    scansNoMore()
    settle(archive)
    stored(archive).lastScanAt shouldBe lastScan
  }

  test("What people have made of the changed files' assets is told of those alone that are made anew") {

    /**
     * Setup:
     *
     * An External folder with seven assets and a removal limit of 3. Four have their files overwritten: one with what another
     * asset has, one with a picture of its own, and two with one and the same new picture. All four were worked on, so each is in
     * an album and at a Location, has an Edit and the Faces of a named and an unnamed Person.
     *
     * Assertions:
     *
     * The hold has the four changed files. Two of them are copies, the first and the last of the two that are alike, whose assets
     * stay as they were. What is told of is the work on the other two.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "3") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 7))
      for (path <- numbered(1 to 4)) workOn(assetAt(archive, path))
      Files.copy(dir.resolve("7.png"), dir.resolve("1.png"), StandardCopyOption.REPLACE_EXISTING)
      image(dir, "2.png", size = 80)
      image(dir, "3.png", size = 90)
      Files.copy(dir.resolve("3.png"), dir.resolve("4.png"), StandardCopyOption.REPLACE_EXISTING)
      scanTwice(archive)

      val detail = externalFolders.holdInDetail(archive.persistedId).get
      (detail.hold.changed, detail.hold.copies) shouldBe (4, 2)
      detail.changedWork shouldBe AssetWork(assets = 2, inAlbums = 2, atLocations = 2, edited = 2, people = 2)
    }
  }
}
