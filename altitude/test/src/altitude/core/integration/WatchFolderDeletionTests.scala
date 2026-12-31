package altitude.core.integration

import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ImportOutcome
import altitude.core.models.PurgeNowTarget
import altitude.core.models.Repository
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderSpec
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ImportPipelineService
import altitude.core.service.WatchFolderService
import altitude.core.service.WatchFolderService.ScanResult
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.Listings
import altitude.core.service.scan.ShownFiles
import altitude.core.service.scan.ShownFiles.Verdict
import altitude.core.util.Sha256

/**
 * What a Watch folder that deletes imported files may delete: no file whose original the store does not have whole, and none that
 * an External folder may have. The two kinds of folder can reach the same files by paths that the server cannot tell are the
 * same: a share mounted twice, by two protocols or under two names. A second directory of hard links to the files stands for such
 * a mount, as the server sees no more in common there, and a directory of copies with the same names, sizes and modified times
 * stands for a mount by another protocol.
 *
 * The External folder is another Library's unless a test says otherwise, so that none of its content is a duplicate in the Watch
 * folder's, which alone would spare the file.
 */
@DoNotDiscover class WatchFolderDeletionTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with WatchedDirectories {
  private val State = WatchFileState

  private def externalFolders = testApp.service.externalFolder

  /** Runs the work in the Library of an External folder, not in the test's own */
  private def in[T](library: Repository)(work: => T): T = {
    switchContextRepo(library)
    try work
    finally switchContextRepo(testContext.repository)
  }

  /** An External folder on the directory, in a Library of its own, which is returned with it */
  private def elsewhere(dir: Path, name: String = "Archive"): (ExternalFolder, Repository) = {
    val library = addLibrary()
    (in(library)(externalFolders.add(ExternalFolderSpec(name, dir.toString))), library)
  }

  /** One scan of an External folder, settled */
  private def scanExternal(externalFolder: ExternalFolder, library: Repository): Unit = in(library) {
    Await.result(externalFolders.scan(externalFolder.persistedId), 60.seconds)
    eventually(testContext.isExternalFolderWorking(externalFolder.persistedId) shouldBe false)
    testContext.letExternalFilesRest()
  }

  /** The file, shown by the other directory at the path, as a second mount of the file's directory shows it */
  private def mirrored(file: Path, dir: Path, relPath: String): Path = {
    val link = dir.resolve(relPath)
    Files.createDirectories(link.getParent)
    Files.createLink(link, file)
  }

