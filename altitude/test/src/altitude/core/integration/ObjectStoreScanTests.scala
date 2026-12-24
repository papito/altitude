package altitude.core.integration

import java.nio.file.Files
import java.nio.file.Path
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.util.Try

import altitude.core.Altitude
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetImage
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ImportOutcome
import altitude.core.models.WatchFolder
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.service.ExternalFolderService
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.ScanResult
import altitude.core.service.scan.ScanRounds

/** The Watch folders and the External folders of a Library whose Object store goes out */
@DoNotDiscover class ObjectStoreScanTests(override val testApp: Altitude) extends OnObjectStore with WatchedDirectories {
  private def externalFolders: ExternalFolderService = testApp.service.externalFolder

  override def beforeEach(): Unit = {
    super.beforeEach()
    eventually(fileStores.isReachable(testContext.repository) shouldBe true)
  }

  /** A directory with images of the paths, that a Watch folder or an External folder shows */
  abstract private class Scanned(relPaths: String*) {
    val dir: Path = directory()
    relPaths.foreach(image(dir, _))

    def scan(pipeline: ImportPipelineService = testApp.service.importPipeline): ScanResult
    def isWorking: Boolean

    /** Each file's state and attempts, by its path */
    def memory: Map[String, (String, Int)]
    def recorded: List[(String, ImportOutcome, Option[String])]
    def imported: Set[String] = relPaths.filter(path => assetOf(dir.resolve(path)).isDefined).toSet

    def settled(): Unit = {
      eventually(isWorking shouldBe false)
      testContext.letWatchedFilesRest()
      testContext.letExternalFilesRest()
    }
  }

  private class Watched(relPaths: String*) extends Scanned(relPaths*) {
    val watchFolder: WatchFolder = watch(dir)

    def scan(pipeline: ImportPipelineService): ScanResult = ObjectStoreScanTests.this.scan(watchFolder, pipeline)
    def isWorking: Boolean = testContext.isWatchFolderWorking(watchFolder.persistedId)
    def memory: Map[String, (String, Int)] =
      ObjectStoreScanTests.this.memory(watchFolder).view.mapValues((state, attempts) => (state.toString, attempts)).toMap
    def recorded: List[(String, ImportOutcome, Option[String])] = ObjectStoreScanTests.this.recorded(watchFolder)
  }

  private class External(relPaths: String*) extends Scanned(relPaths*) {
    val externalFolder: ExternalFolder = externalFolders.add(ExternalFolderSpec("Archive", dir.toString))

    def scan(pipeline: ImportPipelineService): ScanResult =
      Await.result(externalFolders.scan(externalFolder.persistedId, pipeline), 60.seconds)
    def isWorking: Boolean = testContext.isExternalFolderWorking(externalFolder.persistedId)
    def memory: Map[String, (String, Int)] =
      testContext.externalMemory(externalFolder).map(file => file.relPath -> (file.state.toString, file.attempts)).toMap
    def recorded: List[(String, ImportOutcome, Option[String])] =
      testContext.imports
        .filter(_.externalFolderId == externalFolder.id)
        .flatMap(anImport => testContext.importFiles(anImport.persistedId))
        .map(recordOf)
  }

  /** Has the Library use its Object store, which is out, so that it is found to be */
  private def findOut(): Unit = {
    Try(testApp.service.fileStore.getImage(BaseDao.genId, AssetImage.Preview(None))): Unit
    eventually(isUnreachable() shouldBe true)
  }

  test("No scan reads a file while the Library is Unreachable, and the next one starts once it is Reachable") {

    /**
     * Setup:
     *
     * A Watch folder and an External folder with two images each, which a scan has found. The Object store goes out, and both are
     * scanned. Then it is back.
     *
     * Assertions:
     *
     * Neither scan reads a file: they are remembered as before, and no Import is opened. Once the Library is Reachable all four
     * are imported, by scans that nobody asked for.
     */
    val both = List(new Watched("a.png", "b.png"), new External("c.png", "d.png"))
    // What is due at once runs at once, and no round follows the first
    val schedule: ScanRounds.Schedule = (delay, work) => {
      if (delay == 0.seconds) work()
      Cancellable.alreadyCancelled
    }
    testApp.service.watchFolder.start(schedule)
    externalFolders.start(schedule): Unit
    both.foreach(_.settled())
    val before = both.map(_.memory)
    before.map(_.size) shouldBe List(2, 2)

    fileStores.whileOut {
      findOut()
      for (one <- both) {
        one.scan() shouldBe a[ScanResult.Blocked]
        one.settled()
      }
      both.map(_.memory) shouldBe before
      testContext.imports shouldBe empty
    }

    fileStores.comeBack(testContext.repository)
    for (one <- both) {
      eventually(one.imported should have size 2)
      // An asset is found before its files are stored, which would then outlive the test
      one.settled()
    }
  }

