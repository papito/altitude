package altitude.core.integration

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*

import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Import
import altitude.core.models.ImportFile
import altitude.core.models.ImportOutcome
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderSpec
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.service.ImportPipelineService
import altitude.core.service.ImportService
import altitude.core.service.WatchFolderService
import altitude.core.service.WatchFolderService.ScanResult
import altitude.core.util.Sha256

/** What the suites of the Watch folders share: one added on a directory, its scans run to their end, and what came of them */
trait WatchedDirectories extends ServerDirectories {

  protected def watchFolders: WatchFolderService = testApp.service.watchFolder
  protected def imports: ImportService = testApp.service.imports

  protected def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(100, Millis)))(f)

  /** A Watch folder of the context repository on the directory, added by the context account */
  protected def watch(
      dir: Path,
      name: String = "Phone sync",
      destination: Option[Folder] = None,
      deletesImported: Boolean = false): WatchFolder =
    watchFolders.add(WatchFolderSpec(name, dir.toString, destination.flatMap(_.id), deletesImported))

  /** One scan of the Watch folder, up to its last file's offer to the import queue */
  protected def scan(watchFolder: WatchFolder, pipeline: ImportPipelineService = testApp.service.importPipeline): ScanResult =
    Await.result(watchFolders.scan(watchFolder.persistedId, pipeline), 60.seconds)

  /** Waits until nothing of the Watch folder is being scanned or is in the import pipeline */
  protected def settle(watchFolder: WatchFolder): Unit =
    eventually(testContext.isWatchFolderWorking(watchFolder.persistedId) shouldBe false)

  /** One scan, settled, then the rest of the files it has not read yet let pass, so the next scan may read them */
  protected def scanAndSettle(watchFolder: WatchFolder): ScanResult = {
    val result = scan(watchFolder)
    settle(watchFolder)
    testContext.letWatchedFilesRest()
    result
  }

  /** Two settled scans a rest apart, as it takes to read a file found for the first time */
  protected def scanTwice(watchFolder: WatchFolder): ScanResult = {
    scanAndSettle(watchFolder)
    scanAndSettle(watchFolder)
  }

  /** What the Watch folder remembers: each file's state and attempts, by its path */
  protected def memory(watchFolder: WatchFolder): Map[String, (WatchFileState, Int)] =
    testContext.watchFolderMemory(watchFolder.persistedId).map(file => file.relPath -> (file.state, file.attempts)).toMap

  /** The Imports of the Watch folder's scans in the history, the oldest first */
  protected def importsOf(watchFolder: WatchFolder): List[Import] =
    testContext.imports.filter(_.watchFolderId == watchFolder.id).sortBy(_.createdAt)

  /** The files of the Watch folder's Imports, the oldest Import's first: path, outcome and reason */
  protected def recorded(watchFolder: WatchFolder): List[(String, ImportOutcome, Option[String])] =
    importsOf(watchFolder).flatMap(anImport => testContext.importFiles(anImport.persistedId)).map(recordOf)

  protected def recordOf(file: ImportFile): (String, ImportOutcome, Option[String]) = (file.relPath, file.outcome, file.reason)

  /** The live asset of the Library that has the file's content, if any */
  protected def assetOf(file: Path): Option[Asset] = testApp.service.asset.getByChecksum(Sha256.hex(file))

  /** Every file and directory under the directory, by its path under it, directories with a trailing "/" */
  protected def tree(dir: Path): Set[String] = {
    val walk = Files.walk(dir)
    try
      walk
        .iterator()
        .asScala
        .filter(_ != dir)
        // Joined with "/" as a Watch folder's relative paths are, whatever the system's separator
        .map(path => dir.relativize(path).iterator.asScala.mkString("/") + (if (Files.isDirectory(path)) "/" else ""))
        .toSet
    finally walk.close()
  }

  /** An import pipeline that runs `before` as the scan offers its first file, then offers to the instance's own queue */
  protected def pipelineThat(before: => Unit): ImportPipelineService = new ImportPipelineService(testApp) {
    private val isDone = new AtomicBoolean(false)

    override def addToQueue(asset: TDataAssetWithContext): Future[Unit] = {
      if (isDone.compareAndSet(false, true)) before
      testApp.service.importPipeline.addToQueue(asset)
    }
  }
}
