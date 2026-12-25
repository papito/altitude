package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.FeatureOffException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.AssetWithData
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.Report
import altitude.core.models.Settings
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.models.User
import altitude.core.models.WatchFolderSpec
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.service.ExternalFolderService
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.RealPaths
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256

/**
 * The scans of External folders: what a scan finds, reads and remembers, what becomes of each file, when a directory is
 * unavailable, and that a file counts as gone only where the walk could tell. Every directory a test names is a fresh one under
 * the suite's own temporary directory.
 */
@DoNotDiscover class ExternalFolderScanTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  test("A scan imports a file after two unchanged observations into a Library folder matching its directory") {

    /**
     * Setup:
     *
     * An External folder "Archive" on a directory that holds two images already, one of them in "Trips/Lisbon".
     *
     * Assertions:
     *
     * The first scan hands nothing to the pipeline, remembers both files as not read and opens no Import. The second imports both
     * in one closed Import of the External folder, which has its name and its owner's account and goes into its top folder. Each
     * asset is sorted into the folder of Archive that mirrors its directory, with the file as its original, and is remembered so.
     * The External folder is available and has a last scan. Further scans read nothing and open no Import.
     *
     * Edge cases:
     *
     * A file that grew since the last scan is seen again rather than read, and is read by the scan that then finds it unchanged.
     */
    val dir = directory()
    val beach = image(dir, "beach.png")
    val tram = image(dir, "Trips/Lisbon/tram.png")
    val archive = external(dir)

    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    memory(archive) shouldBe Map("beach.png" -> (State.Seen, 0), "Trips/Lisbon/tram.png" -> (State.Seen, 0))
    importsOf(archive) shouldBe empty

    scanAndSettle(archive) shouldBe ScanResult.Scanned(2)

    val List(scanImport) = importsOf(archive): @unchecked
    (scanImport.source, scanImport.name, scanImport.destFolderId) shouldBe
      (ImportSource.ExternalFolder, Some("Archive"), Some(archive.folderId))
    (scanImport.accountId, scanImport.isInProgress, scanImport.imported, scanImport.total) shouldBe (admin.id, false, 2, 2)
    for ((file, place) <- List(beach -> List("Archive"), tram -> List("Archive", "Trips", "Lisbon"))) {
      val asset = assetOf(file).get
      (asset.externalFolderId, asset.ownerUserId, asset.isTriaged) shouldBe (archive.id, admin.persistedId, false)
      placeOf(asset) shouldBe place
      testContext.originalChecksum(asset) shouldBe Some(Sha256.hex(file))
    }
    testContext.externalMemory(archive).map(file => (file.relPath, file.state, file.assetId, file.checksum)) shouldBe
      List("Trips/Lisbon/tram.png" -> tram, "beach.png" -> beach).map(
        (path, file) => (path, State.Indexed, assetOf(file).get.id, Some(Sha256.hex(file))))
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    stored(archive).lastScanAt should not be empty

