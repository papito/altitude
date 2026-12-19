package altitude.core.integration

import altitude.test.IntegrationTestUtil.pngWithTextChunk
import altitude.test.LoggedLine
import altitude.test.StatementCall
import altitude.test.TestContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.Person
import altitude.core.models.RemovedGone
import altitude.core.models.Stats
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ExternalHistory
import altitude.core.service.scan.ExternalHistory.Listed
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256

/**
 * What an External folder costs the server where its directory has a great many files, shown over a few: what is read of each
 * asset, what each scan looks at, which threads it holds, and how often a row is written while everybody waits.
 */
@DoNotDiscover class ExternalFolderScaleTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def library = testApp.service.library

  /** Other metadata in the PNG at each of the paths, and nothing else */
  private def retag(dir: Path, paths: Seq[String]): Unit =
    for (path <- paths) written(dir, path, pngWithTextChunk(Files.readAllBytes(dir.resolve(path)), "Comment", "tagged"))

  /** How often one scan reads all that is remembered of the directory */
  private def readsOfMemory(archive: ExternalFolder): Int =
    LoggedLine.tracedDuring(scan(archive)).count(_.message.contains("SELECT * FROM external_file"))

  test("What a scan, a Removal hold and a removal judge the files by is read of every asset, and no asset is read whole") {

    /**
     * Setup:
     *
     * An External folder with twelve assets. The files of nine are overwritten with other pictures, one of them with that of
     * another asset, and those of two are deleted. The scans have read each, and the External folder is on a Removal hold. Then
     * the metadata that was extracted from the files is spoiled in every row of the Library, so that nothing can read an asset
     * with it: it is a few KB of each, and there may be as many assets as a Library has.
     *
     * Assertions:
     *
     * The next scan finds all as it was, the hold says what it holds, and an Admin has the assets that are gone removed, and the
     * changes taken as they are. An asset that is read whole, in any of it, would fail it.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 12))
    for (n <- 1 to 8) image(dir, s"$n.png", size = 60 + n)
    written(dir, "9.png", Files.readAllBytes(dir.resolve("12.png")))
    for (n <- 10 to 11) Files.delete(dir.resolve(s"$n.png"))
    for (_ <- 1 to 3) scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    val one = assetAt(archive, "12.png")

    testApp.txManager.withTransaction {
      update("UPDATE asset SET extracted_metadata = '[]' WHERE repository_id = ?", testContext.repository.persistedId)
    }
    intercept[ClassCastException](assets.getById(one.persistedId))

    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    val hold = externalFolders.removalHold(archive.persistedId).get
    (hold.assets, hold.changed, hold.copies) shouldBe (2, 9, 1)
    externalFolders.removeGone(archive.persistedId, hold.bound) shouldBe RemovedGone(2, 0, Nil)
    externalFolders.acceptChanges(archive.persistedId, externalFolders.removalHold(archive.persistedId).get.bound)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
  }

  test("The import threads are free between two files that the scans read") {

    /**
     * Setup:
     *
     * Two External folders with eight assets each, whose files were all rewritten with other metadata, or whose directory was
     * renamed. Both are scanned at once, on two threads. As each scan reads its first file, another piece of work comes for a
     * thread, as a stage of an upload's import does.
     *
     * Assertions:
     *
     * That work has its turn before either scan has read its files. The scans read all of them.
     */
    for (kind <- List("rewritten", "renamed")) withClue(s"$kind: ") {
      val archives = List.fill(2) {
        val dir = directory()
        val paths = numbered(1 to 8, in = "Trips/")
        val archive = withImages(dir, paths)
        if (kind == "rewritten") {
          retag(dir, paths)
          scanAndSettle(archive)
        } else Files.move(dir.resolve("Trips"), dir.resolve("Travels"))
        archive
      }

      val pool = Executors.newFixedThreadPool(2)
      val read = new AtomicInteger(0)
      val readBeforeOther = Promise[Int]()
      val haveBegun = new CountDownLatch(2)
      val service = new ExternalFolderService(testApp) {
        override protected def threads: ExecutionContext = ExecutionContext.fromExecutor(pool)
        override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
          if (read.incrementAndGet() <= 2) {
            haveBegun.countDown()
            haveBegun.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
            pool.execute(() => readBeforeOther.trySuccess(read.get): Unit)
          }
          super.describe(externalFolder, file)
        }
      }
      try {
        val scans = archives.map(archive => service.scan(archive.persistedId))
        Await.result(readBeforeOther.future, 60.seconds) should be < 8
        scans.foreach(Await.result(_, 60.seconds))
        read.get should be >= 16
      } finally pool.shutdown()
      // The app's own service has the refreshes that are under way
      archives.foreach(settle)
    }
  }

  test("An original that was given up has no later scan look at every file again, until a file is there that may be it") {

    /**
     * Setup:
     *
     * An External folder with five assets, the file of one of which is overwritten with what is no image. The scans give it up.
     *
     * Assertions:
     *
     * The scans after that read what is remembered as often as one of a directory in which nothing ever changed.
     *
     * Edge cases:
     *
     * A file that comes later with what the original had is found all the same, and the asset goes there with it.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 5))
    val asset = assetAt(archive, "1.png")
    val content = Files.readAllBytes(dir.resolve("1.png"))
    val idle = readsOfMemory(archive)
    textFile(dir, "1.png")
    scanAndSettle(archive)
    readsOfMemory(archive) should be > idle
    settle(archive)
    memory(archive)("1.png") shouldBe (State.Changed, C.MAX_ATTEMPTS)

    readsOfMemory(archive) shouldBe idle
    readsOfMemory(archive) shouldBe idle

    written(dir, "back.png", content)
    scanTwice(archive)
    originalsOf(archive)(asset.persistedId) shouldBe "back.png"
    memory(archive)("back.png")._1 shouldBe State.Indexed
    assets.originalOf(asset).map(Sha256.hex) shouldBe Some(asset.checksum)
  }

  test("A removal and a deletion write the rows of their assets once, and run as many statements for many assets as for few") {

    /**
     * Setup:
     *
     * For a removal of assets, as where an Admin removes all that a Removal hold holds, and for the deletion of an External
     * folder: two External folders, one with two assets and one with six. The assets of each are in an album and at a Location,
     * and have a Face each of one Person, whose cover is on one of them, and each a Face of a Person of its own, whose cover that
     * is. All the assets of each are removed at once, or each External folder is deleted, and the statements of each are counted
     * (`StatementCall`).
     *
     * Assertions:
     *
     * Both run as many statements, the move of every cover after the removal included, and the entry of the External folder
     * history that records it, with the file of each asset, so they grow with neither the assets, the people nor what is made of
     * them. One statement writes the rows of the assets, and puts them in the Trash and marks them for purging and recoverable.
     * They are out of the Library and the stats, each kept with where its file was and its album and Location, and each Person of
     * one asset alone has no cover.
     */
    val removals = List[(String, (ExternalFolder, Set[String]) => Int)](
      "a removal" -> (
        (archive, ids) =>
          library.removeExternalAssets(archive.persistedId)(ids) {
            // Recorded as a scan's removal is, with the file of each asset
            removed =>
              val files = removed.toList.map(id => Listed(s"$id.png", Some(id)))
              ExternalHistory(testApp).record(archive.persistedId, ExternalHistoryKind.Removed, None, files = files): Unit
          }),
      "a deletion" -> ((archive, _) => externalFolders.remove(archive.persistedId))
    )
    for ((name, remove) <- removals) withClue(s"$name: ") {
      val alone = scala.collection.mutable.Set[String]()
      def removable(count: Int): (ExternalFolder, Set[String]) = {
        val archive = withImages(directory(), numbered(1 to count), size = 20 * count)
        val ids = originalsOf(archive).keySet
        testApp.service.album.addAssetsToNewAlbum(s"Album of $count, $name", ids)
        val place = testApp.service.location.addLocation(s"Place of $count, $name", 1, 2)
        testApp.service.location.addAssets(place.persistedId, ids)
        val person = testApp.service.person.addPerson(Person())
        for ((id, n) <- ids.toList.sorted.zipWithIndex) {
          testContext.addTestFace(person, assets.getById(id), TestContext.unitVector(n))
          val own = testApp.service.person.addPerson(Person())
          testContext.addTestFace(own, assets.getById(id), TestContext.unitVector(20 + n), x1 = 50)
          alone += own.persistedId
        }
        (archive, ids)
      }
      // How many statements it runs, and how many of them write rows of assets
      def statementsOf(removable: (ExternalFolder, Set[String])): (Int, Int) = testApp.txManager.withTransaction {
        val (archive, ids) = removable
        val calls = StatementCall.during(remove(archive, ids) shouldBe ids.size).filter(_.isRun)
        (calls.size, calls.count(_.sql.matches("(?s).*UPDATE asset\\s.*")))
      }

      val (few, many) = (removable(2), removable(6))
      val sorted = testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS)
      val ofMany = statementsOf(many)
      (statementsOf(few), ofMany._2) shouldBe (ofMany, 1)

      val ids = few._2 ++ many._2
      liveAssets.intersect(ids) shouldBe empty
      testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS) shouldBe sorted - 8
      testApp.service.stats.reconcile() shouldBe empty
      for (id <- ids) {
        val kept = keptOf(id)
        (kept.isRecoverable, kept.place.isDefined, kept.memberships.size) shouldBe (true, true, 2)
      }
      alone should have size 8
      for (id <- alone) testApp.service.person.getById(id).coverFaceId shouldBe None
    }
  }

  test("A Restore writes the rows of its assets once, and runs as many statements for many assets as for few") {

    /**
     * Setup:
     *
     * Two paused External folders, one with two assets and one with six. The assets of each are in an album and at a Location,
     * and have a Face each of one Person, whose cover is on one of them. Each External folder is deleted and then restored, and
     * the statements of each Restore's transaction are counted (`StatementCall`).
     *
     * Assertions:
     *
     * Both run as many statements, so they grow with neither the assets nor what is made of them. One statement writes the rows
     * of the assets. They are back in the Library and the stats, each in its album and at its Location again, with nothing left
     * of what was kept of it, and the Person's cover is back.
     */
    def restorable(count: Int): (ExternalFolder, Set[String], Person) = {
      val archive = withImages(directory(), numbered(1 to count), size = 30 + 10 * count)
      val ids = originalsOf(archive).keySet
      testApp.service.album.addAssetsToNewAlbum(s"Album of $count, restored", ids)
      val place = testApp.service.location.addLocation(s"Place of $count, restored", 1, 2)
      testApp.service.location.addAssets(place.persistedId, ids)
      val person = testApp.service.person.addPerson(Person())
      for ((id, n) <- ids.toList.sorted.zipWithIndex)
        testContext.addTestFace(person, assets.getById(id), TestContext.unitVector(n))
      externalFolders.pause(archive.persistedId)
      externalFolders.remove(archive.persistedId) shouldBe count
      (archive, ids, person)
    }
    // How many statements it runs, and how many of them write rows of assets
    def statementsOf(restorable: (ExternalFolder, Set[String], Person)): (Int, Int) = testApp.txManager.withTransaction {
      val (archive, ids, _) = restorable
      val calls = StatementCall.during(externalFolders.restore(archive.persistedId).restored shouldBe ids).filter(_.isRun)
      (calls.size, calls.count(_.sql.matches("(?s).*UPDATE asset\\s.*")))
    }

    val (few, many) = (restorable(2), restorable(6))
    val sorted = testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS)
    val ofMany = statementsOf(many)
    (statementsOf(few), ofMany._2) shouldBe (ofMany, 1)

    liveAssets.intersect(few._2 ++ many._2) shouldBe few._2 ++ many._2
    testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS) shouldBe sorted + 8
    testApp.service.stats.reconcile() shouldBe empty
    for ((_, ids, person) <- List(few, many)) {
      for (id <- ids) {
        keptOf(id) shouldBe Kept(isRecoverable = false, None, Set())
        (testApp.service.album.getAlbumsOfAsset(id).size, testApp.service.location.getLocationsOfAsset(id).size) shouldBe (1, 1)
      }
      testApp.service.person.getById(person.persistedId).coverFaceId shouldBe defined
    }
  }

}
