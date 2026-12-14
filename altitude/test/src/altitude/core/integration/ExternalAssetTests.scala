package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestVideos
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.SQLException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.apache.commons.io.FileUtils
import org.apache.pekko.stream.scaladsl.Source
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FileChangedException
import altitude.core.IllegalOperationException
import altitude.core.ImageException
import altitude.core.NotFoundException
import altitude.core.QueueRefusedException
import altitude.core.RequestContext
import altitude.core.UnsupportedMediaTypeException
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.AssetEdit
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.Folder
import altitude.core.models.Import
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.Permissions
import altitude.core.models.Stats
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolderSpec
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalid
import altitude.core.service.EditRenderService.Outcome
import altitude.core.service.ExternalFolderService
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.RealPaths
import altitude.core.service.scan.ScanResult
import altitude.core.util.Query
import altitude.core.util.Sha256
import altitude.core.util.Util

/**
 * External assets: the import of an External folder's files where they are, the original each asset then has, and that nothing
 * the app does to either writes to the directory. The files are imported by scans, but where a test comes between what a scan
 * offers and what the pipeline makes of it: there `TestContext.offeredExternal` offers them.
 */
@DoNotDiscover class ExternalAssetTests(override val testApp: Altitude) extends IntegrationTestCore with ServerDirectories {

  private def assets = testApp.service.asset
  private def imports = testApp.service.imports
  private def library = testApp.service.library
  private def folders = testApp.service.folder
  private def edits = testApp.service.assetEdit
  private val E = Const.Msg.Err
  private val brighter = EditRecipe.Identity.copy(exposure = 1)

  /** An External folder of the context repository on the directory, added by the context account */
  private def external(dir: Path, name: String = "Archive"): ExternalFolder =
    testApp.service.externalFolder.add(ExternalFolderSpec(name, dir.toString))

  /** One scan of the External folder, waited for until every file it offered has settled, then the rest of those not read yet */
  private def scan(externalFolder: ExternalFolder): ScanResult = {
    val result = Await.result(testApp.service.externalFolder.scan(externalFolder.persistedId), 60.seconds)
    Eventually.eventually(Eventually.timeout(Span(60, Seconds))) {
      testContext.isExternalFolderWorking(externalFolder.persistedId) shouldBe false
    }
    testContext.letExternalFilesRest()
    result
  }

  /** The External asset the file becomes by two scans, the second of which reads every file there is to read */
  private def imported(externalFolder: ExternalFolder, relPath: String): Asset = {
    scan(externalFolder)
    scan(externalFolder)
    testContext.externalMemory(externalFolder).find(_.relPath == relPath).flatMap(_.assetId).map(assets.getById).getOrElse {
      fail(s"$relPath was not imported: ${memoryOf(externalFolder)}")
    }
  }

  private def causeOf(result: TAssetOrInvalid): Throwable =
    result.fold(asset => fail(s"$asset was imported"), _.cause.get)

  private def placeOf(asset: Asset): List[String] = folders.getPath(asset.folderId).map(_.name)

  private def memoryOf(externalFolder: ExternalFolder): Map[String, (ExternalFileState, Option[String])] =
    testContext.externalMemory(externalFolder).map(file => file.relPath -> (file.state, file.assetId)).toMap

  /** The files of the Import, by path: outcome, reason and asset */
  private def recorded(anImport: Import): Map[String, (ImportOutcome, Option[String], Option[String])] =
    testContext.importFiles(anImport.persistedId).map(file => file.relPath -> (file.outcome, file.reason, file.assetId)).toMap

  /** The names of the repository's folders, live or recycled, the root left out */
  private def folderNames: Set[String] =
    folders.getAll.filterNot(folder => folders.isRootFolder(folder.persistedId)).map(_.name).toSet

  private def allAssets: List[Asset] = assets.queryAll(new Query()).records

  test("A file of an External folder becomes an asset where it is, in a folder named as its directory is") {

    /**
     * Setup:
     *
     * An External folder "Archive" that one Admin added, on a directory with an image at its top, one in Trips/Lisbon, and two in
     * directories whose names have one Name key. Another Admin's context offers the four files to the import pipeline.
     *
     * Assertions:
     *
     * Each becomes an asset of the Admin who added Archive, with the content, size and name of the file and its Preview. It is
     * sorted on arrival, out of Triage and in no Sequence, in the folder of Archive its directory is mirrored by, which is
     * Archive itself for the one at the top. Asset and folder both say which External folder they are of. The Library's store
     * holds no original of it: the asset's original is the file.
     *
     * The External folder remembers each file as an asset's original, with its asset and its checksum. The Import is one of the
     * External folder: it has its name, goes into it, is its owner's, and counts four files imported, each with its asset. The
     * stats count four sorted assets with their bytes, and a repair of them changes nothing.
     *
     * Edge cases:
     *
     * The two directories whose names have one Name key are one folder.
     */
    val owner = testContext.persistAdmin()
    val dir = directory()
    val paths = List("beach.png", "Trips/Lisbon/tram.png", "ABC/one.png", "ＡＢＣ/two.png")
    paths.zipWithIndex.foreach((relPath, n) => image(dir, relPath, size = 40 + n))
    val before = aged(dir)
    val archive = RequestContext.account.withValue(Some(owner))(external(dir))
    val statsBefore = storedStats

    val (opened, elements) = testContext.offeredExternal(archive, paths*)
    val results = testContext.runImport(elements).map(_.fold(identity, drop => fail("A file was dropped", drop.cause.get)))

    for ((relPath, asset) <- paths.zip(results)) withClue(s"$relPath: ") {
      val file = dir.resolve(relPath)
      val stored = assets.getById(asset.persistedId)
      (stored.ownerUserId, stored.originalOwner.id) shouldBe (owner.persistedId, owner.persistedId)
      (stored.fileName, stored.checksum, stored.sizeBytes) shouldBe
        (file.getFileName.toString, Sha256.hex(file), Files.size(file))
      (stored.isPipelineProcessed, stored.isTriaged, stored.sequenceId) shouldBe (true, false, None)
      stored.externalFolderId shouldBe archive.id
      (asset.folderId, asset.externalFolderId, asset.isTriaged) shouldBe (stored.folderId, archive.id, false)
      folders.getPath(stored.folderId).map(_.externalFolderId).distinct shouldBe List(archive.id)

      Files.exists(testApp.service.fileStore.assetFile(asset.persistedId)) shouldBe false
      assets.originalOf(stored) shouldBe Some(file)
      assets.getPreview(asset.persistedId).data should not be empty
    }
    results.map(placeOf) shouldBe
      List(List("Archive"), List("Archive", "Trips", "Lisbon"), List("Archive", "ABC"), List("Archive", "ABC"))
    results.head.folderId shouldBe archive.folderId

    testContext.externalMemory(archive).map(file => (file.relPath, file.state, file.assetId, file.checksum)).toSet shouldBe
      paths
        .zip(results)
        .map((relPath, asset) => (relPath, ExternalFileState.Indexed, asset.id, Some(Sha256.hex(dir.resolve(relPath)))))
        .toSet

    val scanned = imports.getById(opened.persistedId)
    (scanned.source, scanned.name, scanned.externalFolderId) shouldBe (ImportSource.ExternalFolder, Some("Archive"), archive.id)
    (scanned.destFolderId, scanned.accountId) shouldBe (Some(archive.folderId), owner.id)
    (scanned.imported, scanned.pending, scanned.closedAt.isDefined) shouldBe (4, 0, true)
    recorded(opened) shouldBe paths.zip(results).map((path, asset) => path -> (ImportOutcome.Imported, None, asset.id)).toMap

    val statsAfter = storedStats
    statsAfter(Stats.SORTED_ASSETS) - statsBefore(Stats.SORTED_ASSETS) shouldBe 4
    statsAfter(Stats.SORTED_BYTES) - statsBefore(Stats.SORTED_BYTES) shouldBe results.map(_.sizeBytes).sum
    statsAfter(Stats.TRIAGE_ASSETS) shouldBe statsBefore(Stats.TRIAGE_ASSETS)
    testApp.service.stats.reconcile()
    storedStats shouldBe statsAfter

    contentsOf(dir) shouldBe before
  }