  test("A scan that is under way as the Library becomes Unreachable ends, and counts no attempt against a file") {

    /**
     * Setup:
     *
     * A Watch folder and an External folder, each with three images that are due. The Object store goes out with the first
     * Preview of a scan, which offers its second image only once the Library is found Unreachable. A minute passes.
     *
     * Assertions:
     *
     * The scan offers one image, which fails with the Storage error, and none of the others gets into an Import. No attempt is
     * counted, and the next scan imports all three.
     */
    val kinds = List[(String, () => Scanned)](
      "Watch folder" -> (() => new Watched("a.png", "b.png", "c.png")),
      "External folder" -> (() => new External("a.png", "b.png", "c.png")))
    val pipeline = new ImportPipelineService(testApp) {
      override def addToQueue(asset: TDataAssetWithContext): Future[Unit] =
        testApp.service.importPipeline.addToQueue(asset).map(_ => eventually(isUnreachable() shouldBe true): Unit)
    }
    try
      for ((kind, add) <- kinds) withClue(s"$kind: ") {
        val one = add()
        one.scan() shouldBe ScanResult.Scanned(0)
        one.settled()
        val before = one.memory

        fileStores.whileOutFrom("/preview/") {
          _ =>
            one.scan(pipeline) shouldBe ScanResult.Scanned(1)
            fileStores.letPass(1.minute)(eventually {
              fileStores.checkAgain()
              one.isWorking shouldBe false
            })
            one.recorded.map((_, outcome, reason) => (outcome, reason)) shouldBe
              List((ImportOutcome.Failed, Some(DropCause.STORAGE)))
            one.memory shouldBe before
        }
        fileStores.comeBack(testContext.repository)
        one.scan(): Unit
        one.settled()
        one.imported should have size 3
      }
    finally pipeline.shutdown()
  }

  test("The refresh of a rewritten file goes on after a short outage, and a longer one counts no attempt against it") {

    /**
     * Setup:
     *
     * An External folder with three images, one of which is rewritten. The Object store goes out as the new Preview is uploaded,
     * twice: the first time for over a minute, and then for less.
     *
     * Assertions:
     *
     * The first refresh fails, and leaves the asset as it was and the file with no attempt. The second one waits and is
     * completed.
     */
    val archive = new External("a.png", "b.png", "c.png")
    for (_ <- 1 to 2) {
      archive.scan()
      archive.settled()
    }
    val file = archive.dir.resolve("a.png")
    val asset = assetOf(file).get
    image(archive.dir, "a.png", size = 50)
    archive.scan()
    archive.settled()

    fileStores.whileOutFrom("/preview/") {
      _ =>
        archive.scan()
        eventually(isUnreachable() shouldBe true)
        fileStores.letPass(1.minute)(eventually {
          fileStores.checkAgain()
          archive.isWorking shouldBe false
        })
        assetOf(file) shouldBe None
        testApp.service.asset.getById(asset.persistedId).checksum shouldBe asset.checksum
        archive.memory("a.png")._2 shouldBe 0

        // Within the first outage: a check still under way could find an end of it, and a scan then finish the refresh
        fileStores.whileOutFrom("/preview/") {
          endOutage =>
            eventually {
              fileStores.checkAgain()
              archive.scan()
              (archive.isWorking, isUnreachable()) shouldBe (true, true)
            }
            endOutage()
            fileStores.comeBack(testContext.repository)
            eventually(assetOf(file).flatMap(_.id) shouldBe asset.id)
        }
    }
  }

  test("A file that a scan missed before an outage is looked for by two more scans after it") {

    /**
     * Setup:
     *
     * An External folder with three images, one of which is deleted. A scan finds it gone. Then no scan looks at the directory
     * while the Object store is out, and it is back.
     *
     * Assertions:
     *
     * The first scan after the outage keeps the asset, as nobody looked meanwhile, and the one after that removes it.
     */
    val archive = new External("a.png", "b.png", "c.png")
    for (_ <- 1 to 2) {
      archive.scan()
      archive.settled()
    }
    val asset = assetOf(archive.dir.resolve("a.png")).get
    def isThere: Boolean = !testContext.storedAsset(asset.persistedId).get.isRecycled

    Files.delete(archive.dir.resolve("a.png"))
    archive.scan()
    archive.settled()
    fileStores.whileOut {
      findOut()
      archive.scan() shouldBe a[ScanResult.Blocked]
    }
    fileStores.comeBack(testContext.repository)

    archive.scan()
    archive.settled()
    isThere shouldBe true
    archive.scan()
    isThere shouldBe false
  }
}
