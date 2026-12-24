package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.text.Normalizer
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Settings
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256

/**
 * What happens to an External folder's assets when their files are moved or renamed in its directory: each follows its file,
 * keeping all that the Library holds of it, and none is removed or imported again.
 */
@DoNotDiscover class ExternalFolderMoveTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  /** Moves a file or a directory within the directory, creating the target's parents */
  private def move(dir: Path, from: String, to: String): Unit = {
    Files.createDirectories(dir.resolve(to).getParent)
    Files.move(dir.resolve(from), dir.resolve(to)): Unit
  }

  private def liveIds: Set[String] = allAssets.filterNot(_.isRecycled).map(_.persistedId).toSet

  /** Checks that `work` leaves the External folder's number of Imports unchanged */
  private def withoutAnImport[T](archive: ExternalFolder)(work: => T): T = {
    val before = importsOf(archive).map(_.id)
    val result = work
    importsOf(archive).map(_.id) shouldBe before
    result
  }

  test("An asset follows a renamed or moved file or directory and keeps its Library metadata") {

    /**
     * Setup:
     *
     * An External folder with four assets, each in an album and a Location, with a metadata value, an Edit and a Face of two
     * people. Then one file is renamed, one moved to another directory, and the directory of the other two renamed.
     *
     * Assertions:
     *
     * The first scan that finds the new paths updates each asset from its file: the name, the folder that mirrors the directory,
     * the words it is found by, and the original that is served. Its ID, what the Library holds of it, its Preview and the stats
     * are unchanged. No file is in an Import, and a move is logged at DEBUG. The folders that mirrored the old directories are no
     * longer listed, and the sweep of spent folders deletes them. Further scans find nothing to do.
     *
     * Edge cases:
     *
     * No scan writes to the directory. A file that returns to a directory whose folder was deleted is in that folder again.
     */
    val dir = directory()
    val paths = List("beach.png", "Trips/tram.png", "Pets/cat.png", "Pets/dog.png")
    for ((path, n) <- paths.zipWithIndex) image(dir, path, size = 40 + n)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(4)
    val before = paths.map(path => path -> assetAt(archive, path)).toMap
    before.values.foreach(workOn)
    val work = before.view.mapValues(asset => workOf(asset.persistedId)).toMap
    val previews = paths.map(path => path -> Sha256.hex(assets.getPreview(before(path).persistedId).data)).toMap
    val stats = storedStats

    val now = Map(
      "beach.png" -> "coast.png",
      "Trips/tram.png" -> "2026/Lisbon/tram.png",
      "Pets/cat.png" -> "Animals/cat.png",
      "Pets/dog.png" -> "Animals/dog.png")
    move(dir, "beach.png", "coast.png")
    move(dir, "Trips/tram.png", "2026/Lisbon/tram.png")
    move(dir, "Pets", "Animals")
    Files.delete(dir.resolve("Trips"))
    val onDisk = aged(dir)

    withoutAnImport(archive) {
      val lines = LoggedLine.during(scanAndSettle(archive) shouldBe ScanResult.Scanned(0))
      lines.count(line => line.level == Level.DEBUG && line.message.contains("went with its file")) shouldBe 4
      lines.filter(line => line.level.isGreaterOrEqual(Level.INFO) && line.message.contains("png")) shouldBe empty
      originalsOf(archive) shouldBe before.map((path, asset) => asset.persistedId -> now(path))
      scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    }

    for ((path, to) <- now) withClue(s"$path to $to: ") {
      val (asset, was) = (assets.getById(before(path).persistedId), before(path))
      asset.fileName shouldBe dir.resolve(to).getFileName.toString
      placeOf(asset) shouldBe "Archive" :: to.split("/").toList.init
      testContext.originalChecksum(asset) shouldBe Some(Sha256.hex(dir.resolve(to)))
      (asset.checksum, asset.isRecycled, asset.isTriaged, asset.externalFolderId) shouldBe (
        was.checksum,
        false,
        false,
        archive.id)
      workOf(asset.persistedId) shouldBe work(path)
      work(path).forall((_, values) => values.nonEmpty) shouldBe true
      Sha256.hex(assets.getPreview(asset.persistedId).data) shouldBe previews(path)
      searchWordsOf(asset.persistedId) should contain(asset.fileName.stripSuffix(".png"))
    }
    searchWordsOf(before("beach.png").persistedId) should not contain "beach"
    memory(archive) shouldBe now.values.map(_ -> (State.Indexed, 0)).toMap
    allAssets.map(_.persistedId).toSet shouldBe before.values.map(_.persistedId).toSet
    storedStats shouldBe stats
    mirroredFolders(archive) shouldBe Set("2026", "Lisbon", "Animals")
    contentsOf(dir) shouldBe onDisk

    (testApp.service.folder.getAll.map(_.name) should contain).allOf("Trips", "Pets")
    testApp.service.folder.deleteSpent() shouldBe 2
    (testApp.service.folder.getAll.map(_.name) should contain).noneOf("Trips", "Pets")
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    contentsOf(dir) shouldBe onDisk

    move(dir, "Animals/cat.png", "cat.png")
    move(dir, "Animals/dog.png", "dog.png")
    scanTwice(archive)
    mirroredFolders(archive) shouldBe Set("2026", "Lisbon")
    move(dir, "dog.png", "Animals/dog.png")
    scanTwice(archive)
    placeOf(assetAt(archive, "Animals/dog.png")) shouldBe List("Archive", "Animals")
    assetAt(archive, "Animals/dog.png").id shouldBe before("Pets/dog.png").id
  }

  test("Renaming a directory tree in one operation creates no removals or Imports, regardless of size") {

    /**
     * Setup:
     *
     * An External folder with 24 assets in three directories of a tree, and a text file in each, with a removal limit of 5. The
     * top directory is renamed.
     *
     * Assertions:
     *
     * After two scans the assets are the same, each with its file. The External folder is available and was never on a Removal
     * hold, and no asset's file is in an Import. The text files are in one, as new files, and the old paths are forgotten.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "5") {
      val dir = directory()
      val paths = for (year <- 2024 to 2026; n <- 1 to 8) yield s"$year/$n.png"
      for ((path, n) <- paths.zipWithIndex) image(dir, s"Photos/$path", size = 30 + n)
      for (year <- 2024 to 2026) textFile(dir, s"Photos/$year/notes.txt")
      val archive = external(dir)
      scanTwice(archive) shouldBe ScanResult.Scanned(27)
      val before = originalsOf(archive)

      move(dir, "Photos", "Family/Archive of photos")
      val held = LoggedLine.during {
        scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
        statusOf(archive) shouldBe ExternalFolderStatus.Available
        scanAndSettle(archive) shouldBe ScanResult.Scanned(3)
      }

      originalsOf(archive) shouldBe before.view.mapValues(_.replace("Photos/", "Family/Archive of photos/")).toMap
      statusOf(archive) shouldBe ExternalFolderStatus.Available
      held.filter(_.message.contains("Removal hold")) shouldBe empty
      memory(archive).keySet.filter(_.startsWith("Photos/")) shouldBe empty
      recorded(archive).map(_._1).filter(_.startsWith("Family")).toSet shouldBe
        (2024 to 2026).map(year => s"Family/Archive of photos/$year/notes.txt").toSet
      mirroredFolders(archive) shouldBe Set("Family", "Archive of photos", "2024", "2025", "2026")
    }
  }

  test("Changing only the case or accents in a path preserves the asset and updates its folder name from disk") {

    /**
     * Setup:
     *
     * An External folder with three assets: one in "Trips", one in "Café" and one at the top. Then "Trips" is renamed "TRIPS",
     * the file in it and the one at the top change case too, and "Café" is renamed to the same name with its accent as a separate
     * character. A file system that ignores such differences, like macOS's, finds each file by its old path too.
     *
     * Assertions:
     *
     * After two scans each asset has its file under its new name, in the same folder, which now has the directory's name. Nothing
     * is imported, and no asset is added or removed.
     *
     * Edge cases:
     *
     * Two directories whose names share a name key are one folder. Moving a file from one to the other keeps the folder's name,
     * which is that of a directory that still exists.
     */
    val dir = directory()
    for ((path, n) <- List("Trips/tram.png", "Café/cup.png", "beach.png").zipWithIndex) image(dir, path, size = 40 + n)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(3)
    val List(tram, cup, beach) = List("Trips/tram.png", "Café/cup.png", "beach.png").map(assetAt(archive, _)): @unchecked

    // Through another name, as a case-only rename may do nothing
    def rename(from: String, to: String): Unit = {
      move(dir, from, s"$from-meanwhile")
      move(dir, s"$from-meanwhile", to)
    }
    rename("Trips", "TRIPS")
    rename("TRIPS/tram.png", "TRIPS/Tram.PNG")
    rename("beach.png", "Beach.png")
    rename("Café", Normalizer.normalize("Café", Normalizer.Form.NFD))
    withoutAnImport(archive)(scanTwice(archive) shouldBe ScanResult.Scanned(0))

    val namesOnDisk = contentsOf(dir).keySet
    val originals = originalsOf(archive)
    originals.keySet shouldBe Set(tram, cup, beach).map(_.persistedId)
    originals.values.toSet.subsetOf(namesOnDisk) shouldBe true
    originals(tram.persistedId) shouldBe "TRIPS/Tram.PNG"
    assets.getById(tram.persistedId).fileName shouldBe "Tram.PNG"
    assets.getById(beach.persistedId).fileName shouldBe "Beach.png"
    for ((asset, name) <- List(tram -> "TRIPS", cup -> originals(cup.persistedId).split("/").head)) {
      assets.getById(asset.persistedId).folderId shouldBe asset.folderId
      testApp.service.folder.getById(asset.folderId).name shouldBe name
    }
    mirroredFolders(archive) should have size 2

    image(dir, "Pets/cat.png", size = 60)
    image(dir, "Pets/dog.png", size = 61)
    scanTwice(archive)
    val wide = "Ｐｅｔｓ"
    move(dir, "Pets/dog.png", s"$wide/dog.png")
    scanTwice(archive)
    val dog = assetAt(archive, s"$wide/dog.png")
    dog.folderId shouldBe assetAt(archive, "Pets/cat.png").folderId
    placeOf(dog) shouldBe List("Archive", "Pets")
  }

  test("When identical files move together, the original retains its asset and the copy stays a duplicate") {

    /**
     * Setup:
     *
     * An External folder with an asset of "Trips/b.png" and a copy of the file, "Trips/c.png", found after it. "Trips" is
     * renamed.
     *
     * Assertions:
     *
     * The asset has the file of its name in the new directory. The other is recorded in an Import as already in the Library. Once
     * the original is deleted, the copy takes over the asset, which is neither removed nor created again.
     */
    val dir = directory()
    val original = image(dir, "Trips/b.png")
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(1)
    Files.copy(original, dir.resolve("Trips/a.png"))
    scanTwice(archive) shouldBe ScanResult.Scanned(1)
    val asset = assetAt(archive, "Trips/b.png")
    memory(archive)("Trips/a.png") shouldBe (State.Duplicate, 0)

    move(dir, "Trips", "Travel")
    scanTwice(archive) shouldBe ScanResult.Scanned(1)
    originalsOf(archive) shouldBe Map(asset.persistedId -> "Travel/b.png")
    memory(archive) shouldBe Map("Travel/a.png" -> (State.Duplicate, 0), "Travel/b.png" -> (State.Indexed, 0))

    Files.delete(dir.resolve("Travel/b.png"))
    withoutAnImport(archive)(scanTwice(archive))
    originalsOf(archive) shouldBe Map(asset.persistedId -> "Travel/a.png")
    allAssets.map(_.id) shouldBe List(asset.id)
  }

  test("An asset switches to an older duplicate only once its original is confirmed missing") {

    /**
     * Setup:
     *
     * An External folder with an asset that has work done on it, and a copy of its file that an earlier scan found. The file
     * goes, as when a program deletes it before saving it again, and is back with other content by the next scan. Later it is
     * deleted for good.
     *
     * Assertions:
     *
     * The first scan that misses the file leaves the asset where it is, so once the file is back it is still the asset's
     * original, as a changed one. Once it is gone for good, the asset has the copy and keeps all its work.
     */
    val dir = directory()
    val photo = image(dir, "photo.png")
    Files.copy(photo, Files.createDirectories(dir.resolve("copies")).resolve("photo.png"))
    val archive = external(dir)
    Files.move(dir.resolve("copies"), dir.resolveSibling(s"${dir.getFileName}-copies"))
    scanTwice(archive)
    Files.move(dir.resolveSibling(s"${dir.getFileName}-copies"), dir.resolve("copies"))
    scanTwice(archive)
    val asset = assetAt(archive, "photo.png")
    workOn(asset)
    val work = workOf(asset.persistedId)
    val content = Files.readAllBytes(photo)

    Files.delete(photo)
    scan(archive)
    originalsOf(archive) shouldBe Map(asset.persistedId -> "photo.png")
    Files.write(photo, IntegrationTestUtil.generateRandomImagBytesBgr(60))
    scanAndSettle(archive)
    originalsOf(archive) shouldBe Map(asset.persistedId -> "photo.png")
    memory(archive)("photo.png") shouldBe (State.Changed, 0)
    Files.write(photo, content)
    scanTwice(archive)
    memory(archive)("photo.png") shouldBe (State.Indexed, 0)

    Files.delete(photo)
    scanTwice(archive)
    originalsOf(archive) shouldBe Map(asset.persistedId -> "copies/photo.png")
    workOf(asset.persistedId) shouldBe work
  }

  test("Swapping file names swaps the asset paths, and overwriting a file leaves its asset marked missing") {

    /**
     * Setup:
     *
     * An External folder with six assets. Two of their files swap names. Another is moved over a third, whose content is then
     * lost.
     *
     * Assertions:
     *
     * By the first scan, each of the two assets has the file with its own content, under the other's name, and keeps its work,
     * and the asset of the file that was moved over the other still has that file. The one whose content is lost stays for now,
     * as one whose file is gone, and later scans remove only it.
     */
    val dir = directory()
    val paths = List("a.png", "b.png", "over.png", "under.png", "x.png", "y.png")
    for ((path, n) <- paths.zipWithIndex) image(dir, path, size = 40 + n)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(6)
    val List(a, b, over, under) = paths.take(4).map(assetAt(archive, _)): @unchecked
    List(a, b).foreach(workOn)
    val work = List(a, b).map(asset => workOf(asset.persistedId))

    move(dir, "a.png", "meanwhile")
    move(dir, "b.png", "a.png")
    move(dir, "meanwhile", "b.png")
    Files.move(dir.resolve("over.png"), dir.resolve("under.png"), StandardCopyOption.REPLACE_EXISTING)
    withoutAnImport(archive)(scanAndSettle(archive) shouldBe ScanResult.Scanned(0))

    val originals = originalsOf(archive)
    (originals(a.persistedId), originals(b.persistedId), originals(over.persistedId)) shouldBe ("b.png", "a.png", "under.png")
    List(a, b, over).map(asset => assets.getById(asset.persistedId).fileName) shouldBe List("b.png", "a.png", "under.png")
    List(a, b).map(asset => workOf(asset.persistedId)) shouldBe work
    for (asset <- List(a, b, over))
      testContext.originalChecksum(assets.getById(asset.persistedId)) shouldBe Some(asset.checksum)
    assets.getById(under.persistedId).isRecycled shouldBe false
    testContext.originalChecksum(under) shouldBe None

    scanTwice(archive)
    originalsOf(archive).keySet shouldBe originals.keySet - under.persistedId
  }

  test("An asset follows a moved file discovered on a later scan") {

    /**
     * Setup:
     *
     * An External folder with two assets. The file of one leaves its directory before a scan and appears in another one after it,
     * as when a network mount refreshes the listing of one directory and not the other. A second, new file has the same size.
     *
     * Assertions:
     *
     * The next scan finds the file and gives it to the asset, though it was missing long enough to be removed. The other new file
     * is read too, as it has the same size. Its content differs, so the following scan imports it, once it has rested.
     */
    val dir = directory()
    image(dir, "a.png")
    image(dir, "b.png", size = 50)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(2)
    val asset = assetAt(archive, "a.png")

    val away = directory("away").resolve("a.png")
    Files.move(dir.resolve("a.png"), away)
    scanAndSettle(archive)
    Files.move(away, Files.createDirectories(dir.resolve("Trips")).resolve("a.png"))
    image(dir, "new.png")
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    originalsOf(archive)(asset.persistedId) shouldBe "Trips/a.png"
    memory(archive)("new.png") shouldBe (State.Seen, 0)

    scanAndSettle(archive) shouldBe ScanResult.Scanned(1)
    recorded(archive).map(_._1) should not contain "Trips/a.png"
    assetAt(archive, "new.png").id should not be asset.id
  }

  test("An asset move and rename can commit concurrently with renaming its owner") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder with "a/1.png" and "b/2.png", both assets of the suite's Admin, and "a/1.png" moved to
     * "b/3.png" since. A third transaction holds the folder that mirrors "b" while a scan waits to move the asset into it; then
     * another Admin renames the suite's Admin, which rewrites the importer records of their assets and waits for the one the scan
     * holds; then the folder is released (`workWhileHolding`).
     *
     * Assertions:
     *
     * Both commit: the asset is in the folder of "b" under its new name, and its importer record has the account's new name.
     *
     * Edge cases:
     *
     * The scan writes the asset's row once, its folder and its name together, so it share-locks no account that the rename holds
     * (**Lock order**).
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    image(dir, "a/1.png")
    image(dir, "b/2.png", size = 50)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(2)
    val (asset, beside) = (assetAt(archive, "a/1.png"), assetAt(archive, "b/2.png"))
    move(dir, "a/1.png", "b/3.png")
    val users = testApp.service.user
    val actor = testContext.persistAdmin()
    val renamed = admin.copy(name = s"Renamed ${altitude.core.util.Util.randomStr(6)}")
    val opened = users.openForEdit(admin.persistedId).state

    val (_, failures) = workWhileHolding(query("SELECT id FROM folder WHERE id = ? FOR UPDATE", beside.folderId): Unit)(
      externalFolders.scan(archive.persistedId))(() => users.update(actor.persistedId, renamed, Map.empty, opened): Unit)

    failures shouldBe List(None)
    val moved = assets.getById(asset.persistedId)
    (moved.folderId, moved.fileName, moved.originalOwner.name) shouldBe (beside.folderId, "3.png", renamed.name)
  }

  test("A scan reports its check of changed and moved files as a Background task, and a quiet scan reports none") {

    /**
     * Setup:
     *
     * An External folder named "Slides" with four assets, and listeners that collect the reports of the Library's checking and
     * scanning tasks. One file is rewritten, and a scan finds it changed. Then two others are moved before a scan that nobody
     * asked for, which reads all three.
     *
     * Assertions:
     *
     * The scan that reads the three files reports one External folder task, labelled with the External folder's name. It starts
     * with nothing done and no total, and ends as finished, with three of three files counted. No scan reports a scanning task.
     *
     * Edge cases:
     *
     * The scans that import the files find nothing gone or changed, and report no checking task. A moved file that a later scan
     * cannot read is counted too.
     */
    val dir = directory()
    for ((name, n) <- List("a.png", "b.png", "c.png", "d.png").zipWithIndex) image(dir, name, size = 40 + n)
    val archive = external(dir, name = "Slides")
    val (checking, scanning) = (reportsOf(TaskPhase.Checking), reportsOf(TaskPhase.Scanning))
    scanTwice(archive) shouldBe ScanResult.Scanned(4)
    checking() shouldBe empty

    image(dir, "a.png", size = 70)
    scanAndSettle(archive)
    move(dir, "b.png", "Moved/b.png")
    move(dir, "c.png", "Moved/c.png")
    val before = checking().size
    scanAndSettle(archive)

    val ofCheck = checking().drop(before)
    ofCheck.map(_.id).distinct should have size 1
    ofCheck.map(report => (report.taskClass, report.label)).distinct shouldBe List((TaskClass.ExternalFolder, Some("Slides")))
    (ofCheck.head.done, ofCheck.head.total, ofCheck.head.state) shouldBe (0, None, TaskState.Running)
    (ofCheck.last.done, ofCheck.last.total, ofCheck.last.state) shouldBe (3, Some(3), TaskState.Finished)
    scanning() shouldBe empty

    move(dir, "d.png", "Moved/d.png")
    val unreadable = new ExternalFolderService(testApp) {
      override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData =
        throw new IOException("The file cannot be read")
    }
    val told = checking().size
    scan(archive, service = unreadable)
    val last = checking().drop(told).last
    (last.done, last.total, last.state) shouldBe (1, Some(1), TaskState.Finished)
  }

  test("Scanning resumes a renamed tree after shutdown without reading any file twice") {

    /**
     * Setup:
     *
     * An External folder with four assets in one directory, which is renamed. The service of a server that is about to stop scans
     * it, and is stopped as it reads the second file. Another service then scans it, as after the next start.
     *
     * Assertions:
     *
     * The first service moves no asset and removes none. The other reads only the two files that were not read, and each of the
     * four assets goes with its file.
     */
    val dir = directory()
    for (n <- 1 to 4) image(dir, s"Trips/$n.png", size = 40 + n)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(4)
    val before = originalsOf(archive)
    move(dir, "Trips", "Travel")

    class Counting(stopsAt: Int) extends ExternalFolderService(testApp) {
      val read = scala.collection.mutable.ListBuffer[String]()
      override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
        read += file.relPath
        if (read.size == stopsAt) stop()
        super.describe(externalFolder, file)
      }
    }
    val (stopping, next) = (new Counting(stopsAt = 2), new Counting(stopsAt = 0))
    scan(archive, service = stopping)
    stopping.read should have size 2
    originalsOf(archive) shouldBe before
    liveIds shouldBe before.keySet

    scan(archive, service = next) shouldBe ScanResult.Scanned(0)
    next.read should have size 2
    (stopping.read ++ next.read).toSet shouldBe (1 to 4).map(n => s"Travel/$n.png").toSet
    originalsOf(archive) shouldBe before.view.mapValues(_.replace("Trips/", "Travel/")).toMap
    liveIds shouldBe before.keySet
  }

  test("A move to a path without an available Library folder leaves the asset in place and allows other moves") {

    /**
     * Setup:
     *
     * An External folder with three assets. Two of their files are moved, one of them into a directory whose name is longer than
     * a folder's may be.
     *
     * Assertions:
     *
     * After many scans the asset with the valid path has its file, and the other is neither moved nor removed, as its file still
     * exists. A day later the External folder is on a Removal hold, for an Admin to decide.
     */
    val dir = directory()
    for ((name, n) <- List("a.png", "b.png", "c.png").zipWithIndex) image(dir, name, size = 40 + n)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(3)
    val List(a, b) = List("a.png", "b.png").map(assetAt(archive, _)): @unchecked

    val tooLong = "d" * (Api.Constraints.MAX_FOLDER_NAME_LENGTH + 2)
    move(dir, "a.png", s"$tooLong/a.png")
    move(dir, "b.png", "Trips/b.png")
    for (_ <- 1 to 5) scanAndSettle(archive)
    originalsOf(archive)(b.persistedId) shouldBe "Trips/b.png"
    originalsOf(archive)(a.persistedId) shouldBe "a.png"
    assets.getById(a.persistedId).isRecycled shouldBe false
    statusOf(archive) shouldBe ExternalFolderStatus.Available

    testContext.letExternalFilesRest(java.time.Duration.ofDays(1))
    scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    assets.getById(a.persistedId).isRecycled shouldBe false
  }

  test("A file remains associated with its asset when modified or touched before moving") {

    /**
     * Setup:
     *
     * An External folder with four assets. One file is touched. One is rewritten, and moved after a scan has read it but before
     * its asset is refreshed; another is rewritten, and moved once a scan has found it changed. One changes only the case of its
     * name and is rewritten at the same time.
     *
     * Assertions:
     *
     * The touched file is read and found unchanged, with no Import. Each of the others is its asset's original at its new path,
     * and the asset is refreshed to its new content.
     */
    val dir = directory()
    for ((name, n) <- List("a.png", "b.png", "c.png", "touched.png").zipWithIndex) image(dir, name, size = 40 + n)
    val archive = external(dir)
    scanTwice(archive) shouldBe ScanResult.Scanned(4)
    val List(a, b, c) = List("a.png", "b.png", "c.png").map(assetAt(archive, _)): @unchecked

    withoutAnImport(archive) {
      Files.setLastModifiedTime(dir.resolve("touched.png"), FileTime.fromMillis(1_000_000_000_000L))
      image(dir, "a.png", size = 70)
      readOnly(archive)
      memory(archive).filter(_._2._1 == State.Changed).keySet shouldBe Set("a.png")
      assets.getById(a.persistedId).checksum shouldBe a.checksum

      image(dir, "b.png", size = 80)
      scanAndSettle(archive)
      move(dir, "a.png", "Moved/a.png")
      move(dir, "b.png", "Moved/b.png")
      Files.delete(dir.resolve("c.png"))
      image(dir, "C.png", size = 90)
      for (_ <- 1 to 3) scanAndSettle(archive)
    }

    originalsOf(archive).filter((id, _) => Set(a, b, c).map(_.persistedId).contains(id)) shouldBe
      Map(a.persistedId -> "Moved/a.png", b.persistedId -> "Moved/b.png", c.persistedId -> "C.png")
    for ((asset, path) <- List(a -> "Moved/a.png", b -> "Moved/b.png", c -> "C.png")) withClue(s"$path: ") {
      val file = testContext.externalMemory(archive).find(_.relPath == path).get
      val content = Some(Sha256.hex(dir.resolve(path)))
      (file.state, file.checksum, file.newChecksum) shouldBe (State.Indexed, content, None)
      (Some(assets.getById(asset.persistedId).checksum), content.contains(asset.checksum)) shouldBe (content, false)
    }
  }
}