    val growing = image(dir, "growing.png")
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    Files.write(growing, IntegrationTestUtil.generateRandomImagBytesBgr(60))
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    memory(archive)("growing.png") shouldBe (State.Seen, 0)
    assetOf(growing) shouldBe None
    importsOf(archive) should have size 1

    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    memory(archive)("growing.png") shouldBe (State.Indexed, 0)
    assetOf(growing) should not be empty
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    importsOf(archive) should have size 2
  }

  // The third scan must start within a second of the first, or the file has rested
  test("A scan measures the settling time from when it first saw the current file version", Flaky) {

    /**
     * Setup:
     *
     * An External folder on a directory with one image, scanned back to back, as two manual scans would. The time the image was
     * found is then moved back, to a second less than the rest ago and then a second more.
     *
     * Assertions:
     *
     * The back-to-back scans read nothing, open no Import and leave the time the file was found unchanged. A scan within the rest
     * reads nothing either, and one past it imports the file.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val archive = external(dir)
    def foundAt = testContext.externalMemory(archive).map(_.foundAt)

    scan(archive) shouldBe ScanResult.Scanned(0)
    val first = foundAt
    first.flatten should have size 1
    scan(archive) shouldBe ScanResult.Scanned(0)
    foundAt shouldBe first

    testContext.letExternalFilesRest(Duration.ofSeconds(C.REST_SECONDS - 1L))
    scan(archive) shouldBe ScanResult.Scanned(0)
    importsOf(archive) shouldBe empty
    assetOf(file) shouldBe None

    testContext.letExternalFilesRest(Duration.ofSeconds(C.REST_SECONDS + 1L))
    scan(archive) shouldBe ScanResult.Scanned(1)
    settle(archive)
    assetOf(file) should not be empty
  }

  test("A scan's Import records the expected file count and marks the folder as scanning") {

    /**
     * Setup:
     *
     * An External folder on a directory with three images, all found by a first scan. The next scan runs through a pipeline that
     * reads the scan's Import and the External folder's status at its first offer, and asks for another scan.
     *
     * Assertions:
     *
     * At that moment the Import has one file and expects three, the External folder is being scanned, and the second scan is not
     * started. Once settled, the Import is closed with three imported, and the External folder is available.
     *
     * Edge cases:
     *
     * If the folder is paused meanwhile, the status says so, though the scan still runs.
     */
    val dir = directory()
    List("a.png", "b.png", "c.png").foreach(image(dir, _))
    val archive = external(dir)
    scanAndSettle(archive)
    val repository = testContext.repository
    var atFirstOffer: Option[(Import, ExternalFolderStatus, ScanResult, ExternalFolderStatus)] = None
    val watching = pipelineThat(asAdmin(repository) {
      val anImport = importsOf(archive).head
      val status = statusOf(archive)
      val second = Await.result(externalFolders.scan(archive.persistedId), 10.seconds)
      externalFolders.pause(archive.persistedId)
      val paused = statusOf(archive)
      externalFolders.resume(archive.persistedId)
      atFirstOffer = Some((anImport, status, second, paused))
    })

    withPipeline(watching)(scan(archive, _)) shouldBe ScanResult.Scanned(3)
    settle(archive)

    val (anImport, status, second, paused) = atFirstOffer.get
    (anImport.total, anImport.expectedFiles, anImport.isInProgress) shouldBe (1, Some(3), true)
    (status, second, paused) shouldBe (ExternalFolderStatus.Scanning, ScanResult.NotStarted, ExternalFolderStatus.Paused)
    importsOf(archive).map(anImport => (anImport.imported, anImport.isInProgress)) shouldBe List((3, false))
    statusOf(archive) shouldBe ExternalFolderStatus.Available
  }

  test("Scanning records each file's outcome and avoids rereading duplicate or unsupported content") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image, a copy of it, a text file and the first bytes of a PNG.
     *
     * Assertions:
     *
     * The scan that reads them imports the image, and records the copy as already in the Library, the text file as unsupported
     * and the torn PNG as failed. The copy is remembered as a duplicate and the other two as final, each with its checksum and no
     * attempt. Two more scans read nothing and open no Import.
     *
     * Edge cases:
     *
     * Once the torn file is written whole it is a new file, and is imported.
     */
    val dir = directory()
    val beach = image(dir, "beach.png")
    Files.copy(beach, Files.createDirectories(dir.resolve("copies")).resolve("beach.png"))
    val notes = textFile(dir, "notes.txt")
    val torn = written(dir, "torn.png", IntegrationTestUtil.generateRandomImagBytesBgr(60).take(64))
    val archive = external(dir)

    scanTwice(archive) shouldBe ScanResult.Scanned(4)

    recorded(archive).map(file => (file._1, file._2)).toMap shouldBe Map(
      "beach.png" -> ImportOutcome.Imported,
      "copies/beach.png" -> ImportOutcome.Duplicate,
      "notes.txt" -> ImportOutcome.Unsupported,
      "torn.png" -> ImportOutcome.Failed
    )
    testContext.externalMemory(archive).map(file => (file.relPath, file.state, file.attempts, file.checksum)) shouldBe List(
      ("beach.png", State.Indexed, 0, Some(Sha256.hex(beach))),
      ("copies/beach.png", State.Duplicate, 0, Some(Sha256.hex(beach))),
      ("notes.txt", State.Final, 0, Some(Sha256.hex(notes))),
      ("torn.png", State.Final, 0, Some(Sha256.hex(torn)))
    )

    scanTwice(archive) shouldBe ScanResult.Scanned(0)
    importsOf(archive) should have size 1

    image(dir, "torn.png", size = 50)
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    testContext.externalMemory(archive).filter(_.relPath == "torn.png").map(file => (file.state, file.checksum)) shouldBe
      List((State.Seen, None))
    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    memory(archive)("torn.png") shouldBe (State.Indexed, 0)
  }

  test("A file with repeated Import failures is tried on three scans and then set aside") {

    /**
     * Setup:
     *
     * An External folder on a directory with one image, in a directory whose name is longer than a folder's may be, so that its
     * import fails at its completion. A first scan has found it.
     *
     * Assertions:
     *
     * Each of the next three scans records the file failed in an Import of its own; it is to be retried after the first two, and
     * parked after the third. Two more scans read nothing. No asset is left.
     */
    val dir = directory()
    val relPath = s"${"d" * (Api.Constraints.MAX_FOLDER_NAME_LENGTH + 2)}/a.png"
    image(dir, relPath)
    val archive = external(dir)
    scanAndSettle(archive)

    for ((state, attempts) <- List((State.Retry, 1), (State.Retry, 2), (State.Parked, 3))) {
      scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
      memory(archive) shouldBe Map(relPath -> (state, attempts))
    }
    scanTwice(archive) shouldBe ScanResult.Scanned(0)
    recorded(archive).map(_._2) shouldBe List.fill(3)(ImportOutcome.Failed)
    allAssets shouldBe empty
  }

  test("A Storage failure does not count as a file attempt, and Import resumes once Storage can accept the file") {

    /**
     * Setup:
     *
     * An External folder on a directory with one image, in a Library whose store accepts no Preview, as on a full disk. A first
     * scan has found the image.
     *
     * Assertions:
     *
     * Each of the next four scans, more than it takes to park a file, records the image failed in an Import of its own and leaves
     * it as it was, with no attempt counted. Once the store accepts it, the next scan imports it without an Admin asking.
     */
    val dir = directory()
    image(dir, "a.png")
    val archive = external(dir)
    scanAndSettle(archive)

    breakFileStore(testContext.repository, Const.DataStore.PREVIEW)
    try
      for (n <- 1 to C.MAX_ATTEMPTS + 1) withClue(s"scan $n: ") {
        scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
        memory(archive) shouldBe Map("a.png" -> (State.Seen, 0))
      }
    finally restoreFileStore(testContext.repository, Const.DataStore.PREVIEW)
    recorded(archive) shouldBe List.fill(C.MAX_ATTEMPTS + 1)(("a.png", ImportOutcome.Failed, Some("Storage error")))

    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    memory(archive) shouldBe Map("a.png" -> (State.Indexed, 0))
  }

  test("A temporary directory outage during a file read consumes an attempt without completing the Import") {

    /**
     * Setup:
     *
     * An External folder on a directory with one image, which a first scan has found. As the next scan reads the image, the
     * directory is missing, as when a share reconnects, and it is back right after.
     *
     * Assertions:
     *
     * The image fails as a file that cannot be read, not as one whose name cannot be read, and is to be retried after one
     * attempt. The next scan imports it.
     */
    val dir = directory()
    image(dir, "a.png")
    val archive = external(dir)
    scanAndSettle(archive)
    val away = dir.resolveSibling(s"${dir.getFileName}-away")
    val reconnecting = new ExternalFolderService(testApp) {
      override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
        Files.move(dir, away)
        try super.describe(externalFolder, file)
        finally Files.move(away, dir): Unit
      }
    }

    scan(archive, service = reconnecting) shouldBe ScanResult.Scanned(0)
    settle(archive)
    memory(archive) shouldBe Map("a.png" -> (State.Retry, 1))
    recorded(archive) shouldBe List(("a.png", ImportOutcome.Failed, Some(C.UNREADABLE_FILE)))

    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    memory(archive) shouldBe Map("a.png" -> (State.Indexed, 0))
  }

  test("A transient read error consumes an attempt without marking a supported file unsupported") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image and a file that only starts as one, found by a first scan. As the next scan
     * hands the image to the pipeline, its bytes are replaced with ones that are no image, with its size and modified time
     * unchanged, as a failing disk or share may return.
     *
     * Assertions:
     *
     * The image fails as a file that cannot be read, and is to be retried after one attempt, though its import found no image in
     * it. Once it reads correctly again, the next scan imports it. The other is final after its one import, as one that cannot be
     * decoded, and no scan reads it again.
     */
    val dir = directory()
    val good = image(dir, "a.png")
    val bytes = Files.readAllBytes(good)
    val modifiedAt = Files.getLastModifiedTime(good)
    // Its type is told by the first bytes, and nothing after them can be decoded
    written(dir, "b.png", bytes.take(20) ++ Array.fill[Byte](200)(7))
    val archive = external(dir)
    scanAndSettle(archive)
    def rewrite(content: Array[Byte]): Unit = {
      Files.write(good, content)
      Files.setLastModifiedTime(good, modifiedAt): Unit
    }

    withPipeline(pipelineThat(rewrite(Array.fill[Byte](bytes.length)(7)))) {
      scan(archive, _) shouldBe ScanResult.Scanned(2)
    }
    settle(archive)
    recorded(archive) shouldBe List(
      ("a.png", ImportOutcome.Failed, Some(C.UNREADABLE_FILE)),
      ("b.png", ImportOutcome.Failed, Some("Cannot decode image")))
    memory(archive) shouldBe Map("a.png" -> (State.Retry, 1), "b.png" -> (State.Final, 0))

    rewrite(bytes)
    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    memory(archive) shouldBe Map("a.png" -> (State.Indexed, 0), "b.png" -> (State.Final, 0))
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
  }

  test("A scan marks a file unsupported only after a second look rules out a transient read problem") {

    /**
     * Setup:
     *
     * An External folder on a directory with two images and a text file, which a scan has found. The next scan misreads each
     * image the first time, as when a share briefly returns wrong data: it reads other bytes of the same size for the first, and
     * the right bytes but the wrong type for the second.
     *
     * Assertions:
     *
     * Both images fail in the scan's Import as files that cannot be read, which counts one attempt, with no mention of their
     * type. The text file is permanently unsupported. A later scan, which reads them correctly, imports both images.
     *
     * Edge cases:
     *
     * The text file is described twice, as is each image the first time; an image that reads correctly is described once.
     */
    val dir = directory()
    val (blank, untyped) = (image(dir, "blank.png"), image(dir, "untyped.png"))
    textFile(dir, "notes.txt")
    val archive = external(dir)
    scanAndSettle(archive)
    val described = new ConcurrentLinkedQueue[String]()
    val bytes = Files.readAllBytes(blank)
    val found = Files.getLastModifiedTime(blank)
    def rewrite(content: Array[Byte]): Unit = {
      Files.write(blank, content)
      Files.setLastModifiedTime(blank, found): Unit
    }
    val text = testApp.service.metadataExtractor.detectAssetType(dir.resolve("notes.txt"))
    val service = new ExternalFolderService(testApp) {
      override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
        val isFirst = !described.contains(file.relPath)
        described.add(file.relPath)
        if (isFirst && file.path == blank) rewrite(new Array[Byte](bytes.length))
        try {
          val read = super.describe(externalFolder, file)
          if (isFirst && file.path == untyped) read.copy(asset = read.asset.copy(assetType = text)) else read
        } finally if (file.path == blank) rewrite(bytes)
      }
    }

    scan(archive, service = service) shouldBe ScanResult.Scanned(1)

    eventually {
      memory(archive) shouldBe
        Map("blank.png" -> (State.Retry, 1), "untyped.png" -> (State.Retry, 1), "notes.txt" -> (State.Final, 0))
    }
    recorded(archive).toSet shouldBe Set(
      ("blank.png", ImportOutcome.Failed, Some(C.UNREADABLE_FILE)),
      ("untyped.png", ImportOutcome.Failed, Some(C.UNREADABLE_FILE)),
      ("notes.txt", ImportOutcome.Unsupported, Some("Unsupported media type"))
    )
    described.asScala.count(_ == "notes.txt") shouldBe 2

    // `notes.txt` is not read again
    described.removeIf(_ == "notes.txt")
    scan(archive, service = service) shouldBe ScanResult.Scanned(2)
    eventually(memory(archive).values.map(_._1).toSet shouldBe Set(State.Indexed, State.Final))
    described.asScala.toList.groupMapReduce(identity)(_ => 1)(_ + _) shouldBe Map("blank.png" -> 3, "untyped.png" -> 3)
  }

  test("A file read from a different directory is not accepted as the file found during the scan") {

    /**
     * Setup:
     *
     * An External folder whose path is a symbolic link to a directory with an image, which a first scan has found. As the next
     * scan is about to read the image, the link is pointed at another directory, where the image has other metadata.
     *
     * Assertions:
     *
     * What was read is discarded, and no attempt is counted. The later scans find what is there now, and import that.
     *
     * Edge cases:
     *
     * An asset whose original was rewritten is not refreshed from the other directory's file either, until a scan finds it there.
     */
    for (isRewritten <- List(false, true)) withClue(s"rewritten: $isRewritten, ") {
      val (first, second) = (directory(), directory())
      val picture = Files.readAllBytes(image(first, "tram.png"))
      def tagged(dir: Path, comment: String) =
        written(dir, "tram.png", IntegrationTestUtil.pngWithTextChunk(picture, "Comment", comment))
      val elsewhere = tagged(second, "elsewhere")
      val link = symbolicLink(directory("links").resolve("archive"), first)
      val archive = external(link, name = s"Archive $isRewritten")
      scanAndSettle(archive)
      if (isRewritten) {
        scanAndSettle(archive)
        tagged(first, "here")
        scanAndSettle(archive)
      }
      def known = (allAssets.filter(_.externalFolderId == archive.id), memory(archive)("tram.png")._2)
      val before = known
      before._1 should have size (if (isRewritten) 1 else 0)
      val service = new ExternalFolderService(testApp) {
        override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
          Files.delete(link)
          symbolicLink(link, second)
          super.describe(externalFolder, file)
        }
      }

      LoggedLine.capturing {
        lines =>
          scan(archive, service = service)
          eventually(lines().exists(_.message.contains("is left for a later scan")) shouldBe true)
      }
      known shouldBe before

      scanTwice(archive)
      eventually(assetAt(archive, "tram.png").checksum shouldBe Sha256.hex(elsewhere))
    }
  }

  test("Pausing or changing the file during Import does not consume a file attempt") {

    /**
     * Setup:
     *
     * An External folder on a directory with two images, found by a first scan. As the next scan hands the first of them to the
     * pipeline, the External folder is paused. As the scan after its resume hands over the first image, the file is rewritten.
     *
     * Assertions:
     *
     * Each time the file fails in the scan's Import for that reason, and is remembered as not read, with no attempt. The scan
     * ends at the pause and hands over no second file. The second image is imported by the scan after the resume, and the first
     * once scans have found it twice in its current state.
     */
    val dir = directory()
    val first = image(dir, "a.png")
    val second = image(dir, "b.png")
    val archive = external(dir)
    scanAndSettle(archive)
    val repository = testContext.repository
    val unread = Map("a.png" -> (State.Seen, 0), "b.png" -> (State.Seen, 0))
    def lastReason: Option[String] = testContext.importFiles(importsOf(archive).last.persistedId).head.reason

    withPipeline(pipelineThat(asAdmin(repository)(externalFolders.pause(archive.persistedId)))) {
      scan(archive, _) shouldBe ScanResult.Scanned(1)
    }
    settle(archive)
    lastReason shouldBe Some(E.EXTERNAL_FOLDER_PAUSED)
    memory(archive) shouldBe unread
    externalFolders.resume(archive.persistedId)

    withPipeline(pipelineThat(Files.write(first, IntegrationTestUtil.generateRandomImagBytesBgr(60)))) {
      scan(archive, _) shouldBe ScanResult.Scanned(2)
    }
    settle(archive)
    lastReason shouldBe Some(E.FILE_CHANGED)
    memory(archive) shouldBe Map("a.png" -> (State.Seen, 0), "b.png" -> (State.Indexed, 0))

    scanTwice(archive) shouldBe ScanResult.Scanned(1)
    List(first, second).map(assetOf(_).get.externalFolderId) shouldBe List(archive.id, archive.id)
  }

  test("Scans reconsider a duplicate and import it once no live asset contains its content") {

    /**
     * Setup:
     *
     * An asset the Library keeps, and an External folder on a directory with a copy of its file, which a scan has found to be a
     * duplicate.
     *
     * Assertions:
     *
     * While the asset is out of the Trash, scans leave the copy alone. Once it is in the Trash, the next scan imports the copy,
     * as an External asset. The asset in the Trash stays as it is.
     *
     * Edge cases:
     *
     * A duplicate of another file in the same External folder is told apart: it stays a duplicate throughout.
     */
    val dir = directory()
    val kept = testContext.persistAsset(user = Some(admin))
    val copy = Files.copy(testContext.storedFile(kept.persistedId), dir.resolve("copy.jpg"))
    val own = image(dir, "own/a.png")
    Files.copy(own, dir.resolve("own/b.png"))
    // A fixture's stored file does not match its checksum
    testApp.txManager.withTransaction(update("UPDATE asset SET checksum = ? WHERE id = ?", Sha256.hex(copy), kept.persistedId))
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(3)
    val known =
      Map("copy.jpg" -> (State.Duplicate, 0), "own/a.png" -> (State.Indexed, 0), "own/b.png" -> (State.Duplicate, 0))
    memory(archive) shouldBe known

    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    memory(archive) shouldBe known

    testApp.service.library.recycleAssets(Set(kept.persistedId)): Unit
    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    memory(archive) shouldBe known + ("copy.jpg" -> (State.Indexed, 0))
    assetOf(copy).get.externalFolderId shouldBe archive.id
    assets.getById(kept.persistedId).isRecycled shouldBe true
  }

  test("The next scan does not queue a file already in the pipeline") {

    /**
     * Setup:
     *
     * An External folder on a directory with one image, found by a first scan. The next scan hands it to a pipeline that takes it
     * and passes it on only when the test says so.
     *
     * Assertions:
     *
     * A scan made meanwhile hands over nothing. The image is imported once.
     */
    val dir = directory()
    image(dir, "a.png")
    val archive = external(dir)
    scanAndSettle(archive)
    val passOn = Promise[Unit]()
    val slow = new ImportPipelineService(testApp) {
      override def addToQueue(asset: TDataAssetWithContext): Future[Unit] = {
        passOn.future.foreach(_ => testApp.service.importPipeline.addToQueue(asset))(testApp.importDispatcher)
        Future.unit
      }
    }

    withPipeline(slow) {
      pipeline =>
        scan(archive, pipeline) shouldBe ScanResult.Scanned(1)
        scan(archive) shouldBe ScanResult.Scanned(0)
        passOn.success(())
        settle(archive)
    }

    recorded(archive) shouldBe List(("a.png", ImportOutcome.Imported, None))
    memory(archive) shouldBe Map("a.png" -> (State.Indexed, 0))
  }

  test("An import queue rejection records a failure and ends the scan without consuming a file attempt") {

    /**
     * Setup:
     *
     * An External folder on a directory with two images, found by a first scan, and an import queue of the test's own, shut down.
     *
     * Assertions:
     *
     * A scan through that queue ends at its first file, which is recorded failed in a closed Import; the second is not recorded,
     * and both stay unread with no attempt. The files are where they were. A scan through the instance's own queue then imports
     * both.
     */
    val dir = directory()
    image(dir, "a.png")
    image(dir, "b.png")
    val before = aged(dir)
    val archive = external(dir)
    scanAndSettle(archive)

    val closed = ImportPipelineService(testApp)
    closed.shutdown()
    scan(archive, closed) shouldBe ScanResult.Scanned(0)
    settle(archive)

    recorded(archive) shouldBe List(("a.png", ImportOutcome.Failed, Some("Import queue unavailable")))
    importsOf(archive).map(_.isInProgress) shouldBe List(false)
    memory(archive) shouldBe Map("a.png" -> (State.Seen, 0), "b.png" -> (State.Seen, 0))
    contentsOf(dir) shouldBe before

    scanAndSettle(archive) shouldBe ScanResult.Scanned(2)
  }

  test("Startup rescans files after an interrupted scan, and a stopped service starts no scans") {

    /**
     * Setup:
     *
     * An External folder on a directory with three images, found by a first scan. A second service, like that of a server about
     * to stop, scans it: its pipeline loses the first file, as a stop that does not drain does, and the service is stopped as the
     * file is handed over. Then the startup steps run.
     *
     * Assertions:
     *
     * The scan ends at the stop, having handed over one file, and the stopped service starts no other. The startup marks the lost
     * file as failed in a closed Import, and all three are remembered as not read. The first scan after it imports the three.
     */
    val dir = directory()
    List("a.png", "b.png", "c.png").foreach(image(dir, _))
    val archive = external(dir)
    scanAndSettle(archive)
    val stopping = ExternalFolderService(testApp)
    val losing = new ImportPipelineService(testApp) {
      override def addToQueue(asset: TDataAssetWithContext): Future[Unit] = {
        stopping.stop()
        Future.unit
      }
    }

    withPipeline(losing)(scan(archive, _, stopping)) shouldBe ScanResult.Scanned(1)
    scan(archive, service = stopping) shouldBe ScanResult.NotStarted
    importsOf(archive).map(_.isInProgress) shouldBe List(true)

    imports.startup()
    testApp.service.library.pruneDanglingAssets()
    recorded(archive) shouldBe List(("a.png", ImportOutcome.Failed, Some("Interrupted by a restart")))
    importsOf(archive).map(_.isInProgress) shouldBe List(false)
    memory(archive) shouldBe List("a.png", "b.png", "c.png").map(_ -> (State.Seen, 0)).toMap

    scanAndSettle(archive) shouldBe ScanResult.Scanned(3)
    memory(archive).values.toSet shouldBe Set((State.Indexed, 0))
  }

  test("The second confirming scan forgets missing files only in directories it could inspect") {

    /**
     * Setup:
     *
     * An External folder on a directory with four images, imported, and seven text files, which are final. One of these is in a
     * directory that the server may no longer list, as a scan has found. Then one image is deleted and another rewritten. Of the
     * text files one is deleted, and one with its directory; the others are still there in a way: one emptied, one replaced by a
     * symbolic link to where it was moved, one below a directory replaced by a link, and one whose name can no longer be decoded.
     *
     * Assertions:
     *
     * The next scan keeps all of them: the deleted image is still its asset's original, and the asset is as it was. The one after
     * that forgets the two text files that are gone and the deleted image, whose asset it removes, and keeps the other text files
     * as they were. The rewritten image is remembered as changed by the first, and its asset is refreshed from it by the second:
     * it is the same asset, with the current content. No Import is opened.
     *
     * Edge cases:
     *
     * What could not be read is noted on the External folder, which stays available, and the note goes once the directory can be
     * listed again. The deleted text file is new when it comes back.
     */
    assume(posixPermissions)
    val dir = directory()
    val elsewhere = directory("elsewhere")
    val deleted = image(dir, "deleted.png")
    val rewritten = image(dir, "rewritten.png")
    val others = List("one.png", "two.png")
    others.foreach(image(dir, _))
    val texts = List("gone.txt", "Gone/a.txt", "locked/a.txt", "emptied.txt", "link.txt", "Linked/a.txt", "Café.txt")
    texts.foreach(textFile(dir, _))
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(11)
    val List(assetDeleted, assetRewritten) = List(deleted, rewritten).map(assetOf(_).get): @unchecked
    val known = texts.map(_ -> (State.Final, 0)).toMap ++ others.map(_ -> (State.Indexed, 0))

    val locked = dir.resolve("locked")
    def change(): Unit = {
      Files.delete(deleted)
      image(dir, "rewritten.png", size = 70)
      Files.delete(dir.resolve("gone.txt"))
      Files.delete(dir.resolve("Gone/a.txt"))
      Files.delete(dir.resolve("Gone"))
      Files.write(dir.resolve("emptied.txt"), Array.emptyByteArray)
      for (name <- List("link.txt", "Linked")) {
        Files.move(dir.resolve(name), elsewhere.resolve(name))
        symbolicLink(dir.resolve(name), elsewhere.resolve(name))
      }
      Files.move(dir.resolve("Café.txt"), dir.resolve("Caf\uFFFD.txt"))
    }

    val notes = withPermissions("---------", locked) {
      LoggedLine.capturing {
        lines =>
          scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
          change()
          scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
          val found = Map("rewritten.png" -> (State.Changed, 0), "Caf\uFFFD.txt" -> (State.Seen, 0))
          memory(archive) shouldBe known ++ found + ("deleted.png" -> (State.Indexed, 0))
          assets.getById(assetDeleted.persistedId).isRecycled shouldBe false
          (statusOf(archive), stored(archive).statusReason) shouldBe (ExternalFolderStatus.Available, None)
          stored(archive).scanNote shouldBe Some(C.DIRECTORY_UNREADABLE.format(locked))
          scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
          memory(archive) shouldBe known -- List("gone.txt", "Gone/a.txt") ++
            Map("rewritten.png" -> (State.Indexed, 0), "Caf\uFFFD.txt" -> (State.Final, 0))
          lines().filter(line => line.level == Level.WARN && line.message.contains(locked.toString))
      }
    }
    notes should have size 1

    val original = testContext.externalMemory(archive).find(_.relPath == "rewritten.png").get
    (original.sizeBytes, original.assetId, original.checksum) shouldBe
      (Files.size(rewritten), assetRewritten.id, Some(Sha256.hex(rewritten)))
    assets.getById(assetRewritten.persistedId).checksum shouldBe Sha256.hex(rewritten)
    allAssets.filterNot(_.isRecycled).map(_.fileName).toSet shouldBe Set("rewritten.png") ++ others
    recorded(archive).map(_._1).toSet shouldBe Set("deleted.png", "rewritten.png", "Caf\uFFFD.txt") ++ others ++ texts

    textFile(dir, "gone.txt")
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    stored(archive).scanNote shouldBe None
    memory(archive)("gone.txt") shouldBe (State.Seen, 0)
  }

  test("An unavailable External folder reports why, preserves tracked files and becomes available when its directory returns") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image, imported, a text file, which is final, and a third file found since. The
     * directory is then moved away, a file put in its place, then an empty directory, like a mount point without its volume, and
     * then the directory itself again.
     *
     * Assertions:
     *
     * Each scan meanwhile is blocked because the path does not exist, is not a directory, or is empty though it held files, which
     * is stored as the status reason of an unavailable External folder. Neither what is remembered nor the time of the last scan
     * changes. Once the directory is back, a scan clears the reason and reads only the third file.
     *
     * Edge cases:
     *
     * The reason is logged once for as long as it holds. An empty directory is available if none of its files was an asset's
     * original. What was remembered of it stays, eventually on a Removal hold.
     */
    val dir = directory()
    image(dir, "a.png")
    textFile(dir, "b.txt")
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(2)
    image(dir, "c.png")
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    val remembered = testContext.externalMemory(archive)
    val lastScanAt = stored(archive).lastScanAt
    val away = tempRoot.resolve(s"away-${java.util.UUID.randomUUID}")

    def unavailableFor(reason: String): Unit = withClue(s"$reason: ") {
      val warnings = LoggedLine.capturing {
        lines =>
          for (_ <- 1 to 2) scan(archive) shouldBe ScanResult.Blocked(reason)
          lines().filter(line => line.level == Level.WARN && line.message.contains(reason))
      }
      warnings should have size 1
      (statusOf(archive), stored(archive).statusReason) shouldBe (ExternalFolderStatus.Unavailable, Some(reason))
      testContext.externalMemory(archive) shouldBe remembered
      stored(archive).lastScanAt shouldBe lastScanAt
    }

    Files.move(dir, away)
    unavailableFor(C.PATH_MISSING)
    Files.createFile(dir)
    unavailableFor(C.PATH_NOT_DIRECTORY)
    Files.delete(dir)
    Files.createDirectory(dir)
    unavailableFor(C.DIRECTORY_EMPTIED)
    Files.delete(dir)
    Files.move(away, dir)

    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    (statusOf(archive), stored(archive).statusReason) shouldBe (ExternalFolderStatus.Available, None)
    memory(archive) shouldBe Map("a.png" -> (State.Indexed, 0), "b.txt" -> (State.Final, 0), "c.png" -> (State.Indexed, 0))

    val other = directory("other")
    val text = textFile(other, "b.txt")
    val second = external(other, name = "Second")
    scanTwice(second) shouldBe ScanResult.Scanned(1)
    Files.delete(text)
    scan(second) shouldBe ScanResult.Scanned(0)
    (statusOf(second), memory(second)) shouldBe (ExternalFolderStatus.Available, Map("b.txt" -> (State.Final, 0)))
    testContext.letExternalFilesRest()
    scan(second)
    (statusOf(second), memory(second)) shouldBe (ExternalFolderStatus.OnHold, Map("b.txt" -> (State.Final, 0)))
  }

  test("Scans preserve tracked files when most are missing at once, regardless of replacements") {

    /**
     * Setup:
     *
     * An External folder on a symbolic link to a drive with an image, imported, and four text files, which are final. The link
     * then leads to another drive with ten text files of its own, as after a restart.
     *
     * Assertions:
     *
     * Three scans find the files of the other drive, and forget none of the first one's: those found later do not make them fewer
     * than most. The External folder is on a Removal hold. With the link pointed back, what is remembered of the first drive is
     * as it was, and the hold is over for it.
     *
     * Edge cases:
     *
     * The other drive's files are not forgotten then either, as they are most of the files there were: they are held in turn.
     */
    val (drive, other) = (directory("drive"), directory("other"))
    image(drive, "a.png")
    for (n <- 1 to 4) textFile(drive, s"$n.txt")
    for (n <- 1 to 10) textFile(other, s"other-$n.txt")
    val link = directory("links").resolve("link")
    def leadTo(dir: Path): Unit = {
      Files.deleteIfExists(link)
      symbolicLink(link, dir): Unit
    }
    leadTo(drive)
    val archive = external(link)
    scanTwice(archive) shouldBe ScanResult.Scanned(5)
    def files = testContext
      .externalMemory(archive)
      .filterNot(_.relPath.startsWith("other"))
      .map(
        file => (file.relPath, file.state, file.sizeBytes, file.modifiedAt, file.assetId, file.checksum, file.goneAt.isDefined))
    val remembered = files

    leadTo(other)
    for (_ <- 1 to 3) scanAndSettle(archive)
    files.map(_._1) shouldBe remembered.map(_._1)
    files.forall(_._7) shouldBe true
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    memory(archive) should have size 15

    leadTo(drive)
    for (_ <- 1 to 3) scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    files shouldBe remembered
    memory(archive) should have size 15
    externalFolders.removalHold(archive.persistedId).map(hold => (hold.assets, hold.otherFiles)) shouldBe Some((0, 10))
  }

  test("Losing a volume's worth of files at once preserves their records even when most files remain") {

    /**
     * Setup:
     *
     * An External folder that has found 110 text files in "local" and 50 in "drive", like a drive mounted in its directory whose
     * files are no assets' originals.
     *
     * Assertions:
     *
     * With 49 of the first ones deleted, the second scan after that forgets them. With "drive" gone, the scans after it forget
     * none of the 50, though 61 are left.
     */
    val dir = directory()
    for (n <- 1 to 110) textFile(dir, s"local/$n.txt")
    for (n <- 1 to 50) textFile(dir, s"drive/$n.txt")
    val archive = external(dir)
    scan(archive) shouldBe ScanResult.Scanned(0)
    memory(archive) should have size 160

    for (n <- 1 to 49) Files.delete(dir.resolve(s"local/$n.txt"))
    for (_ <- 1 to 2) scanAndSettle(archive)
    memory(archive) should have size 111

    Files.move(dir.resolve("drive"), directory("away").resolve("drive"))
    for (_ <- 1 to 3) scanAndSettle(archive)
    memory(archive).keySet.count(_.startsWith("drive/")) shouldBe 50
  }

  test("Losing a directory mid-scan neither forgets files nor consumes attempts") {

    /**
     * Setup:
     *
     * An External folder on a directory with three images, found by a first scan. As the next scan hands the first to the
     * pipeline the directory is moved away, as when its volume is unmounted.
     *
     * Assertions:
     *
     * The first fails as a file that disappeared, and the scan skips the others, which are not in its Import. The three are
     * remembered as not read, with no attempt. The next scan is blocked, and with the directory back one imports the three.
     */
    val dir = directory()
    val paths = List("a.png", "b.png", "c.png")
    paths.foreach(image(dir, _))
    val archive = external(dir)
    scanAndSettle(archive)
    val away = tempRoot.resolve(s"away-${java.util.UUID.randomUUID}")

    withPipeline(pipelineThat(Files.move(dir, away)))(scan(archive, _)) shouldBe ScanResult.Scanned(1)
    settle(archive)

    recorded(archive) shouldBe List(("a.png", ImportOutcome.Failed, Some(E.FILE_CHANGED)))
    memory(archive) shouldBe paths.map(_ -> (State.Seen, 0)).toMap
    scan(archive) shouldBe ScanResult.Blocked(C.PATH_MISSING)
    memory(archive) shouldBe paths.map(_ -> (State.Seen, 0)).toMap

    Files.move(away, dir)
    scanAndSettle(archive) shouldBe ScanResult.Scanned(3)
  }

  test("An unreadable file is recorded as a failed Import file and consumes an attempt") {

    /**
     * Setup:
     *
     * An External folder on a directory with two images, found by a first scan. The server may then no longer read one of them.
     *
     * Assertions:
     *
     * The next scan records that one failed, as a file it cannot read, to be retried after one attempt, and imports the other.
     * Once it can be read, the next scan imports it.
     */
    val dir = directory()
    val secret = image(dir, "a.png")
    image(dir, "b.png")
    val archive = external(dir)
    scanAndSettle(archive)

    withPermissions("---------", secret)(scanAndSettle(archive)) shouldBe ScanResult.Scanned(1)
    recorded(archive) shouldBe
      List(("a.png", ImportOutcome.Failed, Some(C.UNREADABLE_FILE)), ("b.png", ImportOutcome.Imported, None))
    memory(archive) shouldBe Map("a.png" -> (State.Retry, 1), "b.png" -> (State.Indexed, 0))

    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    memory(archive)("a.png") shouldBe (State.Indexed, 0)
  }

  test("A file name that cannot be decoded fails permanently, and another name that decodes identically is also reported") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image, and two more whose names hold a byte that is no character in the JVM's
     * file name encoding, a different one each, so both names read as one. Only Linux lets a test write such names; elsewhere the
     * test is cancelled.
     *
     * Assertions:
     *
     * Two scans import the image and record one of the two as failed, since its path as decoded would not find it again; it is
     * final, so later scans leave it alone. The other is named in the External folder's note, which leaves it available.
     */
    assume(System.getProperty("os.name") == "Linux")
    val dir = directory()
    List("plain.png", "first.png", "second.png").foreach(image(dir, _))
    new ProcessBuilder("sh", "-c", """mv first.png "$(printf 'odd\377.png')" && mv second.png "$(printf 'odd\376.png')"""")
      .directory(dir.toFile)
      .start()
      .waitFor() shouldBe 0
    val archive = external(dir)

    scanTwice(archive) shouldBe ScanResult.Scanned(1)
    val odd = "odd\uFFFD.png"
    recorded(archive) shouldBe
      List((odd, ImportOutcome.Failed, Some(C.UNREADABLE_NAME)), ("plain.png", ImportOutcome.Imported, None))
    memory(archive) shouldBe Map(odd -> (State.Final, 0), "plain.png" -> (State.Indexed, 0))
    stored(archive).scanNote shouldBe Some(C.NAME_READS_AS_ANOTHER.format("odd%FF.png"))
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    importsOf(archive) should have size 1
  }

  test("An External folder becomes unavailable with a specific reason if its directory overlaps another") {

    /**
     * Setup:
     *
     * An External folder whose path is a symbolic link to a directory with an image, which is imported. The link is then pointed
     * at the directory of a Watch folder, at one that holds the directory of another External folder, and at the app's own data.
     *
     * Assertions:
     *
     * Each scan is blocked, and the reason says what the path overlaps without naming it. Nothing is read there and the memory is
     * as it was. Once the link leads back, a scan finds the External folder available.
     *
     * Edge cases:
     *
     * On macOS the link is also pointed at a second path to the Watch folder's directory, one that no symbolic link explains.
     */
    val real = directory()
    image(real, "a.png")
    val link = directory("links").resolve("archive")
    symbolicLink(link, real)
    val archive = external(link)
    scanTwice(archive) shouldBe ScanResult.Scanned(1)
    val remembered = memory(archive)

    val watched = directory("watched")
    image(watched, "theirs.png")
    testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", watched.toString)): Unit
    val around = directory("around")
    external(Files.createDirectory(around.resolve("second")), name = "Second")

    def leadTo(target: Path): Unit = {
      Files.delete(link)
      symbolicLink(link, target): Unit
    }
    for (
      (target, reason) <- List(
        watched -> "the path overlaps a Watch folder",
        (if (System.getProperty("os.name").startsWith("Mac")) secondPathOf(watched) else watched) ->
          "the path overlaps a Watch folder",
        around -> "the path overlaps another External folder",
        Path.of(testApp.dataPath).toRealPath() -> C.PATH_OVERLAPS_DATA
      )
    ) withClue(s"$target: ") {
      leadTo(target)
      scanAndSettle(archive) shouldBe ScanResult.Blocked(reason)
      stored(archive).statusReason shouldBe Some(reason)
      memory(archive) shouldBe remembered
    }

    leadTo(real)
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    memory(archive) shouldBe remembered
  }

  test("Scanning pauses a folder whose owner is no longer an active Admin and skips paused or removed folders") {

    /**
     * Setup:
     *
     * Another Admin's External folder on a directory with an image, not paused though its owner was deactivated, as a scan finds
     * one whose deactivation did not pause it. Then one paused by the suite's Admin, and one that was removed.
     *
     * Assertions:
     *
     * The scan of the first is blocked for its owner, and pauses it with that reason. A scan of each of the others is blocked
     * too. "Scan now" refuses the first two, as they are paused, and finds no third. Nothing is remembered of any of them. Once
     * it is resumed, "Scan now" scans the first, whose owner is the Admin who resumed it.
     *
     * Edge cases:
     *
     * One of another Library is not found by "Scan now", and counts as removed for a scan.
     */
    val owner = testContext.persistAdmin()
    val dir = directory()
    image(dir, "a.png")
    val theirs = RequestContext.account.withValue(Some(owner))(external(dir))
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setPaused(theirs.persistedId, isPaused = false, reason = None)
    }

    scan(theirs) shouldBe ScanResult.Blocked(C.OWNER_DEACTIVATED)
    (stored(theirs).isPaused, stored(theirs).statusReason) shouldBe (true, Some(C.OWNER_DEACTIVATED))

    val paused = external(directory("paused"), name = "Paused")
    externalFolders.pause(paused.persistedId)
    scan(paused) shouldBe ScanResult.Blocked(C.PAUSED)
    val removed = external(directory("removed"), name = "Removed")
    externalFolders.remove(removed.persistedId) shouldBe 0
    scan(removed) shouldBe ScanResult.Blocked(ExternalFolderService.REMOVED)

    def refusal(externalFolder: ExternalFolder): String =
      intercept[IllegalOperationException](externalFolders.scanNow(externalFolder.persistedId)).msg
    List(theirs, paused).map(refusal) shouldBe List.fill(2)(E.EXTERNAL_FOLDER_PAUSED)
    intercept[NotFoundException](externalFolders.scanNow(removed.persistedId))
    List(theirs, paused, removed).flatMap(memory) shouldBe empty

    val first = testContext.repository
    switchContextRepo(addLibrary())
    intercept[NotFoundException](externalFolders.scanNow(theirs.persistedId))
    scan(theirs) shouldBe ScanResult.Blocked(ExternalFolderService.REMOVED)
    switchContextRepo(first)

    externalFolders.resume(theirs.persistedId)
    Await.result(externalFolders.scanNow(theirs.persistedId), 60.seconds) shouldBe ScanResult.Scanned(0)
    memory(theirs) shouldBe Map("a.png" -> (State.Seen, 0))
    stored(theirs).accountId shouldBe admin.persistedId
  }

  test("With Import off an External folder and its assets stay as they are, and scans catch up once it is on") {

    /**
     * Setup:
     *
     * An External folder with six images, one of which is deleted and missed by one scan. Two more images arrive, and the next
     * scan runs through a pipeline that turns the Library's Import off as the scan offers the first. Then another image is
     * deleted, one is rewritten with another picture, and 31 days pass, in which the External folder is scanned as often as it
     * takes to remove an asset.
     *
     * Assertions:
     *
     * The first new image is imported, as it was taken before, and the second is not. That scan removes nothing either, and no
     * later one reads, remembers, removes or refreshes anything. The status is Paused, and Scan now is refused. Turned on again,
     * the first scan still removes nothing, as a file counts as gone only once two have missed it. Then the second image is
     * imported, the rewritten one is refreshed, and the two whose files are gone are Recoverable assets.
     *
     * Edge cases:
     *
     * An External folder of another Library is scanned meanwhile.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 6))
    val (first, second, rewritten) = (assetAt(archive, "1.png"), assetAt(archive, "2.png"), assetAt(archive, "3.png"))
    Files.delete(dir.resolve("1.png"))
    val (new1, new2) = (image(dir, "7.png", size = 51), image(dir, "8.png", size = 52))
    scanAndSettle(archive)
    val repository = testContext.repository
    withPipeline(pipelineThat(asAdmin(repository)(turnImport(isOn = false)))) {
      turningOff => scan(archive, turningOff) shouldBe ScanResult.Scanned(1)
    }
    settle(archive)
    (assetOf(new1).isDefined, assetOf(new2).isDefined) shouldBe (true, false)

    Files.delete(dir.resolve("2.png"))
    image(dir, "3.png", size = 61)
    val (assetsBefore, memoryBefore) = (allAssets, memory(archive))
    for (_ <- 1 to 3) {
      scanAndSettle(archive) shouldBe ScanResult.Blocked(Const.ScannedDirectory.IMPORT_OFF)
      letDaysPass(31)
    }
    externalFolders.scanAll()
    settle(archive)
    (allAssets, memory(archive)) shouldBe (assetsBefore, memoryBefore)
    recoverable shouldBe empty
    statusOf(archive) shouldBe ExternalFolderStatus.Paused
    intercept[FeatureOffException](externalFolders.scanNow(archive.persistedId))

    switchContextRepo(addLibrary())
    val elsewhere = external(directory("elsewhere"), name = "Elsewhere")
    scan(elsewhere) shouldBe ScanResult.Scanned(0)
    switchContextRepo(repository)

    turnImport(isOn = true)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    scanAndSettle(archive)
    recoverable shouldBe empty
    scanTwice(archive)
    recoverable shouldBe Set(first, second).map(_.persistedId)
    assetOf(new2) should not be empty
    eventually(assets.getById(rewritten.persistedId).checksum shouldBe Sha256.hex(dir.resolve("3.png")))
  }

  test("A scan discards findings from the old directory if the folder's path changes") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image it has not seen, and a second, empty directory. An edit moving it to the
     * second directory holds its transaction open while a scan, which read the first, reaches its memory write and waits; then
     * the edit commits.
     *
     * Assertions:
     *
     * The scan ends as blocked by the change of path and remembers nothing.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    image(dir, "old.png")
    val moved = directory("moved")
    val archive = external(dir)
    val holding = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val holderPid = new java.util.concurrent.atomic.AtomicReference[AnyRef]()

    val (holder, failure) = onAnotherThread {
      testApp.txManager.withTransaction {
        externalFolders.update(archive.persistedId, ExternalFolderSpec("Archive", moved.toString)): Unit
        holderPid.set(backendPid())
        holding.countDown()
        holdUntil(release)
      }
    }
    try {
      holding.await(30, TimeUnit.SECONDS) shouldBe true
      val scanning = externalFolders.scan(archive.persistedId)
      eventually(backendsWaitingOn(holderPid.get) shouldBe 1)
      release.countDown()
      Await.result(scanning, 60.seconds) shouldBe ScanResult.Blocked(ExternalFolderService.PATH_CHANGED)
    } finally {
      release.countDown()
      holder.join(THREAD_WAIT_SECONDS * 1000L)
      failure.get.foreach(throw _)
    }

    memory(archive) shouldBe empty
    (stored(archive).path, stored(archive).lastScanAt) shouldBe (moved.toString, None)
  }

  test("A scan discards its findings if the External folder is removed") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image it has not seen, beside a Watch folder. As a scan of it checks its path
     * against the Watch folder's, the External folder is removed.
     *
     * Assertions:
     *
     * The scan is blocked, as the External folder was removed, and no file is remembered.
     */
    val watched = directory("watched")
    testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", watched.toString)): Unit
    val dir = directory()
    image(dir, "a.png")
    val archive = external(dir)

    val repository = testContext.repository
    val meanwhile = askedFirst(watched)(asAdmin(repository)(externalFolders.remove(archive.persistedId)): Unit)
    val service = new ExternalFolderService(testApp) { override protected def realPaths: RealPaths = meanwhile }
    scan(archive, service = service) shouldBe ScanResult.Blocked(ExternalFolderService.REMOVED)
    memory(archive) shouldBe empty
  }

  /** Locks the row of what the External folder remembers of the file at the path, for a holder of `workWhileHolding` */
  private def lockedFile(externalFolder: ExternalFolder, relPath: String): Unit =
    query(
      "SELECT id FROM external_file WHERE external_folder_id = ? AND rel_path = ? FOR UPDATE",
      externalFolder.persistedId,
      relPath) should have size 1

  test("A scan that finds rewritten or returned originals can commit concurrently with External folder removal") {

    /**
     * Setup:
     *
     * On PostgreSQL, two External folders, each with four images that are assets. In the first one image is rewritten. The second
     * remembers its files as on a volume mounted at "usb" (`noteVolume`), and one image, which its last scan found gone, is back,
     * on the volume the walk finds. For each, a third transaction holds what the External folder remembers of that image while a
     * scan waits to write it; then the External folder is removed, which locks its assets and waits for its row; then the image's
     * row is let go (`workWhileHolding`).
     *
     * Assertions:
     *
     * Both commit: the scan ends, and the removal removes the four assets and the External folder.
     *
     * Edge cases:
     *
     * The scan writes what it remembers of each file once, so it share-locks no asset that the removal holds (**Lock order**).
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    def removedWhileHeld(archive: ExternalFolder, relPath: String): Unit = {
      val (_, failures) = workWhileHolding(lockedFile(archive, relPath))(externalFolders.scan(archive.persistedId))(
        () => externalFolders.remove(archive.persistedId) shouldBe 4)
      failures shouldBe List(None)
      externalFolders.all().map(_.id) should not contain archive.id
    }

    val rewritten = directory()
    val first = withImages(rewritten, numbered(1 to 4))
    image(rewritten, "2.png", size = 77)
    removedWhileHeld(first, "2.png")

    val back = directory()
    val second = withImages(back, numbered(1 to 4, in = "usb/"))
    val away = directory("away").resolve("2.png")
    Files.move(back.resolve("usb/2.png"), away)
    scanAndSettle(second)
    testContext.externalMemory(second).find(_.relPath == "usb/2.png").flatMap(_.goneAt) should not be empty
    testContext.noteVolume(second, "usb")
    Files.move(away, back.resolve("usb/2.png"))
    removedWhileHeld(second, "usb/2.png")
  }

  test("A scan that finds a returned directory or observes a file can commit concurrently with deactivating its owner") {

    /**
     * Setup:
     *
     * On PostgreSQL, two Admins of their own, each with an External folder of four images that are assets, one of them rewritten
     * since. The last scan of the first found its directory missing, and it is back. In the second, another image is now an empty
     * file, which the next scan notes. For each, a third transaction holds what the External folder remembers of the rewritten
     * image while a scan waits to write it; then the suite's Admin deactivates the owner, which waits for the External folder's
     * row; then the image's row is let go (`workWhileHolding`).
     *
     * Assertions:
     *
     * Both commit: the owner is deactivated, and the External folder is paused with the deactivation's reason.
     *
     * Edge cases:
     *
     * The scan writes the External folder's row once, with its status reason and its note, so it share-locks no account that the
     * deactivation holds (**Lock order**).
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    def deactivatedWhileHeld(owner: User, archive: ExternalFolder): Unit = {
      val (_, failures) = workWhileHolding(lockedFile(archive, "2.png"))(externalFolders.scan(archive.persistedId))(
        () => testApp.service.user.deactivate(admin.persistedId, owner.persistedId))
      failures shouldBe List(None)
      (stored(archive).isPaused, stored(archive).statusReason) shouldBe (true, Some(C.OWNER_DEACTIVATED))
      testApp.service.user.getById(owner.persistedId).isActive shouldBe false
    }
    def ownedBy(owner: User, dir: Path): ExternalFolder =
      RequestContext.account.withValue(Some(owner))(withImages(dir, numbered(1 to 4)))

    val (missing, noted) = (testContext.persistAdmin(), testContext.persistAdmin())
    val dir = directory()
    val first = ownedBy(missing, dir)
    val away = tempRoot.resolve(s"away-${java.util.UUID.randomUUID}")
    Files.move(dir, away)
    scan(first) shouldBe a[ScanResult.Blocked]
    stored(first).statusReason should not be empty
    Files.move(away, dir)
    image(dir, "2.png", size = 77)
    deactivatedWhileHeld(missing, first)

    val other = directory()
    val second = ownedBy(noted, other)
    Files.write(other.resolve("3.png"), Array.emptyByteArray)
    image(other, "2.png", size = 77)
    deactivatedWhileHeld(noted, second)
  }

  test("A scan of an unavailable old path leaves the new path's status alone") {

    /**
     * Setup:
     *
     * An External folder whose path is a symbolic link that now leads to a Watch folder's directory. As a scan checks that path,
     * an Admin edits it to another directory.
     *
     * Assertions:
     *
     * The scan is blocked for the overlap of the path it read, and the External folder, on the new one, is available, with no
     * status reason.
     */
    val watched = directory("watched")
    testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", watched.toString)): Unit
    val link = symbolicLink(directory("links").resolve("link"), directory())
    val archive = external(link)
    Files.delete(link)
    symbolicLink(link, watched)
    val moved = directory("moved")
    val repository = testContext.repository

    val meanwhile = askedFirst(watched) {
      asAdmin(repository) {
        externalFolders.update(archive.persistedId, ExternalFolderSpec("Archive", moved.toString)): Unit
      }
    }
    val service = new ExternalFolderService(testApp) { override protected def realPaths: RealPaths = meanwhile }
    scan(archive, service = service) shouldBe ScanResult.Blocked(C.PATH_OVERLAPS_WATCH_FOLDER)

    (stored(archive).path, stored(archive).statusReason) shouldBe (moved.toString, None)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
  }

  test("A Scan now reports its walk as a Background task, and a round's scan reports none") {

    /**
     * Setup:
     *
     * An External folder named "Slides" on a directory with three images, one of them in a subdirectory, and a listener that
     * collects the reports of the Library's scanning tasks.
     *
     * Assertions:
     *
     * A scan of every External folder, as a round runs, reports nothing. Then a Scan now reports one External folder task,
     * labelled with the External folder's name: it starts with nothing done, never has a total, and ends as finished with the
     * three files counted.
     *
     * Edge cases:
     *
     * A Scan now that finds the directory gone reports no task.
     */
    val dir = directory()
    for (relPath <- List("a.png", "b.png", "trip/c.png")) image(dir, relPath)
    val archive = external(dir, name = "Slides")
    val reports = reportsOf(TaskPhase.Scanning)

    def scanNow(): ScanResult = Await.result(externalFolders.scanNow(archive.persistedId), 60.seconds)

    externalFolders.scanAll()
    settle(archive)
    reports() shouldBe empty

    scanNow() shouldBe a[ScanResult.Scanned]
    val ofScan = reports()
    ofScan.map(_.id).distinct should have size 1
    ofScan.map(report => (report.taskClass, report.label, report.total)).distinct shouldBe
      List((TaskClass.ExternalFolder, Some("Slides"), None))
    (ofScan.head.done, ofScan.head.state) shouldBe (0, TaskState.Running)
    (ofScan.last.done, ofScan.last.state) shouldBe (3, TaskState.Finished)

    Files.move(dir, tempRoot.resolve(s"away-${java.util.UUID.randomUUID}"))
    scanNow() shouldBe ScanResult.Blocked(C.PATH_MISSING)
    reports() shouldBe ofScan
  }

  test("A Scan now that waits for a running scan to end still reports its walk") {

    /**
     * Setup:
     *
     * An External folder on a directory with two images, which a first scan found. The next scan, as a round runs it, goes
     * through a pipeline that asks for a Scan now at its first offer.
     *
     * Assertions:
     *
     * The Scan now does not start beside the running scan, which reports nothing. Once that scan has ended, the one that waited
     * runs and reports one External folder task, which ends as finished with both files counted.
     */
    val dir = directory()
    List("a.png", "b.png").foreach(image(dir, _))
    val archive = external(dir)
    scanAndSettle(archive)
    val reports = reportsOf(TaskPhase.Scanning)
    val repository = testContext.repository
    var atFirstOffer: Option[(ScanResult, List[Report])] = None
    val asking = pipelineThat(asAdmin(repository) {
      atFirstOffer = Some((Await.result(externalFolders.scanNow(archive.persistedId), 10.seconds), reports()))
    })

    withPipeline(asking)(scan(archive, _)) shouldBe ScanResult.Scanned(2)
    atFirstOffer shouldBe Some((ScanResult.NotStarted, Nil))

    eventually {
      reports().lastOption.map(report => (report.taskClass, report.done, report.state)) shouldBe
        Some((TaskClass.ExternalFolder, 2, TaskState.Finished))
    }
    reports().map(_.id).distinct should have size 1
    settle(archive)
  }

  test("Startup scans External folders in every Library, and each round schedules the next using the current Setting") {

    /**
     * Setup:
     *
     * Two Libraries, each with an External folder on a directory of its own with one image, and a third folder that is paused.
     * The scans are started as a server's start does, with a schedule of the test's own that records each round and its delay and
     * runs none, so the test runs a round when it chooses.
     *
     * Assertions:
     *
     * Starting scans the two at once and not the paused one. One round is scheduled, 10 minutes on, the Setting's default.
     * Running it once the files have rested imports each image into its own Library, and schedules the next.
     *
     * Edge cases:
     *
     * The Setting is read as each round is scheduled: saved as 90 while a round waits, the one that round schedules is 90 minutes
     * on.
     */
    val firstLibrary = testContext.repository
    val firstFile = image(directory("first"), "a.png")
    val first = external(firstFile.getParent)
    val paused = external(directory("paused"), name = "Paused")
    externalFolders.pause(paused.persistedId)
    val secondLibrary = addLibrary()
    val secondFile = image(directory("second"), "b.png")
    val second = asAdmin(secondLibrary)(external(secondFile.getParent))
    switchContextRepo(firstLibrary)
    val rounds = scala.collection.mutable.ListBuffer[(FiniteDuration, () => Unit)]()
    def schedule(delay: FiniteDuration, round: () => Unit): Cancellable = {
      rounds += ((delay, round))
      Cancellable.alreadyCancelled
    }
    def settleBoth(): Unit = {
      List(first, second).foreach(settle)
      testContext.letExternalFilesRest()
    }

    externalFolders.start(schedule)
    settleBoth()
    memory(first) shouldBe Map("a.png" -> (State.Seen, 0))
    asAdmin(secondLibrary)(memory(second)) shouldBe Map("b.png" -> (State.Seen, 0))
    stored(paused).lastScanAt shouldBe None
    rounds.map(_._1).toList shouldBe List(10.minutes)

    rounds.head._2()
    eventually {
      memory(first) shouldBe Map("a.png" -> (State.Indexed, 0))
      asAdmin(secondLibrary)(memory(second)) shouldBe Map("b.png" -> (State.Indexed, 0))
    }
    settleBoth()
    (assetOf(secondFile), asAdmin(secondLibrary)(assetOf(firstFile))) shouldBe (None, None)

    withSetting(Settings.EXTERNAL_FOLDER_SCAN_INTERVAL, "90") {
      rounds(1)._2()
      settleBoth()
    }
    rounds.map(_._1).toList shouldBe List(10.minutes, 10.minutes, 90.minutes)
  }

  test("Scans leave the directory untouched regardless of what they find") {

    /**
     * Setup:
     *
     * An External folder on a directory with every kind of entry a scan meets: images, some in directories whose names map to one
     * folder, a copy, a text file, noise named as a JPEG, the first bytes of a PNG, an empty file, files and a directory under
     * names that imports ignore, and symbolic links to a file, to a directory and to nothing.
     *
     * Assertions:
     *
     * After each of four scans, of which the second reads the files and the third retries one that failed, every file and
     * directory has the name, size, modified time and bytes it had.
     *
     * Edge cases:
     *
     * The same holds once an asset has an Edit, and when an External folder that has forgotten the files reads them again.
     */
    val dir = directory()
    val outside = directory("outside")
    val beach = image(dir, "beach.png")
    image(dir, "ABC/one.png", size = 41)
    image(dir, "ＡＢＣ/two.png", size = 42)
    Files.copy(beach, dir.resolve("ABC/beach.png"))
    image(dir, s"${"d" * (Api.Constraints.MAX_FOLDER_NAME_LENGTH + 2)}/long.png", size = 43)
    textFile(dir, "notes.txt")
    written(dir, "noise.jpg", Array.tabulate(400)(n => (n * 37 % 251 + 1).toByte))
    written(dir, "torn.png", IntegrationTestUtil.generateRandomImagBytesBgr(60).take(64))
    written(dir, "empty.png", Array.emptyByteArray)
    image(dir, ".hidden.png")
    image(dir, "@eaDir/thumb.png")
    image(outside, "target.png")
    for ((name, target) <- List("file.png" -> "target.png", "Linked" -> "", "dangling.png" -> "nothing.png"))
      symbolicLink(dir.resolve(name), outside.resolve(target))
    val before = aged(dir)
    val beforeOutside = contentsOf(outside)
    val archive = external(dir)

    for (offered <- List(0, 8, 1, 1)) {
      scanAndSettle(archive) shouldBe ScanResult.Scanned(offered)
      contentsOf(dir) shouldBe before
    }
    memory(archive).values.groupMapReduce(_._1)(_ => 1)(_ + _) shouldBe
      Map(State.Indexed -> 3, State.Duplicate -> 1, State.Final -> 3, State.Parked -> 1)

    val photo = allAssets.find(_.fileName == "one.png").get
    testApp.service.assetEdit.save(photo.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), admin): Unit
    testApp.service.editRender.render(photo.persistedId): Unit
    testApp.txManager.withTransaction(update("DELETE FROM external_file WHERE external_folder_id = ?", archive.persistedId))
    scanTwice(archive) shouldBe ScanResult.Scanned(8)
    contentsOf(dir) shouldBe before
    contentsOf(outside) shouldBe beforeOutside
  }
}
