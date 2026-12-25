package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.tagobjects.Slow

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Random

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.Folder
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.Permissions
import altitude.core.models.Settings
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.models.User
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderSpec
import altitude.core.models.WatchFolderStatus
import altitude.core.service.ImportPipelineService
import altitude.core.service.WatchFolderService
import altitude.core.service.WatchFolderService.ScanResult
import altitude.core.service.scan.RealPaths
import altitude.core.util.Sha256

/**
 * Watch folders: the path rules, the scan and what it remembers, retries, statuses, owner rules and the deletion of imported
 * files. Every directory a test watches is a fresh one under the suite's own temporary directory.
 */
@DoNotDiscover class WatchFolderServiceTests(override val testApp: Altitude) extends IntegrationTestCore with WatchedDirectories {

  private val F = FieldConst.WatchFolder
  private val E = Const.Msg.Err

  /** The names of the folders the asset is in, below the root */
  private def placeOf(asset: Asset): List[String] = testApp.service.folder.getPath(asset.folderId).map(_.name)

  /** An asset imported by a Watch folder of its own, so its stored file has the content its checksum names */
  private def importedAsset(): Asset = {
    val dir = directory("library")
    val file = image(dir, "known.png")
    scanTwice(watch(dir, name = "Library")) shouldBe ScanResult.Scanned(1)
    assetOf(file).get
  }