  /** A copy of the file at the path, modified `laterBy` milliseconds later */
  private def copied(file: Path, dir: Path, relPath: String, laterBy: Long = 0): Path = {
    val copy = written(dir, relPath, Files.readAllBytes(file))
    Files.setLastModifiedTime(copy, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis + laterBy))
  }

  /** Makes an External folder forget every file that is not where it was, as once the assets of such files are removed */
  private def forgetLost(externalFolder: ExternalFolder, library: Repository): Unit = in(library) {
    val lost =
      testContext.externalMemory(externalFolder).filterNot(file => Files.exists(Path.of(externalFolder.path, file.relPath)))
    testApp.txManager.withTransaction(lost.foreach(file => update("DELETE FROM external_file WHERE id = ?", file.persistedId)))
  }

  /** The Watch folder service of a test's own, whose listings of the External folders' directories call `looking` */
  private def listing(looking: Path => Unit): WatchFolderService = new WatchFolderService(testApp) {
    override protected val listings: Listings = new Listings(looking = looking)
  }

  private def found(file: Path): Found =
    Found(file.getFileName.toString, file, Files.size(file), Files.getLastModifiedTime(file))

  private def isKeeping(watchFolder: WatchFolder): Boolean =
    watchFolders.cards().find(_.watchFolder.id == watchFolder.id).get.isKeeping

  /**
   * The External folders that the Watch folder keeps imported files for: each one's ID, when it was deleted, and whether it was
   * purged now
   */
  private def keptFor(watchFolder: WatchFolder): List[(String, Option[LocalDateTime], Boolean)] =
    watchFolders.keptFor(watchFolder.persistedId).map(placed => (placed.id, placed.removedAt, placed.isPurged))

  private def deleted(files: Path*): Unit = files.map(file => file -> Files.exists(file)) shouldBe files.map(_ -> false)
  private def kept(files: Path*): Unit = files.map(file => file -> Files.exists(file)) shouldBe files.map(_ -> true)

  /**
   * Has the test's own Watch folder service scan the Watch folder, and imports the files it offers. Each function returned
   * settles one file, in path order: the app's pipeline takes the files, and the service is told of each as the pipeline's last
   * stage tells the app's own, which knows none of them.
   */
  private def offeredBy(service: WatchFolderService, watchFolder: WatchFolder): List[() => Unit] = {
    val offered = new ConcurrentLinkedQueue[TDataAssetWithContext]()
    val keeping = new ImportPipelineService(testApp) {
      override def addToQueue(asset: TDataAssetWithContext): Future[Unit] = {
        offered.add(asset)
        Future.unit
      }
    }
    try Await.result(service.scan(watchFolder.persistedId, keeping), 10.seconds) shouldBe a[ScanResult.Scanned]
    finally keeping.shutdown()

    val elements = offered.asScala.toList
    for (((dataAsset, context), result) <- elements.zip(testContext.runImport(elements)))
      yield () =>
        PipelineUtils.withContext(context) {
          service.settled(dataAsset.origin.get, result.fold(identity, _.payload), result.toOption.map(_.cause))
        }
  }

  /**
   * Settles what the service's scan of the Watch folder offers ([[offeredBy]]), one file after another. `between` runs before
   * each but the first, with the number already settled, deleted or not.
   */
  private def settlingEach(service: WatchFolderService, watchFolder: WatchFolder)(between: Int => Unit): Unit = {
    val settlings = offeredBy(service, watchFolder)
    for ((settling, n) <- settlings.zipWithIndex) {
      if (n > 0) between(n)
      settling()
      eventually(testContext.filesInFlight(watchFolder.persistedId, service) shouldBe settlings.size - n - 1)
    }
  }

  /** Deletes the asset's latest version for good, with its file, so that it shows the version before again */
  private def deleteLatestVersion(latest: Asset, former: Asset): Unit = {
    testApp.txManager.withTransaction {
      update("DELETE FROM asset_version WHERE asset_id = ? AND version = ?", latest.persistedId, latest.version)
      testApp.service.asset.updateById(latest.persistedId, Map(FieldConst.Asset.VERSION -> former.version)): Unit
      testApp.service.asset.setOfFile(former): Unit
    }
    Files.delete(testContext.storedFile(latest))
  }

  test("A Watch folder keeps files accessible through an External folder's other path, even before that folder scans") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with "trip/beach.png", "trip/new.png" and "own.png". Another
     * Library's External folder shows the first two by another path. It has scanned only the first, and is paused.
     *
     * Assertions:
     *
     * All three are imported. "own.png" is deleted. The two that the External folder shows stay, with their directory, remembered
     * as final, with one warning each that names the file and the External folder's directory, which is as it was.
     *
     * Edge cases:
     *
     * No later scan reads the two again.
     */
    val dir = directory("watched")
    val List(beach, recent, own) =
      List("trip/beach.png" -> 40, "trip/new.png" -> 44, "own.png" -> 48).map(image(dir, _, _)): @unchecked
    val shown = directory("shown")
    mirrored(beach, shown, "2026/beach.png")
    val (archive, library) = elsewhere(shown)
    scanExternal(archive, library)
    mirrored(recent, shown, "2026/new.png")
    in(library)(externalFolders.pause(archive.persistedId))
    val before = contentsOf(shown)
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)

    val warnings = LoggedLine.during(scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(3)).filter(_.level == Level.WARN)

    recorded(watchFolder).map(_._2) shouldBe List.fill(3)(ImportOutcome.Imported)
    deleted(own)
    kept(beach, recent)
    contentsOf(shown) shouldBe before
    memory(watchFolder) shouldBe
      Map("own.png" -> (State.Handled, 0), "trip/beach.png" -> (State.Final, 0), "trip/new.png" -> (State.Final, 0))
    for (file <- List(beach, recent))
      warnings.count(line => line.message.contains(file.toString) && line.message.contains(shown.toString)) shouldBe 1

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(0)
    isKeeping(watchFolder) shouldBe false
  }

  test("Across protocols, matching size and either matching name or modification time prevent deletion") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image for each of these copies that an External folder
     * shows: one whose name is in another case, hours earlier; one whose accents are spelled another way, hours later; one under
     * another name, a second later; one under another name, an hour later; and one with the same name and time but other content,
     * a byte longer.
     *
     * Assertions:
     *
     * The first three stay, as each may be the file that the External folder shows. The last two are deleted.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val hours = 3 * 3600 * 1000L
    val List(cased, accented, renamed, later, longer) =
      List("Beach.PNG", "café.png", "dune.png", "early.png", "fish.png").zipWithIndex.map {
        (name, n) => image(dir, name, size = 40 + 4 * n)
      }: @unchecked
    copied(cased, shown, "2026/beach.png", laterBy = -hours)
    copied(accented, shown, Normalizer.normalize("café.png", Normalizer.Form.NFD), laterBy = hours)
    copied(renamed, shown, "DUNE~1.PNG", laterBy = 1000)
    copied(later, shown, "another.png", laterBy = 3600 * 1000)
    Files.write(shown.resolve("fish.png"), Files.readAllBytes(longer) :+ 0.toByte)
    Files.setLastModifiedTime(shown.resolve("fish.png"), Files.getLastModifiedTime(longer))
    elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(5)

    kept(cased, accented, renamed)
    deleted(later, longer)
    memory(watchFolder).values.map(_._1).toList.sortBy(_.ordinal) shouldBe
      List(State.Handled, State.Handled, State.Final, State.Final, State.Final)
  }

  test("A Watch folder keeps files that become accessible through an External folder during import") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with two images, and an External folder on a directory with a
     * file of its own. As the scan hands over its first file, the External folder comes to show both images, and one more arrives
     * in both directories.
     *
     * Assertions:
     *
     * Both images are imported and stay. The one that arrived last is found by the next scan, imported by the one after, and
     * stays too.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val files = List("a.png" -> 40, "b.png" -> 44).map(image(dir, _, _))
    textFile(shown, "notes.txt")
    elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val arriving = pipelineThat {
      files.foreach(file => mirrored(file, shown, s"incoming/${file.getFileName}"))
      mirrored(image(dir, "late.png", size = 48), shown, "incoming/late.png"): Unit
    }

    try {
      scan(watchFolder, arriving) shouldBe ScanResult.Scanned(2)
      settle(watchFolder)
    } finally arriving.shutdown()
    kept(files*)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    kept(dir.resolve("late.png") :: files*)
    memory(watchFolder).values.toSet shouldBe Set((State.Final, 0))
  }

  // A failed listing is reused for five times as long as it took
  test("Imported files stay while an External folder cannot be listed and are checked again once it is available", Flaky) {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with two images, one of which an External folder shows. Before
     * the images are imported, the External folder's directory goes away: it is missing, a file is in its place, the server may
     * not read it, or it has nothing in it but the system's own files, like a mount point without its volume.
     *
     * Assertions:
     *
     * Both images are imported and stay, remembered as imported with no attempt counted. Three more scans hand over nothing and
     * open no Import, and the card says that files are kept. It is logged once for all the scans, with why, and no file has a
     * warning.
     *
     * Once the directory is back, the next scan hands over nothing either, deletes the one that the External folder does not show
     * and keeps the other as final, and the card no longer mentions it.
     *
     * Edge cases:
     *
     * One whose asset is in the Trash by then is not deleted: it is imported again first.
     */
    def whileAway(state: String, dir: Path)(scans: => Unit): Unit = state match {
      case "missing" => scans
      case "a file" =>
        Files.write(dir, "x".getBytes)
        scans
      case "an empty mount point" =>
        written(dir, ".DS_Store", "finder".getBytes)
        scans
      case "unreadable" => withPermissions("---------", Files.createDirectory(dir))(scans)
    }
    // Root reads whatever the permissions say
    val states = List("missing", "a file", "an empty mount point") ++ Option.when(unreadableFiles)("unreadable")
    // The External folders of all rounds stay, so all images differ in size
    for ((state, n) <- states.zipWithIndex)
      withClue(s"$state: ") {
        val (dir, shown) = (directory("watched"), directory("shown"))
        val (theirs, own) = (image(dir, "theirs.png", size = 40 + 8 * n), image(dir, "own.png", size = 44 + 8 * n))
        mirrored(theirs, shown, "theirs.png")
        elsewhere(shown, name = s"Archive ($state)")
        val watchFolder = watch(dir, name = state, deletesImported = true)
        scanAndSettle(watchFolder)
        val safe = shown.resolveSibling(s"${shown.getFileName}-away")
        Files.move(shown, safe)

        var lines = List.empty[Seq[LoggedLine]]
        whileAway(state, shown) {
          lines = List.fill(4)(LoggedLine.during(scanAndSettle(watchFolder)))
        }

        kept(theirs, own)
        memory(watchFolder) shouldBe Map("own.png" -> (State.Imported, 0), "theirs.png" -> (State.Imported, 0))
        recorded(watchFolder).map(_._2) shouldBe List.fill(2)(ImportOutcome.Imported)
        isKeeping(watchFolder) shouldBe true
        val warnings = lines.flatten.filter(_.level.isGreaterOrEqual(Level.WARN)).map(_.message)
        warnings.filter(message => List(dir, shown).exists(path => message.contains(path.toString))) shouldBe empty
        lines.map(_.count(line => line.level == Level.INFO && line.message.contains(shown.toString))) shouldBe List(1, 0, 0, 0)

        if (Files.exists(shown)) FileUtils.forceDelete(shown.toFile)
        Files.move(safe, shown)
        val isInTrash = n == 0
        if (isInTrash) testApp.service.library.recycleAssets(Set(assetOf(own).get.persistedId)): Unit
        scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
        if (isInTrash) {
          kept(own)
          memory(watchFolder)("own.png") shouldBe (State.Seen, 0)
          scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
        }

        deleted(own)
        kept(theirs)
        memory(watchFolder) shouldBe Map("own.png" -> (State.Handled, 0), "theirs.png" -> (State.Final, 0))
        recorded(watchFolder).drop(2).map(_._2) shouldBe (if (isInTrash) List(ImportOutcome.Imported) else Nil)
        isKeeping(watchFolder) shouldBe false
      }
  }

  test("Inaccessible External folder directories delay deletion when they have remembered files") {

    /**
     * Setup:
     *
     * An External folder with a file of its own and an image in "private", which the server may not read, like a volume's
     * "lost+found". The External folder is scanned. A Watch folder that deletes imported files, on a directory with an image of
     * its own.
     *
     * Assertions:
     *
     * The image is deleted. The server may then read "private" for only two scans of the External folder, as when a volume is
     * mounted there on a mount point that nobody may read. The image of "private" and a second one arrive in the Watch folder's
     * directory: both are imported and stay for now.
     *
     * Once the server may read it again, the next scan deletes the second image and keeps that of "private" for good, as the
     * External folder's.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val own = image(dir, "own.png", size = 44)
    textFile(shown, "notes.txt")
    val secret = image(shown, "private/secret.png", size = 40)
    val (archive, library) = elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)
    val locked = shown.resolve("private")

    withPermissions("---------", locked) {
      scanExternal(archive, library)
      scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    }
    deleted(own)

    for (_ <- 1 to 2) scanExternal(archive, library)
    val (theirs, second) = (mirrored(secret, dir, "secret.png"), image(dir, "second.png", size = 48))
    withPermissions("---------", locked) {
      scanExternal(archive, library)
      scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
    }
    kept(theirs, second)
    memory(watchFolder) shouldBe
      Map("own.png" -> (State.Handled, 0), "second.png" -> (State.Imported, 0), "secret.png" -> (State.Imported, 0))
    isKeeping(watchFolder) shouldBe true

    // A listing that failed is good for five times as long as it took, so a scan a moment later may still go by it
    eventually {
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
      deleted(second)
    }
    kept(theirs)
    memory(watchFolder)("secret.png") shouldBe (State.Final, 0)
    isKeeping(watchFolder) shouldBe false
  }

  // A failed listing is reused for five times as long as it took
  test("An empty External folder subdirectory can indicate a missing volume and delay deletion", Flaky) {

    /**
     * Setup:
     *
     * An External folder with an image of its own and "volume/known.png", which it has scanned. The scans note that this one is
     * on a volume, which the test writes for them, as it cannot mount one. The volume then goes, with an image that has arrived
     * on it since. Its mount point is left empty, or goes with it, as a plugged-in drive's does, or is left with a file written
     * there without the volume. The External folder is scanned again. A Watch folder that deletes imported files reaches the
     * volume by another path.
     *
     * Assertions:
     *
     * Both images are imported and stay for now, remembered as imported. One more scan hands over nothing and opens no Import.
     * Once the volume is back, the next scan keeps both for good, as the External folder's.
     *
     * Edge cases:
     *
     * A directory that was always empty keeps nothing back: an image that no External folder has is deleted then.
     */
    for ((left, n) <- List("empty", "nothing", "a file").zipWithIndex) withClue(s"$left is left: ") {
      val (shown, dir) = (directory("shown"), directory("watched"))
      val volume = shown.resolve("volume")
      // All images differ in size
      val size = 40 + 16 * n
      image(shown, "local.png", size)
      Files.createDirectory(shown.resolve("always-empty"))
      mirrored(image(volume, "known.png", size + 4), dir, "known.png")
      val (archive, library) = elsewhere(shown, name = s"Archive ($left)")
      for (_ <- 1 to 2) scanExternal(archive, library)
      testContext.noteVolume(archive, "volume")

      val away = directory("away").resolve("volume")
      Files.move(volume, away)
      mirrored(image(away, "arrived.png", size + 8), dir, "arrived.png")
      if (left != "nothing") Files.createDirectory(volume)
      if (left == "a file") textFile(volume, "written-without-the-volume.txt")
      for (_ <- 1 to 2) scanExternal(archive, library)
      val watchFolder = watch(dir, name = left, deletesImported = true)
      val paths = List("arrived.png", "known.png")

      scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
      kept(paths.map(dir.resolve)*)
      memory(watchFolder) shouldBe paths.map(_ -> (State.Imported, 0)).toMap
      importsOf(watchFolder) should have size 1
      isKeeping(watchFolder) shouldBe true

      FileUtils.deleteDirectory(volume.toFile)
      Files.move(away, volume)
      scanAndSettle(watchFolder)
      kept(paths.map(dir.resolve)*)
      memory(watchFolder) shouldBe paths.map(_ -> (State.Final, 0)).toMap

      val other = image(dir, "other.png", size + 12)
      scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
      deleted(other)
    }
  }

  test("Imported copies of missing External files stay until the External folder forgets the originals") {

    /**
     * Setup:
     *
     * An External folder with three images of its own, which it has scanned. One is then moved out of it, into the directory of a
     * Watch folder that deletes imported files. Another one is rewritten, which a scan of the External folder finds, and its
     * former content is in the Watch folder's directory, under another name and modified hours before. Beside the two is an image
     * of the Watch folder's own.
     *
     * Assertions:
     *
     * The three are imported, and the Watch folder's own is deleted. The other two stay for now, since the External folder may
     * have lost them to a volume that is away: remembered as imported, with the card saying that files are kept. Two more scans
     * hand over nothing and open no Import.
     *
     * Once the External folder remembers neither any more, the next scan deletes both.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    for ((name, n) <- List("moved.png", "rewritten.png", "stays.png").zipWithIndex) image(shown, name, size = 40 + 4 * n)
    val (archive, library) = elsewhere(shown)
    for (_ <- 1 to 2) scanExternal(archive, library)
    val moved = Files.move(shown.resolve("moved.png"), dir.resolve("moved.png"))
    val asItWas = copied(shown.resolve("rewritten.png"), dir, "as-it-was.png", laterBy = -5 * 3600 * 1000L)
    val own = image(dir, "own.png", size = 60)
    image(shown, "rewritten.png", size = 64)
    scanExternal(archive, library)
    val watchFolder = watch(dir, deletesImported = true)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(3)
    deleted(own)
    for (_ <- 1 to 2) scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    kept(moved, asItWas)
    memory(watchFolder) shouldBe
      Map("as-it-was.png" -> (State.Imported, 0), "moved.png" -> (State.Imported, 0), "own.png" -> (State.Handled, 0))
    importsOf(watchFolder) should have size 1
    isKeeping(watchFolder) shouldBe true

    in(library)(testApp.txManager.withTransaction(update("DELETE FROM external_file WHERE rel_path = 'rewritten.png'")))
    forgetLost(archive, library)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    deleted(moved, asItWas)
    memory(watchFolder).values.toSet shouldBe Set((State.Handled, 0))
    isKeeping(watchFolder) shouldBe false
  }

  test("Files from an External folder's previous directory are kept until an Admin reviews the mistaken path change") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with six images, which an External folder shows by another path
     * and has scanned. Then the External folder's path is edited to an older copy of its directory, which lacks one of them, and
     * it is scanned there.
     *
     * Assertions:
     *
     * All six are imported and stay. The five that the copy has are final. The one that it lacks is kept for now, however often
     * either is scanned, since the External folder remembers it: it is on a Removal hold, though for only that one.
     *
     * Once an Admin has removed its asset from the External folder's Library, the next scan of the Watch folder deletes it.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val files = (1 to 6).map(n => image(dir, s"$n.png", size = 40 + 4 * n)).toList
    files.foreach(file => mirrored(file, shown, file.getFileName.toString))
    val (archive, library) = elsewhere(shown)
    for (_ <- 1 to 2) scanExternal(archive, library)
    val older = directory("older")
    files.tail.foreach(file => copied(file, older, file.getFileName.toString))
    in(library)(externalFolders.update(archive.persistedId, ExternalFolderSpec("Archive", older.toString)))
    for (_ <- 1 to 3) scanExternal(archive, library)
    val watchFolder = watch(dir, deletesImported = true)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(6)
    for (_ <- 1 to 2) {
      scanExternal(archive, library)
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    }
    kept(files*)
    memory(watchFolder) shouldBe
      files.tail.map(_.getFileName.toString -> (State.Final, 0)).toMap.updated("1.png", (State.Imported, 0))
    isKeeping(watchFolder) shouldBe true

    in(library) {
      val hold = externalFolders.removalHold(archive.persistedId).get
      externalFolders.removeGone(archive.persistedId, hold.bound).removed shouldBe 1
    }
    // The listing that the last scan used still includes the file that is now forgotten
    val afresh = new WatchFolderService(testApp)
    Await.result(afresh.scan(watchFolder.persistedId), 60.seconds) shouldBe ScanResult.Scanned(0)
    eventually(testContext.filesInFlight(watchFolder.persistedId, afresh) shouldBe 0)
    deleted(files.head)
    kept(files.tail*)
  }

  test("Removing an External folder allows deletion once the Library holds its own originals") {

    /**
     * Setup:
     *
     * An External folder of the Watch folder's own Library with three images, one of them a copy of an asset whose original the
     * Library keeps. A Watch folder that deletes imported files reaches the directory by another path. The three have gone
     * through its pipeline and are about to settle as copies of assets when the External folder is deleted. By then an Admin has
     * purged it now, so that it is gone, or its Recovery window is still open.
     *
     * Assertions:
     *
     * Where the External folder is gone, the copy of the Library's own asset is deleted. The other two stay: their assets were
     * purged, so the Library no longer has their content. The next scan imports them, and then they are deleted, with the Library
     * keeping their originals.
     *
     * Edge cases:
     *
     * Until the External folder is gone every file stays, as nothing may delete one of its directory.
     */
    for ((isGone, n) <- List(true, false).zipWithIndex) withClue(s"gone: $isGone: ") {
      val library = testContext.repository
      val (dir, shown) = (directory("watched"), directory("shown"))
      val files = List("a.png", "b.png", "own.png").zipWithIndex.map((name, m) => image(dir, name, size = 40 + 12 * n + 4 * m))
      val own = testContext
        .addAsset(testApp.service.intake.fileToAsset("own.png", testApp.service.staging.stageCopy(files.last)))
      files.foreach(file => mirrored(file, shown, file.getFileName.toString))
      val archive = externalFolders.add(ExternalFolderSpec(s"Archive $n", shown.toString))
      for (_ <- 1 to 2) scanExternal(archive, library)
      val shownAssets = files.init.map(file => assetOf(file).get)
      shownAssets.map(_.externalFolderId) shouldBe List.fill(2)(archive.id)

      val watchFolder = watch(dir, name = s"Phone $n", deletesImported = true)
      scanAndSettle(watchFolder)
      val service = listing(_ => ())
      val settlings = offeredBy(service, watchFolder)
      settlings should have size 3
      def purgedNow(): Unit = {
        confirmedPurge(PurgeNowTarget.Deleted(archive.persistedId)) should have size 2
        eventually(externalFolders.everywhere() shouldBe empty)
      }
      externalFolders.remove(archive.persistedId) shouldBe 2
      if (isGone) purgedNow()

      settlings.foreach(_())
      eventually(testContext.filesInFlight(watchFolder.persistedId, service) shouldBe 0)
      kept(files.init*)
      Files.exists(files.last) shouldBe !isGone
      if (isGone) {
        val contents = files.init.map(file => Sha256.hex(file))
        scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(2)
        deleted(files*)
        for (checksum <- contents) {
          val kept = testApp.service.asset.getByChecksum(checksum).get
          testContext.originalChecksum(kept) shouldBe Some(checksum)
        }
        tree(dir) shouldBe empty
      } else {
        scanTwice(watchFolder)
        kept(files*)
        purgedNow()
      }
      testApp.service.asset.getById(own.persistedId).isRecycled shouldBe false
    }
  }

  // A failed listing is reused for five times as long as it took
  test("An unlistable deleted External folder delays deletions until its records are gone", Flaky) {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image of its own. An External folder of its Library has
     * scanned a directory with an image of its own, which then goes away, like an unplugged drive. The External folder stays, or
     * an Admin deletes it.
     *
     * Assertions:
     *
     * The Watch folder's image is imported and stays, remembered as imported, and the card says that files are kept. They are
     * kept for that External folder, which is named with its deletion time, if any, and as not purged now. A deleted one still
     * delays the image's deletion 29 days later, within its Recovery window, after the daily job has run. The next scan deletes
     * the image once the live one's directory is back, once an Admin has purged the deleted one now and the purge has taken its
     * asset, or once the deleted one's window has ended and the daily job has purged it. Nothing is kept for any External folder
     * then.
     *
     * Edge cases:
     *
     * Until the purge has taken the asset of the one purged now, as while the database refuses to delete it, the image is still
     * kept for it, and it is named as purged now: its rows are still there.
     */
    for ((ending, n) <- List("its directory is back", "purged now", "its window ended").zipWithIndex) withClue(s"$ending: ") {
      val (dir, shown) = (directory("watched"), directory("shown"))
      // All images differ in size
      val own = image(dir, "own.png", size = 40 + 8 * n)
      val theirs = image(shown, "theirs.png", size = 44 + 8 * n)
      val archive = externalFolders.add(ExternalFolderSpec(s"Archive $n", shown.toString))
      for (_ <- 1 to 2) scanExternal(archive, testContext.repository)
      val asset = assetOf(theirs).get
      val away = shown.resolveSibling(s"${shown.getFileName}-away")
      Files.move(shown, away)
      val isDeleted = n > 0
      if (isDeleted) externalFolders.remove(archive.persistedId) shouldBe 1
      val watchFolder = watch(dir, name = ending, deletesImported = true)
      def isKeptFor(isPurged: Boolean): Unit = {
        val stored = testApp.txManager.asReadOnly {
          testApp.DAO.externalFolder.findRemoved(archive.persistedId).orElse(testApp.DAO.externalFolder.find(archive.persistedId))
        }
        kept(own)
        memory(watchFolder) shouldBe Map("own.png" -> (State.Imported, 0))
        isKeeping(watchFolder) shouldBe true
        keptFor(watchFolder) shouldBe List((archive.persistedId, stored.flatMap(_.removedAt), isPurged))
      }

      scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
      isKeptFor(isPurged = false)
      if (isDeleted) {
        letDaysPass(29)
        externalFolders.endRecoveryWindows()
        scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
        isKeptFor(isPurged = false)
      }
      ending match {
        case "its directory is back" => Files.move(away, shown)
        case "purged now" =>
          val letGo = refuse("DELETE", "asset", asset.persistedId)
          try {
            confirmedPurge(PurgeNowTarget.Deleted(archive.persistedId)) shouldBe Set(asset.persistedId)
            scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
            isKeptFor(isPurged = true)
          } finally letGo()
          testApp.service.purge.requeuePurgePending()
        case _ =>
          letDaysPass(2)
          externalFolders.endRecoveryWindows()
      }
      if (isDeleted) eventually(externalFolders.everywhere() shouldBe empty)

      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
      deleted(own)
      memory(watchFolder) shouldBe Map("own.png" -> (State.Handled, 0))
      isKeeping(watchFolder) shouldBe false
      keptFor(watchFolder) shouldBe empty
      forgetExternalFolders()
    }
  }

  test("Files shown by a deleted Library's External folder are kept while its rows are there") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with two images. Another Library's External folder shows the
     * first by another path. That Library is deleted, and its removal waits, as while a backup runs.
     *
     * Assertions:
     *
     * Both images are imported. The one that the External folder shows stays, and the other is deleted. No directory is refused
     * for that External folder any more.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val List(beach, own) = List("beach.png" -> 40, "own.png" -> 48).map(image(dir, _, _)): @unchecked
    mirrored(beach, shown, "2026/beach.png")
    val (archive, library) = elsewhere(shown)
    scanExternal(archive, library)
    val watchFolder = watch(dir, deletesImported = true)

    testApp.service.purgePipeline.holding {
      in(library)(testApp.service.repository.delete(library.name, admin.persistedId))
      externalFolders.directories() shouldBe empty

      scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
      kept(beach)
      deleted(own)
    }
    eventually(externalFolders.everywhere() shouldBe empty)
    kept(beach)
  }

  test("Deleted or moved External files delay deletion only if their former directory has none of its known files left") {

    /**
     * Setup:
     *
     * An External folder that has scanned "a/1.png" to "a/4.png" and "b/5.png". In its directory most of the files of "a" are
     * then deleted, and the one of "b" is moved to "a", which leaves "b" empty. A Watch folder that deletes imported files, on a
     * directory with an image of its own.
     *
     * Assertions:
     *
     * The image is deleted: "a" still has one of its files, and the one from "b" is found in "a".
     *
     * Edge cases:
     *
     * With the last file of "b" deleted instead, the next image waits. Once the External folder remembers none of what is gone,
     * as once the assets of gone files are removed, the next scan deletes it.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    for (n <- 1 to 4) image(shown, s"a/$n.png", size = 40 + 4 * n)
    image(shown, "b/5.png", size = 60)
    val (archive, library) = elsewhere(shown)
    for (_ <- 1 to 2) scanExternal(archive, library)
    for (n <- 1 to 3) Files.delete(shown.resolve(s"a/$n.png"))
    Files.move(shown.resolve("b/5.png"), shown.resolve("a/5.png"))
    val watchFolder = watch(dir, deletesImported = true)

    val first = image(dir, "first.png", size = 70)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    deleted(first)

    Files.delete(shown.resolve("a/5.png"))
    val second = image(dir, "second.png", size = 74)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    kept(second)
    isKeeping(watchFolder) shouldBe true

    forgetLost(archive, library)
    // An inconclusive listing is reused for five times as long as it took (`ShownFiles`), so a scan that comes sooner still
    // keeps the file
    eventually {
      scanAndSettle(watchFolder)
      deleted(second)
    }
    isKeeping(watchFolder) shouldBe false
  }

  // A failed listing is reused for five times as long as it took
  test("A replacement volume at an External folder's path cannot authorize deletion of files from its original volume", Flaky) {

    /**
     * Setup:
     *
     * An External folder that has scanned its directory, a drive with three images. The drives are then mounted the other way
     * round, as after a restart: the External folder's path leads to a camera's card, whose files have the same paths or others,
     * or to a directory with a file of its own, where nothing is mounted. The path of the Watch folder, which deletes imported
     * files, leads to the drive.
     *
     * Assertions:
     *
     * The three images of the drive are imported and stay for now. Once the drives are back where they were, they are gone from
     * the Watch folder's directory, and scans of it read the card's files and delete them.
     *
     * Edge cases:
     *
     * The drive's images stay as well where the External folder is scanned while the wrong drive is there, as it is at every
     * start, though its scans take that drive's files for its own; and so does an image that has arrived on the drive since.
     */
    val drivePaths = (1 to 3).toList.map(n => s"DCIM/IMG_$n.png")
    val cards = List(drivePaths, (4 to 8).toList.map(n => s"DCIM/IMG_$n.png"), Nil)
    for ((cardPaths, n) <- cards.zipWithIndex; isScanned <- List(false, true))
      withClue(s"a card with $cardPaths, scanned: $isScanned: ") {
        val (drive, card) = (directory("drive"), directory("card"))
        // All images differ in size, across rounds too
        val size = 40 + 80 * n + (if (isScanned) 40 else 0)
        for ((path, n) <- drivePaths.zipWithIndex) image(drive, path, size + 4 * n)
        for ((path, n) <- cardPaths.zipWithIndex) image(card, path, size + 16 + 4 * n)
        if (cardPaths.isEmpty) textFile(card, "written-without-the-drive.txt")
        val mounts = directory("mounts")
        val List(own, watched) = List("usb1", "usb2").map(mounts.resolve): @unchecked
        def mount(first: Path, second: Path): Unit =
          for ((link, volume) <- List(own -> first, watched -> second)) {
            Files.deleteIfExists(link)
            symbolicLink(link, volume)
          }
        mount(drive, card)
        val (archive, library) = elsewhere(own, name = s"Archive $n $isScanned")
        for (_ <- 1 to 2) scanExternal(archive, library)
        val watchFolder = watch(watched, name = s"Camera $n $isScanned", deletesImported = true)

        mount(card, drive)
        if (isScanned) {
          image(drive, "DCIM/arrived.png", size + 12)
          for (_ <- 1 to 2) scanExternal(archive, library)
        }
        val before = tree(drive)
        scanTwice(watchFolder) shouldBe ScanResult.Scanned(if (isScanned) 4 else 3)
        if (isScanned) {
          scanExternal(archive, library)
          scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
        }
        tree(drive) shouldBe before
        memory(watchFolder).values.toSet shouldBe Set((State.Imported, 0))

        mount(drive, card)
        scanTwice(watchFolder) shouldBe ScanResult.Scanned(if (cardPaths.isEmpty) 1 else cardPaths.size)
        tree(drive) shouldBe before
        if (!isScanned) deleted(cardPaths.map(card.resolve)*)
        forgetExternalFolders()
      }
  }

  test("An External folder whose files are all duplicates does not forget them while its volume is away") {

    /**
     * Setup:
     *
     * A Library that keeps three images, and an External folder of it on a drive with copies of the three, each found to be a
     * duplicate. The drive is then mounted at the path of a Watch folder that deletes imported files, and the External folder's
     * path leads to a directory with a file of its own, or to another drive with more images than the first. The External folder
     * is scanned.
     *
     * Assertions:
     *
     * The scans of the Watch folder find the three to be in the Library already, and leave them for now.
     */
    for ((other, n) <- List("a file of its own", "another drive").zipWithIndex) withClue(s"$other: ") {
      val (uploads, drive, instead) = (directory("uploads"), directory("drive"), directory("instead"))
      val paths = (1 to 3).toList.map(n => s"DCIM/$n.png")
      for ((path, at) <- paths.zipWithIndex) {
        val photo = image(drive, path, size = 40 + 40 * n + 4 * at)
        Files.copy(photo, uploads.resolve(photo.getFileName))
      }
      scanTwice(watch(uploads, name = s"Uploads $n")) shouldBe ScanResult.Scanned(3)
      val mounts = directory("mounts")
      val (own, watched) = (mounts.resolve("usb1"), mounts.resolve("usb2"))
      symbolicLink(own, drive)
      val library = testContext.repository
      val archive = externalFolders.add(ExternalFolderSpec(s"Archive $n", own.toString))
      for (_ <- 1 to 2) scanExternal(archive, library)
      testContext.externalMemory(archive).map(_.state).toSet shouldBe Set(ExternalFileState.Duplicate)

      if (n == 0) textFile(instead, "written-without-the-drive.txt")
      else for (at <- 1 to 8) image(instead, s"DCIM/other-$at.png", size = 200 + 4 * at)
      Files.delete(own)
      symbolicLink(own, instead)
      symbolicLink(watched, drive)
      val watchFolder = watch(watched, name = s"Camera $n", deletesImported = true)
      scanAndSettle(watchFolder)
      for (_ <- 1 to 3) scanExternal(archive, library)

      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(3)

      kept(paths.map(drive.resolve)*)
      memory(watchFolder).values.toSet shouldBe Set((State.Imported, 0))
      forgetExternalFolders()
    }
  }

  test("A directory that disappears or changes during listing cannot authorize deletion") {

    /**
     * Setup:
     *
     * An External folder, scanned or not, with images in "a" and one in "b" that a Watch folder which deletes imported files
     * shows by another path. As the listing reaches its first or third file, the directory is moved away, like an unmounted
     * volume.
     *
     * Assertions:
     *
     * The image is imported and stays for now. With the directory back, the next scan keeps it for good.
     */
    // Windows refuses to move a directory that the walk has open
    assume(!System.getProperty("os.name").startsWith("Windows"))
    for ((isScanned, at) <- List((false, 1), (true, 1), (true, 3))) withClue(s"scanned: $isScanned, at file $at: ") {
      val (dir, shown) = (directory("watched"), directory("shown"))
      for (n <- 1 to 3) image(shown, s"a/$n.png", size = 40 + 4 * n)
      val second = mirrored(image(shown, "b/theirs.png", size = 80), dir, "theirs.png")
      val (archive, library) = elsewhere(shown, name = s"Archive $isScanned $at")
      if (isScanned) for (_ <- 1 to 2) scanExternal(archive, library)
      val watchFolder = watch(dir, name = s"Phone $isScanned $at", deletesImported = true)
      scanAndSettle(watchFolder)
      val away = shown.resolveSibling(s"${shown.getFileName}-away")
      val files = new AtomicInteger()
      val service =
        listing(entry => if (Files.isRegularFile(entry) && files.incrementAndGet() == at) Files.move(shown, away): Unit)

      settlingEach(service, watchFolder)(_ => ())
      Files.exists(away) shouldBe true
      kept(second)
      memory(watchFolder) shouldBe Map("theirs.png" -> (State.Imported, 0))

      Files.move(away, shown)
      scanAndSettle(watchFolder)
      memory(watchFolder) shouldBe Map("theirs.png" -> (State.Final, 0))
      forgetExternalFolders()
    }
  }

  test("External folders added or redirected during a listing are listed too") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image, and an External folder that does not show it. As
     * that one's directory is listed, another External folder comes to show the image: it is added, or is moved there.
     *
     * Assertions:
     *
     * The image stays for good, as the External folder's.
     */
    for (isAdded <- List(true, false)) withClue(s"added: $isAdded: ") {
      val (dir, slow, shown) = (directory("watched"), directory("slow"), directory("shown"))
      val file = image(dir, "a.png", size = if (isAdded) 40 else 44)
      mirrored(file, shown, "a.png")
      for (other <- List(slow, shown)) textFile(other, "notes.txt")
      elsewhere(slow, name = s"Slow $isAdded")
      val library = addLibrary()
      val before = Option.unless(isAdded) {
        val elsewhere = directory("elsewhere")
        textFile(elsewhere, "notes.txt")
        in(library)(externalFolders.add(ExternalFolderSpec("Moved", elsewhere.toString)))
      }
      switchContextRepo(testContext.repository)
      val watchFolder = watch(dir, name = s"Phone $isAdded", deletesImported = true)
      scanAndSettle(watchFolder)
      val isDone = new AtomicBoolean(false)
      val service = listing(
        entry =>
          if (entry.startsWith(slow) && isDone.compareAndSet(false, true)) asAdmin(library) {
            before match {
              case Some(moved) => externalFolders.update(moved.persistedId, ExternalFolderSpec("Moved", shown.toString))
              case None => externalFolders.add(ExternalFolderSpec("Added", shown.toString))
            }
          }: Unit)

      settlingEach(service, watchFolder)(_ => ())

      isDone.get shouldBe true
      kept(file)
      memory(watchFolder) shouldBe Map("a.png" -> (State.Final, 0))
      forgetExternalFolders()
    }
  }

  test("An expired listing is refreshed to discover volumes mounted since the previous listing") {

    /**
     * Setup:
     *
     * An External folder on a symbolic link to a directory with a file of its own, and an image elsewhere. The check of whether
     * the image is the External folder's has listed the directory, and then the link is pointed at the image's directory.
     *
     * Assertions:
     *
     * If a listing is reused only for a few times as long as it took, the image is soon the External folder's.
     *
     * Edge cases:
     *
     * If one is reused for a minute, the image is in no External folder until then: the directory is not listed for each file.
     * But for a file that has been there only since that listing began, it is listed again.
     */
    val (shown, dir) = (directory("shown"), directory("watched"))
    textFile(shown, "notes.txt")
    val file = found(image(dir, "a.png"))
    for ((goodFor, isSeen) <- List(0.seconds -> true, 1.minute -> false)) withClue(s"$goodFor: ") {
      val link = symbolicLink(directory("links").resolve("link"), shown)
      elsewhere(link, name = s"Archive $goodFor")
      val files = ShownFiles(testApp, Listings(), goodFor)
      val since = Instant.now()

      files.verdictOn(file, since) shouldBe Verdict.NotShown
      Files.delete(link)
      symbolicLink(link, dir)
      if (isSeen) eventually(files.verdictOn(file, since) shouldBe Verdict.Shown(link))
      else {
        files.verdictOn(file, since) shouldBe Verdict.NotShown
        files.verdictOn(file, Instant.now()) shouldBe Verdict.Shown(link)
      }
      forgetExternalFolders()
    }
  }

  test("A listing that expires while another directory is listed is refreshed before file deletion is checked") {

    /**
     * Setup:
     *
     * Two External folders, one on a directory whose listing takes long, and one on a symbolic link to a directory that is listed
     * at once. While the first is still being listed, the link is pointed at the directory of an image. A listing is reused for a
     * moment, or for a few times as long as it took.
     *
     * Assertions:
     *
     * The image is the second External folder's.
     *
     * Edge cases:
     *
     * Nothing can be told about a file that has not rested yet, and nothing is listed for it.
     */
    val (slow, shown, dir) = (directory("slow"), directory("shown"), directory("watched"))
    val slowFile = textFile(slow, "notes.txt")
    textFile(shown, "notes.txt")
    val link = symbolicLink(directory("links").resolve("link"), shown)
    elsewhere(slow, name = "Slow")
    elsewhere(link, name = "Quick")
    val file = found(image(dir, "a.png"))
    val isLed = new AtomicBoolean(false)
    val listings = new Listings(looking = entry =>
      if (entry == slowFile && isLed.compareAndSet(false, true)) {
        Thread.sleep(500)
        Files.delete(link)
        symbolicLink(link, dir): Unit
      })
    val files = ShownFiles(testApp, listings, goodFor = 100.millis)

    files.verdictOn(file, since = Instant.now().plusSeconds(60)) shouldBe a[Verdict.Unknown]
    isLed.get shouldBe false
    files.verdictOn(file, since = Instant.now()) shouldBe Verdict.Shown(link)
  }

  test("A directory newly shared by another External folder is relisted and checked against both folders' remembered files") {

    /**
     * Setup:
     *
     * Two External folders of two Libraries, each on a directory with an image of its own. The second has scanned its directory.
     * The check of whether a file is an External folder's has listed both. The second one is then moved to the first one's
     * directory.
     *
     * Assertions:
     *
     * For a file that was in neither, the check is no longer conclusive: the directory has none of the files that the second one
     * remembers, so it may not be the intended one.
     */
    val List(first, second) = List("first", "second").map(directory(_)): @unchecked
    image(first, "a.png", size = 40)
    image(second, "b.png", size = 44)
    elsewhere(first, name = "First")
    val (moved, library) = elsewhere(second, name = "Second")
    for (_ <- 1 to 2) scanExternal(moved, library)
    val file = found(image(directory("watched"), "c.png", size = 48))
    val files = ShownFiles(testApp, Listings())
    val since = Instant.now()
    files.verdictOn(file, since) shouldBe Verdict.NotShown

    in(library)(externalFolders.update(moved.persistedId, ExternalFolderSpec("Second", first.toString)))

    files.verdictOn(file, since) shouldBe Verdict.Unknown(first, Const.ExternalFolder.FILES_LOST)
  }

  test("Files in an External folder are kept even if its scan skips them") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image that the External folder's directory has in
     * ".incoming", a name that no scan reads.
     *
     * Assertions:
     *
     * The image is imported and stays: nothing in that directory is deleted, including what the External folder leaves out.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val file = image(dir, "a.png")
    textFile(shown, "notes.txt")
    mirrored(file, shown, ".incoming/a.png")
    elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)

    kept(file)
    memory(watchFolder) shouldBe Map("a.png" -> (State.Final, 0))
  }

  test("A Watch folder deletes imported files and their empty directories when External folders hold none of those files") {

    /**
     * Setup:
     *
     * Two External folders, one of the same Library and one of another, each with files of its own, one of them in the
     * subdirectory "2026/trip". A Watch folder that deletes imported files, on a directory with "top.png", "2026/trip/a.png" and,
     * beside a file that stays, "kept/b.png".
     *
     * Assertions:
     *
     * The three images are imported and deleted, and so are the directories they leave empty. The Watch folder is available and
     * says nothing of files kept, and the External folders' directories are as they were.
     */
    val (dir, shown, other) = (directory("watched"), directory("shown"), directory("other"))
    List("top.png" -> 40, "2026/trip/a.png" -> 44, "kept/b.png" -> 48).foreach(image(dir, _, _))
    written(dir, "kept/.DS_Store", "finder".getBytes)
    image(shown, "2026/trip/c.png", size = 52)
    image(other, "d.png", size = 56)
    externalFolders.add(ExternalFolderSpec("Scans", shown.toString))
    elsewhere(other)
    val before = (contentsOf(shown), contentsOf(other))
    val watchFolder = watch(dir, deletesImported = true)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(3)

    tree(dir) shouldBe Set("kept/", "kept/.DS_Store")
    memory(watchFolder).values.toSet shouldBe Set((State.Handled, 0))
    watchFolders.getById(watchFolder.persistedId).statusReason shouldBe None
    isKeeping(watchFolder) shouldBe false
    (contentsOf(shown), contentsOf(other)) shouldBe before
  }

  test("A settled file is imported and kept until a fresh listing rules out an External copy") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image that a scan found a minute ago. An External folder
     * is there from the start, or is added once the image is in the import pipeline; or the Watch folder is told to delete only
     * then.
     *
     * Assertions:
     *
     * The scan imports the image, which stays, remembered as imported: a listing made a minute after the file was found may be
     * outdated, since a network mount may keep showing a directory as it was. The next scan, two minutes after the file was
     * found, deletes it and hands over nothing.
     *
     * Edge cases:
     *
     * Without an External folder a minute is enough to delete it.
     */
    val (minute, two) = (java.time.Duration.ofMinutes(1), java.time.Duration.ofMinutes(2))
    for ((when, n) <- List("from the start", "meanwhile", "told to delete meanwhile", "never").zipWithIndex)
      withClue(s"$when: ") {
        val (dir, shown) = (directory("watched"), directory("shown"))
        val file = image(dir, "a.png", size = 40 + 4 * n)
        textFile(shown, "notes.txt")
        val library = addLibrary()
        switchContextRepo(testContext.repository)
        if (n == 0 || n == 2) elsewhere(shown, name = s"Archive $n")
        val watchFolder = watch(dir, name = when, deletesImported = n != 2)
        scan(watchFolder)
        testContext.letWatchedFilesRest(minute)
        val arriving = pipelineThat {
          if (n == 1) asAdmin(library)(externalFolders.add(ExternalFolderSpec("Archive 1", shown.toString))): Unit
          if (n == 2) asAdmin(testContext.repository) {
            watchFolders.update(watchFolder.persistedId, WatchFolderSpec(when, dir.toString, deletesImported = true)): Unit
          }
        }

        try scan(watchFolder, arriving) shouldBe ScanResult.Scanned(1)
        finally arriving.shutdown()
        settle(watchFolder)
        if (n == 3) deleted(file)
        else {
          kept(file)
          memory(watchFolder) shouldBe Map("a.png" -> (State.Imported, 0))
          testContext.letWatchedFilesRest(two)
          scan(watchFolder) shouldBe ScanResult.Scanned(0)
          settle(watchFolder)
          deleted(file)
        }
        memory(watchFolder) shouldBe Map("a.png" -> (State.Handled, 0))
        forgetExternalFolders()
      }
  }

  test("Without an External folder, the second scan's import deletes the file as soon as it settles") {

    /**
     * Setup:
     *
     * A server with no External folder, and a Watch folder that deletes imported files, on a directory with an image in a
     * subdirectory.
     *
     * Assertions:
     *
     * The first scan remembers the image as seen, and the second one hands it over, after the usual rest. It is gone, with its
     * directory, and remembered as handled, once the stage that settles files has been told of it, on the thread that tells it.
     * No directory is listed for it and no thread is started.
     *
     * Edge cases:
     *
     * A file that was kept for an External folder that is now gone is deleted by the next scan.
     */
    val dir = directory("watched")
    image(dir, "trip/a.png")
    val watchFolder = watch(dir, deletesImported = true)
    scan(watchFolder) shouldBe ScanResult.Scanned(0)
    settle(watchFolder)
    memory(watchFolder) shouldBe Map("trip/a.png" -> (State.Seen, 0))
    testContext.letWatchedFilesRest(java.time.Duration.ofSeconds(6))
    val looked = new ConcurrentLinkedQueue[Path]()
    def threads: Set[Thread] =
      Thread.getAllStackTraces.keySet.asScala.toSet.filter(
        thread => List("watch-folder-deletions", "listings").contains(thread.getName))
    val before = threads

    val settlings = offeredBy(listing(looked.add(_): Unit), watchFolder)

    settlings should have size 1
    settlings.foreach(_())
    tree(dir) shouldBe empty
    memory(watchFolder) shouldBe Map("trip/a.png" -> (State.Handled, 0))
    looked.asScala shouldBe empty
    (threads -- before) shouldBe empty
    isKeeping(watchFolder) shouldBe false

    val later = image(dir, "later.png", size = 44)
    elsewhere(directory("empty"))
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    kept(later)
    forgetExternalFolders()
    scanAndSettle(watchFolder)
    deleted(later)
  }

  test("A Watch folder deletes no file that looks like one the app stores, whichever Library or store it may be of") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory of copies that stands for a mount of a bucket, as the server
     * sees nothing in common there. It has an original of the Library, and of a Library that this server does not know an
     * original, a Preview, the Preview of a later version and a Face image. It also has two files of a person's own: one named by
     * an ID in a directory of another name, and one in a directory named by its first two letters, which begin no ID. A second
     * Watch folder is on one of the directories that a store keeps its originals in.
     *
     * Assertions:
     *
     * The first is a duplicate, and all of the others are imported. Those that look stored stay, with one warning each,
     * remembered as final, so that no later scan reads them. The person's own are deleted.
     */
    def storedIn(dir: Path, suffix: String, size: Int): Path = {
      val id = BaseDao.genId
      image(dir, s"${id.take(2)}/$id$suffix", size)
    }
    val library = directory("library")
    val known = image(library, "known.png", size = 40)
    scanTwice(watch(library, name = "Library")) shouldBe ScanResult.Scanned(1)
    val dir = directory("watched")
    val own = copied(known, dir, testContext.storedOriginal(assetOf(known).get))
    val foreignLibrary = dir.resolve(BaseDao.genId)
    val foreign = List(
      (Const.DataStore.FILES, ".png", 44),
      (Const.DataStore.PREVIEW, ".webp", 48),
      (Const.DataStore.PREVIEW, "-c0123456789abcdef.webp", 52),
      (Const.DataStore.FACES, "-display.png", 56)
    ).map { case (kind, suffix, size) => storedIn(foreignLibrary.resolve(kind), suffix, size) }
    val inPart = storedIn(directory("files"), suffix = ".png", size = 60)
    val stored = own :: inPart :: foreign
    val others = List(image(dir, s"photos/${BaseDao.genId}", size = 64), image(dir, "be/beach.png", size = 68))
    val whole = watch(dir, deletesImported = true)
    val part = watch(inPart.getParent, name = "Part", deletesImported = true)

    val warnings = LoggedLine
      .during {
        scanTwice(whole) shouldBe ScanResult.Scanned(7)
        scanTwice(part) shouldBe ScanResult.Scanned(1)
      }
      .filter(_.level == Level.WARN)

    kept(stored*)
    deleted(others*)
    recorded(whole).groupMapReduce(_._2)(_ => 1)(_ + _) shouldBe Map(ImportOutcome.Duplicate -> 1, ImportOutcome.Imported -> 6)
    recorded(part).map(_._2) shouldBe List(ImportOutcome.Imported)
    (memory(whole) ++ memory(part)).values.map(_._1).count(_ == State.Final) shouldBe stored.size
    for (file <- stored) warnings.count(_.message.contains(file.toString)) shouldBe 1

    scanAndSettle(whole) shouldBe ScanResult.Scanned(0)
    scanAndSettle(part) shouldBe ScanResult.Scanned(0)
  }

  test("A Watch folder keeps imported and duplicate files until the store has the whole original") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with a new image and a copy of an asset's file. Before the two
     * settle, the stored originals of both assets go missing, get shorter or cannot be read. That is so on a server with no
     * External folder, and on one with an External folder that has neither file.
     *
     * Assertions:
     *
     * Both files stay, recorded as imported and as a duplicate, and remembered as imported with no attempt counted. Two more
     * scans hand over nothing and open no Import. Over all of it, each file has one warning, and the card does not say that an
     * External folder may need it.
     *
     * Once the originals are back, the next scan deletes both files.
     */
    val breaks = List[(String, Path => Unit)](
      ("missing", Files.delete(_)),
      ("shorter", stored => Files.write(stored, Files.readAllBytes(stored).dropRight(1)): Unit),
      ("unreadable", testContext.makeUnreadable(_))
    )
    for {
      ((state, break), n) <- breaks.zipWithIndex
      isBeside <- List(false, true)
    } withClue(s"$state, beside an External folder: $isBeside: ") {
      val name = s"$state $isBeside"
      val library = directory("library")
      val known = image(library, "known.png", size = 40 + 4 * n)
      scanTwice(watch(library, name = s"Library $name")) shouldBe ScanResult.Scanned(1)
      val dir = directory("watched")
      val files = List(Files.copy(known, dir.resolve("copy.png")), image(dir, "new.png", size = 60 + 4 * n))
      if (isBeside) {
        val shown = directory("shown")
        textFile(shown, "notes.txt")
        elsewhere(shown, name = s"Archive $name"): Unit
      }
      val watchFolder = watch(dir, name = name, deletesImported = true)
      scanAndSettle(watchFolder)
      val service = new WatchFolderService(testApp)

      val warnings = LoggedLine.capturing {
        lines =>
          val settlings = offeredBy(service, watchFolder)
          val stored = files.map(file => testContext.storedFile(assetOf(file).get))
          val originals = stored.map(Files.readAllBytes)
          stored.foreach(break)
          settlings should have size 2
          settlings.foreach(_())
          def settled(): Unit = eventually(testContext.isWatchFolderWorking(watchFolder.persistedId, service) shouldBe false)
          settled()

          for (_ <- 1 to 2) {
            kept(files*)
            memory(watchFolder) shouldBe Map("copy.png" -> (State.Imported, 0), "new.png" -> (State.Imported, 0))
            service.cards().find(_.watchFolder.id == watchFolder.id).get.isKeeping shouldBe false
            offeredBy(service, watchFolder) shouldBe empty
            settled()
          }
          kept(files*)
          recorded(watchFolder).map(file => (file._1, file._2)) shouldBe
            List(("copy.png", ImportOutcome.Duplicate), ("new.png", ImportOutcome.Imported))
          val warned = lines().filter(_.level.isGreaterOrEqual(Level.WARN)).map(_.message)

          for ((file, bytes) <- stored.zip(originals)) {
            Files.deleteIfExists(file)
            Files.write(file, bytes)
          }
          offeredBy(service, watchFolder) shouldBe empty
          settled()
          warned
      }

      for (file <- files) warnings.count(_.contains(file.toString)) shouldBe 1
      deleted(files*)
      memory(watchFolder).values.toSet shouldBe Set((State.Handled, 0))
      forgetExternalFolders()
    }
  }

  test("Open pages hear that a kept file waits for the store and no longer for an External folder") {

    /**
     * Setup:
     *
     * An External folder with an image in "private", which the server may not read. A Watch folder that deletes imported files
     * has imported an image and keeps it, as the External folder may have it. The stored original then goes missing, and
     * "private" can be read again.
     *
     * Assertions:
     *
     * A scan finds that the External folder does not have the file, which stays for its original. The last change announced comes
     * after the card has stopped naming an External folder.
     *
     * Edge cases:
     *
     * The listing ends after the scan has, so the change that the scan announces as it ends comes too early to tell.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    image(shown, "private/secret.png", size = 40): Unit
    val (archive, library) = elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)
    val file = image(dir, "own.png", size = 44)
    @volatile var isListable = CountDownLatch(0)
    val service = listing(_ => isListable.await())
    def isKeepingNow: Boolean = service.cards().find(_.watchFolder.id == watchFolder.id).get.isKeeping
    def settled(): Unit = eventually(testContext.isWatchFolderWorking(watchFolder.persistedId, service) shouldBe false)

    for (_ <- 1 to 2) scanExternal(archive, library)
    withPermissions("---------", shown.resolve("private")) {
      scanExternal(archive, library)
      scanAndSettle(watchFolder)
      offeredBy(service, watchFolder).foreach(_())
      settled()
    }
    isKeepingNow shouldBe true

    Files.delete(testContext.storedFile(assetOf(file).get))
    val announced = new ConcurrentLinkedQueue[Boolean]()
    // It is called on threads that know no Library
    service.onChange(_ => RequestContext.repository.withValue(Some(testContext.repository))(announced.add(isKeepingNow)): Unit)
    // A listing that failed is good for a moment, so a scan may still go by it
    eventually {
      isListable = CountDownLatch(1)
      try offeredBy(service, watchFolder) shouldBe empty
      finally isListable.countDown()
      settled()
      isKeepingNow shouldBe false
    }
    announced.asScala.last shouldBe false
    kept(file)
  }

  test("A file is kept if its asset is purged while External folders are listed for it") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image, and an External folder that does not have it. As
     * the External folder's directory is listed for the image, its new asset is moved to the Trash and purged.
     *
     * Assertions:
     *
     * The image stays, remembered as imported. The next scan finds that the Library has it no longer, so the one after imports it
     * again.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val file = image(dir, "a.png")
    textFile(shown, "notes.txt")
    elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val repository = testContext.repository
    val isDone = new AtomicBoolean(false)

    settlingEach(
      listing(
        _ =>
          if (isDone.compareAndSet(false, true)) asAdmin(repository) {
            val assetIds = Set(assetOf(file).get.persistedId)
            testApp.service.library.recycleAssets(assetIds)
            testApp.service.purge.purgeSelectedAssets(assetIds) shouldBe 1
          }),
      watchFolder
    )(_ => ())

    isDone.get shouldBe true
    kept(file)
    memory(watchFolder) shouldBe Map("a.png" -> (State.Imported, 0))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    memory(watchFolder) shouldBe Map("a.png" -> (State.Seen, 0))
    kept(file)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    recorded(watchFolder).map(_._2) shouldBe List.fill(2)(ImportOutcome.Imported)
  }

  test("Its source file is deleted only while a version holds the content") {

    /**
     * Setup:
     *
     * An asset with two versions, and a Watch folder that deletes imported files, on a directory with a copy of the file of each.
     * An External folder has neither. When the copies settle, the stored file of the older version is missing. As the External
     * folder's directory is listed for the copy of the latest version, that version is deleted.
     *
     * Assertions:
     *
     * Both copies stay, though the asset is there with the file of its latest version. Once the older version's file is back, the
     * next scan deletes its copy. The other copy still stays, and is deleted only once it is imported again.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    textFile(shown, "notes.txt")
    elsewhere(shown)
    val (older, newer) = (image(dir, "1.png", size = 40), image(dir, "2.png", size = 44))
    val imported = testContext.addFile("photo.png", Files.readAllBytes(older))
    val latest = testContext.addVersion(imported, Files.readAllBytes(newer))
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val repository = testContext.repository
    val away = directory("away").resolve("1.png")
    Files.move(testContext.storedFile(imported), away)
    val isDone = new AtomicBoolean(false)

    settlingEach(
      listing(_ => if (isDone.compareAndSet(false, true)) asAdmin(repository)(deleteLatestVersion(latest, former = imported))),
      watchFolder
    )(_ => ())

    isDone.get shouldBe true
    recorded(watchFolder).map(_._2) shouldBe List.fill(2)(ImportOutcome.Duplicate)
    kept(older, newer)

    Files.move(away, testContext.storedFile(imported))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    deleted(older)
    kept(newer)
    memory(watchFolder) shouldBe Map("1.png" -> (State.Handled, 0), "2.png" -> (State.Seen, 0))

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    recorded(watchFolder).last._2 shouldBe ImportOutcome.Imported
    deleted(newer)
  }

  test("External folder listings delay deletion without delaying imports, and scans do not extend the wait") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image that was imported and kept while an External
     * folder's directory was away. The directory is back, and its listing hangs. An image has arrived in the Watch folder's
     * directory since.
     *
     * Assertions:
     *
     * While the listing hangs, the scan ends with the new image handed over, and three more scans of the Watch folder end too. No
     * more than the two images wait, and the directory is listed once.
     *
     * Once the listing goes on, both images are deleted without another scan.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val first = image(dir, "first.png", size = 40)
    textFile(shown, "notes.txt")
    elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)
    val away = shown.resolveSibling(s"${shown.getFileName}-away")
    Files.move(shown, away)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    kept(first)
    val arrived = image(dir, "arrived.png", size = 44)
    scanAndSettle(watchFolder)
    Files.move(away, shown)
    val release = new CountDownLatch(1)
    val listed = new AtomicInteger()
    val service = listing(
      entry =>
        if (entry == shown) {
          listed.incrementAndGet()
          release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS): Unit
        })
    def waiting: Int = testContext.filesInFlight(watchFolder.persistedId, service)

    try {
      val settlings = offeredBy(service, watchFolder)
      settlings should have size 1
      settlings.foreach(_())
      assetOf(arrived) should not be empty
      for (_ <- 1 to 3) Await.result(service.scan(watchFolder.persistedId), 10.seconds) shouldBe ScanResult.Scanned(0)
      eventually(listed.get shouldBe 1)
      waiting shouldBe 2
      kept(first, arrived)
    } finally release.countDown()

    eventually(waiting shouldBe 0)
    deleted(first, arrived)
    listed.get shouldBe 1
  }

  test("One listing serves every Watch folder, and a failed External folder listing is retried first") {

    /**
     * Setup:
     *
     * Four Watch folders that delete imported files, each on a directory with two images, and an External folder with a file of
     * its own.
     *
     * Assertions:
     *
     * The directory is listed once for all the files of the four, which are found before, and they are deleted.
     *
     * Edge cases:
     *
     * With another External folder whose directory is away, and one more image in each, the files are imported and kept. Further
     * scans of the four do not list the directory of the first one again, while the other's is away.
     */
    val shown = directory("shown")
    textFile(shown, "notes.txt")
    elsewhere(shown)
    val listed = new AtomicInteger()
    val service = listing(entry => if (entry == shown) listed.incrementAndGet(): Unit)
    val dirs = List.fill(4)(directory("watched"))
    for ((dir, n) <- dirs.zipWithIndex; at <- 0 to 1) image(dir, s"$at.png", size = 40 + 8 * n + 4 * at)
    val phones = dirs.zipWithIndex.map((dir, n) => watch(dir, name = s"Phone $n", deletesImported = true))
    phones.foreach(scanAndSettle)

    phones.foreach(settlingEach(service, _)(_ => ()))
    dirs.map(tree(_)) shouldBe List.fill(4)(Set.empty)
    listed.get shouldBe 1

    for ((dir, n) <- dirs.zipWithIndex) image(dir, "more.png", size = 100 + 4 * n)
    phones.foreach(scanAndSettle)
    elsewhere(directory("empty"), name = "Away")
    listed.set(0)
    phones.foreach(settlingEach(service, _)(_ => ()))
    for (_ <- 1 to 3; watchFolder <- phones) {
      Await.result(service.scan(watchFolder.persistedId), 60.seconds) shouldBe ScanResult.Scanned(0)
      eventually(testContext.isWatchFolderWorking(watchFolder.persistedId, service) shouldBe false)
      // So that no earlier listing is evidence
      testContext.letWatchedFilesRest()
    }
    listed.get should be <= 1
    dirs.map(tree(_)) shouldBe List.fill(4)(Set("more.png"))
  }

  test("An External folder's symbolic link protects a file of the same name across protocols") {

    /**
     * Setup:
     *
     * An External folder with a file of its own and the symbolic link "Link.png", which leads to an image elsewhere. A Watch
     * folder that deletes imported files, on a directory with "link.png", as a server that follows links shows the link by SMB,
     * and an image of its own.
     *
     * Assertions:
     *
     * Both are imported. The Watch folder's own is deleted, and "link.png" stays for now: deleting it may delete the link.
     */
    val (dir, shown, beyond) = (directory("watched"), directory("shown"), directory("beyond"))
    val link = image(dir, "link.png", size = 40)
    val own = image(dir, "own.png", size = 44)
    textFile(shown, "notes.txt")
    symbolicLink(shown.resolve("Link.png"), image(beyond, "real.png", size = 48))
    elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)

    deleted(own)
    kept(link)
    memory(watchFolder) shouldBe Map("link.png" -> (State.Imported, 0), "own.png" -> (State.Handled, 0))
    isKeeping(watchFolder) shouldBe true
  }

  test("Deletion rechecks where the External folders and the Backups are") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with four images, "1.png" to "4.png", and one in the
     * subdirectory "backups", and an External folder "Archive" that shows "4.png". Once "1.png" is deleted, and "Archive" listed
     * for it, another External folder is added that shows "2.png". Once that image is settled, the new one is edited to a
     * directory that shows "3.png". Once that is, "Archive" is gone. Before the last image is settled, the path that the Backups
     * go to leads to its subdirectory.
     *
     * Assertions:
     *
     * "2.png" and "3.png" stay, each shown by the time it was to be deleted, and "4.png", which none shows any more, is deleted.
     * The image in the directory of the Backups stays.
     */
    val dir = directory("watched")
    val List(first, second, third, fourth) = (1 to 4).toList.map(n => image(dir, s"$n.png", size = 40 + 4 * n)): @unchecked
    val amongBackups = image(dir, "backups/5.png", size = 60)
    val List(shown, added, edited) = List("shown", "added", "edited").map(directory(_)): @unchecked
    backUpTo(directory("backups"))
    for ((file, dir) <- List(fourth -> shown, second -> added, third -> edited)) mirrored(file, dir, file.getFileName.toString)
    val (archive, _) = elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    var other = Option.empty[(ExternalFolder, Repository)]

    settlingEach(new WatchFolderService(testApp), watchFolder) {
      case 1 =>
        deleted(first)
        other = Some(elsewhere(added, name = "Added"))
      case 2 =>
        val (externalFolder, library) = other.get
        in(library)(externalFolders.update(externalFolder.persistedId, ExternalFolderSpec("Added", edited.toString))): Unit
      case 3 =>
        testApp.txManager.withTransaction {
          update("UPDATE folder SET external_folder_id = NULL WHERE external_folder_id = ?", archive.persistedId)
          update("DELETE FROM external_folder WHERE id = ?", archive.persistedId)
        }: Unit
      case 4 =>
        testApp.txManager.withTransaction(update("UPDATE backup SET destination = ?", amongBackups.getParent.toString)): Unit
    }

    kept(second, third, amongBackups)
    deleted(first, fourth)
    memory(watchFolder).map((relPath, remembered) => relPath -> remembered._1) shouldBe
      Map(
        "1.png" -> State.Handled,
        "2.png" -> State.Final,
        "3.png" -> State.Final,
        "4.png" -> State.Handled,
        "backups/5.png" -> State.Handled)
  }

  test("An unresponsive External folder delays deletion while imports continue") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with two images, one of which an External folder shows. The walk
     * of that one's directory hangs, as on a mount whose server is gone. The test's Watch folders wait only a moment for a
     * stalled walk.
     *
     * Assertions:
     *
     * Both images are imported and stay. While they wait for the directory, the stage that settles files goes on: it is told of
     * each at once. Two more scans hand over nothing, and no other walk of the directory begins.
     *
     * Once it answers, the next scan has the one deleted and the other kept as the External folder's.
     */
    val (dir, shown) = (directory("watched"), directory("shown"))
    val (theirs, own) = (image(dir, "theirs.png", size = 40), image(dir, "own.png", size = 44))
    val hung = mirrored(theirs, shown, "theirs.png")
    elsewhere(shown)
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val release = new CountDownLatch(1)
    val walks = new AtomicInteger()
    val service = new WatchFolderService(testApp) {
      override protected val listings: Listings = new Listings(
        stall = 500.millis,
        looking = at =>
          if (at == hung) {
            walks.incrementAndGet()
            release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS): Unit
          })
    }

    try {
      settlingEach(service, watchFolder)(_ => ())
      kept(theirs, own)
      memory(watchFolder).values.toSet shouldBe Set((State.Imported, 0))
      service.cards().map(_.isKeeping) shouldBe List(true)

      for (_ <- 1 to 2) Await.result(service.scan(watchFolder.persistedId), 60.seconds) shouldBe ScanResult.Scanned(0)
      walks.get shouldBe 1
    } finally release.countDown()

    eventually {
      settlingEach(service, watchFolder)(_ => ())
      memory(watchFolder) shouldBe Map("own.png" -> (State.Handled, 0), "theirs.png" -> (State.Final, 0))
    }
    deleted(own)
    kept(theirs)
    service.cards().map(_.isKeeping) shouldBe List(false)
  }

  test("Pausing, disabling deletion or stopping a Watch folder during a listing prevents deletion") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image, and an External folder that does not show it. As
     * the External folder's directory is listed, the Watch folder is paused, or edited to delete nothing, or the scans are
     * stopped, as the server stops.
     *
     * Assertions:
     *
     * The image is imported and stays, remembered as imported. Once the Watch folder is resumed, is set to delete again, or is
     * scanned after the next start, a scan has the image deleted.
     *
     * Edge cases:
     *
     * While deletion is off, a scan leaves the image.
     */
    for (meanwhile <- List("paused", "edited", "stopped")) withClue(s"$meanwhile: ") {
      val (dir, shown) = (directory("watched"), directory("shown"))
      val file = image(dir, "a.png")
      textFile(shown, "notes.txt")
      elsewhere(shown, name = s"Archive ($meanwhile)")
      val watchFolder = watch(dir, name = meanwhile, deletesImported = true)
      val id = watchFolder.persistedId
      scanAndSettle(watchFolder)
      def edit(deletesImported: Boolean): Unit =
        watchFolders.update(id, WatchFolderSpec(meanwhile, dir.toString, deletesImported = deletesImported)): Unit
      val isDone = new AtomicBoolean(false)
      val repository = testContext.repository
      val service: WatchFolderService = new WatchFolderService(testApp) {
        override protected val listings: Listings = new Listings(looking = _ =>
          if (isDone.compareAndSet(false, true)) meanwhile match {
            case "paused" => asAdmin(repository)(watchFolders.pause(id))
            case "edited" => asAdmin(repository)(edit(deletesImported = false))
            case "stopped" => stop()
          })
      }

      settlingEach(service, watchFolder)(_ => ())

      isDone.get shouldBe true
      kept(file)
      memory(watchFolder) shouldBe Map("a.png" -> (State.Imported, 0))
      if (meanwhile == "paused") watchFolders.resume(id)
      if (meanwhile == "edited") {
        scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
        kept(file)
        edit(deletesImported = true)
      }
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
      deleted(file)
    }
  }
}