  test("No import writes to an External folder's directory: one that succeeds, fails, is a duplicate or is of no kind it takes") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image, a second copy of it, noise in a file named as a JPEG, the first bytes of a
     * PNG, an image and a video. The memory of the second image is forgotten as it is offered, so its import fails at its
     * completion, after its asset, Preview and Faces are stored. Another image is offered to an import queue that is closed.
     *
     * Assertions:
     *
     * The first image and the video are imported, and of the others one is already in the Library, one is unsupported and two
     * fail, each in its Import file with its reason. Nothing of the four is left: no asset, no stored file, no Preview. The queue
     * refuses the last, and nothing of it is left either. Every file of the directory and every directory in it has the name,
     * size, modified time and bytes it had, and no file was staged.
     *
     * Edge cases:
     *
     * The noise is unsupported and not an image that cannot be decoded: a file's type is told by its content and not by its name,
     * so the video has the type an upload of it has.
     */
    val dir = directory()
    val beach = image(dir, "beach.png")
    Files.copy(beach, Files.createDirectories(dir.resolve("again")).resolve("beach.png"))
    written(dir, "noise.jpg", Array.tabulate(400)(n => (n * 37 % 251 + 1).toByte))
    written(dir, "torn.png", IntegrationTestUtil.generateRandomImagBytesBgr(60).take(64))
    image(dir, "late.png", size = 90)
    image(dir, "refused.png", size = 70)
    Files.move(TestVideos.clip(Seq(TestVideos.person("affleck.jpg", seconds = 1))), dir.resolve("clip.mp4"))
    val before = aged(dir)
    val archive = external(dir)

    val paths = List("beach.png", "again/beach.png", "noise.jpg", "torn.png", "late.png", "clip.mp4")
    val (opened, elements) = testContext.offeredExternal(archive, paths*)
    testApp.txManager.withTransaction {
      update("DELETE FROM external_file WHERE external_folder_id = ? AND rel_path = ?", archive.persistedId, "late.png")
    }
    val results = paths.zip(testContext.runImport(elements)).toMap

    causeOf(results("again/beach.png")) shouldBe a[DuplicateException]
    causeOf(results("noise.jpg")) shouldBe a[UnsupportedMediaTypeException]
    causeOf(results("torn.png")) shouldBe an[ImageException]
    causeOf(results("late.png")) shouldBe a[FileChangedException]
    val List(photo, clip) = List("beach.png", "clip.mp4").map(path => results(path).left.toOption.get): @unchecked
    recorded(opened) shouldBe Map(
      "beach.png" -> (ImportOutcome.Imported, None, photo.id),
      "again/beach.png" -> (ImportOutcome.Duplicate, Some("Archive"), photo.id),
      "noise.jpg" -> (ImportOutcome.Unsupported, Some("Unsupported media type"), None),
      "torn.png" -> (ImportOutcome.Failed, Some("Cannot decode image"), None),
      "late.png" -> (ImportOutcome.Failed, Some(FileChangedException().getMessage), None),
      "clip.mp4" -> (ImportOutcome.Imported, None, clip.id)
    )

    val closed = ImportPipelineService(testApp)
    closed.shutdown()
    val (_, List(refused)) = testContext.offeredExternal(archive, "refused.png"): @unchecked
    intercept[QueueRefusedException](Await.result(closed.addToQueue(refused), 30.seconds))