  /** Runs `work` with the test Library's store at `target`, as on another volume: a symbolic link in the data directory */
  private def withStoreAt[T](target: Path)(work: => T): T = {
    val inData = Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES, testContext.repository.persistedId)
    FileUtils.deleteDirectory(inData.toFile)
    Files.createDirectories(inData.getParent)
    symbolicLink(inData, target)
    try work
    finally Files.delete(inData)
  }

  test("A new Watch folder belongs to its Library and is owned by the account that adds it") {

    /**
     * Setup:
     *
     * An Admin, a folder of the Library, and two empty directories on the server.
     *
     * Assertions:
     *
     * A Watch folder on the first directory is stored with its name trimmed, no destination, deletion off, not paused, no status
     * reason or scan yet, and the Admin as owner. One on the second with a destination and deletion on is stored so. The cards
     * list both by name, watching, with nothing imported or failed.
     *
     * Edge cases:
     *
     * A path written with a "." and a ".." in it is stored without them.
     */
    val folder = testApp.service.folder.add("Scans")
    val first = directory()
    val second = directory()

    val plain = watch(first, name = "  Phone sync ")
    val sorted = watchFolders.add(
      WatchFolderSpec(
        "Scanner",
        s"${second.getParent}/./${second.getFileName}/../${second.getFileName}",
        folder.id,
        deletesImported = true))

    val stored = watchFolders.getById(plain.persistedId)
    (stored.name, stored.path, stored.destFolderId, stored.deletesImported) shouldBe ("Phone sync", first.toString, None, false)
    (stored.isPaused, stored.statusReason, stored.lastScanAt) shouldBe (false, None, None)
    stored.accountId shouldBe admin.persistedId

    val storedSorted = watchFolders.getById(sorted.persistedId)
    (storedSorted.path, storedSorted.destFolderId, storedSorted.deletesImported) shouldBe (second.toString, folder.id, true)

    val cards = watchFolders.cards()
    cards.map(_.watchFolder.name) shouldBe List("Phone sync", "Scanner")
    cards.map(_.status).toSet shouldBe Set(WatchFolderStatus.Watching)
    cards.map(card => (card.destination, card.imported, card.failed, card.isScanning)) shouldBe
      List((None, 0, 0, false), (Some("Scans"), 0, 0, false))
  }

  test("Watch folders are listed in natural order on both engines, with ID breaking ties") {

    /**
     * Setup:
     *
     * An Admin and a Watch folder into one folder under each of `TestContext.NATURAL_NAMES`, and one more named "a.jpg", each on
     * a directory of its own, added in a shuffled order. The last is renamed "a.jpg" from "x" by an edit.
     *
     * Assertions:
     *
     * The cards, and the Watch folders whose destination is their folder, list them in that order on both engines, the order
     * `SortKey.of` sorts the names in memory. The two named "a.jpg" come in ID order.
     *
     * Edge cases:
     *
     * The renamed one sorts by its new name.
     */
    val folder = testApp.service.folder.add("Scans")
    val added = Random.shuffle(TestContext.NATURAL_NAMES).map(name => watch(directory(), name, Some(folder)))
    val renamed = watch(directory(), "x", Some(folder))
    watchFolders.update(
      renamed.persistedId,
      WatchFolderSpec("a.jpg", renamed.path, Some(folder.persistedId), renamed.deletesImported)): Unit
    val all = renamed.copy(name = "a.jpg") :: added
    val expected = TestContext.NATURAL_NAMES.flatMap(name => all.filter(_.name == name).map(_.persistedId).sorted)

    watchFolders.cards().map(_.watchFolder.persistedId) shouldBe expected
    watchFolders.targeting(folder.persistedId).map(_.persistedId) shouldBe expected
  }

  test("Watch folder names, paths and destinations are validated") {

    /**
     * Setup:
     *
     * An Admin, a directory on the server with a file in it and a directory in it that the server cannot read, and a folder of
     * the Library that is in the Trash.
     *
     * Assertions:
     *
     * Each is refused with its reason on the path's field and adds nothing: no path, a relative or missing path, a file, an
     * unreadable directory and, with deletion on, an unwritable one. A blank name is refused on the name's field, and a
     * destination in the Trash on the destination's.
     *
     * Edge cases:
     *
     * An unwritable directory is accepted with deletion off. A name and a path refused together are both named. A destination
     * that is no folder of the Library is not found.
     */
    val dir = directory()
    val file = image(dir, "photo.png")
    val unreadable = Files.createDirectory(dir.resolve("locked"))
    val readOnly = Files.createDirectory(dir.resolve("read-only"))
    val recycled = testApp.service.folder.add("Gone")
    testApp.service.library.deleteFolderById(recycled.persistedId)

    def add(path: String, name: String = "Watched", destination: Option[String] = None, deletes: Boolean = false) =
      watchFolders.add(WatchFolderSpec(name, path, destination, deletes))

    assume(posixPermissions)
    try {
      Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"))
      Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("r-xr-xr-x"))
      // Root reads and writes whatever the permissions say, so it cannot hit these two rules
      assume(!Files.isReadable(unreadable) && !Files.isWritable(readOnly))

      refusal(add("  ")) shouldBe Map(F.PATH -> E.VALUE_REQUIRED)
      refusal(add("relative/path")) shouldBe Map(F.PATH -> E.SERVER_PATH_RELATIVE)
      refusal(add(dir.resolve("missing").toString)) shouldBe Map(F.PATH -> E.SERVER_PATH_MISSING)
      refusal(add(file.toString)) shouldBe Map(F.PATH -> E.SERVER_PATH_NOT_DIRECTORY)
      refusal(add(unreadable.toString)) shouldBe Map(F.PATH -> E.SERVER_PATH_UNREADABLE)
      refusal(add(readOnly.toString, deletes = true)) shouldBe Map(F.PATH -> E.WATCH_PATH_UNWRITABLE)
      refusal(add(dir.toString, name = " ")) shouldBe Map(F.NAME -> E.VALUE_REQUIRED)
      refusal(add(dir.toString, destination = recycled.id)) shouldBe Map(F.DEST_FOLDER_ID -> E.DESTINATION_IN_TRASH)
      refusal(add("relative", name = "")) shouldBe Map(F.NAME -> E.VALUE_REQUIRED, F.PATH -> E.SERVER_PATH_RELATIVE)
      intercept[NotFoundException](add(dir.toString, destination = Some(java.util.UUID.randomUUID.toString)))

      watchFolders.cards() shouldBe empty

      add(readOnly.toString).deletesImported shouldBe false
    } finally {
      Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("rwxr-xr-x"))
      Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("rwxr-xr-x"))
    }
  }

  test("Watch folder validation rejects paths over the byte limit and names containing control characters") {

    /**
     * Setup:
     *
     * A Watch folder on a directory, and paths under the suite's temporary directory of `Const.WatchFolder.MAX_PATH_BYTES` bytes
     * and of one byte more, neither of which exists.
     *
     * Assertions:
     *
     * An add or an edit onto the longer path is refused on the path's field for its length, and one with a name holding a NUL, a
     * line break or a right-to-left override on the name's field. Nothing is added and the Watch folder keeps its name and path.
     *
     * Edge cases:
     *
     * A path of the maximum length is refused only as missing.
     */
    val dir = directory()
    val watchFolder = watch(dir)
    val max = Const.WatchFolder.MAX_PATH_BYTES

    // A path under the suite's temporary directory of `bytes` bytes, in names of one or two letters
    def pathOf(bytes: Int): String = {
      val left = bytes - tempRoot.toString.length
      val names = if (left % 2 == 1) "dd" :: List.fill((left - 3) / 2)("d") else List.fill(left / 2)("d")
      (tempRoot.toString :: names).mkString("/")
    }

    pathOf(max + 1).getBytes(java.nio.charset.StandardCharsets.UTF_8).length shouldBe max + 1
    val tooLong = Map(F.PATH -> "Path limit is 2,600 bytes.")
    refusal(watchFolders.add(WatchFolderSpec("Long", pathOf(max + 1)))) shouldBe tooLong
    refusal(watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Long", pathOf(max + 1)))) shouldBe tooLong
    refusal(watchFolders.add(WatchFolderSpec("Long", pathOf(max)))) shouldBe Map(F.PATH -> E.SERVER_PATH_MISSING)

    for (name <- List("Phone\u0000sync", "Phone\nsync", "Phone\u202esync")) withClue(s"[${name.map(_.toInt)}]: ") {
      refusal(watchFolders.add(WatchFolderSpec(name, directory().toString))) shouldBe Map(F.NAME -> E.CONTROL_CHARACTERS)
      refusal(watchFolders.update(watchFolder.persistedId, WatchFolderSpec(name, dir.toString))) shouldBe
        Map(F.NAME -> E.CONTROL_CHARACTERS)
    }

    watchFolders.cards().map(card => (card.watchFolder.name, card.watchFolder.path)) shouldBe List(
      (watchFolder.name, dir.toString))
  }

  test("Watch folders cannot overlap one another across Libraries, the data directory or the Backups' destination") {

    /**
     * Setup:
     *
     * A Watch folder "Phone sync" on a directory that has a subdirectory, in the first Library, and a second Library. The Backups
     * go to a directory that was entered as a symbolic link to it.
     *
     * Assertions:
     *
     * In either Library, a Watch folder on the same directory, its subdirectory or its parent is refused on the path's field,
     * naming "Phone sync" (and, from the second Library, the first Library). The data directory and the Backups' destination, a
     * directory inside either and the parent of either are refused as overlapping the app's own directories. Nothing is added.
     *
     * Edge cases:
     *
     * A path reaching any of these through a symbolic link is refused the same way. A sibling of the watched directory is
     * accepted. An edit of "Phone sync" is not refused for its own path, nor is a save of the same destination again. Once the
     * link of the destination leads into the directory of "Phone sync", that is not scanned.
     */
    val parent = directory("parent")
    val watched = Files.createDirectory(parent.resolve("watched"))
    val inside = Files.createDirectories(watched.resolve("2026/trip"))
    val sibling = Files.createDirectory(parent.resolve("sibling"))
    val linkToWatched = symbolicLink(parent.resolve("link-to-watched"), watched)
    val linkInside = symbolicLink(parent.resolve("link-inside"), inside)
    val data = Path.of(testApp.dataPath).toRealPath()
    val linkToData = symbolicLink(parent.resolve("link-to-data"), data)
    val firstLibrary = testContext.repository
    val phoneSync = watch(watched)
    val backups = Files.createDirectory(directory("volume").resolve("backups"))
    val inBackups = Files.createDirectory(backups.resolve("files"))
    val destination = symbolicLink(parent.resolve("link-to-backups"), backups)
    for (_ <- 1 to 2) backUpTo(destination)

    def refusedAs(path: Path, expected: String): Unit =
      refusal(watch(path, name = "Another")) shouldBe Map(F.PATH -> expected)

    def refusedEverywhere(library: String): Unit = {
      refusedAs(watched, E.WATCH_PATH_SAME.format("Phone sync", library))
      refusedAs(linkToWatched, E.WATCH_PATH_SAME.format("Phone sync", library))
      refusedAs(inside, E.WATCH_PATH_INSIDE.format("Phone sync", watched, library))
      refusedAs(linkInside, E.WATCH_PATH_INSIDE.format("Phone sync", watched, library))
      refusedAs(parent, E.WATCH_PATH_CONTAINS.format("Phone sync", watched, library))
      refusedAs(data, E.SERVER_PATH_OVERLAPS_DATA)
      refusedAs(linkToData, E.SERVER_PATH_OVERLAPS_DATA)
      refusedAs(Files.createDirectories(data.resolve("staging")), E.SERVER_PATH_OVERLAPS_DATA)
      refusedAs(data.getParent, E.SERVER_PATH_OVERLAPS_DATA)
      for (path <- List(backups, destination, inBackups, backups.getParent)) refusedAs(path, E.SERVER_PATH_OVERLAPS_DATA)
    }

    refusedEverywhere(library = "")
    watchFolders.update(phoneSync.persistedId, WatchFolderSpec("Phone sync 2", watched.toString)).name shouldBe "Phone sync 2"
    watchFolders.update(phoneSync.persistedId, WatchFolderSpec("Phone sync", watched.toString)): Unit
    watchFolders.cards().map(_.watchFolder.path) shouldBe List(watched.toString)

    switchContextRepo(addLibrary())
    refusedEverywhere(library = E.SERVER_PATH_OTHER_LIBRARY.format(firstLibrary.name))
    watchFolders.cards() shouldBe empty
    watch(sibling, name = "Sibling").path shouldBe sibling.toString
    switchContextRepo(firstLibrary)

    Files.delete(destination)
    symbolicLink(destination, inside)
    scanAndSettle(phoneSync) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_OVERLAPS_DATA)
  }

  test("No Watch folder overlaps an External folder of any Library") {

    /**
     * Setup:
     *
     * An External folder "Archive" on a directory that has a subdirectory, in the first Library, a Watch folder on another
     * directory, and a second Library.
     *
     * Assertions:
     *
     * In either Library, a Watch folder on the External folder's directory, its subdirectory or its parent is refused on the
     * path's field, naming "Archive" (and, from the second Library, the first). Nothing is added, and the deletion notice counts
     * no files of such a path.
     *
     * Edge cases:
     *
     * A path reaching the directory through a symbolic link is refused the same way, and so is an edit that moves the Watch
     * folder there. A sibling of the directory is accepted.
     */
    val parent = directory("parent")
    val shown = Files.createDirectory(parent.resolve("shown"))
    val inside = Files.createDirectories(shown.resolve("2026/trip"))
    val sibling = Files.createDirectory(parent.resolve("sibling"))
    val link = symbolicLink(parent.resolve("link"), shown)
    val firstLibrary = testContext.repository
    testApp.service.externalFolder.add(ExternalFolderSpec("Archive", shown.toString))
    val phoneSync = watch(directory())

    def refusedEverywhere(library: String): Unit =
      List(
        shown -> E.EXTERNAL_PATH_SAME.format("Archive", library),
        link -> E.EXTERNAL_PATH_SAME.format("Archive", library),
        inside -> E.EXTERNAL_PATH_INSIDE.format("Archive", shown, library),
        parent -> E.EXTERNAL_PATH_CONTAINS.format("Archive", shown, library)
      ).foreach {
        (path, expected) =>
          withClue(s"[$path]: ") {
            refusal(watch(path, name = "Another")) shouldBe Map(F.PATH -> expected)
            watchFolders.fileCount(path.toString) shouldBe None
          }
      }

    refusedEverywhere(library = "")
    refusal(watchFolders.update(phoneSync.persistedId, WatchFolderSpec("Phone sync", link.toString))) shouldBe
      Map(F.PATH -> E.EXTERNAL_PATH_SAME.format("Archive", ""))
    watchFolders.cards().map(_.watchFolder.path) shouldBe List(phoneSync.path)

    switchContextRepo(addLibrary())
    refusedEverywhere(library = E.SERVER_PATH_OTHER_LIBRARY.format(firstLibrary.name))
    watchFolders.cards() shouldBe empty
    watch(sibling, name = "Sibling").path shouldBe sibling.toString
    switchContextRepo(firstLibrary)
  }

  test("A Watch folder cannot overlap an External folder through another path, even without a symbolic link") {

    /**
     * Setup:
     *
     * An External folder "Archive" on a directory that has a photo, a subdirectory and a parent of its own; a second real path to
     * each of them, as a volume mounted twice gives; and a Watch folder that deletes imported files, on a symbolic link to an
     * empty directory.
     *
     * Assertions:
     *
     * A Watch folder on the second path to the External folder's directory, to its subdirectory or to its parent is refused on
     * the path's field, as on the first, and the deletion notice counts no files there. Once the link leads to the second path of
     * the directory, two scans are blocked for the overlap, and the photo stays where it is, neither read nor remembered.
     *
     * Edge cases:
     *
     * A sibling of the directory is accepted by its second path.
     */
    val parent = directory("parent")
    val shown = Files.createDirectory(parent.resolve("shown"))
    val photo = image(shown, "photo.png")
    val inside = Files.createDirectories(shown.resolve("2026/trip"))
    val sibling = Files.createDirectory(parent.resolve("sibling"))
    // First, as it cancels the test where there is no second path
    val shownAgain = secondPathOf(shown)
    val link = symbolicLink(directory().resolve("link"), directory())
    val watchFolder = watch(link, deletesImported = true)
    testApp.service.externalFolder.add(ExternalFolderSpec("Archive", shown.toString))

    List(
      shownAgain -> E.EXTERNAL_PATH_SAME.format("Archive", ""),
      secondPathOf(inside) -> E.EXTERNAL_PATH_INSIDE.format("Archive", shown, ""),
      secondPathOf(parent) -> E.EXTERNAL_PATH_CONTAINS.format("Archive", shown, "")
    ).foreach {
      (path, expected) =>
        withClue(s"[$path]: ") {
          refusal(watch(path, name = "Another")) shouldBe Map(F.PATH -> expected)
          watchFolders.fileCount(path.toString) shouldBe None
        }
    }

    Files.delete(link)
    symbolicLink(link, shownAgain)
    scanTwice(watchFolder) shouldBe ScanResult.Blocked(Const.ExternalFolder.PATH_OVERLAPS)
    memory(watchFolder) shouldBe empty
    Files.exists(photo) shouldBe true

    watch(secondPathOf(sibling), name = "Sibling").path shouldBe secondPathOf(sibling).toString
  }

  test("A Watch folder becomes unavailable and skips its files when its path starts resolving into an External folder") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a symbolic link to an empty directory, and an External folder "Archive" on a
     * directory with a file. The link is then made to lead to the External folder's directory.
     *
     * Assertions:
     *
     * Two scans a rest apart are blocked for the overlap, which the Watch folder keeps as its reason without the External
     * folder's name, and the file stays where it is, with nothing imported or remembered.
     */
    val shown = directory()
    val file = image(shown, "photo.png")
    val link = symbolicLink(directory().resolve("link"), directory())
    val watchFolder = watch(link, deletesImported = true)
    testApp.service.externalFolder.add(ExternalFolderSpec("Archive", shown.toString))
    Files.delete(link)
    symbolicLink(link, shown)

    val overlaps = Const.ExternalFolder.PATH_OVERLAPS
    scanTwice(watchFolder) shouldBe ScanResult.Blocked(overlaps)
    watchFolders.getById(watchFolder.persistedId).statusReason shouldBe Some(overlaps)
    memory(watchFolder) shouldBe empty
    Files.exists(file) shouldBe true
    assetOf(file) shouldBe None
  }

  test("An unresponsive External folder or Backup destination does not block adding or scanning a Watch folder") {

    /**
     * Setup:
     *
     * The External folder "Archive", on a directory that never returns its real path, and a Watch folder on an empty directory.
     * Then the directory that the Backups go to is the one that does not answer. The test's services wait for a directory only a
     * moment, or long enough to look at what is written.
     *
     * Assertions:
     *
     * A scan of the Watch folder ends as scanned. An add of another Watch folder and an edit of the first commit. Each asks the
     * directory before its transaction: while it waits, the paths' turn, and on SQLite the one write connection, are free, so
     * another transaction takes them and finds nothing written yet.
     *
     * Edge cases:
     *
     * A Watch folder on a directory inside the one that does not answer is refused as before, by the path as it is written.
     */
    val hung = directory()
    val inside = Files.createDirectory(hung.resolve("inside"))
    testApp.service.externalFolder.add(ExternalFolderSpec("Archive", hung.toString))
    val dir = directory()
    val watchFolder = watch(dir)
    val destination = directory("backups")
    backUpTo(destination)
    val release = new CountDownLatch(1)
    val written = new ConcurrentLinkedQueue[List[String]]()
    def names: List[String] = watchFolders.cards().map(_.watchFolder.name).sorted

    def over(hanging: RealPaths): WatchFolderService =
      new WatchFolderService(testApp) { override protected def realPaths: RealPaths = hanging }
    def waitingBriefly: WatchFolderService = over(hangingAt(hung, release, 100.millis)(()))

    /** A Watch folder service that, while it waits for the directory, notes which Watch folders are written */
    def notingAt(hanging: Path): WatchFolderService = over(hangingAt(hanging, release, 2.seconds) {
      testApp.txManager.withTransaction {
        testApp.DAO.watchFolder.lockPaths()
        written.add(testApp.DAO.watchFolder.everywhere().map(_.name).sorted): Unit
      }
    })

    try {
      Await.result(waitingBriefly.scan(watchFolder.persistedId), 60.seconds) shouldBe ScanResult.Scanned(0)

      for ((hanging, n) <- List(hung, destination).zipWithIndex) withClue(s"[$hanging]: ") {
        written.clear()
        val before = names
        notingAt(hanging).add(WatchFolderSpec(s"Scanner $n", directory().toString))
        val between = names
        notingAt(hanging).update(watchFolder.persistedId, WatchFolderSpec(s"Edited $n", dir.toString))
        written.asScala.toList shouldBe List(before, between)
      }
      names shouldBe List("Edited 1", "Scanner 0", "Scanner 1")

      refusal(waitingBriefly.add(WatchFolderSpec("Inside", inside.toString))) shouldBe
        Map(F.PATH -> E.EXTERNAL_PATH_INSIDE.format("Archive", hung, ""))
    } finally release.countDown()
  }

  test("Watch folders cannot overlap Storage reached through a symbolic link in the data directory") {

    /**
     * Setup:
     *
     * A directory "volume" holding "store" and "photos", the test Library's store kept in "store" through a symbolic link in the
     * data directory, and an asset imported so the store holds its file.
     *
     * Assertions:
     *
     * A Watch folder on "store", on "volume" or on the directory of the asset's file is refused as overlapping the data
     * directory, though none is under it. Nothing is added.
     *
     * Edge cases:
     *
     * "photos", beside the store, is accepted.
     */
    val volume = directory("volume")
    val store = Files.createDirectory(volume.resolve("store"))
    val photos = Files.createDirectory(volume.resolve("photos"))

    withStoreAt(store) {
      val stored = testContext.storedFile(testContext.persistAsset(user = Some(admin)).persistedId).toRealPath()
      stored.startsWith(store) shouldBe true

      List(store, volume, stored.getParent.getParent).foreach {
        path => refusal(watch(path)) shouldBe Map(F.PATH -> E.SERVER_PATH_OVERLAPS_DATA)
      }
      watchFolders.cards() shouldBe empty

      watch(photos).path shouldBe photos.toString
    }
  }

  test("Concurrent Watch folder additions with overlapping paths allow only the first") {

    /**
     * Setup:
     *
     * A directory with a subdirectory. One transaction adds a Watch folder on the directory and stays open while another adds one
     * on the subdirectory.
     *
     * Assertions:
     *
     * The second waits for the first and is then refused as inside it, so the Library has only the first.
     */
    val watched = directory()
    val inside = Files.createDirectory(watched.resolve("inside"))
    val repository = testContext.repository
    var refused: Option[ValidationException] = None

    contend(
      asAdmin(repository)(watch(watched, name = "Outer"): Unit),
      asAdmin(repository) {
        try watch(inside, name = "Inner"): Unit
        catch { case ex: ValidationException => refused = Some(ex) }
      }
    )

    refused.map(_.errors.toMap) shouldBe Some(Map(F.PATH -> E.WATCH_PATH_INSIDE.format("Outer", watched, "")))
    watchFolders.cards().map(_.watchFolder.name) shouldBe List("Outer")
  }

  test("A scan picks up existing files once two consecutive scans find them unchanged") {

    /**
     * Setup:
     *
     * A Watch folder with no destination on a directory that holds two images already, one of them in a subdirectory.
     *
     * Assertions:
     *
     * The first scan hands nothing to the pipeline, remembers both files as seen and opens no Import. The second imports both in
     * one closed Import named after the Watch folder, with the owner as its account and no destination. Both assets are in Triage
     * and owned by the owner, both files are remembered as handled and left in the directory, and the card counts two imported
     * and has a last scan.
     *
     * Edge cases:
     *
     * A file that grew since the last scan is seen again rather than read, and read by the scan after, which finds it unchanged.
     */
    val dir = directory()
    val first = image(dir, "a.png")
    val second = image(dir, "2026/b.png")
    val watchFolder = watch(dir)

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0), "2026/b.png" -> (WatchFileState.Seen, 0))
    importsOf(watchFolder) shouldBe empty

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(2)

    val List(scanImport) = importsOf(watchFolder)
    (scanImport.source, scanImport.name, scanImport.destFolderId) shouldBe (ImportSource.WatchFolder, Some("Phone sync"), None)
    scanImport.accountId shouldBe Some(admin.persistedId)
    scanImport.isInProgress shouldBe false
    (scanImport.imported, scanImport.total) shouldBe (2, 2)
    recorded(watchFolder) shouldBe List(("2026/b.png", ImportOutcome.Imported, None), ("a.png", ImportOutcome.Imported, None))
    for (file <- List(first, second)) {
      val asset = assetOf(file).value
      (asset.isTriaged, asset.ownerUserId) shouldBe (true, admin.persistedId)
    }
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Handled, 0), "2026/b.png" -> (WatchFileState.Handled, 0))
    tree(dir) shouldBe Set("a.png", "2026/", "2026/b.png")
    val card = watchFolders.cards().head
    (card.imported, card.failed, card.lastScanAt.isDefined) shouldBe (2, 0, true)

    val growing = image(dir, "growing.png")
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    Files.write(growing, IntegrationTestUtil.generateRandomImagBytesBgr(60))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    memory(watchFolder)("growing.png") shouldBe (WatchFileState.Seen, 0)
    assetOf(growing) shouldBe None

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    memory(watchFolder)("growing.png") shouldBe (WatchFileState.Handled, 0)
    assetOf(growing) should not be empty
  }

  test("A scan only reads a file after its settling period") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with one image, scanned back to back, as two manual scans would.
     *
     * Assertions:
     *
     * The first scan remembers the file as seen. The second finds it unchanged but reads nothing, since it was first seen less
     * than the rest ago, and leaves the memory (first-seen time included) as it was and opens no Import. A scan once the rest has
     * passed imports the file.
     *
     * Edge cases:
     *
     * A third scan inside the rest reads nothing either: the rest counts from the first sight of the file, not the last scan.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val watchFolder = watch(dir)
    def firstSeen: List[AnyRef] = testApp.txManager.asReadOnly {
      query("SELECT last_seen_at FROM watch_folder_file WHERE watch_folder_id = ?", watchFolder.persistedId).map(
        _("last_seen_at"))
    }

    scan(watchFolder) shouldBe ScanResult.Scanned(0)
    val seenAt = firstSeen
    seenAt should have size 1

    scan(watchFolder) shouldBe ScanResult.Scanned(0)
    scan(watchFolder) shouldBe ScanResult.Scanned(0)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
    firstSeen shouldBe seenAt
    importsOf(watchFolder) shouldBe empty
    assetOf(file) shouldBe None

    // The rest itself, in real time: the one test that waits for it
    Thread.sleep(Const.WatchFolder.REST_SECONDS * 1000L + 250)
    scan(watchFolder) shouldBe ScanResult.Scanned(1)
    settle(watchFolder)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Handled, 0))
    assetOf(file) should not be empty
  }

  test("A scan's Import counts the files it is about to queue") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with three images, all seen by a first scan. The next scan runs through a pipeline that reads
     * the scan's Import at its first offer.
     *
     * Assertions:
     *
     * At that moment the Import has one file and expects three. Once settled, it is closed with three imported and still expects
     * three.
     */
    val dir = directory()
    for (name <- List("a.png", "b.png", "c.png")) image(dir, name)
    val watchFolder = watch(dir)
    scanAndSettle(watchFolder)
    val repository = testContext.repository
    var atFirstOffer: Option[Import] = None
    val watching = pipelineThat(asAdmin(repository) { atFirstOffer = importsOf(watchFolder).headOption })

    try {
      scan(watchFolder, watching) shouldBe ScanResult.Scanned(3)
      settle(watchFolder)
    } finally watching.shutdown()

    atFirstOffer.map(anImport => (anImport.total, anImport.expectedFiles, anImport.isInProgress)) shouldBe Some(
      (1, Some(3), true))
    importsOf(watchFolder).map(anImport => (anImport.imported, anImport.expectedFiles, anImport.isInProgress)) shouldBe
      List((3, Some(3), false))
  }

  test("A Watch folder skips handled files until they change") {

    /**
     * Setup:
     *
     * A Watch folder whose two scans imported its one image.
     *
     * Assertions:
     *
     * Further scans read nothing and open no Import. Once the file is overwritten with another image, the next scan sees it as
     * new and the one after imports it in a second Import, as a second asset.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val watchFolder = watch(dir)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    val original = assetOf(file).value

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    importsOf(watchFolder) should have size 1

    Files.write(file, IntegrationTestUtil.generateRandomImagBytesBgr(60))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)

    importsOf(watchFolder) should have size 2
    assetOf(file).value.id should not be original.id
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Handled, 0))
  }

  test("A scan skips ignored files and never follows or reads symbolic links") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory holding one image, files imports ignore (hidden, `Thumbs.db`, a
     * partial download, an empty file, images in `@eaDir` and in a hidden directory), and symbolic links to an image and to a
     * directory outside it.
     *
     * Assertions:
     *
     * After two scans the one image is imported and deleted, and it is the only file remembered or recorded. Everything else in
     * the directory is as it was, links included, and the outside images are still there and are no assets.
     */
    val outside = directory("outside")
    val outsideImage = image(outside, "private.png")
    val outsideNested = image(outside, "album/nested.png")
    val dir = directory()
    image(dir, "photo.png")
    image(dir, ".hidden.png")
    image(dir, "Thumbs.db")
    image(dir, "movie.mp4.part")
    Files.createFile(dir.resolve("empty.png"))
    image(dir, "@eaDir/thumb.png")
    image(dir, ".trash/old.png")
    symbolicLink(dir.resolve("linked.png"), outsideImage)
    symbolicLink(dir.resolve("linked-album"), outside.resolve("album"))
    val watchFolder = watch(dir, deletesImported = true)
    val before = tree(dir)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    eventually(Files.exists(dir.resolve("photo.png")) shouldBe false)

    memory(watchFolder).keySet shouldBe Set("photo.png")
    recorded(watchFolder) shouldBe List(("photo.png", ImportOutcome.Imported, None))
    tree(dir) shouldBe before - "photo.png"
    Files.isSymbolicLink(dir.resolve("linked.png")) shouldBe true
    Files.isSymbolicLink(dir.resolve("linked-album")) shouldBe true
    for (file <- List(outsideImage, outsideNested)) {
      Files.exists(file) shouldBe true
      assetOf(file) shouldBe None
    }
  }

  test("A Watch folder with a destination mirrors its directory's tree under it") {

    /**
     * Setup:
     *
     * A Watch folder whose destination is the folder "Archive", on a directory with an image at its top, one in "2026" and one in
     * "2026/Trip". "Archive" holds a folder "2026" already.
     *
     * Assertions:
     *
     * After two scans the Import's destination is "Archive" and the three assets are out of Triage: the top one in "Archive", the
     * others in the existing "Archive/2026" and in "Archive/2026/Trip", which is created.
     */
    val archive = testApp.service.folder.add("Archive")
    val existing = testApp.service.folder.add("2026", archive.id)
    val dir = directory()
    val top = image(dir, "top.png")
    val year = image(dir, "2026/year.png")
    val trip = image(dir, "2026/Trip/trip.png")
    val watchFolder = watch(dir, destination = Some(archive))

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(3)

    importsOf(watchFolder).map(_.destFolderId) shouldBe List(archive.id)
    assetOf(top).map(asset => (asset.isTriaged, placeOf(asset))) shouldBe Some((false, List("Archive")))
    assetOf(year).map(asset => (asset.folderId, placeOf(asset))) shouldBe Some((existing.persistedId, List("Archive", "2026")))
    assetOf(trip).map(placeOf) shouldBe Some(List("Archive", "2026", "Trip"))
    watchFolders.cards().head.destination shouldBe Some("Archive")
  }

  test("A folder name conflict with an External folder is recorded once and retried when the name is free") {

    /**
     * Setup:
     *
     * The External folder "Archive" on a directory with a text file, and a Watch folder that keeps the folder structure in the
     * root folder and deletes imported files, on a directory with the images "archive/2026/b.png", "archive/a.png" and
     * "Beach/c.png".
     *
     * Assertions:
     *
     * Once the files have rested, a scan offers only the third to the pipeline, which imports it. The other two are recorded
     * failed in the scan's Import with the reason that an External folder has the name, are to be read again with no attempt
     * counted, and stay where they are. The next scan offers nothing and records nothing more. Once the External folder is
     * renamed, a scan imports both into a folder of the Library's own.
     *
     * Edge cases:
     *
     * After an Admin retries the failed files they are refused once more, in an Import of that scan.
     */
    val externalFolders = testApp.service.externalFolder
    val shown = directory()
    textFile(shown, "notes.txt")
    val archive = externalFolders.add(ExternalFolderSpec("Archive", shown.toString))
    val dir = directory()
    val refused = List("archive/2026/b.png", "archive/a.png")
    val files = refused.map(image(dir, _))
    val sea = image(dir, "Beach/c.png")
    val root = testApp.service.folder.getById(testContext.repository.rootFolderId)
    val watchFolder = watch(dir, destination = Some(root), deletesImported = true)
    val why = E.DESTINATION_FOLDER_NAME.format(E.FOLDER_NAME_EXTERNAL)
    val inOneImport = refused.map((_, ImportOutcome.Failed, Some(why)))
    val seaContent = Sha256.hex(sea)
    val contents = files.map(Sha256.hex(_))

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    recorded(watchFolder) shouldBe inOneImport :+ ("Beach/c.png", ImportOutcome.Imported, None)
    testApp.service.asset.getByChecksum(seaContent).map(placeOf) shouldBe Some(List("Beach"))
    memory(watchFolder).filter((path, _) => refused.contains(path)) shouldBe refused.map(_ -> (WatchFileState.Retry, 0)).toMap
    tree(dir) shouldBe Set("archive/", "archive/a.png", "archive/2026/", "archive/2026/b.png")

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    importsOf(watchFolder).size shouldBe 1

    watchFolders.retryFailed(watchFolder.persistedId) shouldBe 2
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    recorded(watchFolder).drop(3) shouldBe inOneImport

    externalFolders.update(archive.persistedId, ExternalFolderSpec("Old photos", shown.toString))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(2)
    contents.map(testApp.service.asset.getByChecksum(_).map(placeOf)) shouldBe
      List(Some(List("archive", "2026")), Some(List("archive")))
    tree(dir) shouldBe empty
  }

  test("An External folder name conflict during import defers the file without counting an attempt") {

    /**
     * Setup:
     *
     * A Watch folder that keeps the folder structure in the root folder, on a directory with the seen image "archive/a.png". The
     * next scan runs through a pipeline that adds the External folder "Archive" at the scan's first offer.
     *
     * Assertions:
     *
     * The file fails at its completion, with the reason that an External folder has the name, and is to be read again with no
     * attempt counted, as one refused before it was read. The next scan offers nothing. Once the External folder is renamed, a
     * scan imports the file.
     */
    val externalFolders = testApp.service.externalFolder
    val shown = directory()
    val dir = directory()
    val file = image(dir, "archive/a.png")
    val root = testApp.service.folder.getById(testContext.repository.rootFolderId)
    val watchFolder = watch(dir, destination = Some(root))
    scanAndSettle(watchFolder)
    val repository = testContext.repository
    def archive = asAdmin(repository)(externalFolders.all().headOption)
    val adding = pipelineThat(asAdmin(repository)(externalFolders.add(ExternalFolderSpec("Archive", shown.toString)): Unit))

    try {
      scan(watchFolder, adding) shouldBe ScanResult.Scanned(1)
      settle(watchFolder)
    } finally adding.shutdown()

    val why = E.DESTINATION_FOLDER_NAME.format(E.FOLDER_NAME_EXTERNAL)
    recorded(watchFolder) shouldBe List(("archive/a.png", ImportOutcome.Failed, Some(why)))
    memory(watchFolder) shouldBe Map("archive/a.png" -> (WatchFileState.Retry, 0))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    importsOf(watchFolder).size shouldBe 1

    externalFolders.update(archive.get.persistedId, ExternalFolderSpec("Old photos", shown.toString))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    assetOf(file).map(placeOf) shouldBe Some(List("archive"))
  }

  test("Three unsuccessful imports suspend retries until an Admin retries the failed files") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with one image, in a database that refuses its asset, like a
     * value that it cannot store, so every import fails. The first scan has seen the file.
     *
     * Assertions:
     *
     * Each of the next three scans records the file failed in an Import of its own; it is to be retried after the first two, and
     * parked after the third. Two more scans read nothing, and the file stays in the directory. Once the database accepts the
     * asset, retrying the failed files resets it to seen with no attempts, and the next scan imports and deletes it.
     *
     * Edge cases:
     *
     * The card counts the three failed files of the Imports, and one imported after the retry.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val content = Sha256.hex(file)
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val allow = refuse("INSERT", "asset", testContext.repository.persistedId, key = "repository_id")

    try {
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
      memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Retry, 1))
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
      memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Retry, 2))
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
      memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Parked, 3))

      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
      recorded(watchFolder).map(_._2) shouldBe List.fill(3)(ImportOutcome.Failed)
      Files.exists(file) shouldBe true
      watchFolders.cards().map(card => (card.imported, card.failed)) shouldBe List((0, 3))
    } finally allow()

    watchFolders.retryFailed(watchFolder.persistedId) shouldBe 1
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)

    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Handled, 0))
    testApp.service.asset.getByChecksum(content) should not be empty
    Files.exists(file) shouldBe false
    watchFolders.cards().map(card => (card.imported, card.failed)) shouldBe List((1, 3))
  }

  test("Storage failures do not count as attempts, and import resumes when Storage is available") {

    /**
     * Setup:
     *
     * Watch folders that delete imported files, each on a directory with one image that a first scan has seen. The Library's
     * store accepts no file, as on a full disk, or the staging directory accepts no copy of one.
     *
     * Assertions:
     *
     * Each of the next four scans, more than it takes to park a file, records the image failed with a storage error in an Import
     * of its own and leaves it as it was, with no attempt counted, in its directory. Once it can be stored, the next scan imports
     * and deletes it without an Admin asking.
     */
    val staging = testApp.service.staging.dir
    def breakStaging(): Unit = {
      org.apache.commons.io.FileUtils.deleteDirectory(staging.toFile)
      Files.createFile(staging): Unit
    }
    val failures = List[(String, () => Unit, () => Unit)](
      ("the store", () => breakFileStore(testContext.repository), () => restoreFileStore(testContext.repository)),
      ("staging", () => breakStaging(), () => Files.delete(staging))
    )
    for ((name, break, repair) <- failures) withClue(s"$name: ") {
      val dir = directory()
      val file = image(dir, "a.png")
      val content = Sha256.hex(file)
      val watchFolder = watch(dir, name = name, deletesImported = true)
      scanAndSettle(watchFolder)
      val scans = Const.WatchFolder.MAX_ATTEMPTS + 1

      break()
      try
        for (n <- 1 to scans) withClue(s"scan $n: ") {
          scanAndSettle(watchFolder)
          memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
        }
      finally repair()
      recorded(watchFolder) shouldBe List.fill(scans)(("a.png", ImportOutcome.Failed, Some("Storage error")))
      Files.exists(file) shouldBe true

      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
      testApp.service.asset.getByChecksum(content) should not be empty
      Files.exists(file) shouldBe false
    }
  }

  test("An unsupported file is not retried until it changes or an Admin retries failed files") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with one text file, which no import supports.
     *
     * Assertions:
     *
     * The second scan records the file unsupported; it is remembered as final with no attempt counted and stays in the directory.
     * Further scans read nothing. Retrying the failed files makes the next scan record it unsupported again, final.
     *
     * Edge cases:
     *
     * Rewritten, the file is a new file: seen by one scan, read by the next.
     */
    val dir = directory()
    val file = textFile(dir, "notes.txt")
    val watchFolder = watch(dir, deletesImported = true)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    memory(watchFolder) shouldBe Map("notes.txt" -> (WatchFileState.Final, 0))
    recorded(watchFolder).map(file => (file._1, file._2)) shouldBe List(("notes.txt", ImportOutcome.Unsupported))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    Files.exists(file) shouldBe true

    watchFolders.retryFailed(watchFolder.persistedId) shouldBe 1
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    memory(watchFolder) shouldBe Map("notes.txt" -> (WatchFileState.Final, 0))
    importsOf(watchFolder) should have size 2

    textFile(dir, "notes.txt", "and longer")
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    memory(watchFolder) shouldBe Map("notes.txt" -> (WatchFileState.Seen, 0))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    Files.exists(file) shouldBe true
  }

  test("A queue refusal records a failure without counting an attempt, and a later scan retries the file") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with two images, both seen by a first scan, and an import queue of the test's own, shut down.
     *
     * Assertions:
     *
     * A scan through that queue ends at its first file, which is recorded failed in a closed Import; the second is not recorded,
     * and both stay seen with no attempt. A scan through the instance's own queue then imports both.
     */
    val dir = directory()
    val first = image(dir, "a.png")
    val second = image(dir, "b.png")
    val watchFolder = watch(dir)
    scanAndSettle(watchFolder)
    val closedQueue = ImportPipelineService(testApp)
    closedQueue.shutdown()

    scan(watchFolder, closedQueue) shouldBe ScanResult.Scanned(0)
    settle(watchFolder)

    recorded(watchFolder) shouldBe List(("a.png", ImportOutcome.Failed, Some("Import queue unavailable")))
    importsOf(watchFolder).map(_.isInProgress) shouldBe List(false)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0), "b.png" -> (WatchFileState.Seen, 0))

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(2)
    assetOf(first) should not be empty
    assetOf(second) should not be empty
  }

  test("One scan of a Watch folder runs at a time") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with one seen image. The test holds a transaction that has written the Watch folder's row, so
     * a scan cannot finish remembering what it found, and asks for two scans in a row.
     *
     * Assertions:
     *
     * The second scan reports at once that it did not start, while the first still runs. Once the transaction ends the first scan
     * imports the file once.
     */
    val dir = directory()
    image(dir, "a.png")
    val watchFolder = watch(dir)
    scanAndSettle(watchFolder)

    val first = testApp.txManager.withTransaction {
      update("UPDATE import_watch_folder SET name = name WHERE id = ?", watchFolder.persistedId)
      val first = watchFolders.scan(watchFolder.persistedId)
      Await.result(watchFolders.scan(watchFolder.persistedId), 10.seconds) shouldBe ScanResult.NotStarted
      first.isCompleted shouldBe false
      watchFolders.cards().map(_.isScanning) shouldBe List(true)
      first
    }

    Await.result(first, 60.seconds) shouldBe ScanResult.Scanned(1)
    settle(watchFolder)
    recorded(watchFolder) shouldBe List(("a.png", ImportOutcome.Imported, None))
    watchFolders.cards().map(_.isScanning) shouldBe List(false)
  }

  test("A file imported while the next scan loads tracked files is not queued again") {

    /**
     * Setup:
     *
     * A Watch folder with one image, seen and rested. On PostgreSQL it also remembers 100,000 other files, so reading its memory
     * takes far longer than settling one file, and the memory's table is locked as a second scan offers the image: the image's
     * import waits at its memory write, and a third scan at its memory read. Once released, the third scan's read starts with the
     * image unread, and the image settles meanwhile. On SQLite, whose one write connection never lets a file settle inside a
     * scan's transaction, the scans run without the lock.
     *
     * Assertions:
     *
     * The third scan hands nothing to the pipeline, since the image was in it when the scan looked. It is imported once and
     * remembered as handled.
     */
    val isPostgres = testApp.dataSourceType == Const.DbEngineName.POSTGRES
    val dir = directory()
    image(dir, "only.png")
    val watchFolder = watch(dir)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)

    val locked = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val locker = new java.util.concurrent.atomic.AtomicReference[Option[(Thread, AnyRef)]](None)

    if (isPostgres) testApp.txManager.withTransaction {
      update(
        "INSERT INTO watch_folder_file (id, repository_id, watch_folder_id, rel_path, size_bytes, modified_at, state, last_seen_at) " +
          "SELECT lpad(n::text, 36, '0'), ?, ?, 'elsewhere/' || n, 1, 1, 'handled', now() FROM generate_series(1, 100000) AS n",
        testContext.repository.persistedId,
        watchFolder.persistedId
      )
    }

    // Locks the memory's table as the scan offers its file, which then settles only once the lock is released
    val locking = pipelineThat {
      if (isPostgres) {
        val pid = new java.util.concurrent.atomic.AtomicReference[AnyRef]()
        val (thread, _) = onAnotherThread {
          testApp.txManager.withTransaction {
            update("LOCK TABLE watch_folder_file IN ACCESS EXCLUSIVE MODE")
            pid.set(backendPid())
            locked.countDown()
            holdUntil(release)
          }
        }
        locked.await(30, TimeUnit.SECONDS) shouldBe true
        locker.set(Some((thread, pid.get)))
      }
    }
    // Counted by the lock's holder: the import and the scan run on threads the test does not start
    def waitingOnTheLock: Int = backendsWaitingOn(locker.get.get._2)

    try {
      scan(watchFolder, locking) shouldBe ScanResult.Scanned(1)
      // The image's import waits at its memory's write
      if (isPostgres) eventually(waitingOnTheLock shouldBe 1)

      val next = watchFolders.scan(watchFolder.persistedId)
      // And the next scan at its read of the memory
      if (isPostgres) eventually(waitingOnTheLock shouldBe 2)
      release.countDown()

      Await.result(next, 60.seconds) shouldBe ScanResult.Scanned(0)
      settle(watchFolder)
    } finally {
      release.countDown()
      locker.get.foreach((thread, _) => thread.join(THREAD_WAIT_SECONDS * 1000L))
      locking.shutdown()
    }

    recorded(watchFolder) shouldBe List(("only.png", ImportOutcome.Imported, None))
    importsOf(watchFolder) should have size 1
    memory(watchFolder)("only.png") shouldBe (WatchFileState.Handled, 0)
  }

  /**
   * `workWhileHolding` of a scan of the Watch folder, each of `meanwhile` run as the suite's Admin. Returns the scan's result and
   * what each of `meanwhile` threw.
   */
  private def scanWhileHolding(watchFolder: WatchFolder)(first: => Unit)(
      meanwhile: (() => Unit)*): (ScanResult, List[Option[Throwable]]) = {
    val repository = testContext.repository
    workWhileHolding(first)(watchFolders.scan(watchFolder.persistedId))(
      meanwhile.map(other => () => asAdmin(repository)(other()))*)
  }

  test("Retrying failed files and forgetting missing files wait for the same Watch folder lock as a scan") {

    /**
     * Setup:
     *
     * A Watch folder scanned once. A third transaction holds its row, as a scan writing its memory does, until a retry of its
     * failed files waits on it; then again until the prune's forgetting of absent files waits on it (`contend`).
     *
     * Assertions:
     *
     * Each waits for the row before it writes the Watch folder's files, and then ends: neither changes a file a scan is
     * remembering at the same time.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    image(dir, "a.png")
    val watchFolder = watch(dir)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    def holdingTheRow: Unit = query("SELECT id FROM import_watch_folder WHERE id = ? FOR UPDATE", watchFolder.persistedId): Unit

    contend(first = holdingTheRow, second = watchFolders.retryFailed(watchFolder.persistedId): Unit)
    contend(first = holdingTheRow, second = watchFolders.forgetAbsent(30))

    memory(watchFolder).keySet shouldBe Set("a.png")
  }

  test("A scan and a concurrent Watch folder edit both finish and preserve the edit") {

    /**
     * Setup:
     *
     * A Watch folder whose image was imported and has changed since, beside a new image. A third transaction holds the Watch
     * folder's row while a scan reaches its memory write and waits; then an edit switching the deletion of imported files on
     * starts and waits; then the row is let go.
     *
     * Assertions:
     *
     * Neither fails. The scan, first in line, remembers the changed image and the new one as seen and reads neither yet; the
     * Watch folder deletes imported files from then on.
     *
     * Edge cases:
     *
     * A memory write that updates the changed image's row before it writes the Watch folder's would hold that row while the edit,
     * holding the Watch folder's, reads its imported files again: a deadlock PostgreSQL ends by failing one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    image(dir, "changed.png")
    val watchFolder = watch(dir)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    image(dir, "changed.png", size = 60)
    image(dir, "new.png")

    val (result, failures) =
      scanWhileHolding(watchFolder)(
        query("SELECT id FROM import_watch_folder WHERE id = ? FOR UPDATE", watchFolder.persistedId): Unit)(
        () => watchFolders.update(watchFolder.persistedId, WatchFolderSpec(watchFolder.name, dir.toString, None, true)): Unit)

    failures shouldBe List(None)
    result shouldBe ScanResult.Scanned(0)
    watchFolders.getById(watchFolder.persistedId).deletesImported shouldBe true
    memory(watchFolder) shouldBe Map("changed.png" -> (WatchFileState.Seen, 0), "new.png" -> (WatchFileState.Seen, 0))
  }

  test("Removing a Watch folder during a scan stops the scan and prevents imports") {

    /**
     * Setup:
     *
     * A Watch folder with an image it has not seen. Its removal holds its transaction open while a scan reaches its memory write
     * and waits; then the removal commits.
     *
     * Assertions:
     *
     * The scan ends as blocked by the removal, remembering nothing, and nothing is imported.
     *
     * Edge cases:
     *
     * A memory write that inserts the image's row before it writes the Watch folder's fails its foreign key once the removal
     * commits, and the scan would end with a stack trace.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    image(dir, "new.png")
    val watchFolder = watch(dir)

    val (result, _) = scanWhileHolding(watchFolder)(watchFolders.remove(watchFolder.persistedId))()

    result shouldBe ScanResult.Blocked(altitude.core.service.WatchFolderService.REMOVED)
    intercept[NotFoundException](watchFolders.getById(watchFolder.persistedId))
    testApp.txManager.asReadOnly(
      query("SELECT id FROM watch_folder_file WHERE watch_folder_id = ?", watchFolder.persistedId)) shouldBe
      empty
    importsOf(watchFolder) shouldBe empty
  }

  test("A returning Watch folder directory does not clear a concurrent pause due to its owner's deactivation") {

    /**
     * Setup:
     *
     * A second Admin's Watch folder, whose last scan found its directory missing; the directory is back since. The suite's Admin
     * deactivates the owner, which pauses the Watch folder, and holds that transaction open while a scan, which read the Watch
     * folder before the pause, reaches its memory write and waits; then the deactivation commits.
     *
     * Assertions:
     *
     * The Watch folder stays paused with the deactivation's reason: the scan finds the directory available again but does not
     * clear a pause's reason.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val owner = testContext.persistAdmin()
    val dir = directory()
    switchContextUser(owner)
    val watchFolder = watch(dir)
    switchContextUser(admin)
    val away = tempRoot.resolve(s"away-${java.util.UUID.randomUUID}")
    Files.move(dir, away)
    scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_MISSING)
    Files.move(away, dir)

    val (result, _) =
      scanWhileHolding(watchFolder)(testApp.service.user.deactivate(admin.persistedId, owner.persistedId))()

    result shouldBe ScanResult.Scanned(0)
    val stored = watchFolders.getById(watchFolder.persistedId)
    (stored.isPaused, stored.statusReason) shouldBe (true, Some(Const.WatchFolder.OWNER_DEACTIVATED))
  }

  test("A scan finding a returning directory and a concurrent owner deactivation both commit") {

    /**
     * Setup:
     *
     * On PostgreSQL, a second Admin's Watch folder whose last scan found its directory missing; the directory is back since, and
     * the image it remembers there was rewritten. A third transaction holds what the Watch folder remembers of the image while a
     * scan waits to write it; then the suite's Admin deactivates the owner, which waits for the Watch folder's row; then the
     * image's row is let go.
     *
     * Assertions:
     *
     * Both commit: the scan ends as scanned, the owner is deactivated, and the Watch folder is paused with the deactivation's
     * reason.
     *
     * Edge cases:
     *
     * The scan writes the Watch folder's row once, with its status reason, so it share-locks no account that the deactivation
     * holds (**Lock order**).
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val owner = testContext.persistAdmin()
    val dir = directory()
    image(dir, "a.png")
    switchContextUser(owner)
    val watchFolder = watch(dir)
    switchContextUser(admin)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    val away = tempRoot.resolve(s"away-${java.util.UUID.randomUUID}")
    Files.move(dir, away)
    scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_MISSING)
    Files.move(away, dir)
    image(dir, "a.png", size = 77)

    val (result, failures) = scanWhileHolding(watchFolder)(
      query(
        "SELECT id FROM watch_folder_file WHERE watch_folder_id = ? AND rel_path = ? FOR UPDATE",
        watchFolder.persistedId,
        "a.png") should have size 1)(() => testApp.service.user.deactivate(admin.persistedId, owner.persistedId))

    (result, failures) shouldBe (ScanResult.Scanned(0), List(None))
    val stored = watchFolders.getById(watchFolder.persistedId)
    (stored.isPaused, stored.statusReason) shouldBe (true, Some(Const.WatchFolder.OWNER_DEACTIVATED))
    testApp.service.user.getById(owner.persistedId).isActive shouldBe false
  }

  test("Editing a paused Watch folder during resume leaves it resumed") {

    /**
     * Setup:
     *
     * A paused Watch folder. Its resume holds its transaction open while an edit of its name, which reads it paused, waits on it;
     * then the resume commits.
     *
     * Assertions:
     *
     * The Watch folder is resumed and has the edit's name: an edit writes no pause of its own.
     */
    val dir = directory()
    val watchFolder = watch(dir)
    watchFolders.pause(watchFolder.persistedId)
    val repository = testContext.repository

    contend(
      asAdmin(repository)(watchFolders.resume(watchFolder.persistedId)),
      asAdmin(repository)(watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Edited", dir.toString)): Unit)
    )

    val stored = watchFolders.getById(watchFolder.persistedId)
    (stored.name, stored.isPaused) shouldBe ("Edited", false)
  }

  test("Resuming a Watch folder with a missing owner keeps an owner set by a concurrent edit") {

    /**
     * Setup:
     *
     * A second Admin's Watch folder, paused by that Admin's deactivation. A third Admin edits it, which makes them its owner, and
     * holds that transaction open while the suite's Admin resumes it, having read the deactivated owner, and waits on its row;
     * then the edit commits.
     *
     * Assertions:
     *
     * The Watch folder is resumed with the edit's name and stays the editing Admin's: the resume gives it to the resuming Admin
     * only while the owner it read still owns it, so it overwrites no owner an edit made meanwhile.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val (owner, editor) = (testContext.persistAdmin(), testContext.persistAdmin())
    val dir = directory()
    switchContextUser(owner)
    val watchFolder = watch(dir)
    switchContextUser(admin)
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)
    watchFolders.getById(watchFolder.persistedId).isPaused shouldBe true
    val repository = testContext.repository

    contend(
      RequestContext.account.withValue(Some(editor)) {
        watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Edited", dir.toString)): Unit
      },
      asAdmin(repository)(watchFolders.resume(watchFolder.persistedId))
    )

    val stored = watchFolders.getById(watchFolder.persistedId)
    (stored.name, stored.isPaused, stored.accountId) shouldBe ("Edited", false, editor.persistedId)
  }

  test("Resuming a concurrently removed Watch folder returns not found after removal commits") {

    /**
     * Setup:
     *
     * A paused Watch folder. Its removal holds its transaction open while a resume of it waits on its row; then the removal
     * commits.
     *
     * Assertions:
     *
     * The resume fails with `NotFoundException`, as a resume of an unknown Watch folder does, rather than report a resume of a
     * row that is gone; the Watch folder stays removed.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val watchFolder = watch(directory())
    watchFolders.pause(watchFolder.persistedId)
    val repository = testContext.repository

    intercept[NotFoundException] {
      contend(
        asAdmin(repository)(watchFolders.remove(watchFolder.persistedId)),
        asAdmin(repository)(watchFolders.resume(watchFolder.persistedId))
      )
    }
    intercept[NotFoundException](watchFolders.getById(watchFolder.persistedId))
  }

  test("A scan does not pause a Watch folder when an Admin's concurrent edit has replaced its former owner") {

    /**
     * Setup:
     *
     * A second Admin's Watch folder, unpaused though its owner was deactivated, as a scan finds one whose deactivation did not
     * pause it. The suite's Admin edits it, which makes them its owner, and holds that transaction open while a scan, which read
     * the deactivated owner, pauses it and waits; then the edit commits.
     *
     * Assertions:
     *
     * The scan does not start, rather than be blocked for the owner it read, and the Watch folder is not paused and has no
     * reason: it is the editing Admin's, with the edit's name.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val owner = testContext.persistAdmin()
    val dir = directory()
    switchContextUser(owner)
    val watchFolder = watch(dir)
    switchContextUser(admin)
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)
    testApp.txManager.withTransaction(
      update("UPDATE import_watch_folder SET is_paused = FALSE, status_reason = NULL WHERE id = ?", watchFolder.persistedId))

    val (result, _) =
      scanWhileHolding(watchFolder)(watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Edited", dir.toString)): Unit)()

    result shouldBe ScanResult.NotStarted
    val stored = watchFolders.getById(watchFolder.persistedId)
    (stored.name, stored.isPaused, stored.statusReason, stored.accountId) shouldBe ("Edited", false, None, admin.persistedId)
  }

  test("A scan does not pause a Watch folder whose owner was just reactivated") {

    /**
     * Setup:
     *
     * A second Admin's Watch folder, unpaused though its owner was deactivated, as a scan finds one whose deactivation did not
     * pause it. The suite's Admin reactivates the owner and, in the same transaction, holds the Watch folder's row, while a scan
     * that read the deactivated owner goes to pause it and waits; then the reactivation commits.
     *
     * Assertions:
     *
     * The scan does not start, and the Watch folder is not paused and has no reason: its owner is an active Admin again.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val owner = testContext.persistAdmin()
    val dir = directory()
    switchContextUser(owner)
    val watchFolder = watch(dir)
    switchContextUser(admin)
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)
    testApp.txManager.withTransaction(
      update("UPDATE import_watch_folder SET is_paused = FALSE, status_reason = NULL WHERE id = ?", watchFolder.persistedId))

    val (result, _) = scanWhileHolding(watchFolder) {
      testApp.service.user.reactivate(admin.persistedId, owner.persistedId)
      query("SELECT id FROM import_watch_folder WHERE id = ? FOR UPDATE", watchFolder.persistedId): Unit
    }()

    result shouldBe ScanResult.NotStarted
    val stored = watchFolders.getById(watchFolder.persistedId)
    (stored.isPaused, stored.statusReason, stored.accountId) shouldBe (false, None, owner.persistedId)
  }

  test("A scan cannot save file records from a Watch folder's old directory after a concurrent path change") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with an image it has not seen, and a second, empty directory. An edit moving the Watch folder
     * to the second directory holds its transaction open while a scan, which read the first, reaches its memory write and waits;
     * then the edit commits.
     *
     * Assertions:
     *
     * The scan ends as blocked by the change of path, remembering nothing, and the Watch folder is on the second directory with
     * no status reason.
     *
     * Edge cases:
     *
     * A memory write that went on would remember the first directory's image in the memory the edit had cleared for the second.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    image(dir, "old.png")
    val moved = directory("moved")
    val watchFolder = watch(dir)

    val (result, _) = scanWhileHolding(watchFolder)(
      watchFolders.update(watchFolder.persistedId, WatchFolderSpec(watchFolder.name, moved.toString)): Unit)()

    result shouldBe ScanResult.Blocked(altitude.core.service.WatchFolderService.PATH_CHANGED)
    memory(watchFolder) shouldBe empty
    val stored = watchFolders.getById(watchFolder.persistedId)
    (stored.path, stored.statusReason) shouldBe (moved.toString, None)
  }

  test("A scan finding the old directory unavailable leaves the Watch folder's new directory status alone") {

    /**
     * Setup:
     *
     * A Watch folder whose path is a symbolic link that now leads to an External folder's directory. As a scan checks that path,
     * an Admin edits it to another directory.
     *
     * Assertions:
     *
     * The scan is blocked for the overlap of the path it read, and the Watch folder, on the new one, is being watched, with no
     * status reason.
     */
    val shown = directory("shown")
    testApp.service.externalFolder.add(ExternalFolderSpec("Archive", shown.toString))
    val link = symbolicLink(directory("links").resolve("link"), directory())
    val watchFolder = watch(link)
    Files.delete(link)
    symbolicLink(link, shown)
    val moved = directory("moved")
    val repository = testContext.repository

    val meanwhile = askedFirst(shown) {
      asAdmin(repository)(watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Phone sync", moved.toString)): Unit)
    }
    val service = new WatchFolderService(testApp) { override protected def realPaths: RealPaths = meanwhile }
    Await.result(service.scan(watchFolder.persistedId), 60.seconds) shouldBe
      ScanResult.Blocked(Const.ExternalFolder.PATH_OVERLAPS)

    val List(card) = watchFolders.cards(): @unchecked
    (card.watchFolder.path, card.status, card.reason) shouldBe (moved.toString, WatchFolderStatus.Watching, None)
  }

  test("An unavailable Watch folder reports why, retains its file records and resumes scans when its directory returns") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with two images, both imported by two scans. The directory is then moved away.
     *
     * Assertions:
     *
     * The next scan is blocked because the path does not exist, which is stored as the status reason and shown on the Unavailable
     * card; the memory is kept. With a file where the directory was, the reason is that it is not a directory. Once the directory
     * is back, a scan clears the reason, the card says Watching, and nothing is read again.
     *
     * Edge cases:
     *
     * A Watch folder that deletes imported files is unavailable while the server cannot write to its directory.
     */
    val dir = directory()
    image(dir, "a.png")
    image(dir, "b.png")
    val watchFolder = watch(dir)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
    val remembered = memory(watchFolder)
    val away = tempRoot.resolve(s"away-${java.util.UUID.randomUUID}")

    def card = watchFolders.cards().head

    Files.move(dir, away)
    scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_MISSING)
    watchFolders.getById(watchFolder.persistedId).statusReason shouldBe Some(Const.WatchFolder.PATH_MISSING)
    (card.status, card.reason) shouldBe (WatchFolderStatus.Unavailable, Some(Const.WatchFolder.PATH_MISSING))
    memory(watchFolder) shouldBe remembered

    Files.createFile(dir)
    scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_NOT_DIRECTORY)
    (card.status, card.reason) shouldBe (WatchFolderStatus.Unavailable, Some(Const.WatchFolder.PATH_NOT_DIRECTORY))
    memory(watchFolder) shouldBe remembered

    Files.delete(dir)
    Files.move(away, dir)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    watchFolders.getById(watchFolder.persistedId).statusReason shouldBe None
    (card.status, card.reason) shouldBe (WatchFolderStatus.Watching, None)
    memory(watchFolder) shouldBe remembered
    importsOf(watchFolder) should have size 1

    watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Phone sync", dir.toString, deletesImported = true)): Unit
    assume(posixPermissions)
    try {
      Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"))
      assume(!Files.isWritable(dir))
      scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_UNWRITABLE)
      (card.status, card.reason) shouldBe (WatchFolderStatus.Unavailable, Some(Const.WatchFolder.PATH_UNWRITABLE))
    } finally Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"))
  }

  test("A Watch folder reports an unreadable directory on its card and imports the rest of the tree") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with an image at its top, one in "locked" and one in "open/deep", "locked" then made
     * unreadable to the server.
     *
     * Assertions:
     *
     * Two scans import the top image and the one in "open/deep", walking past "locked". The stored status reason, shown on the
     * Unavailable card, names "locked" and says the rest is scanned, and nothing in "locked" is remembered. Once "locked" is
     * readable again, a scan clears the reason and two scans import its image.
     *
     * Edge cases:
     *
     * The deletion notice's file count, asked meanwhile, counts the two readable files.
     */
    val dir = directory()
    image(dir, "top.png")
    val hidden = image(dir, "locked/hidden.png")
    image(dir, "open/deep/deep.png")
    val locked = hidden.getParent
    val watchFolder = watch(dir)
    val reason = Const.WatchFolder.DIRECTORY_UNREADABLE.format(locked)

    def card = watchFolders.cards().head

    assume(posixPermissions)
    try {
      Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
      assume(!Files.isReadable(locked))

      scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
      recorded(watchFolder).toSet shouldBe
        Set(("top.png", ImportOutcome.Imported, None), ("open/deep/deep.png", ImportOutcome.Imported, None))
      watchFolders.getById(watchFolder.persistedId).statusReason shouldBe Some(reason)
      (card.status, card.reason) shouldBe (WatchFolderStatus.Unavailable, Some(reason))
      memory(watchFolder).keySet shouldBe Set("top.png", "open/deep/deep.png")
      watchFolders.fileCount(dir.toString, watchFolder.id) shouldBe Some(2)
    } finally Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"))

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    watchFolders.getById(watchFolder.persistedId).statusReason shouldBe None
    (card.status, card.reason) shouldBe (WatchFolderStatus.Watching, None)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    assetOf(hidden) shouldBe defined
  }

  test("A path too long to track is skipped and named on the Watch folder's card") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with an image at its top and one so deep that its path under the directory passes
     * `Const.WatchFolder.MAX_PATH_BYTES`, and past the 2652 bytes PostgreSQL's index on the memory takes. A file system that
     * cannot hold so long a path cancels the test.
     *
     * Assertions:
     *
     * Two scans import the top image and skip the deep one, which is neither remembered nor recorded. The stored status reason,
     * shown on the Unavailable card, names the deep file's path, shortened, and says the rest is scanned.
     */
    val dir = directory()
    image(dir, "top.png")
    // Random names, which PostgreSQL's compression of an index row does not shrink below its limit
    val deepPath = (List.fill(14)(Random.alphanumeric.take(200).mkString) :+ "deep.png").mkString("/")
    deepPath.getBytes(java.nio.charset.StandardCharsets.UTF_8).length should be > 2652
    val deep =
      try Some(image(dir, deepPath))
      catch { case _: java.io.IOException => None }
    assume(deep.isDefined)
    val watchFolder = watch(dir)
    val shown = deepPath.take(Const.WatchFolder.SHOWN_PATH_LENGTH) + "…"
    val reason = Const.WatchFolder.PATH_TOO_LONG.format(Const.WatchFolder.MAX_PATH_BYTES, shown)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    recorded(watchFolder) shouldBe List(("top.png", ImportOutcome.Imported, None))
    memory(watchFolder).keySet shouldBe Set("top.png")
    watchFolders.getById(watchFolder.persistedId).statusReason shouldBe Some(reason)
    val card = watchFolders.cards().head
    (card.status, card.reason) shouldBe (WatchFolderStatus.Unavailable, Some(reason))
  }

  test("A scan treats two names that resolve to the same path as one file and reports the skipped name") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with an image, and two more images whose names hold a byte that is no character in the JVM's
     * file name encoding, a different byte each, so both names read as one. Only Linux lets a test write such names; elsewhere
     * the test is cancelled.
     *
     * Assertions:
     *
     * Two scans import the image and the one of the two whose name's bytes sort first, and the memory holds one file for their
     * path. The stored status reason, shown on the Unavailable card, names the other by its bytes, percent-encoded, and says the
     * rest is scanned. A third scan reads nothing.
     */
    assume(System.getProperty("os.name") == "Linux")
    val dir = directory()
    image(dir, "plain.png")
    image(dir, "first.png")
    image(dir, "second.png")
    // Neither 0xFF nor 0xFE is a byte of UTF-8 text, or of ASCII: each name reads with U+FFFD in its place
    val renamed =
      new ProcessBuilder("sh", "-c", """mv first.png "$(printf 'odd\377.png')" && mv second.png "$(printf 'odd\376.png')"""")
        .directory(dir.toFile)
        .start()
        .waitFor()
    renamed shouldBe 0
    val odd = tree(dir).filter(_.startsWith("odd"))
    assume(odd.size == 1)

    val watchFolder = watch(dir)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
    recorded(watchFolder).map(file => (file._1, file._2)).toSet shouldBe
      Set(("plain.png", ImportOutcome.Imported), (odd.head, ImportOutcome.Imported))
    memory(watchFolder).keySet shouldBe Set("plain.png", odd.head)
    val reason = Const.WatchFolder.NAME_READS_AS_ANOTHER.format("odd%FF.png")
    watchFolders.getById(watchFolder.persistedId).statusReason shouldBe Some(reason)
    val card = watchFolders.cards().head
    (card.status, card.reason) shouldBe (WatchFolderStatus.Unavailable, Some(reason))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
  }

  test("A Watch folder pauses without touching files while its destination is in the Trash") {

    /**
     * Setup:
     *
     * A Watch folder with the destination "Scans", on a directory with one seen image. "Scans" is then recycled.
     *
     * Assertions:
     *
     * A scan is blocked with the destination in the Trash, and a manual scan is refused saying so. The card says Paused with that
     * reason, though the Watch folder is not stored as paused. No Import is opened and the file stays seen and in the directory.
     * Once the folder is restored, a scan imports the file into it, and the card says Watching.
     *
     * Edge cases:
     *
     * Replacing a lost destination resumes the Watch folder too: with "Scans" recycled again and the Watch folder edited to
     * "Other", a second image is imported into "Other".
     */
    val scans = testApp.service.folder.add("Scans")
    val other = testApp.service.folder.add("Other")
    val dir = directory()
    val file = image(dir, "a.png")
    val watchFolder = watch(dir, destination = Some(scans))
    scanAndSettle(watchFolder)

    def card = watchFolders.cards().head
    def recycleScans(): Unit = testApp.service.library.deleteFolderById(scans.persistedId)

    recycleScans()
    scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.DESTINATION_LOST)
    intercept[IllegalOperationException](watchFolders.scanNow(watchFolder.persistedId)).getMessage shouldBe E.DESTINATION_IN_TRASH
    (card.status, card.reason) shouldBe (WatchFolderStatus.Paused, Some(Const.WatchFolder.DESTINATION_LOST))
    watchFolders.getById(watchFolder.persistedId).isPaused shouldBe false
    importsOf(watchFolder) shouldBe empty
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
    Files.exists(file) shouldBe true

    testApp.service.folder.restoreRecycled(testApp.service.folder.getById(scans.persistedId)): Unit
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    assetOf(file).map(placeOf) shouldBe Some(List("Scans"))
    (card.status, card.reason) shouldBe (WatchFolderStatus.Watching, None)

    recycleScans()
    val second = image(dir, "b.png")
    scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.DESTINATION_LOST)
    watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Phone sync", dir.toString, other.id)): Unit
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    assetOf(second).map(placeOf) shouldBe Some(List("Other"))
  }

  test("Recycling the destination stops the scan without counting an attempt for its queued file") {

    /**
     * Setup:
     *
     * A Watch folder with the destination "Scans", on a directory with two seen images. The next scan runs through a pipeline
     * that recycles "Scans" at the scan's first offer.
     *
     * Assertions:
     *
     * The first file is recorded failed for the destination in the Trash, and the second is not recorded, the scan having ended.
     * Both stay seen with no attempt and in the directory, and neither is an asset.
     */
    val scans = testApp.service.folder.add("Scans")
    val dir = directory()
    val first = image(dir, "a.png")
    val second = image(dir, "b.png")
    val watchFolder = watch(dir, destination = Some(scans))
    scanAndSettle(watchFolder)
    val repository = testContext.repository
    val recycling = pipelineThat(asAdmin(repository)(testApp.service.library.deleteFolderById(scans.persistedId)))

    try {
      scan(watchFolder, recycling) shouldBe ScanResult.Scanned(1)
      settle(watchFolder)
    } finally recycling.shutdown()

    recorded(watchFolder) shouldBe List(("a.png", ImportOutcome.Failed, Some(E.DESTINATION_IN_TRASH)))
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0), "b.png" -> (WatchFileState.Seen, 0))
    for (file <- List(first, second)) {
      Files.exists(file) shouldBe true
      assetOf(file) shouldBe None
    }
  }

  test("Pausing a Watch folder stops its scans until it is resumed") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with one image, seen by a first scan, then paused.
     *
     * Assertions:
     *
     * It is stored as paused and its card says Paused, with no reason. A scan reads nothing, a manual scan is refused, and a scan
     * of every Watch folder leaves it out: the file stays seen and no Import is opened. Resumed, it is watching again, and a scan
     * of every Watch folder imports the file.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val watchFolder = watch(dir)
    scanAndSettle(watchFolder)

    watchFolders.pause(watchFolder.persistedId)

    watchFolders.getById(watchFolder.persistedId).isPaused shouldBe true
    watchFolders.cards().map(card => (card.status, card.reason)) shouldBe List((WatchFolderStatus.Paused, None))
    scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(WatchFolderStatus.Paused.label)
    intercept[IllegalOperationException](watchFolders.scanNow(watchFolder.persistedId)).getMessage shouldBe E.WATCH_FOLDER_PAUSED
    watchFolders.scanAll()
    settle(watchFolder)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
    importsOf(watchFolder) shouldBe empty

    watchFolders.resume(watchFolder.persistedId)

    watchFolders.cards().map(card => (card.status, card.reason)) shouldBe List((WatchFolderStatus.Watching, None))
    watchFolders.scanAll()
    eventually(assetOf(file) should not be empty)
    settle(watchFolder)
    watchFolders.getById(watchFolder.persistedId).accountId shouldBe admin.persistedId
  }

  test("A scan of every Watch folder reads the Watch folders of every Library") {

    /**
     * Setup:
     *
     * Two Libraries, each with a Watch folder on a directory of its own holding one image.
     *
     * Assertions:
     *
     * Two scans of every Watch folder, asked for from the first Library, import each image into its Watch folder's Library alone.
     */
    val firstLibrary = testContext.repository
    val firstDir = directory("first")
    val firstFile = image(firstDir, "a.png")
    val firstWatch = watch(firstDir, name = "First")
    val secondLibrary = addLibrary()
    switchContextRepo(secondLibrary)
    val secondDir = directory("second")
    val secondFile = image(secondDir, "b.png")
    val secondWatch = watch(secondDir, name = "Second")
    switchContextRepo(firstLibrary)

    def settleBoth(): Unit = {
      settle(firstWatch)
      settle(secondWatch)
      testContext.letWatchedFilesRest()
    }

    watchFolders.scanAll()
    settleBoth()
    watchFolders.scanAll()
    eventually {
      assetOf(firstFile) should not be empty
      asAdmin(secondLibrary)(assetOf(secondFile)) should not be empty
    }
    settleBoth()

    assetOf(secondFile) shouldBe None
    asAdmin(secondLibrary)(assetOf(firstFile)) shouldBe None
  }

  test("A Scan now reports its walk as a Background task, and a round's scan reports none") {

    /**
     * Setup:
     *
     * A Watch folder named "Camera uploads" on a directory with three images, one of them in a subdirectory, and a listener that
     * collects the reports of the Library's scanning tasks.
     *
     * Assertions:
     *
     * A scan of every Watch folder, as a round runs, reports nothing. Then a Scan now reports one Watch folder task, labelled
     * with the Watch folder's name: it starts with nothing done, never has a total, and ends as finished with the three files
     * counted.
     *
     * Edge cases:
     *
     * A Scan now that finds the directory gone reports no task.
     */
    val dir = directory()
    for (relPath <- List("a.png", "b.png", "trip/c.png")) image(dir, relPath)
    val watchFolder = watch(dir, name = "Camera uploads")
    val reports = reportsOf(TaskPhase.Scanning)

    def scanNow(): ScanResult = Await.result(watchFolders.scanNow(watchFolder.persistedId), 60.seconds)

    watchFolders.scanAll()
    settle(watchFolder)
    reports() shouldBe empty

    scanNow() shouldBe a[ScanResult.Scanned]
    val ofScan = reports()
    ofScan.map(_.id).distinct should have size 1
    ofScan.map(report => (report.taskClass, report.label, report.total)).distinct shouldBe
      List((TaskClass.WatchFolder, Some("Camera uploads"), None))
    (ofScan.head.done, ofScan.head.state) shouldBe (0, TaskState.Running)
    (ofScan.last.done, ofScan.last.state) shouldBe (3, TaskState.Finished)

    FileUtils.deleteDirectory(dir.toFile)
    scanNow() shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_MISSING)
    reports() shouldBe ofScan
  }

  test("Scanning starts with every Watch folder and schedules each subsequent round using the configured interval") {

    /**
     * Setup:
     *
     * A Watch folder on a directory with one image. The scans are started as a server's start does, with a schedule of the test's
     * own that records each round and its delay and runs none, so the test runs a round when it chooses.
     *
     * Assertions:
     *
     * Starting scans at once: the file is remembered as seen and the Watch folder has a last scan. One round is scheduled, 10
     * minutes on (the Setting's default), and nothing more. Once the file has rested, running that round imports the file and
     * schedules the next, 10 minutes on again.
     *
     * Edge cases:
     *
     * The Setting is read as each round is scheduled: saved as 90 while a round waits, that round keeps its delay and the one it
     * schedules is 90 minutes on.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val watchFolder = watch(dir)
    val rounds = scala.collection.mutable.ListBuffer[(FiniteDuration, () => Unit)]()
    def schedule(delay: FiniteDuration, round: () => Unit): Cancellable = {
      rounds += ((delay, round))
      Cancellable.alreadyCancelled
    }

    watchFolders.start(schedule)
    settle(watchFolder)

    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
    watchFolders.getById(watchFolder.persistedId).lastScanAt should not be empty
    assetOf(file) shouldBe None
    rounds.map(_._1).toList shouldBe List(10.minutes)

    testContext.letWatchedFilesRest()
    rounds.head._2()
    eventually(assetOf(file) should not be empty)
    settle(watchFolder)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Handled, 0))
    rounds.map(_._1).toList shouldBe List(10.minutes, 10.minutes)

    withSetting(Settings.WATCH_FOLDER_SCAN_INTERVAL, "90") {
      rounds(1)._2()
      settle(watchFolder)
    }
    rounds.map(_._1).toList shouldBe List(10.minutes, 10.minutes, 90.minutes)
  }

  test("Scanning warns if the JVM reads file names using an encoding other than UTF-8") {

    /**
     * Setup:
     *
     * The application's log captured (`LoggedLine.during`), and `sun.jnu.encoding`, the JVM's file name encoding, read as ASCII,
     * as a start under the C locale reads it; then as UTF-8. Scans are started each time with a schedule that runs no round.
     *
     * Assertions:
     *
     * The start under ASCII logs a WARN naming the encoding and a UTF-8 locale; the one under UTF-8 logs none.
     *
     * Edge cases:
     *
     * Windows reads file names as UTF-16 whatever the property says, so there the test is cancelled.
     */
    assume(!System.getProperty("os.name").startsWith("Windows"))
    val encoding = System.getProperty("sun.jnu.encoding")

    def warnings(read: String): List[String] = {
      System.setProperty("sun.jnu.encoding", read)
      LoggedLine
        .during(watchFolders.start((_, _) => Cancellable.alreadyCancelled))
        .filter(_.level == ch.qos.logback.classic.Level.WARN)
        .map(_.message)
        .toList
    }

    try {
      val ascii = warnings("ANSI_X3.4-1968")
      ascii.exists(line => line.contains("ANSI_X3.4-1968") && line.contains("UTF-8")) shouldBe true
      warnings("UTF-8") shouldBe empty
    } finally System.setProperty("sun.jnu.encoding", encoding)
  }

  test("Deactivating or demoting an Admin pauses their Watch folders, and deletion transfers them to the acting Admin") {

    /**
     * Setup:
     *
     * Three Admins besides the acting one, each owning a Watch folder in the first Library, the first also one in a second
     * Library. The acting Admin deactivates the first, demotes the second to a User, and deletes the third.
     *
     * Assertions:
     *
     * The deactivated and the demoted Admins' Watch folders are paused, each with its reason, and keep their owners. The deleted
     * Admin's passes to the acting Admin, unpaused. A scan of a paused one reads nothing.
     *
     * Edge cases:
     *
     * Once resumed, a Watch folder whose owner cannot own it is the resuming Admin's, and its files are imported as theirs. A
     * reactivated owner's Watch folder stays paused until resumed, and stays its owner's.
     */
    val users = testApp.service.user
    val firstLibrary = testContext.repository
    val deactivated = testContext.persistAdmin()
    val demoted = testContext.persistAdmin()
    val deleted = testContext.persistAdmin()

    def watchAs(owner: User, name: String): (WatchFolder, Path) = {
      switchContextUser(owner)
      val dir = directory()
      val added = watch(dir, name = name)
      switchContextUser(admin)
      (added, dir)
    }

    val (ofDeactivated, deactivatedDir) = watchAs(deactivated, "Deactivated")
    val (ofDemoted, _) = watchAs(demoted, "Demoted")
    val (ofDeleted, _) = watchAs(deleted, "Deleted")
    val secondLibrary = addLibrary()
    switchContextRepo(secondLibrary)
    val (elsewhere, _) = watchAs(deactivated, "Elsewhere")
    switchContextRepo(firstLibrary)
    val file = image(deactivatedDir, "a.png")
    scanAndSettle(ofDeactivated)

    users.deactivate(admin.persistedId, deactivated.persistedId)
    users.update(
      admin.persistedId,
      users.getById(demoted.persistedId).copy(accountType = AccountType.User),
      Map(firstLibrary.persistedId -> Permissions.all),
      users.openForEdit(demoted.persistedId).state
    )
    users.delete(admin.persistedId, deleted.persistedId)

    def stored(watchFolder: WatchFolder): (Boolean, Option[String], String) = {
      val now = watchFolders.getById(watchFolder.persistedId)
      (now.isPaused, now.statusReason, now.accountId)
    }

    stored(ofDeactivated) shouldBe (true, Some(Const.WatchFolder.OWNER_DEACTIVATED), deactivated.persistedId)
    asAdmin(secondLibrary)(stored(elsewhere)) shouldBe (true, Some(Const.WatchFolder.OWNER_DEACTIVATED), deactivated.persistedId)
    stored(ofDemoted) shouldBe (true, Some(Const.WatchFolder.OWNER_DEMOTED), demoted.persistedId)
    stored(ofDeleted) shouldBe (false, None, admin.persistedId)
    scanAndSettle(ofDeactivated) shouldBe ScanResult.Blocked(Const.WatchFolder.OWNER_DEACTIVATED)
    memory(ofDeactivated) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))

    watchFolders.resume(ofDeactivated.persistedId)
    stored(ofDeactivated) shouldBe (false, None, admin.persistedId)
    scanAndSettle(ofDeactivated) shouldBe ScanResult.Scanned(1)
    assetOf(file).map(_.ownerUserId) shouldBe Some(admin.persistedId)

    users.reactivate(admin.persistedId, deactivated.persistedId)
    asAdmin(secondLibrary) {
      stored(elsewhere) shouldBe (true, Some(Const.WatchFolder.OWNER_DEACTIVATED), deactivated.persistedId)
      watchFolders.resume(elsewhere.persistedId)
      stored(elsewhere) shouldBe (false, None, deactivated.persistedId)
    }
  }

  test("A Watch folder edit and a concurrent deletion of its owner both commit") {

    /**
     * Setup:
     *
     * An Admin who owns a Watch folder and an asset, and a second Admin who deletes them. A third transaction holds the asset
     * while the delete locks the Admins' rows and waits on it to pass it on; then the suite's Admin edits the Watch folder, which
     * makes them its owner, and ends, since the delete's lock of the Admins lets its share lock through (`ends`); then the asset
     * is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails. The owner is gone, their asset is the deleting Admin's, and the Watch folder is the editor's, as edited.
     *
     * Edge cases:
     *
     * The edit's share lock of its editor, an Admin the delete holds among the active Admins, goes through that lock, so the edit
     * commits while the delete waits. A lock that stopped it would hold every Admin's Watch folder edit up behind any Admin's
     * write of another account.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val owner = testContext.persistAdmin()
    val deleter = testContext.persistAdmin()
    val dir = directory()
    switchContextUser(owner)
    val watchFolder = watch(dir)
    val asset = testContext.persistAsset(user = Some(owner))
    switchContextUser(admin)

    whileHolding(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", asset.persistedId): Unit)(
      () => testApp.service.user.delete(deleter.persistedId, owner.persistedId): Unit,
      ends(watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Edited", dir.toString, None)): Unit)
    )

    testApp.txManager.asReadOnly(testApp.DAO.user.getAll).map(_.persistedId) should not contain owner.persistedId
    testApp.service.asset.getById(asset.persistedId).ownerUserId shouldBe deleter.persistedId
    val edited = watchFolders.getById(watchFolder.persistedId)
    (edited.name, edited.accountId) shouldBe ("Edited", admin.persistedId)
  }

  test("A Watch folder edit by a concurrently deleted Admin is refused once the deletion commits") {

    /**
     * Setup:
     *
     * A Watch folder of the suite's Admin, and a second Admin who owns an asset. A third transaction holds the asset while a
     * third Admin's delete of the second locks their account and waits on it; then the second edits the Watch folder, which would
     * make them its owner, and waits; then the asset is let go (`whileHolding`).
     *
     * Assertions:
     *
     * The delete commits and the edit is refused as the act of an account no longer active: the Watch folder stays as it was, the
     * suite's Admin's.
     *
     * Edge cases:
     *
     * An edit that wrote the Watch folder before it share-locked its editor would fail its foreign key once the delete commits, a
     * raw `SQLException`.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    val watchFolder = watch(dir)
    val (editor, deleter) = (testContext.persistAdmin(), testContext.persistAdmin())
    val asset = testContext.persistAsset(user = Some(editor))

    intercept[ForbiddenException] {
      whileHolding(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", asset.persistedId): Unit)(
        () => testApp.service.user.delete(deleter.persistedId, editor.persistedId): Unit,
        () =>
          RequestContext.account.withValue(Some(editor)) {
            watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Edited", dir.toString, None)): Unit
          }
      )
    }

    testApp.txManager.asReadOnly(testApp.DAO.user.getAll).map(_.persistedId) should not contain editor.persistedId
    val kept = watchFolders.getById(watchFolder.persistedId)
    (kept.name, kept.accountId) shouldBe (watchFolder.name, admin.persistedId)
  }

  test("Adding a Watch folder is refused if the Admin is concurrently demoted, deactivated or deleted") {

    /**
     * Setup:
     *
     * Three Admins. The suite's Admin demotes the first to a User, deactivates the second and deletes the third, and each time
     * the transaction stays open while the Admin concerned adds a Watch folder.
     *
     * Assertions:
     *
     * Each add waits for the change of its account and is then refused as the act of an account that is no longer an active
     * Admin, and there is no Watch folder.
     *
     * Edge cases:
     *
     * An add that did not lock its account first would leave a Watch folder that runs for an owner who may not own one, or, for a
     * deleted account, fail its foreign key, a raw `SQLException`.
     */
    val users = testApp.service.user
    val grants = Map(testContext.repository.persistedId -> Permissions.all)
    def demote(adder: User): Unit =
      users.update(
        admin.persistedId,
        adder.copy(accountType = AccountType.User),
        grants,
        users.openForEdit(adder.persistedId).state): Unit
    val changes: List[(String, User => Unit)] = List(
      "demoted" -> demote,
      "deactivated" -> (adder => users.deactivate(admin.persistedId, adder.persistedId)),
      "deleted" -> (adder => users.delete(admin.persistedId, adder.persistedId): Unit)
    )

    for ((change, changed) <- changes) withClue(s"[$change]: ") {
      val adder = testContext.persistAdmin()
      intercept[ForbiddenException] {
        contend(changed(adder), RequestContext.account.withValue(Some(adder))(watch(directory()): Unit))
      }
      watchFolders.cards() shouldBe empty
    }
  }

  test("An edit of a Watch folder by an Admin being demoted is refused once the demotion commits") {

    /**
     * Setup:
     *
     * A Watch folder of the suite's Admin, and a second Admin who owns another. A third transaction holds the second's Watch
     * folder while a third Admin's demotion of the second to a User locks their account and waits on it to pause it; then the
     * second edits the suite's Admin's Watch folder, which would make them its owner, and waits; then the Watch folder is let go
     * (`whileHolding`).
     *
     * Assertions:
     *
     * The demotion commits and the edit is refused as the act of an account that is no longer an Admin: the Watch folder stays
     * the suite's Admin's, as it was, since a User cannot own one.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val users = testApp.service.user
    val dir = directory()
    val watchFolder = watch(dir)
    val (editor, demoter) = (testContext.persistAdmin(), testContext.persistAdmin())
    switchContextUser(editor)
    val theirs = watch(directory(), name = "Theirs")
    switchContextUser(admin)
    val grants = Map(testContext.repository.persistedId -> Permissions.all)
    val opened = users.openForEdit(editor.persistedId).state

    intercept[ForbiddenException] {
      whileHolding(query("SELECT id FROM import_watch_folder WHERE id = ? FOR UPDATE", theirs.persistedId): Unit)(
        () => users.update(demoter.persistedId, editor.copy(accountType = AccountType.User), grants, opened): Unit,
        () =>
          RequestContext.account.withValue(Some(editor)) {
            watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Edited", dir.toString, None)): Unit
          }
      )
    }

    users.getById(editor.persistedId).accountType shouldBe AccountType.User
    val kept = watchFolders.getById(watchFolder.persistedId)
    (kept.name, kept.accountId) shouldBe (watchFolder.name, admin.persistedId)
  }

  test("A concurrent Watch folder destination assignment protects that folder from deletion") {

    /**
     * Setup:
     *
     * On PostgreSQL, the empty folders Trips and Home, and Work, which is deleted. A Watch folder into Trips is added and its
     * transaction held open until Trips is deleted, and the spent folders then swept, on another thread. Then the same with an
     * edit of the Watch folder, which gives it the destination Home. Then a delete of Last, another folder, is held open until an
     * add and an edit with that destination wait for it (`whileHolding`).
     *
     * Assertions:
     *
     * Each delete waits for the write, so each sweep sees the Watch folder's destination: the first deletes Work alone, the
     * second Trips, which the edit stopped using, and Home stays in the Trash as the destination. The add and the edit into Last
     * wait for its delete and are refused, their destination in the Trash, and write nothing.
     *
     * Edge cases:
     *
     * An add or an edit without the tree's turn would be seen by neither the delete nor the sweep, which would take its
     * destination for spent and fail on the Watch folder's key to it.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val folders = testApp.service.folder
    val library = testApp.service.library
    val List(trips, home, last, work) = List("Trips", "Home", "Last", "Work").map(folders.add(_)): @unchecked
    library.deleteFolderById(work.persistedId)
    val dir = directory()
    def recycled = folders.getAll.filter(_.isRecycled).map(_.name)
    def edit(destination: Folder): Unit =
      watchFolders.update(
        watchFolders.cards().head.watchFolder.persistedId,
        WatchFolderSpec("Edited", dir.toString, destination.id)): Unit

    whileHolding(watch(dir, destination = Some(trips)): Unit) {
      () =>
        library.deleteFolderById(trips.persistedId)
        folders.deleteSpent() shouldBe 1
    }
    recycled shouldBe List("Trips")

    whileHolding(edit(home)) {
      () =>
        library.deleteFolderById(home.persistedId)
        folders.deleteSpent() shouldBe 1
    }
    recycled shouldBe List("Home")

    val inTrash = Map(F.DEST_FOLDER_ID -> E.DESTINATION_IN_TRASH)
    whileHolding(library.deleteFolderById(last.persistedId))(
      () => refusal(watch(directory(), destination = Some(last))) shouldBe inTrash,
      () => refusal(edit(last)) shouldBe inTrash
    )
    watchFolders.cards().map(_.watchFolder.destFolderId) shouldBe List(home.id)
  }

  test("A Watch folder edit waits for the folder tree lock before locking rows") {

    /**
     * Setup:
     *
     * On PostgreSQL, a Watch folder with no destination. The folder tree's turn is held while an edit giving the Watch folder a
     * destination starts, and waits for it; then its editor's account and the Watch folder are each locked for a write, and let
     * go, before the turn is (`whileHolding`).
     *
     * Assertions:
     *
     * Neither lock waits, so the edit holds neither row; once it has the turn, it commits.
     *
     * Edge cases:
     *
     * A turn comes before any row (**Lock order**): an import's completion holds its owner's row as it waits for the same turn,
     * and an account's write can wait on rows that a holder of the turn has.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val trips = testApp.service.folder.add("Trips")
    val dir = directory()
    val watchFolder = watch(dir)
    def locking(table: String, id: String) = ends(query(s"SELECT id FROM $table WHERE id = ? FOR UPDATE", id): Unit)

    whileHolding(testApp.service.folder.lockTree())(
      () => watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Edited", dir.toString, trips.id)): Unit,
      locking("account", admin.persistedId),
      locking("import_watch_folder", watchFolder.persistedId)
    )

    watchFolders.getById(watchFolder.persistedId).destFolderId shouldBe trips.id
  }

  test("Removing a Watch folder and a scan recording an unreadable file both commit") {

    /**
     * Setup:
     *
     * On PostgreSQL, a Watch folder that remembers one file, with a scan's Import in progress. A third transaction holds the
     * remembered file while the Watch folder is removed, which waits on it; then the file is recorded as one the scan could not
     * read, failed in the Import and then in the memory, and waits; then the file is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails. The Watch folder is gone with its memory, and the Import stays, naming no Watch folder, with its failed
     * file.
     *
     * Edge cases:
     *
     * A removal that reached the Import only after the memory, as the keys of its row would, would wait on it while holding the
     * file the scan waits for: a deadlock.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    image(dir, "a.png")
    val watchFolder = watch(dir)
    scanAndSettle(watchFolder)
    val List(remembered) = testContext.watchFolderMemory(watchFolder.persistedId): @unchecked
    val opened = imports.open(ImportSource.WatchFolder, watchFolderId = watchFolder.id)

    whileHolding(query("SELECT id FROM watch_folder_file WHERE id = ? FOR UPDATE", remembered.persistedId): Unit)(
      () => watchFolders.remove(watchFolder.persistedId),
      () => {
        val file = imports.addFile(opened.persistedId, remembered.relPath, remembered.sizeBytes)
        imports.settle(file.persistedId, ImportOutcome.Failed, reason = Some(Const.WatchFolder.UNREADABLE_FILE))
        testApp.DAO.watchFolderFile.failed(
          watchFolder.persistedId,
          remembered.relPath,
          remembered.sizeBytes,
          remembered.modifiedAt,
          Const.WatchFolder.MAX_ATTEMPTS): Unit
      }
    )

    intercept[NotFoundException](watchFolders.getById(watchFolder.persistedId))
    memory(watchFolder) shouldBe empty
    val kept = imports.getById(opened.persistedId)
    (kept.watchFolderId, kept.failed) shouldBe (None, 1)
  }

  test("Editing transfers ownership, changing the path clears old file records, and removal preserves files and Imports") {

    /**
     * Setup:
     *
     * A Watch folder whose image was imported, and a second directory with an image. Another Admin edits the Watch folder to a
     * new name, the second directory and the destination "Scans".
     *
     * Assertions:
     *
     * The Watch folder is stored as edited, owned by the editor, and remembers nothing of the first directory. Two scans import
     * the second image into "Scans", owned by the editor. Removed, the Watch folder and its memory are gone, both directories
     * keep their files, and both Imports stay in the history, pointing at no Watch folder.
     *
     * Edge cases:
     *
     * Every action on a Watch folder of another Library is not found (a scan is blocked), and it stays as it is.
     */
    val scans = testApp.service.folder.add("Scans")
    val firstDir = directory("first")
    val firstFile = image(firstDir, "a.png")
    val secondDir = directory("second")
    val secondFile = image(secondDir, "b.png")
    val watchFolder = watch(firstDir)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    val editor = testContext.persistAdmin()

    switchContextUser(editor)
    watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Renamed", secondDir.toString, scans.id)): Unit
    switchContextUser(admin)

    val edited = watchFolders.getById(watchFolder.persistedId)
    (edited.name, edited.path, edited.destFolderId, edited.accountId) shouldBe
      ("Renamed", secondDir.toString, scans.id, editor.persistedId)
    memory(watchFolder) shouldBe empty
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(1)
    assetOf(secondFile).map(asset => (placeOf(asset), asset.ownerUserId)) shouldBe Some((List("Scans"), editor.persistedId))
    val scanImports = importsOf(watchFolder).map(_.persistedId)
    scanImports should have size 2

    watchFolders.remove(watchFolder.persistedId)

    watchFolders.cards() shouldBe empty
    intercept[NotFoundException](watchFolders.getById(watchFolder.persistedId))
    testApp.txManager.asReadOnly(query("SELECT id FROM watch_folder_file")) shouldBe empty
    Files.exists(firstFile) shouldBe true
    Files.exists(secondFile) shouldBe true
    scanImports.map(imports.getById).map(_.watchFolderId) shouldBe List(None, None)
    testContext.imports.size shouldBe 2

    val theirs = watch(firstDir, name = "Theirs")
    switchContextRepo(addLibrary())
    val id = theirs.persistedId
    intercept[NotFoundException](watchFolders.update(id, WatchFolderSpec("Mine", secondDir.toString)))
    intercept[NotFoundException](watchFolders.pause(id))
    intercept[NotFoundException](watchFolders.resume(id))
    intercept[NotFoundException](watchFolders.retryFailed(id))
    intercept[NotFoundException](watchFolders.scanNow(id))
    intercept[NotFoundException](watchFolders.remove(id))
    intercept[NotFoundException](imports.open(ImportSource.WatchFolder, watchFolderId = Some(id)))
    Await.result(watchFolders.scan(id), 60.seconds) shouldBe a[ScanResult.Blocked]
    switchContextRepo(testContext.repository)
    val kept = watchFolders.getById(id)
    (kept.name, kept.path, kept.isPaused) shouldBe ("Theirs", firstDir.toString, false)
  }

  test("With deletion enabled, a Watch folder removes imported and duplicate files and the directories they leave empty") {

    /**
     * Setup:
     *
     * A Library holding an asset, and a Watch folder that deletes imported files, on a directory holding an image at its top, one
     * alone in "2026/Trip", a copy of the existing asset alone in "copies", an image beside a `.DS_Store` in "kept", a text file
     * in "docs", a PNG cut off halfway in "broken", and an empty directory "empty".
     *
     * Assertions:
     *
     * After two scans the three new images are assets and the copy is a duplicate; all four are deleted, as are the directories
     * they left empty, and remembered as handled. What stays: the watched directory, "kept" with its `.DS_Store`, "docs" with the
     * text file (unsupported, final), "broken" with the PNG that cannot be decoded (failed, final), and "empty", which no deleted
     * file was in.
     *
     * Edge cases:
     *
     * A Watch folder whose only file is imported and deleted keeps its directory, empty.
     */
    val existing = directory("existing")
    val known = image(existing, "known.png")
    val library = watch(existing, name = "Library")
    scanTwice(library) shouldBe ScanResult.Scanned(1)

    val dir = directory()
    val top = image(dir, "top.png")
    val trip = image(dir, "2026/Trip/trip.png")
    val copy = Files.copy(known, Files.createDirectories(dir.resolve("copies")).resolve("copy.png"))
    val beside = image(dir, "kept/beside.png")
    Files.write(dir.resolve("kept/.DS_Store"), "finder".getBytes)
    textFile(dir, "docs/notes.txt")
    val whole = IntegrationTestUtil.generateRandomImagBytesBgr(50)
    written(dir, "broken/cut.png", whole.take(whole.length / 2))
    Files.createDirectory(dir.resolve("empty"))
    val watchFolder = watch(dir, deletesImported = true)
    val checksums = List(top, trip, beside).map(Sha256.hex)

    scanTwice(watchFolder) shouldBe ScanResult.Scanned(6)

    recorded(watchFolder).map(file => (file._1, file._2)).toSet shouldBe Set(
      ("top.png", ImportOutcome.Imported),
      ("2026/Trip/trip.png", ImportOutcome.Imported),
      ("kept/beside.png", ImportOutcome.Imported),
      ("copies/copy.png", ImportOutcome.Duplicate),
      ("docs/notes.txt", ImportOutcome.Unsupported),
      ("broken/cut.png", ImportOutcome.Failed)
    )
    checksums.map(testApp.service.asset.getByChecksum(_).isDefined) shouldBe List(true, true, true)
    tree(dir) shouldBe Set("kept/", "kept/.DS_Store", "docs/", "docs/notes.txt", "broken/", "broken/cut.png", "empty/")
    Files.isDirectory(dir) shouldBe true
    Files.exists(copy) shouldBe false
    memory(watchFolder) shouldBe Map(
      "top.png" -> (WatchFileState.Handled, 0),
      "2026/Trip/trip.png" -> (WatchFileState.Handled, 0),
      "kept/beside.png" -> (WatchFileState.Handled, 0),
      "copies/copy.png" -> (WatchFileState.Handled, 0),
      "docs/notes.txt" -> (WatchFileState.Final, 0),
      "broken/cut.png" -> (WatchFileState.Final, 0)
    )
    // The Watch folder that does not delete kept its file
    Files.exists(known) shouldBe true

    val single = directory("single")
    image(single, "only.png")
    val emptied = watch(single, name = "Single", deletesImported = true)
    scanTwice(emptied) shouldBe ScanResult.Scanned(1)
    Files.isDirectory(single) shouldBe true
    tree(single) shouldBe empty
  }

  test("A file that changed after its copy was staged is not deleted") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with one seen image. The next scan runs through a pipeline that
     * overwrites the file as the scan offers it, its copy staged by then.
     *
     * Assertions:
     *
     * The staged image is imported, and the file stays with its new content, which is no asset. The next scan sees it as new, and
     * the one after imports and deletes it.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val staged = Sha256.hex(file)
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val overwriting = pipelineThat(Files.write(file, IntegrationTestUtil.generateRandomImagBytesBgr(60)): Unit)

    try {
      scan(watchFolder, overwriting) shouldBe ScanResult.Scanned(1)
      settle(watchFolder)
    } finally overwriting.shutdown()

    testApp.service.asset.getByChecksum(staged) should not be empty
    Files.exists(file) shouldBe true
    val changed = Sha256.hex(file)
    changed should not be staged
    testApp.service.asset.getByChecksum(changed) shouldBe None

    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)
    testApp.service.asset.getByChecksum(changed) should not be empty
    Files.exists(file) shouldBe false
  }

  test("Replacing a file or directory with a symbolic link prevents deletion through it") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with a seen image at its top and one in "album". At the next
     * scan's first offer, a pipeline moves "album" and the top image out of the directory, leaving a symbolic link to each in its
     * place.
     *
     * Assertions:
     *
     * Whatever was staged before the swap is imported, and nothing is deleted: both images are where they were moved to, and both
     * links are still in place.
     */
    val outside = directory("outside")
    val dir = directory()
    val nested = image(dir, "album/nested.png")
    val top = image(dir, "top.png")
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val movedAlbum = outside.resolve("album")
    val movedTop = outside.resolve("top.png")
    val swapping = pipelineThat {
      Files.move(dir.resolve("album"), movedAlbum)
      symbolicLink(dir.resolve("album"), movedAlbum)
      Files.move(top, movedTop)
      symbolicLink(top, movedTop): Unit
    }

    try {
      scan(watchFolder, swapping)
      settle(watchFolder)
    } finally swapping.shutdown()

    // The first file, in path order, was staged before the swap
    recorded(watchFolder).map(file => (file._1, file._2)) should contain(("album/nested.png", ImportOutcome.Imported))
    Files.exists(movedAlbum.resolve("nested.png")) shouldBe true
    Files.exists(movedTop) shouldBe true
    Files.isSymbolicLink(dir.resolve("album")) shouldBe true
    Files.isSymbolicLink(top) shouldBe true
    Files.exists(nested) shouldBe true
  }

  test("A Watch folder overlapping the data directory is unavailable and leaves the stored files untouched") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory "volume" with an image in "photos". The test Library's store is
     * then moved to "volume/store" through a symbolic link in the data directory, and an asset imported, so the store holds its
     * file and its Preview, both files a scan would take.
     *
     * Assertions:
     *
     * Two scans are blocked as overlapping the data directory, the card's reason beside Unavailable. No Import is opened, nothing
     * is remembered, and the stored file, its Preview and the image in "photos" are untouched.
     *
     * Edge cases:
     *
     * The deletion notice counts no files for the directory.
     */
    val volume = directory("volume")
    val photo = image(volume, "photos/new.png")
    val store = Files.createDirectory(volume.resolve("store"))
    val watchFolder = watch(volume, deletesImported = true)

    withStoreAt(store) {
      val stored = testContext.storedFile(importedAsset().persistedId).toRealPath()
      stored.startsWith(store) shouldBe true
      val before = tree(volume)
      before.count(_.endsWith(".webp")) shouldBe 1

      scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_OVERLAPS_DATA)
      scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.WatchFolder.PATH_OVERLAPS_DATA)

      val card = watchFolders.cards().find(_.watchFolder.id == watchFolder.id).get
      (card.status, card.reason) shouldBe (WatchFolderStatus.Unavailable, Some(Const.WatchFolder.PATH_OVERLAPS_DATA))
      importsOf(watchFolder) shouldBe empty
      memory(watchFolder) shouldBe empty
      tree(volume) shouldBe before
      Files.exists(stored) shouldBe true
      Files.exists(photo) shouldBe true
      watchFolders.fileCount(volume.toString, watchFolder.id) shouldBe None
    }
  }

  test("A duplicate of an asset is neither deleted nor tracked if it is the asset's own stored file") {

    /**
     * Setup:
     *
     * A Library holding an asset, and a Watch folder that deletes imported files, on a directory on the store's file system
     * holding a hard link to the asset's stored file and a copy of it.
     *
     * Assertions:
     *
     * After two scans both are duplicates. The copy is deleted and remembered as handled. The link and the stored file stay, and
     * the link is remembered as final, so no later scan reads it again.
     */
    val stored = testContext.storedFile(importedAsset().persistedId).toRealPath()
    // Beside the data directory's parent: on its file system, which a hard link cannot leave, yet outside it
    val dir = Files.createTempDirectory(Path.of(testApp.dataPath).toRealPath().getParent.getParent, "watched-links")

    try {
      val link = Files.createLink(dir.resolve("link.png"), stored)
      val copy = Files.copy(stored, dir.resolve("copy.png"))
      val watchFolder = watch(dir, deletesImported = true)

      scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)

      recorded(watchFolder).map(file => (file._1, file._2)).toSet shouldBe
        Set(("copy.png", ImportOutcome.Duplicate), ("link.png", ImportOutcome.Duplicate))
      Files.exists(copy) shouldBe false
      Files.exists(link) shouldBe true
      Files.exists(stored) shouldBe true
      memory(watchFolder) shouldBe Map("copy.png" -> (WatchFileState.Handled, 0), "link.png" -> (WatchFileState.Final, 0))

      scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(0)
    } finally FileUtils.deleteDirectory(dir.toFile)
  }

  test("A file moved into an External folder after the scan's path check is kept") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with an image at its top and one of another size in "album".
     * Another Library's External folder is on a symbolic link to a directory elsewhere that has a file, so the two do not
     * overlap; it is paused and was never scanned. As the next scan hands over its first file, all its checks done, the link is
     * made to lead to "album".
     *
     * Assertions:
     *
     * Both images are imported. The one at the top is deleted, and the one in "album" stays, with its bytes and its directory,
     * remembered as final, and a warning says why. The next scan of the Watch folder is blocked for the overlap. With the
     * External folder gone from there, a scan reads nothing again.
     *
     * Edge cases:
     *
     * It is so whether the link leads to "album" by its own path or by a second one that no symbolic link explains, where the
     * system has one.
     */
    val firstLibrary = testContext.repository
    val isMac = System.getProperty("os.name").startsWith("Mac")

    for (isSecondPath <- if (isMac) List(false, true) else List(false)) withClue(s"second path: $isSecondPath: ") {
      val elsewhere = directory("elsewhere")
      textFile(elsewhere, "notes.txt")
      val link = symbolicLink(directory("links").resolve("link"), elsewhere)
      switchContextRepo(addLibrary())
      val archive = testApp.service.externalFolder.add(ExternalFolderSpec("Archive", link.toString))
      testApp.service.externalFolder.pause(archive.persistedId)
      switchContextRepo(firstLibrary)

      val dir = directory()
      val top = image(dir, "top.png", size = 60)
      val shown = image(dir, "album/shown.png")
      val before = contentsOf(dir.resolve("album"))
      val watchFolder = watch(dir, name = s"Phone sync $isSecondPath", deletesImported = true)
      scanAndSettle(watchFolder)

      def leadTo(target: Path): Unit = {
        Files.delete(link)
        symbolicLink(link, target): Unit
      }
      val album = dir.resolve("album")
      val showing = pipelineThat(leadTo(if (isSecondPath) secondPathOf(album) else album))
      val warnings =
        try
          LoggedLine.capturing {
            lines =>
              scan(watchFolder, showing) shouldBe ScanResult.Scanned(2)
              settle(watchFolder)
              lines().filter(line => line.level == Level.WARN && line.message.contains(shown.toString))
          }
        finally showing.shutdown()

      recorded(watchFolder).map(_._2) shouldBe List.fill(2)(ImportOutcome.Imported)
      Files.exists(top) shouldBe false
      contentsOf(album) shouldBe before
      memory(watchFolder) shouldBe
        Map("album/shown.png" -> (WatchFileState.Final, 0), "top.png" -> (WatchFileState.Handled, 0))
      warnings should have size 1

      scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.ExternalFolder.PATH_OVERLAPS)
      leadTo(elsewhere)
      scanTwice(watchFolder) shouldBe ScanResult.Scanned(0)
      contentsOf(album) shouldBe before
    }
  }

  test("A paused Watch folder deletes nothing and checks the file again when resumed") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with one seen image. The next scan runs through a pipeline that
     * pauses the Watch folder as the scan offers the file.
     *
     * Assertions:
     *
     * The file is imported but stays in the directory, remembered as seen, not handled. Once resumed, a scan reads it again,
     * records it as a duplicate, and deletes it.
     */
    val dir = directory()
    val file = image(dir, "a.png")
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val repository = testContext.repository
    val pausing = pipelineThat(asAdmin(repository)(watchFolders.pause(watchFolder.persistedId)))

    try {
      scan(watchFolder, pausing) shouldBe ScanResult.Scanned(1)
      settle(watchFolder)
    } finally pausing.shutdown()

    assetOf(file) should not be empty
    Files.exists(file) shouldBe true
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0))

    watchFolders.resume(watchFolder.persistedId)
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(1)

    recorded(watchFolder).map(_._2) shouldBe List(ImportOutcome.Imported, ImportOutcome.Duplicate)
    Files.exists(file) shouldBe false
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Handled, 0))
  }

  test("With Import off a scan ends before its next file, no source is deleted, and nothing is scanned until it is on") {

    /**
     * Setup:
     *
     * A Watch folder that deletes imported files, on a directory with two seen images. The next scan runs through a pipeline that
     * turns the Library's Import off as the scan offers the first. Then a third image arrives.
     *
     * Assertions:
     *
     * The first image is imported, as it was taken before, and the second is not. Both stay in the directory, remembered as seen.
     * No later scan reads anything, whichever way it is started, and the third image is not even remembered. Turned on again, two
     * scans import what is new and delete all three.
     *
     * Edge cases:
     *
     * A Watch folder of another Library is scanned meanwhile.
     */
    val dir = directory()
    val files = List("a.png", "b.png").zip(List(30, 31)).map((name, size) => image(dir, name, size = size))
    val watchFolder = watch(dir, deletesImported = true)
    scanAndSettle(watchFolder)
    val repository = testContext.repository
    val turningOff = pipelineThat(asAdmin(repository)(turnImport(isOn = false)))

    try {
      scan(watchFolder, turningOff) shouldBe ScanResult.Scanned(1)
      settle(watchFolder)
    } finally turningOff.shutdown()
    files.map(assetOf(_).isDefined) shouldBe List(true, false)

    val third = image(dir, "c.png", size = 32)
    for (_ <- 1 to 2) scanAndSettle(watchFolder) shouldBe ScanResult.Blocked(Const.ScannedDirectory.IMPORT_OFF)
    watchFolders.scanAll()
    settle(watchFolder)
    (third :: files).forall(Files.exists(_)) shouldBe true
    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0), "b.png" -> (WatchFileState.Seen, 0))
    importsOf(watchFolder) should have size 1

    switchContextRepo(addLibrary())
    val elsewhere = watch(directory("elsewhere"), name = "Elsewhere")
    scan(elsewhere) shouldBe ScanResult.Scanned(0)
    switchContextRepo(repository)

    turnImport(isOn = true)
    scanTwice(watchFolder)
    recorded(watchFolder).map((path, outcome, _) => path -> outcome) should contain theSameElementsAs List(
      "a.png" -> ImportOutcome.Imported,
      "a.png" -> ImportOutcome.Duplicate,
      "b.png" -> ImportOutcome.Imported,
      "c.png" -> ImportOutcome.Imported)
    tree(dir) shouldBe empty
  }

  test("Enabling deletion makes the next scan recheck and delete imported files, reimporting them if needed") {

    /**
     * Setup:
     *
     * A Watch folder that does not delete, whose two images were imported and stay in the directory. The second's asset is then
     * recycled, and the Watch folder edited to delete imported files.
     *
     * Assertions:
     *
     * The edit marks both files to be read again. The next scan records the first a duplicate and deletes it, and imports the
     * second, whose only copy is in the Trash, again and deletes it. The directory is empty.
     *
     * Edge cases:
     *
     * Switching the deletion off again reads nothing again.
     */
    val dir = directory()
    val kept = image(dir, "a.png")
    val recycled = image(dir, "b.png")
    val watchFolder = watch(dir)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
    tree(dir) shouldBe Set("a.png", "b.png")
    testApp.service.library.recycleAssets(Set(assetOf(recycled).value.persistedId))

    watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Phone sync", dir.toString, deletesImported = true)): Unit

    memory(watchFolder) shouldBe Map("a.png" -> (WatchFileState.Seen, 0), "b.png" -> (WatchFileState.Seen, 0))
    scanAndSettle(watchFolder) shouldBe ScanResult.Scanned(2)
    testContext.importFiles(importsOf(watchFolder).last.persistedId).map(file => (file.relPath, file.outcome)) shouldBe
      List(("a.png", ImportOutcome.Duplicate), ("b.png", ImportOutcome.Imported))
    tree(dir) shouldBe empty
    Files.exists(kept) shouldBe false

    watchFolders.update(watchFolder.persistedId, WatchFolderSpec("Phone sync", dir.toString)): Unit
    memory(watchFolder).values.toSet shouldBe Set((WatchFileState.Handled, 0))
  }

  test("Pruning forgets files that scans have found absent for the Import history period") {

    /**
     * Setup:
     *
     * A Watch folder whose two images were imported, the second then removed from the directory. Both files are stamped as last
     * found 100 days ago, and a scan follows. A second Watch folder, last scanned 100 days ago, remembers a file from then too.
     *
     * Assertions:
     *
     * The prune, with the Import history kept 90 days, forgets the absent file and keeps the one the scan found again; the Watch
     * folder not scanned since forgets nothing.
     *
     * Edge cases:
     *
     * With the Import history kept forever, an absent file is forgotten after 30 days: one last found 40 days ago goes, one last
     * found 20 days ago stays.
     */
    val dir = directory()
    image(dir, "present.png")
    val absent = image(dir, "absent.png")
    val watchFolder = watch(dir)
    scanTwice(watchFolder) shouldBe ScanResult.Scanned(2)
    val idleDir = directory("idle")
    image(idleDir, "idle.png")
    val idle = watch(idleDir, name = "Idle")
    scanAndSettle(idle)

    def daysAgo(days: Int): Any =
      getSqlDateTime(java.sql.Timestamp.from(java.time.Instant.now.minus(java.time.Duration.ofDays(days))))
    def lastSeen(relPath: String, days: Int): Unit = testApp.txManager.withTransaction {
      update("UPDATE watch_folder_file SET last_seen_at = ? WHERE rel_path = ?", daysAgo(days), relPath)
    }

    Files.delete(absent)
    lastSeen("present.png", 100)
    lastSeen("absent.png", 100)
    lastSeen("idle.png", 100)
    testApp.txManager.withTransaction {
      update("UPDATE import_watch_folder SET last_scan_at = ? WHERE id = ?", daysAgo(100), idle.persistedId)
    }
    // No simulated rest after the scan, so the last-found times stay the test's own
    scan(watchFolder)
    settle(watchFolder)

    imports.prune()

    memory(watchFolder).keySet shouldBe Set("present.png")
    memory(idle).keySet shouldBe Set("idle.png")

    val older = image(dir, "older.png")
    val newer = image(dir, "newer.png")
    scanAndSettle(watchFolder)
    Files.delete(older)
    Files.delete(newer)
    lastSeen("older.png", 40)
    lastSeen("newer.png", 20)
    scan(watchFolder)
    settle(watchFolder)

    withSetting(Settings.IMPORT_HISTORY_DAYS, "0")(imports.prune())

    memory(watchFolder).keySet shouldBe Set("present.png", "newer.png")
  }

  test("Watch folder lookups support more destination IDs than the statement parameter limit", Slow) {

    /**
     * Setup:
     *
     * Two Watch folders, one sorting into a folder and one into Triage. The Watch folders targeting the folder are read by its ID
     * among 70,000 unknown IDs, more parameters than a PostgreSQL statement takes, as a Delete of a folder with that many folders
     * below it reads them.
     *
     * Assertions:
     *
     * The read finds only the Watch folder sorting into the folder.
     */
    val folder = testApp.service.folder.add("Scans")
    val sorting = watch(directory(), name = "Scanner", destination = Some(folder))
    watch(directory())

    val folderIds = amongManyUnknownIds(Set(folder.persistedId))
    testApp.txManager.asReadOnly(testApp.DAO.watchFolder.targeting(folderIds)).map(_.persistedId) shouldBe
      List(sorting.persistedId)
  }
}
