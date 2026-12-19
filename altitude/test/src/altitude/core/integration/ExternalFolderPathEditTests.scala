package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ExternalFolderClosedException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ImportOutcome
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256

/**
 * What an edit of an External folder's path does: a directory that was moved to another place keeps every asset, and a wrong path
 * costs none. Until the directory there has proved to be the right one, whatever is missing from it waits for an Admin.
 */
@DoNotDiscover class ExternalFolderPathEditTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  /** A copy of the directory, with the files' modified times or, as a plain `cp -r` makes one, without */
  private def copyOf(dir: Path, keepsTimes: Boolean = true): Path = {
    val copy = directory("copy")
    FileUtils.copyDirectory(dir.toFile, copy.toFile, keepsTimes)
    copy
  }

  /** The External folder's assets as they are stored, by ID, but for where they are and when they were last written */
  private def rowsOf(archive: ExternalFolder): Map[String, Map[String, Any]] =
    testApp.txManager
      .asReadOnly(query("SELECT * FROM asset WHERE external_folder_id = ?", archive.persistedId))
      .map {
        row =>
          row("id").toString -> (row -- Set("folder_id", "updated_at")).map {
            case (column, bytes: Array[Byte]) => column -> bytes.toSeq
            case (column, value) => column -> Option(value).map(_.toString)
          }
      }
      .toMap

  /** How often the External folder's assets were refreshed while `work` ran */
  private def refreshesDuring(work: => Any): Int =
    LoggedLine.during(work).count(_.message.startsWith("Refreshing "))

  /** Whether a file that is deleted from the directory takes its asset along by the second scan, with no Admin asked */
  private def losesUnasked(archive: ExternalFolder, dir: Path, relPath: String): Boolean = {
    val asset = assetAt(archive, relPath)
    Files.delete(dir.resolve(relPath))
    scanTwice(archive)
    !liveAssets.contains(asset.persistedId)
  }

  /** The same file with other metadata, so of the same picture */
  private def retag(file: Path): Unit =
    Files.write(file, IntegrationTestUtil.pngWithTextChunk(Files.readAllBytes(file), "Comment", "retagged")): Unit

  test("A directory that was moved elsewhere keeps every asset as it is, also where each file of a copy has another time") {

    /**
     * Setup:
     *
     * An External folder with eight images, half of them in "Trips/Lisbon". One in each place has all that the Library holds of
     * an asset. The directory is copied, with the files' modified times or without, and "Trips" is "2026" in the copy. The first
     * one is deleted, and the path is edited to the copy.
     *
     * Assertions:
     *
     * After each scan the External folder is available, never on a Removal hold. In the end every asset is the one it was, with
     * its albums, Faces, Edit and the rest, its row not written anew but for its folder, which is the one of the directory it is
     * in now. None was refreshed, no Import was opened, and each original is the copy's file.
     *
     * Edge cases:
     *
     * The path is not proven right after the edit, and is once the files were found. Then one file that is deleted takes its
     * asset along unasked, as in any External folder. The scans wrote nothing to the copy.
     */
    for (keepsTimes <- List(true, false)) withClue(s"keeps the times: $keepsTimes: ") {
      val dir = directory("first")
      val archive = withImages(dir, numbered(1 to 4) ++ numbered(1 to 4, in = "Trips/Lisbon/"))
      val worked = List("1.png", "Trips/Lisbon/1.png").map(assetAt(archive, _))
      worked.foreach(workOn)
      val (before, rows, opened) = (originalsOf(archive), rowsOf(archive), importsOf(archive).map(_.id))
      val work = worked.map(asset => workOf(asset.persistedId))

      val copy = copyOf(dir, keepsTimes)
      Files.move(copy.resolve("Trips"), copy.resolve("2026"))
      FileUtils.deleteDirectory(dir.toFile)
      val onDisk = contentsOf(copy)
      editTo(archive, copy).isPathUnproven shouldBe true

      refreshesDuring {
        for (_ <- 1 to 3) {
          scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
          statusOf(archive) shouldBe ExternalFolderStatus.Available
        }
      } shouldBe 0
      originalsOf(archive) shouldBe before.view.mapValues(_.replace("Trips/", "2026/")).toMap
      memory(archive).values.toSet shouldBe Set((State.Indexed, 0))
      (rowsOf(archive), worked.map(asset => workOf(asset.persistedId))) shouldBe (rows, work)
      (importsOf(archive).map(_.id), contentsOf(copy)) shouldBe (opened, onDisk)
      placeOf(assets.getById(worked(1).persistedId)).tail shouldBe List("2026", "Lisbon")
      for (asset <- worked) {
        val original = assets.originalOf(asset).get
        (original.startsWith(copy), Sha256.hex(original)) shouldBe (true, asset.checksum)
      }

      stored(archive).isPathUnproven shouldBe false
      losesUnasked(archive, copy, "2.png") shouldBe true
      statusOf(archive) shouldBe ExternalFolderStatus.Available
    }
  }

  test("A wrong path that lacks a single file removes nothing and refreshes nothing, and the right one has all as it was") {

    /**
     * Setup:
     *
     * An External folder with twelve images, whose path is edited to an older copy of its directory. The copy lacks one of them,
     * has another picture in the place of a second, and other metadata in a third.
     *
     * Assertions:
     *
     * The External folder is on a Removal hold of the one that is missing and of the one that is another picture, however few
     * they are beside the rest. No asset is removed, and none is refreshed, also not the third. The scans after it change nothing
     * of that.
     *
     * With the path edited back, the first scan ends the hold. Every asset is as it was, with all that the Library holds of it,
     * and from then on one file that is deleted takes its asset along unasked.
     */
    val dir = directory("right")
    val archive = withImages(dir, numbered(1 to 12))
    val worked = numbered(1 to 3).map(assetAt(archive, _))
    worked.foreach(workOn)
    val (before, rows, work) = (originalsOf(archive), rowsOf(archive), worked.map(asset => workOf(asset.persistedId)))

    val older = copyOf(dir)
    Files.delete(older.resolve("1.png"))
    image(older, "2.png", size = 90)
    retag(older.resolve("3.png"))
    editTo(archive, older)

    refreshesDuring {
      for (_ <- 1 to 4) scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    } shouldBe 0
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    val hold = externalFolders.removalHold(archive.persistedId).get
    (hold.assets, hold.otherFiles, hold.changed, hold.firstGone) shouldBe (1, 0, 1, List("1.png"))
    (originalsOf(archive), rowsOf(archive), stored(archive).isPathUnproven) shouldBe (before, rows, true)

    editTo(archive, dir)
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    refreshesDuring(scanAndSettle(archive)) shouldBe 0
    (originalsOf(archive), rowsOf(archive)) shouldBe (before, rows)
    worked.map(asset => workOf(asset.persistedId)) shouldBe work
    memory(archive).values.toSet shouldBe Set((State.Indexed, 0))
    stored(archive).isPathUnproven shouldBe false
    losesUnasked(archive, dir, "4.png") shouldBe true
  }

  test("An Admin's acceptance of what the new directory has changed and the deactivation of its owner at once both commit") {

    /**
     * Setup:
     *
     * On PostgreSQL, a second Admin's External folder with twelve images, whose path they edit to a copy of its directory with
     * another picture in the place of one, which puts it on a Removal hold. A third transaction holds what the External folder
     * remembers of that file while the suite's Admin accepts the change, which waits on it and holds the External folder; then
     * the owner is deactivated, which waits for the External folder; then the file is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Both commit: the hold is over, the path is proven, and the External folder is paused for its owner's deactivation.
     *
     * Edge cases:
     *
     * The acceptance writes the External folder's row once, so it share-locks no account that the deactivation holds (**Lock
     * order**).
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val owner = testContext.persistAdmin()
    val dir = directory("first")
    val archive = RequestContext.account.withValue(Some(owner))(withImages(dir, numbered(1 to 12)))
    val copy = copyOf(dir)
    image(copy, "3.png", size = 90)
    RequestContext.account.withValue(Some(owner))(editTo(archive, copy))
    for (_ <- 1 to 3) scanAndSettle(archive)
    (statusOf(archive), stored(archive).isPathUnproven) shouldBe (ExternalFolderStatus.OnHold, true)
    val hold = externalFolders.removalHold(archive.persistedId).get

    whileHolding(
      query(
        "SELECT id FROM external_file WHERE external_folder_id = ? AND rel_path = ? FOR UPDATE",
        archive.persistedId,
        "3.png") should have size 1)(
      () => externalFolders.acceptChanges(archive.persistedId, hold.bound),
      () => testApp.service.user.deactivate(admin.persistedId, owner.persistedId)
    )

    val now = stored(archive)
    (now.heldUpTo, now.isPathUnproven, now.isPaused, now.statusReason) shouldBe (None, false, true, Some(C.OWNER_DEACTIVATED))
  }

  test("An Admin's decision on what the new directory lacks settles that it is the right one") {

    /**
     * Setup:
     *
     * An External folder with twelve images, whose path is edited to a copy of its directory. The copy lacks two of them, or has
     * another picture in the place of one, or both.
     *
     * Assertions:
     *
     * Where two are missing, the External folder is on a Removal hold until the Admin removes the two assets. Where one is
     * another picture, it is until the Admin accepts that, and the next scan refreshes the asset. From then on the path is
     * proven: one file more that is deleted takes its asset along unasked.
     *
     * Edge cases:
     *
     * Where there are both, the first decision, whichever it is, leaves the External folder on hold for the other, and the path
     * is not proven until that one is made.
     */
    for (decisions <- List(List("remove"), List("accept"), List("remove", "accept"), List("accept", "remove")))
      withClue(s"$decisions: ") {
        val dir = directory("first")
        val archive = withImages(dir, numbered(1 to 12))
        val List(second, third) = List("2.png", "3.png").map(assetAt(archive, _)): @unchecked
        val copy = copyOf(dir)
        if (decisions.contains("remove")) numbered(1 to 2).foreach(path => Files.delete(copy.resolve(path)))
        if (decisions.contains("accept")) image(copy, "3.png", size = 90): Unit
        editTo(archive, copy)
        for (_ <- 1 to 3) scanAndSettle(archive)

        def decide(decision: String): Unit = {
          (statusOf(archive), stored(archive).isPathUnproven) shouldBe (ExternalFolderStatus.OnHold, true)
          val hold = externalFolders.removalHold(archive.persistedId).get
          if (decision == "remove") externalFolders.removeGone(archive.persistedId, hold.bound).removed shouldBe 2
          else externalFolders.acceptChanges(archive.persistedId, hold.bound)
        }
        decisions.foreach(decide)

        (statusOf(archive), stored(archive).isPathUnproven) shouldBe (ExternalFolderStatus.Available, false)
        liveAssets.contains(second.persistedId) shouldBe !decisions.contains("remove")
        scanTwice(archive)
        assets.getById(third.persistedId).checksum shouldBe Sha256.hex(copy.resolve("3.png"))
        losesUnasked(archive, copy, "4.png") shouldBe true
        statusOf(archive) shouldBe ExternalFolderStatus.Available
      }
  }

  test("That a path is not proven outlasts a restart, an edit of the name and a second edit, and no other edit raises it") {

    /**
     * Setup:
     *
     * An External folder with twelve images. Its name is edited, then nothing of it, then its path as it is, spelled another way.
     * Then the path is edited to a directory of something else, before any scan to a copy of its own that lacks one image, and
     * last the name again. The scans are those of a server that was started since.
     *
     * Assertions:
     *
     * The first three edits leave the path proven, so a file that is deleted takes its asset along unasked. After the others the
     * one image that is missing puts the External folder on a Removal hold.
     */
    val dir = directory("first")
    val archive = withImages(dir, numbered(1 to 12))
    def named(name: String, path: String): ExternalFolder =
      externalFolders.update(archive.persistedId, ExternalFolderSpec(name, path))
    val unchanged =
      List(named("Attic", dir.toString), named("Attic", dir.toString), named("Attic", s"$dir/../${dir.getFileName}/"))
    unchanged.map(edited => (edited.path, edited.isPathUnproven)) shouldBe List.fill(3)((dir.toString, false))
    losesUnasked(archive, dir, "1.png") shouldBe true

    val copy = copyOf(dir)
    Files.delete(copy.resolve("2.png"))
    editTo(archive, directory("another"))
    editTo(archive, copy)
    named("Loft", copy.toString).isPathUnproven shouldBe true
    val before = originalsOf(archive)
    val restarted = new ExternalFolderService(testApp)
    for (_ <- 1 to 3) {
      scan(archive, service = restarted) shouldBe ScanResult.Scanned(0)
      testContext.letExternalFilesRest()
    }
    (statusOf(archive), originalsOf(archive)) shouldBe (ExternalFolderStatus.OnHold, before)
  }

  test("A new path is proven only by finding every original, and where there is none every file") {

    /**
     * Setup:
     *
     * An External folder with nine images and a text file, three of the images in "locked". Its path is edited to a copy in which
     * the server may not read "locked", then one image beside that is deleted from the copy. Another External folder has two
     * copies of assets and two text files, and no asset of its own. Its path is edited to a copy that lacks one of the text
     * files.
     *
     * Assertions:
     *
     * The first is not proven while "locked" cannot be read, so the one image that went is held. It is once "locked" can be read
     * and the image is back, also without the text file. The second is on a Removal hold of the one file, with no asset.
     */
    assume(posixPermissions)
    val dir = directory("first")
    val paths = numbered(1 to 6) ++ numbered(1 to 3, in = "locked/")
    val archive = withImages(dir, paths)
    textFile(dir, "notes.txt")
    scanTwice(archive)
    val before = originalsOf(archive)
    val copy = copyOf(dir)
    Files.delete(copy.resolve("notes.txt"))
    withPermissions("---------", copy.resolve("locked")) {
      editTo(archive, copy)
      scanTwice(archive)
      (statusOf(archive), stored(archive).isPathUnproven) shouldBe (ExternalFolderStatus.OnHold, true)
      externalFolders.removalHold(archive.persistedId).map(hold => (hold.assets, hold.otherFiles)) shouldBe Some((0, 1))
      Files.delete(copy.resolve("1.png"))
      scanTwice(archive)
      externalFolders.removalHold(archive.persistedId).map(hold => (hold.assets, hold.otherFiles)) shouldBe Some((1, 1))
    }
    Files.copy(dir.resolve("1.png"), copy.resolve("1.png"), StandardCopyOption.COPY_ATTRIBUTES)
    scanAndSettle(archive)
    (originalsOf(archive), stored(archive).isPathUnproven) shouldBe (before, false)

    val copies = directory("copies")
    for (path <- numbered(1 to 2)) Files.copy(dir.resolve(path), copies.resolve(path))
    for (name <- List("a.txt", "b.txt")) textFile(copies, name)
    val second = external(copies, name = "Copies")
    scanTwice(second)
    memory(second).values.map(_._1).toSet shouldBe Set(State.Duplicate, State.Final)
    val lacking = copyOf(copies)
    Files.delete(lacking.resolve("a.txt"))
    editTo(second, lacking)
    scanTwice(second)
    (statusOf(second), stored(second).isPathUnproven) shouldBe (ExternalFolderStatus.OnHold, true)
    externalFolders.removalHold(second.persistedId).map(hold => (hold.assets, hold.otherFiles)) shouldBe Some((0, 1))
  }

  test("A file that is in the pipeline as the path is edited is not imported from the old directory") {

    /**
     * Setup:
     *
     * An External folder with an image that the pipeline has, as its path is edited to another directory, which has another image
     * at that path and one more.
     *
     * Assertions:
     *
     * The file fails as the path was changed, with no asset and no folder for it, and counts no attempt. The next scans import
     * the images of the new directory, and nothing of the old one.
     */
    val (dir, other) = (directory("first"), directory("second"))
    image(dir, "Trips/tram.png")
    image(other, "Trips/tram.png", size = 60)
    image(other, "boat.png", size = 70)
    val archive = external(dir)
    val (opened, elements) = testContext.offeredExternal(archive, "Trips/tram.png")
    editTo(archive, other)

    val result = testContext.runImport(elements)
    result.map(_.toOption.flatMap(_.cause).map(_.getClass)) shouldBe List(Some(classOf[ExternalFolderClosedException]))
    testContext.importFiles(opened.persistedId).map(file => (file.outcome, file.reason)) shouldBe
      List((ImportOutcome.Failed, Some(E.EXTERNAL_FOLDER_MOVED)))
    (allAssets, mirroredFolders(archive)) shouldBe (Nil, Set())
    memory(archive) shouldBe Map("Trips/tram.png" -> (State.Seen, 0))

    scanTwice(archive) shouldBe ScanResult.Scanned(2)
    val imported: List[Asset] = allAssets
    imported.map(_.checksum).toSet shouldBe Set("Trips/tram.png", "boat.png").map(path => Sha256.hex(other.resolve(path)))
    stored(archive).isPathUnproven shouldBe false
  }
}