    val uploaded = testApp.service.staging.stageCopy(dir.resolve("clip.mp4"))
    clip.assetType shouldBe library.fileToAsset("clip.mp4", uploaded).asset.assetType
    testApp.service.staging.discard(uploaded)
    allAssets.flatMap(_.id).toSet shouldBe Set(photo.persistedId, clip.persistedId)
    folderNames shouldBe Set("Archive")
    val late = results("late.png").toOption.get.payload
    intercept[NotFoundException](assets.getPreview(late.persistedId))
    val staging = testApp.service.staging.dir
    if (Files.exists(staging)) Using.resource(Files.list(staging))(_.iterator.asScala.toList) shouldBe empty
    contentsOf(dir) shouldBe before
  }

  test("An External folder's files are imported from a directory the server cannot write to") {

    /**
     * Setup:
     *
     * An External folder on a directory with an image in a subdirectory, none of which the server may write to.
     *
     * Assertions:
     *
     * The image is imported, and its original read, as from any directory: nothing on the way asks to write.
     */
    val dir = directory()
    image(dir, "Trips/tram.png")
    val paths = List("", "Trips", "Trips/tram.png").map(dir.resolve)

    assume(posixPermissions)
    try {
      paths.reverse.foreach {
        path =>
          val mode = if (Files.isDirectory(path)) "r-xr-xr-x" else "r--r--r--"
          Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode))
      }
      // Root writes whatever the permissions say
      assume(!Files.isWritable(dir))

      val tram = imported(external(dir), "Trips/tram.png")

      assets.originalOf(tram) shouldBe Some(dir.resolve("Trips/tram.png"))
      placeOf(tram) shouldBe List("Archive", "Trips")
    } finally paths.foreach(Files.setPosixFilePermissions(_, PosixFilePermissions.fromString("rwxr-xr-x")))
  }

  test("What runs on an External asset after its import reads its original and leaves it as it was") {

    /**
     * Setup:
     *
     * An External asset of a person's photo, and an unrelated file beside it in the directory.
     *
     * Assertions:
     *
     * Its Edit is saved, its edited images are rendered from the file and stored in the Library's store, and auto-straighten
     * reads the file. The asset is then removed, as one is whose file is gone, and purged: its row, its Preview and its edited
     * images are gone, and so is what the External folder remembers of the file. The directory is as it was all along, the photo
     * in it.
     */
    val dir = directory()
    Files.copy(IntegrationTestUtil.getImportAsset("people/affleck.jpg").path, dir.resolve("me.jpg"))
    textFile(dir, "readme.txt")
    val before = aged(dir)
    val archive = external(dir)
    val photo = imported(archive, "me.jpg")
    val store = testApp.service.fileStore
    val kinds = List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)

    edits.save(photo.persistedId, 0, brighter, admin).width should not be empty
    testApp.service.editRender.render(photo.persistedId) should matchPattern { case _: Outcome.Rendered => }
    kinds.foreach(kind => Files.exists(store.editedImagePath(photo.persistedId, kind)) shouldBe true)
    edits.autoStraighten(photo.persistedId, EditRecipe.Identity): Unit
    contentsOf(dir) shouldBe before

    // The one road of an External asset to the purge: a user's recycle leaves it
    library.recycleAssets(Set(photo.persistedId)).recycled shouldBe empty
    library.removeExternalAssets(archive.persistedId)(Set(photo.persistedId))(()) shouldBe 1
    Eventually.eventually(Eventually.timeout(Span(60, Seconds))) {
      intercept[NotFoundException](assets.getById(photo.persistedId))
    }

    intercept[NotFoundException](assets.getPreview(photo.persistedId))
    kinds.foreach(kind => Files.exists(store.editedImagePath(photo.persistedId, kind)) shouldBe false)
    memoryOf(archive) shouldBe Map("readme.txt" -> (ExternalFileState.Final, None))
    contentsOf(dir) shouldBe before
  }

  test("One asset holds a content, whether the Library keeps its original or an External folder does") {

    /**
     * Setup:
     *
     * An asset uploaded into the folder "Trips", and an External folder "Archive" whose directory has a copy of the uploaded file
     * and, in "2026", an image of its own, which is imported.
     *
     * Assertions:
     *
     * The copy in the directory is a duplicate of the uploaded asset, with Trips as the reason, and the External folder remembers
     * it as one. An upload of the image's content is refused as a duplicate of the External asset, with Archive/2026 as the
     * reason. Each content has the one asset it had.
     *
     * Edge cases:
     *
     * Once the uploaded asset is in the Trash, its content is free: the copy in the directory is imported.
     */
    val bytes = IntegrationTestUtil.generateRandomImagBytesBgr(50)
    val trips = folders.add("Trips")
    def upload(bytes: Array[Byte], folder: Folder): (ImportOutcome, Option[String], Option[String]) = {
      val opened = imports.openUpload(destFolderId = folder.id)
      val staged = testApp.service.staging.stage(bytes)
      val file = imports.addFile(opened.persistedId, "upload.png", sizeBytes = bytes.length)
      val origin = ImportOrigin(file.persistedId)
      val element = library.fileToAsset("upload.png", staged).copy(origin = Some(origin))
      testContext.runImport(List((element, PipelineContext(testContext.repository, Some(admin), Permissions.all)))): Unit
      recorded(opened)("upload.png")
    }
    upload(bytes, trips)._1 shouldBe ImportOutcome.Imported
    val kept = assets.getByChecksum(Sha256.hex(bytes)).get
    val dir = directory()
    written(dir, "copy.png", bytes)
    val own = image(dir, "2026/own.png")
    val archive = external(dir)
    val shown = imported(archive, "2026/own.png")

    val (opened, elements) = testContext.offeredExternal(archive, "copy.png")
    causeOf(testContext.runImport(elements).head) shouldBe a[DuplicateException]
    recorded(opened) shouldBe Map("copy.png" -> (ImportOutcome.Duplicate, Some("Trips"), kept.id))
    memoryOf(archive)("copy.png") shouldBe (ExternalFileState.Duplicate, None)

    upload(Files.readAllBytes(own), trips) shouldBe (ImportOutcome.Duplicate, Some("Archive/2026"), shown.id)
    allAssets.flatMap(_.id).toSet shouldBe Set(kept.persistedId, shown.persistedId)

    library.recycleAssets(Set(kept.persistedId)): Unit
    val copied = imported(archive, "copy.png")
    (copied.checksum, copied.externalFolderId) shouldBe (kept.checksum, archive.id)
    (assets.getById(kept.persistedId).isRecycled, assets.getById(kept.persistedId).externalFolderId) shouldBe (true, None)
  }

  test("A file that changes or goes while it is imported fails, and nothing of it is kept") {

    /**
     * Setup:
     *
     * An External folder with three images in "2026", each described and then, before the pipeline has read it: rewritten with
     * other bytes of the same length; rewritten longer, with its modified time set back to what it was; and deleted.
     *
     * Assertions:
     *
     * Each fails for that and for nothing else, with the reason in its Import file. No asset, folder or Preview is left, and the
     * External folder remembers each as not read. The files are as the rewrites left them.
     *
     * Edge cases:
     *
     * Offered again as it is now, the first is imported with the checksum of its new bytes.
     */
    val dir = directory()
    val List(same, longer, gone) = List("same", "longer", "gone").map(name => image(dir, s"2026/$name.png")): @unchecked
    aged(dir)
    val archive = external(dir)
    val paths = List("2026/same.png", "2026/longer.png", "2026/gone.png")
    val (opened, elements) = testContext.offeredExternal(archive, paths*)

    val rewritten = Files.readAllBytes(same)
    rewritten(rewritten.length - 1) = (rewritten.last + 1).toByte
    Files.write(same, rewritten)
    val stamp = Files.getLastModifiedTime(longer)
    Files.write(longer, IntegrationTestUtil.generateRandomImagBytesBgr(90))
    Files.setLastModifiedTime(longer, stamp)
    Files.delete(gone)
    val before = contentsOf(dir)

    testContext.runImport(elements).map(causeOf).foreach(_ shouldBe a[FileChangedException])

    val failed = (ImportOutcome.Failed, Some("The file changed or was removed while it was read"), None)
    recorded(opened) shouldBe paths.map(_ -> failed).toMap
    imports.getById(opened.persistedId).failed shouldBe 3
    allAssets shouldBe empty
    folderNames shouldBe Set("Archive")
    memoryOf(archive) shouldBe paths.map(_ -> (ExternalFileState.Seen, None)).toMap
    contentsOf(dir) shouldBe before

    imported(archive, "2026/same.png").checksum shouldBe Sha256.hex(same)
  }

  test("A file is linked to its asset only while the External folder remembers it as it was read") {

    /**
     * Setup:
     *
     * An External folder with four images offered to the pipeline. Meanwhile a scan has found the first of another size and the
     * second modified at another time, the third is forgotten, and the fourth is the original of another asset. The files
     * themselves did not change.
     *
     * Assertions:
     *
     * Each fails as one that changed, so the next scan reads it anew, and leaves no asset and no row of the memory written: the
     * fourth is still the other asset's.
     */
    val dir = directory()
    val paths = List("a.png", "b.png", "c.png", "d.png")
    paths.foreach(image(dir, _))
    val archive = external(dir)
    val other = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    val (_, elements) = testContext.offeredExternal(archive, paths*)
    testApp.txManager.withTransaction {
      def set(assignment: String, relPath: String, values: Any*): Unit =
        update(
          s"UPDATE external_file SET $assignment WHERE external_folder_id = ? AND rel_path = ?",
          (values ++ List(archive.persistedId, relPath))*)
      set("size_bytes = size_bytes + 1", "a.png")
      set("modified_at = modified_at + 1", "b.png")
      update("DELETE FROM external_file WHERE external_folder_id = ? AND rel_path = ?", archive.persistedId, "c.png")
      set("asset_id = ?, state = 'indexed'", "d.png", other.persistedId)
    }
    val remembered = testContext.externalMemory(archive)

    testContext.runImport(elements).map(causeOf).foreach(_ shouldBe a[FileChangedException])

    testContext.externalMemory(archive) shouldBe remembered
    allAssets.map(_.id) shouldBe List(other.id)
  }

  test("A file whose External folder is paused, removed or its owner's no longer fails, and is imported once that is over") {

    /**
     * Setup:
     *
     * An External folder with an image in "2026", offered to the pipeline. Before it is imported the External folder is paused;
     * or its owner is demoted, which pauses it; or another one, with an image of its own, is removed.
     *
     * Assertions:
     *
     * Each time the file fails because the External folder takes no files, the reason in its Import file saying which it is. No
     * asset is left, no folder for it, and the file is remembered as not read. After a resume it is imported.
     *
     * Edge cases:
     *
     * One whose rows are gone altogether is a removed one too.
     */
    val dir = directory()
    image(dir, "2026/tram.png")
    val archive = external(dir)
    val externalFolders = testApp.service.externalFolder

    def failsAs(reason: String)(close: => Unit): Unit = withClue(s"$reason: ") {
      val (opened, elements) = testContext.offeredExternal(archive, "2026/tram.png")
      close
      val cause = causeOf(testContext.runImport(elements).head)
      cause shouldBe an[ExternalFolderClosedException]
      cause.getMessage shouldBe reason
      recorded(opened)("2026/tram.png") shouldBe (ImportOutcome.Failed, Some(reason), None)
      allAssets shouldBe empty
      folderNames shouldBe Set("Archive")
    }

    failsAs(E.EXTERNAL_FOLDER_PAUSED)(externalFolders.pause(archive.persistedId))
    memoryOf(archive) shouldBe Map("2026/tram.png" -> (ExternalFileState.Seen, None))
    externalFolders.resume(archive.persistedId)

    failsAs(E.EXTERNAL_FOLDER_PAUSED) {
      val other = testContext.persistAdmin()
      demote(actor = other, admin)
      switchContextUser(other)
    }
    externalFolders.resume(archive.persistedId)

    val tram = imported(externalFolders.getById(archive.persistedId), "2026/tram.png")
    placeOf(tram) shouldBe List("Archive", "2026")

    def failsOnceRemoved(remove: ExternalFolder => Any): Unit = {
      val other = external(directory("other"), name = "Other")
      image(Path.of(other.path), "2026/boat.png")
      val (opened, elements) = testContext.offeredExternal(other, "2026/boat.png")
      remove(other)
      causeOf(testContext.runImport(elements).head) shouldBe an[ExternalFolderClosedException]
      recorded(opened)("2026/boat.png") shouldBe (ImportOutcome.Failed, Some(E.EXTERNAL_FOLDER_REMOVED), None)
      allAssets.map(_.id) shouldBe List(tram.id)
    }
    failsOnceRemoved(other => externalFolders.remove(other.persistedId))
    failsOnceRemoved {
      other =>
        testApp.txManager.withTransaction {
          update("UPDATE folder SET external_folder_id = NULL WHERE external_folder_id = ?", other.persistedId)
          update("DELETE FROM external_folder WHERE id = ?", other.persistedId)
        }
    }
  }

  test("A completion waits for the demotion of its External folder's owner under way, and a demotion for it") {

    /**
     * Setup:
     *
     * Files of an External folder that have each gone through the pipeline up to their completion, as another Admin demotes its
     * owner.
     *
     * Assertions:
     *
     * A completion that comes while the demotion is open waits for it, finds the External folder paused and fails, which leaves
     * its asset unfinished. The demotion that comes while a completion is open waits for that: both commit, the asset imported
     * and then the External folder paused.
     */
    val dir = directory()
    image(dir, "first.png")
    image(dir, "second.png")
    val actor = testContext.persistAdmin()

    def unfinished(externalFolder: ExternalFolder, relPath: String): () => Asset = {
      val (_, List((element, _))) = testContext.offeredExternal(externalFolder, relPath): @unchecked
      val persisted = library.persistAndIndex(element.asset)
      () => library.completeImport(persisted, element.origin)
    }

    val archive = external(dir)
    val completeFirst = unfinished(archive, "first.png")
    intercept[ExternalFolderClosedException](contend(demote(actor, admin), completeFirst(): Unit)).getMessage shouldBe
      E.EXTERNAL_FOLDER_PAUSED
    allAssets.map(_.isPipelineProcessed) shouldBe List(false)
    library.pruneDanglingAssets()

    val owner = testContext.persistAdmin()
    val other = RequestContext.account.withValue(Some(owner)) {
      testApp.service.externalFolder.update(archive.persistedId, ExternalFolderSpec("Archive", dir.toString)): Unit
      testApp.service.externalFolder.resume(archive.persistedId)
      testApp.service.externalFolder.getById(archive.persistedId)
    }
    val completeSecond = RequestContext.account.withValue(Some(owner))(unfinished(other, "second.png"))
    contend(completeSecond(): Unit, demote(actor, owner))
    allAssets.map(asset => (asset.isPipelineProcessed, asset.externalFolderId)) shouldBe List((true, archive.id))
    testApp.service.externalFolder.getById(archive.persistedId).isPaused shouldBe true
  }

  test("The Import of an External folder's scan goes into its own top folder, and no Import is opened for one that is closed") {

    /**
     * Setup:
     *
     * An External folder "Archive", and one of another Library.
     *
     * Assertions:
     *
     * Its Import is in progress, named after it, into its top folder, with the number of files expected. While it is paused, and
     * once it was removed, none is opened, and the refusal says which it is. Neither is one for the other Library's or for an ID
     * of none.
     *
     * Edge cases:
     *
     * A negative number of files is refused, as for any Import. The call that opens every other Import opens none of an External
     * folder, whatever folder it names.
     */
    val archive = external(directory())
    val top = folders.getById(archive.folderId)
    val first = testContext.repository
    val second = addLibrary()
    val theirs = asAdmin(second)(external(directory(), name = "Theirs"))
    switchContextRepo(first)

    val opened = imports.openExternal(archive.persistedId, expectedFiles = Some(3))
    val stored = imports.getById(opened.persistedId)
    (stored.source, stored.name, stored.externalFolderId, stored.destFolderId) shouldBe
      (ImportSource.ExternalFolder, Some("Archive"), archive.id, top.id)
    (stored.accountId, stored.expectedFiles, stored.isInProgress, stored.watchFolderId) shouldBe (admin.id, Some(3), true, None)

    val rows = testContext.rowsOf(first)
    def refusedAs(reason: String, id: String = archive.persistedId): Unit =
      intercept[ExternalFolderClosedException](imports.openExternal(id)).getMessage shouldBe reason

    intercept[ValidationException](imports.openExternal(archive.persistedId, expectedFiles = Some(-1))).message shouldBe
      E.EXPECTED_FILES_INVALID
    for (folderId <- List(None, top.id))
      intercept[IllegalArgumentException](imports.open(ImportSource.ExternalFolder, destFolderId = folderId))
    refusedAs(E.EXTERNAL_FOLDER_REMOVED, theirs.persistedId)
    refusedAs(E.EXTERNAL_FOLDER_REMOVED, java.util.UUID.randomUUID.toString)
    testContext.rowsOf(first) shouldBe rows

    testApp.service.externalFolder.pause(archive.persistedId)
    refusedAs(E.EXTERNAL_FOLDER_PAUSED)
    testApp.service.externalFolder.resume(archive.persistedId)
    testApp.service.externalFolder.remove(archive.persistedId) shouldBe 0
    refusedAs(E.EXTERNAL_FOLDER_REMOVED)
    testContext.imports.map(_.id) shouldBe List(opened.id)
  }

  test("An External asset's original is the file its External folder remembers, where it really is, or none") {

    /**
     * Setup:
     *
     * An External asset of "Trips/tram.png", an asset the Library keeps, and a file outside the directory.
     *
     * Assertions:
     *
     * The External asset's original is the file, and the other's is the store's, though neither place holds both. It is none
     * while the file is gone, while a directory or a symbolic link to the outside file has its name, while the directory it is in
     * is a symbolic link out of the External folder's, and while that one is gone. The file is found again once it is back.
     *
     * Edge cases:
     *
     * The directory is itself given by a symbolic link, which is followed. After an edit of the path, the file at the same place
     * below the new directory is the original. A remembered path that leads out of the directory is followed nowhere: neither one
     * with a ".." in it nor an absolute one, to a file that is there.
     *
     * A file that is found under one path and remembered under another, as one whose name on the disk is no text would be, is not
     * offered to the pipeline: its original could not be found again.
     */
    val outside = directory("outside")
    val stranger = image(outside, "stranger.png")
    val real = directory()
    val tramFile = image(real, "Trips/tram.png")
    val link = Files.createSymbolicLink(directory("links").resolve("archive"), real)
    val archive = external(link)
    val tram = imported(archive, "Trips/tram.png")
    val kept = testContext.persistAsset(user = Some(admin))
    def original: Option[Path] = assets.originalOf(tram)

    original shouldBe Some(tramFile)
    assets.originalOf(kept) shouldBe Some(testApp.service.fileStore.assetFile(kept.persistedId))

    def without(path: Path)(instead: => Unit): Unit = {
      val aside = outside.resolve("aside")
      Files.move(path, aside)
      instead
      original shouldBe None
      Files.deleteIfExists(path)
      Files.move(aside, path)
      original shouldBe Some(tramFile)
    }
    without(tramFile)(())
    without(tramFile)(Files.createDirectory(tramFile))
    without(tramFile)(Files.createSymbolicLink(tramFile, stranger))
    without(tramFile)(Files.createSymbolicLink(tramFile, outside.resolve("aside")))
    without(tramFile.getParent)(Files.createSymbolicLink(tramFile.getParent, outside.resolve("aside")))
    without(real)(())

    def remembered(relPath: String): Unit = testApp.txManager.withTransaction {
      update("UPDATE external_file SET rel_path = ? WHERE asset_id = ?", relPath, tram.persistedId)
    }
    for (
      path <- List(s"../${outside.getFileName}/stranger.png", stranger.toString, "Trips/../Trips/tram.png", "Trips", "", "\u0000")
    )
      withClue(s"[$path]: ") {
        if (path != "\u0000" || testApp.dataSourceType == Const.DbEngineName.SQLITE) {
          remembered(path)
          original shouldBe None
        }
      }
    remembered("Trips/tram.png")

    val found = Found("Trips/tr\uFFFDm.png", tramFile, Files.size(tramFile), Files.getLastModifiedTime(tramFile))
    intercept[NoSuchFileException](testApp.service.externalFolder.describe(archive, found))

    val moved = directory("moved")
    FileUtils.copyDirectory(real.toFile, moved.toFile)
    testApp.service.externalFolder.update(archive.persistedId, ExternalFolderSpec("Archive", moved.toString)): Unit
    original shouldBe Some(moved.resolve("Trips/tram.png"))
  }

  test("An original is opened as the file it was found to be, not through a link that comes in its way meanwhile") {

    /**
     * Setup:
     *
     * An External asset of "Trips/tram.png", and a directory outside the External folder's with another file "tram.png". The
     * directory is changed after the original was found and before it is opened.
     *
     * Assertions:
     *
     * With nothing changed, the original is opened and has its bytes. With the file replaced by a symbolic link to the one
     * outside, or its directory by a link to the one outside, nothing is opened to read: what was opened through the second link
     * is closed again, unread.
     *
     * Edge cases:
     *
     * A file that is gone by then, or that the server may not read by then, where the system has permissions, is no original to
     * read either.
     */
    val outside = directory("outside")
    val stranger = image(outside, "tram.png")
    val dir = directory()
    val tramFile = image(dir, "Trips/tram.png")
    val tram = imported(external(dir), "Trips/tram.png")
    var opened: Option[FileChannel] = None

    def openedAfter(change: => Unit): Option[Array[Byte]] = {
      opened = None
      val service = new ExternalFolderService(testApp) {
        override protected def open(file: Path): FileChannel = {
          change
          opened = Some(super.open(file))
          opened.get
        }
      }
      service.openOriginal(tram.persistedId).map(original => Using.resource(Channels.newInputStream(original))(_.readAllBytes()))
    }
    def without(path: Path)(instead: => Unit): Unit = {
      val aside = outside.resolve("aside")
      openedAfter {
        Files.move(path, aside)
        instead
      } shouldBe None
      opened.foreach(_.isOpen shouldBe false)
      Files.deleteIfExists(path)
      Files.move(aside, path)
    }

    openedAfter(()).get shouldBe Files.readAllBytes(tramFile)
    without(tramFile)(Files.createSymbolicLink(tramFile, stranger))
    opened shouldBe None
    without(tramFile.getParent)(Files.createSymbolicLink(tramFile.getParent, outside))
    opened should not be empty
    without(tramFile)(())
    if (posixPermissions) {
      Files.setPosixFilePermissions(tramFile, PosixFilePermissions.fromString("---------"))
      if (!Files.isReadable(tramFile)) assets.openOriginal(tram) shouldBe None
      Files.setPosixFilePermissions(tramFile, PosixFilePermissions.fromString("rw-r--r--"))
    }
    openedAfter(()).get shouldBe Files.readAllBytes(tramFile)
  }

  test(
    "Whether an External asset has an original to read is told by the disk as it is now, and soon where that does not answer") {

    /**
     * Setup:
     *
     * An External asset of "Trips/tram.png". No scan runs after its import.
     *
     * Assertions:
     *
     * It has an original while the file is there. It has none while the directory is away, and has one again as soon as that is
     * back. It has none while a directory has the file's name, nor, where the file system takes permissions, while the server may
     * not read the file. Looking leaves the file open nowhere and changes nothing in the directory.
     *
     * Edge cases:
     *
     * A directory that never answers, as on a mount whose server is gone, is waited for no longer than the limit, and then the
     * asset has none. Asked once more meanwhile, it does not keep another thread. The same is so where the directory answers and
     * the file does not, as one below it on a mount of its own: while its open hangs, neither it nor another file of the same
     * directory is opened again. A removed External folder's asset has none.
     */
    val dir = directory()
    val tramFile = image(dir, "Trips/tram.png")
    image(dir, "Trips/pier.png", size = 40): Unit
    val archive = external(dir)
    val List(tram, pier) = List("Trips/tram.png", "Trips/pier.png").map(imported(archive, _).persistedId): @unchecked
    val before = aged(dir)
    val externalFolders = testApp.service.externalFolder

    externalFolders.hasOriginal(tram) shouldBe true
    val unmounted = dir.resolveSibling(s"${dir.getFileName}-unmounted")
    Files.move(dir, unmounted)
    externalFolders.hasOriginal(tram) shouldBe false
    Files.move(unmounted, dir)
    externalFolders.hasOriginal(tram) shouldBe true
    if (posixPermissions) withPermissions("---------", tramFile)(externalFolders.hasOriginal(tram) shouldBe false)
    contentsOf(dir) shouldBe before

    val aside = directory("aside").resolve("tram.png")
    Files.move(tramFile, aside)
    Files.createDirectory(tramFile)
    externalFolders.hasOriginal(tram) shouldBe false
    Files.delete(tramFile)
    Files.move(aside, tramFile)

    val (release, asked) = (CountDownLatch(1), AtomicInteger())
    val hanging = new ExternalFolderService(testApp) {
      override protected def isThere(directory: Path): Boolean = {
        asked.incrementAndGet()
        release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS)
      }
    }
    try {
      val began = Deadline.now
      for (_ <- 1 to 2) hanging.hasOriginal(tram) shouldBe false
      Deadline.now - began should be < RealPaths.LIMIT * 2
      asked.get shouldBe 1
    } finally release.countDown()
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)))(hanging.hasOriginal(tram) shouldBe true)

    val (answer, opened) = (CountDownLatch(1), ConcurrentLinkedQueue[String]())
    val stuck = new ExternalFolderService(testApp) {
      override protected def open(file: Path): FileChannel = {
        opened.add(file.getFileName.toString)
        answer.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS)
        super.open(file)
      }
    }
    try {
      val began = Deadline.now
      for (asset <- List(tram, tram, pier)) stuck.hasOriginal(asset) shouldBe false
      Deadline.now - began should be < RealPaths.LIMIT * 2
      opened.asScala.toList shouldBe List("tram.png")
    } finally answer.countDown()
    Eventually.eventually(Eventually.timeout(Span(60, Seconds))) {
      List(tram, pier).map(stuck.hasOriginal) shouldBe List(true, true)
    }

    externalFolders.remove(archive.persistedId) shouldBe 2
    externalFolders.hasOriginal(tram) shouldBe false
  }

  test("An External asset whose original cannot be read is edited no more until it can be, and the Edit it has waits") {

    /**
     * Setup:
     *
     * An External asset with a saved Edit that is not rendered yet. Its directory is then gone, as an unmounted volume's is.
     *
     * Assertions:
     *
     * A save and auto-straighten are refused, as the original is unavailable, and the Edit is answered without its size. Its
     * render waits, and leaves the Edit as one to render. With the directory back, a save is taken, over the original's size, and
     * rendered.
     */
    val dir = directory()
    image(dir, "tram.png", size = 60)
    val archive = external(dir)
    val tram = imported(archive, "tram.png")
    testApp.txManager.withTransaction {
      testApp.DAO.assetEdit
        .insert(AssetEdit(tram.persistedId, brighter, 1, isEdited = true, width = 60, height = 60), admin.persistedId)
    }
    val unmounted = dir.resolveSibling(s"${dir.getFileName}-unmounted")
    Files.move(dir, unmounted)

    intercept[IllegalOperationException](edits.save(tram.persistedId, 1, brighter.copy(exposure = 2), admin)).msg shouldBe
      E.ORIGINAL_UNAVAILABLE
    intercept[IllegalOperationException](edits.autoStraighten(tram.persistedId, EditRecipe.Identity)).msg shouldBe
      E.ORIGINAL_UNAVAILABLE
    edits.get(tram.persistedId).upright shouldBe None
    testApp.service.editRender.render(tram.persistedId) shouldBe Outcome.Waiting
    edits.status(tram.persistedId).renderedVersion shouldBe None

    Files.move(unmounted, dir)
    edits.save(tram.persistedId, 1, brighter.copy(exposure = 2), admin).upright shouldBe Some((60, 60))
    testApp.service.editRender.render(tram.persistedId) should matchPattern { case _: Outcome.Rendered => }
  }

  test("A Watch folder takes an External asset's original for what it is, and does not delete it under another path") {

    /**
     * Setup:
     *
     * An External asset, and a Watch folder that deletes imported files, on another directory of the same file system, which has
     * a hard link to the asset's original.
     *
     * Assertions:
     *
     * Two scans find the link to be a duplicate and leave it, remembered as final, so that no later scan reads it. The original
     * is as it was.
     *
     * Edge cases:
     *
     * A second link is left too, though the External folder's directory is away as it is read, and nobody can tell what it is.
     */
    val dir = directory()
    val tramFile = image(dir, "tram.png")
    imported(external(dir), "tram.png")
    val watched = directory("watched")
    val link = Files.createLink(watched.resolve("link.png"), tramFile)
    val before = contentsOf(dir)
    val watchFolder = testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", watched.toString, deletesImported = true))

    def scanTwice(): Unit = for (_ <- 1 to 2) {
      Await.result(testApp.service.watchFolder.scan(watchFolder.persistedId), 60.seconds)
      Eventually.eventually(Eventually.timeout(Span(60, Seconds))) {
        testContext.isWatchFolderWorking(watchFolder.persistedId) shouldBe false
      }
      testContext.letWatchedFilesRest()
    }

    scanTwice()
    Files.exists(link) shouldBe true
    testContext.watchFolderMemory(watchFolder.persistedId).map(file => (file.relPath, file.state)) shouldBe
      List(("link.png", WatchFileState.Final))

    val second = Files.createLink(watched.resolve("second.png"), tramFile)
    val away = Files.move(dir, dir.resolveSibling(s"${dir.getFileName}-away"))
    scanTwice()
    Files.exists(second) shouldBe true
    testContext.watchFolderMemory(watchFolder.persistedId).map(_.state).toSet shouldBe Set(WatchFileState.Final)
    contentsOf(Files.move(away, dir)) shouldBe before
  }

  test("A Watch folder never deletes a file whose content only an External folder has") {

    /**
     * Setup:
     *
     * Two External assets, and a Watch folder that deletes imported files, on another directory that has a copy of the original
     * of the first, in a directory of its own, beside an image of its own, of another size, and a copy of that one.
     *
     * Assertions:
     *
     * The scan that reads them imports the Watch folder's own image and deletes it with its copy, as the Library keeps that
     * content. The copy of the first External asset's file is there after it, recorded as already in the Library and remembered
     * as final, and so it is after the next scan. It is there as well once the External folder's file is gone, after a scan of
     * each: by then it may be the last copy of that content.
     *
     * Edge cases:
     *
     * Switching the deletion off and on again has the files that were handled read once more, and not this one. Once the External
     * asset is marked for purging, an Admin's retry of the failed files has the copy imported, so the Library keeps the content
     * now. It is deleted only once the External folder has forgotten its own file of that content, which may be on a volume that
     * is away.
     */
    val dir = directory()
    val tramFile = image(dir, "tram.png")
    image(dir, "boat.png", size = 52)
    val archive = external(dir)
    val tram = imported(archive, "tram.png")
    imported(archive, "boat.png"): Unit
    val watched = directory("watched")
    val copy = Files.copy(tramFile, Files.createDirectories(watched.resolve("2026")).resolve("copy.png"))
    val own = image(watched, "own.png", size = 60)
    val ownAgain = Files.copy(own, watched.resolve("own-again.png"))
    val bytes = Files.readAllBytes(copy).toSeq
    val watchFolders = testApp.service.watchFolder
    val spec = WatchFolderSpec("Phone sync", watched.toString, deletesImported = true)
    val watchFolder = watchFolders.add(spec)

    def scanWatched(): Unit = {
      Await.result(watchFolders.scan(watchFolder.persistedId), 60.seconds)
      Eventually.eventually(Eventually.timeout(Span(60, Seconds))) {
        testContext.isWatchFolderWorking(watchFolder.persistedId) shouldBe false
      }
      testContext.letWatchedFilesRest()
    }
    def spared(): Unit = {
      Files.readAllBytes(copy).toSeq shouldBe bytes
      testContext
        .watchFolderMemory(watchFolder.persistedId)
        .filter(_.relPath == "2026/copy.png")
        .map(file => (file.state, file.attempts)) shouldBe List((WatchFileState.Final, 0))
    }

    scanWatched()
    scanWatched()
    spared()
    (Files.exists(own), Files.exists(ownAgain)) shouldBe (false, false)
    val List(delivery) = testContext.imports.filter(_.watchFolderId == watchFolder.id): @unchecked
    recorded(delivery)("2026/copy.png") shouldBe (ImportOutcome.Duplicate, Some("Archive"), tram.id)

    scanWatched()
    spared()

    Files.delete(tramFile)
    scan(archive)
    scanWatched()
    spared()

    watchFolders.update(watchFolder.persistedId, spec.copy(deletesImported = false)): Unit
    watchFolders.update(watchFolder.persistedId, spec): Unit
    scanWatched()
    spared()

    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_recycled = TRUE, is_purged = TRUE WHERE id = ?", tram.persistedId)
    }
    watchFolders.retryFailed(watchFolder.persistedId) shouldBe 1
    testContext.letWatchedFilesRest()
    scanWatched()
    Files.exists(copy) shouldBe true
    testApp.txManager.withTransaction(update("DELETE FROM external_file WHERE asset_id = ?", tram.persistedId))
    scanWatched()
    Files.exists(copy) shouldBe false
    val kept = assets.getByChecksum(tram.checksum).get
    kept.externalFolderId shouldBe None
    Files.readAllBytes(assets.originalOf(kept).get).toSeq shouldBe bytes
  }

  test("The schema keeps an External folder while it has an asset, and its files go with their asset and with it") {

    /**
     * Setup:
     *
     * An External folder with two assets and a file not read yet, and its closed Import.
     *
     * Assertions:
     *
     * The database refuses a delete of the External folder while it has an asset. A delete of one asset takes what is remembered
     * of its file along, and leaves the rest. A file that is said to be an asset's original without an asset is refused, and so
     * is a second file for one asset. With the assets and then the folders gone, the External folder's row is deleted, its memory
     * with it, and its Import stays in the history, the same but for the External folder it names.
     */
    val dir = directory()
    List("a.png", "b.png", "c.png").foreach(image(dir, _))
    val archive = external(dir)
    val (opened, elements) = testContext.offeredExternal(archive, "a.png", "b.png")
    val List(a, b) = testContext.runImport(elements).map(_.left.toOption.get): @unchecked
    testApp.txManager.withTransaction {
      val unread = ExternalFile(externalFolderId = archive.persistedId, relPath = "c.png", sizeBytes = 1, modifiedAt = 1)
      testApp.DAO.externalFile.addAll(Seq(unread), Util.utcNow)
    }
    def write(sql: String, values: Any*): Unit = testApp.txManager.withTransaction(update(sql, values*))

    intercept[SQLException] {
      testApp.txManager.withTransaction {
        // As far as the folders go it could be deleted
        update("UPDATE folder SET external_folder_id = NULL WHERE external_folder_id = ?", archive.persistedId)
        update("DELETE FROM external_folder WHERE id = ?", archive.persistedId)
      }
    }
    for (state <- List("indexed", "changed", "gone"))
      intercept[SQLException](write("UPDATE external_file SET state = ? WHERE rel_path = 'c.png'", state))
    intercept[SQLException](write("UPDATE external_file SET state = 'unheard of' WHERE rel_path = 'c.png'"))
    intercept[SQLException](write("UPDATE external_file SET asset_id = ? WHERE rel_path = 'c.png'", b.persistedId))
    testApp.service.externalFolder.getById(archive.persistedId).id shouldBe archive.id

    write("DELETE FROM asset WHERE id = ?", a.persistedId)
    memoryOf(archive) shouldBe Map("b.png" -> (ExternalFileState.Indexed, b.id), "c.png" -> (ExternalFileState.Seen, None))

    write("DELETE FROM asset WHERE id = ?", b.persistedId)
    imports.releaseDestinations(Set(archive.folderId))
    testApp.txManager.withTransaction {
      update("DELETE FROM folder WHERE external_folder_id = ?", archive.persistedId)
      update("DELETE FROM external_folder WHERE id = ?", archive.persistedId)
    }
    testContext.externalMemory(archive) shouldBe empty
    val closed = imports.getById(opened.persistedId)
    (closed.externalFolderId, closed.source, closed.name, closed.imported) shouldBe
      (None, ImportSource.ExternalFolder, Some("Archive"), 2)
  }
}
