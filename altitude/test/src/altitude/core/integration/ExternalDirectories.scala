package altitude.core.integration

import altitude.test.TestContext
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.apache.pekko.actor.Cancellable
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.FieldType
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.models.Person
import altitude.core.models.UserMetadataField
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.service.AssetService
import altitude.core.service.ExternalFolderService
import altitude.core.service.ImportPipelineService
import altitude.core.service.ImportService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWatch
import altitude.core.service.scan.ScanResult
import altitude.core.util.Query
import altitude.core.util.Sha256

/** What the suites of the External folders' scans share: one added on a directory, its scans run to their end, what came of them */
trait ExternalDirectories extends ServerDirectories {

  protected def externalFolders: ExternalFolderService = testApp.service.externalFolder
  protected def imports: ImportService = testApp.service.imports
  protected def assets: AssetService = testApp.service.asset
  protected val C = Const.ExternalFolder
  protected val E = Const.Msg.Err
  protected val State = ExternalFileState

  protected def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(50, Millis)))(f)

  /** An External folder of the context repository on the directory, added by the context account */
  protected def external(dir: Path, name: String = "Archive"): ExternalFolder =
    externalFolders.add(ExternalFolderSpec(name, dir.toString))

  /** An External folder on the directory with an image at each of the paths, each of a size of its own, all imported */
  protected def withImages(dir: Path, paths: Seq[String], size: Int = 30): ExternalFolder = {
    for ((path, n) <- paths.zipWithIndex) image(dir, path, size = size + n)
    val archive = external(dir, name = s"Archive ${java.util.UUID.randomUUID}")
    scanTwice(archive) shouldBe ScanResult.Scanned(paths.size)
    archive
  }

  /** The paths "1.png", "2.png" and so on, each with `in` before it */
  protected def numbered(range: Range, in: String = ""): Seq[String] = range.map(n => s"$in$n.png")

  /** Edits the path of the External folder, which keeps its name, as the context account */
  protected def editTo(externalFolder: ExternalFolder, dir: Path): ExternalFolder =
    externalFolders.update(externalFolder.persistedId, ExternalFolderSpec(nameOf(externalFolder), dir.toString))

  protected def nameOf(externalFolder: ExternalFolder): String =
    testApp.service.folder.getById(externalFolder.folderId).name

  protected def stored(externalFolder: ExternalFolder): ExternalFolder = externalFolders.getById(externalFolder.persistedId)

  protected def statusOf(externalFolder: ExternalFolder): ExternalFolderStatus =
    externalFolders.statuses()(externalFolder.folderId)

  /**
   * A service of the test's own whose rounds are started, and the work it puts off, each with after how long. It has the
   * directories watched by what `watch` makes, if anything.
   */
  protected def scheduling(
      service: ExternalFolderService = new ExternalFolderService(testApp),
      watch: Option[DirectoryWatch.Open] = None): (ExternalFolderService, mutable.Buffer[(FiniteDuration, () => Unit)]) = {
    val putOff = mutable.Buffer.empty[(FiniteDuration, () => Unit)]
    service.start(
      (delay, work) => {
        putOff.synchronized(putOff += delay -> work): Unit
        Cancellable.alreadyCancelled
      },
      watch)
    // The next round, which the start has put off
    putOff.clear()
    (service, putOff)
  }

  /** One scan, up to its last file's offer to the import queue */
  protected def scan(
      externalFolder: ExternalFolder,
      pipeline: ImportPipelineService = testApp.service.importPipeline,
      service: ExternalFolderService = externalFolders): ScanResult =
    Await.result(service.scan(externalFolder.persistedId, pipeline), 60.seconds)

  /** Waits until nothing of the External folder is being scanned or is in the import pipeline */
  protected def settle(externalFolder: ExternalFolder): Unit =
    eventually(testContext.isExternalFolderWorking(externalFolder.persistedId) shouldBe false)

  /** One scan, settled, then the rest of the files it has not read yet let pass, so the next scan may read them */
  protected def scanAndSettle(externalFolder: ExternalFolder): ScanResult = {
    val result = scan(externalFolder)
    settle(externalFolder)
    testContext.letExternalFilesRest()
    result
  }

  /** Two settled scans a rest apart, as it takes to read a file found for the first time */
  protected def scanTwice(externalFolder: ExternalFolder): ScanResult = {
    scanAndSettle(externalFolder)
    scanAndSettle(externalFolder)
  }

  /**
   * Scans until the files that were rewritten are read, by a service that is stopped before it offers the first refresh: what the
   * files have is known then, and their assets are as they were
   */
  protected def readOnly(externalFolder: ExternalFolder): Unit = {
    scanAndSettle(externalFolder)
    val changed = memory(externalFolder).count(_._2._1 == ExternalFileState.Changed)
    val stopping = new ExternalFolderService(testApp) {
      private var read = 0
      override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
        read += 1
        try super.describe(externalFolder, file)
        finally if (read == changed) stop()
      }
    }
    scan(externalFolder, service = stopping): Unit
    settle(externalFolder)
  }

  /** What the External folder remembers: each file's state and attempts, by its path */
  protected def memory(externalFolder: ExternalFolder): Map[String, (ExternalFileState, Int)] =
    testContext.externalMemory(externalFolder).map(file => file.relPath -> (file.state, file.attempts)).toMap

  /** The Imports of the External folder's scans, the oldest first */
  protected def importsOf(externalFolder: ExternalFolder): List[Import] =
    testContext.imports.filter(_.externalFolderId == externalFolder.id).sortBy(_.createdAt)

  /** The files of those Imports, the oldest Import's first: path, outcome and reason */
  protected def recorded(externalFolder: ExternalFolder): List[(String, ImportOutcome, Option[String])] =
    importsOf(externalFolder)
      .flatMap(anImport => testContext.importFiles(anImport.persistedId))
      .map(file => (file.relPath, file.outcome, file.reason))

  /** The live asset of the Library that has the file's content, if any */
  protected def assetOf(file: Path): Option[Asset] = assets.getByChecksum(Sha256.hex(file))

  /** The IDs of the repository's assets that are out of the Trash */
  protected def liveAssets: Set[String] = allAssets.filterNot(_.isRecycled).map(_.persistedId).toSet

  /** Whether no row of the asset is left */
  protected def isPurged(asset: Asset): Boolean =
    try { assets.getById(asset.persistedId): Unit; false }
    catch { case _: NotFoundException => true }

  protected def placeOf(asset: Asset): List[String] = testApp.service.folder.getPath(asset.folderId).map(_.name)

  /** Every asset of the repository, as stored */
  protected def allAssets: List[Asset] = assets.queryAll(new Query()).records

  /** An import pipeline that runs `before` as the scan offers its first file, then offers to the instance's own queue */
  protected def pipelineThat(before: => Unit): ImportPipelineService = new ImportPipelineService(testApp) {
    private val isDone = new AtomicBoolean(false)

    override def addToQueue(asset: TDataAssetWithContext): Future[Unit] = {
      if (isDone.compareAndSet(false, true)) before
      testApp.service.importPipeline.addToQueue(asset)
    }
  }

  protected def withPipeline[T](pipeline: ImportPipelineService)(work: ImportPipelineService => T): T =
    try work(pipeline)
    finally pipeline.shutdown()

  /** The asset whose original the External folder remembers at the path, or the test fails */
  protected def assetAt(externalFolder: ExternalFolder, relPath: String): Asset =
    testContext.externalMemory(externalFolder).find(_.relPath == relPath).flatMap(_.assetId).map(assets.getById).getOrElse {
      fail(s"No asset's original is at $relPath: ${memory(externalFolder)}")
    }

  /** The paths of the originals of the External folder's assets, by the asset */
  protected def originalsOf(externalFolder: ExternalFolder): Map[String, String] =
    testContext.externalMemory(externalFolder).flatMap(file => file.assetId.map(_ -> file.relPath)).toMap

  /**
   * Gives the asset what the Library holds of one beside its file: an album, a Location, a metadata value, an Edit, and a Face of
   * a named and of an unnamed Person, whose cover it is
   */
  protected def workOn(asset: Asset): Unit = {
    val ids = Set(asset.persistedId)
    val unique = java.util.UUID.randomUUID.toString
    testApp.service.album.addAssetsToNewAlbum(s"Album $unique", ids)
    testApp.service.location.addAssets(testApp.service.location.addLocation(s"Place $unique", 1, 2).persistedId, ids)
    val field = testApp.service.metadata.addField(UserMetadataField(name = s"Field $unique", fieldType = FieldType.KEYWORD))
    testApp.service.metadata.addMetadataValue(asset.persistedId, field.persistedId, s"value-$unique")
    testApp.service.assetEdit.save(asset.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), admin)
    for (name <- List(Some(s"Person $unique"), None)) {
      val person = testApp.service.person.addPerson(Person(name = name))
      testContext.addTestFace(person, asset, TestContext.unitVector(unique.hashCode + name.size), withFiles = true)
    }
  }

  /** What [[workOn]] gives an asset, as it is stored now, with the people whose cover is a Face of it */
  protected def workOf(assetId: String): Map[String, Set[String]] = {
    val faces = testApp.service.person.getAssetFacesWithPeople(assetId)
    Map(
      "albums" -> testApp.service.album.getAlbumsOfAsset(assetId).map(_.name).toSet,
      "locations" -> testApp.service.location.getLocationsOfAsset(assetId).map(_.name).toSet,
      "metadata" -> testApp.service.metadata.getMetadata(assetId).data.values.flatten.map(_.value).toSet,
      "edit" -> Set(testApp.service.assetEdit.get(assetId).recipe.toString),
      "faces" -> faces.map((face, _) => face.persistedId).toSet,
      "covers" -> faces.filter((face, person) => person.coverFaceId == face.id).map((_, person) => person.persistedId).toSet
    )
  }

  /** The words an asset is found by in a search of text */
  protected def searchWordsOf(assetId: String): Set[String] =
    testApp.txManager
      .asReadOnly(query("SELECT * FROM search_document WHERE asset_id = ?", assetId))
      .map(_("body").toString)
      .flatMap(_.split(" "))
      .toSet

  /** The names of the live folders below the External folder's top one */
  protected def mirroredFolders(externalFolder: ExternalFolder): Set[String] =
    testApp.service.folder.getChildrenRecursive(externalFolder.folderId).map(_.name).toSet
}
