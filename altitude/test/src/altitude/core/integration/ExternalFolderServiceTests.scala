package altitude.core.integration

import altitude.test.StatementCall
import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigValueFactory
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.Environment
import altitude.core.FieldConst
import altitude.core.FolderNamesRefusedException
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.ImportDestinationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.TempFolder
import altitude.core.ValidationException
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.CountedAssets
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Folder
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.User
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderSpec
import altitude.core.service.ExternalFolderService
import altitude.core.service.FaceDetectionService
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.RealPaths
import altitude.core.util.SearchQuery
import altitude.core.util.Util

/**
 * External folders: the rules of their names and paths, the top folder each has, who owns and pauses them, and what no other
 * write may do to their folders. Every directory a test names is a fresh one under the suite's own temporary directory.
 */
@DoNotDiscover class ExternalFolderServiceTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ServerDirectories {

  private def externalFolders = testApp.service.externalFolder
  private def watchFolders = testApp.service.watchFolder
  private def folders = testApp.service.folder
  private val F = FieldConst.ExternalFolder
  private val E = Const.Msg.Err

  /** An External folder of the context repository on the directory, added by the context account */
  private def external(dir: Path, name: String = "Archive"): ExternalFolder =
    externalFolders.add(ExternalFolderSpec(name, dir.toString))

  /** [[external]], added by the account, which then owns it */
  private def externalOf(owner: User, dir: Path = directory(), name: String = "Archive"): ExternalFolder =
    RequestContext.account.withValue(Some(owner))(external(dir, name))

  private def edit(externalFolder: ExternalFolder, name: String, dir: Path): ExternalFolder =
    externalFolders.update(externalFolder.persistedId, ExternalFolderSpec(name, dir.toString))

  private def watch(dir: Path, name: String = "Phone sync"): WatchFolder =
    watchFolders.add(WatchFolderSpec(name, dir.toString))

  private def stored(externalFolder: ExternalFolder): ExternalFolder = externalFolders.getById(externalFolder.persistedId)

  private def topOf(externalFolder: ExternalFolder): Folder = folders.getById(externalFolder.folderId)

  /** The names and the paths of the repository's External folders, by path */
  private def listed: List[(String, String)] =
    externalFolders.all().map(externalFolder => (topOf(externalFolder).name, externalFolder.path))

  /** Every folder of the repository but its root: its name, and whether it is in the Trash, triaged and of an External folder */
  private def tree: Set[(String, Boolean, Boolean, Boolean)] =
    folders.getAll
      .filterNot(folder => folders.isRootFolder(folder.persistedId))
      .map(folder => (folder.name, folder.isRecycled, folder.isTriaged, folder.externalFolderId.isDefined))
      .toSet

  /** The folder at the path below the External folder's top one, which a scan of it sorts a file into */
  private def mirrored(externalFolder: ExternalFolder, names: String*): Folder =
    folders.ensurePath(externalFolder.folderId, names, externalFolder.id)

  /** The External folder "Archive" with the folder "2026" in it and "Lisbon" in that, the three of them from the top down */
  private def archiveOfThree(): List[Folder] = {
    val archive = external(directory())
    List(topOf(archive), mirrored(archive, "2026"), mirrored(archive, "2026", "Lisbon"))
  }

  /** An asset of the suite's Admin, with no file, in the folder, or in none that is listed */
  private def asset(folder: Option[Folder] = None, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(testContext.makeAsset(user = Some(admin), folder = folder, isTriaged = isTriaged))

  /** Runs the write, which must throw `T` and leave every row of the repository as it was; what it threw */
  private def refused[T <: Throwable: reflect.ClassTag](write: => Any): T = {
    val before = testContext.rowsOf(testContext.repository)
    val refusal = intercept[T](write)
    testContext.rowsOf(testContext.repository) shouldBe before
    refusal
  }

  /** Runs the write, which must be refused in the words of a write to an External folder and change nothing */
  private def refusesExternal(write: => Any): Unit =
    refused[IllegalOperationException](write).msg shouldBe E.EXTERNAL_FOLDER_READ_ONLY

  /** Puts the folder in the Trash by its row alone, as no write of a user does */
  private def intoTheTrash(folder: Folder): Unit =
    testApp.txManager.withTransaction {
      testApp.DAO.folder.updateById(folder.persistedId, Map(FieldConst.Folder.IS_RECYCLED -> true)) shouldBe 1
    }

  /** Locks the row for a write, until the caller's transaction ends */
  private def locked(table: String, id: String): Unit = query(s"SELECT id FROM $table WHERE id = ? FOR UPDATE", id): Unit

  /** Pauses the External folder for the reason, as a change of its owner's account would */
  private def pausedFor(externalFolder: ExternalFolder, reason: String): Unit =
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setPaused(externalFolder.persistedId, isPaused = true, Some(reason)) shouldBe 1
    }

  /** Whether the External folder is paused, its status reason and its owner's ID, as stored */
  private def ownership(externalFolder: ExternalFolder): (Boolean, Option[String], String) = {
    val now = stored(externalFolder)
    (now.isPaused, now.statusReason, now.accountId)
  }

  test("Adding an External folder creates a named top-level folder owned by its creator") {

    /**
     * Setup:
     *
     * An Admin, and an empty directory on the server.
     *
     * Assertions:
     *
     * An External folder on it is stored with the path, the Admin as owner, not paused, and no status reason or scan yet. Its top
     * folder is a live folder of Browse under the repository root, with the name trimmed, that names the External folder it is
     * in; the folder tree lists it. The list of the Library's External folders has it alone.
     *
     * Edge cases:
     *
     * A path written with a "." and a ".." in it is stored without them. A folder of the Library's own names no External folder.
     */
    val dir = directory()
    val own = folders.add("Trips")

    val added =
      externalFolders.add(ExternalFolderSpec("  Photo archive ", s"${dir.getParent}/./${dir.getFileName}/../${dir.getFileName}"))

    stored(added).copy(createdAt = None) shouldBe
      ExternalFolder(id = added.id, folderId = added.folderId, path = dir.toString, accountId = admin.persistedId)
    val top = topOf(added)
    (top.name, top.parentId, top.externalFolderId) shouldBe
      ("Photo archive", testContext.repository.rootFolderId, added.id)
    (top.isRecycled, top.isTriaged) shouldBe (false, false)

    folders.getTree().children.map(folder => (folder.persistedId, folder.externalFolderId)) shouldBe
      List((added.folderId, added.id), (own.persistedId, None))
    externalFolders.all().map(_.id) shouldBe List(added.id)
  }

  test("Adding or editing an External folder validates its name and path") {

    /**
     * Setup:
     *
     * An External folder "Archive", a file in its directory, and a path one byte longer than the path rule allows.
     *
     * Assertions:
     *
     * An add and an edit are refused with the reason on the path's field where the path is empty, relative, missing, too long, a
     * file's, or has a control character, such as a line break that would start a line of the log; and on the name's where the
     * name is blank, over a folder's length or has a control character. Nothing is added, not even a folder, and the External
     * folder keeps its name and path.
     *
     * Edge cases:
     *
     * A name and a path refused together are both named.
     */
    val dir = directory()
    val file = Files.write(dir.resolve("photo.txt"), "text".getBytes)
    val archive = external(dir)
    val max = Const.ScannedDirectory.MAX_PATH_BYTES
    val tooLong = tempRoot.toString + "/d" * ((max + 2 - tempRoot.toString.length) / 2)
    val free = directory()

    def refusedAs(name: String, path: String, expected: (String, String)*): Unit = withClue(s"[$name] [$path]: ") {
      val spec = ExternalFolderSpec(name, path)
      refusal(externalFolders.add(spec)) shouldBe expected.toMap
      refusal(externalFolders.update(archive.persistedId, spec)) shouldBe expected.toMap
    }

    refusedAs("Another", " ", F.PATH -> E.VALUE_REQUIRED)
    refusedAs("Another", "relative/path", F.PATH -> E.SERVER_PATH_RELATIVE)
    refusedAs("Another", dir.resolve("missing").toString, F.PATH -> E.SERVER_PATH_MISSING)
    refusedAs("Another", file.toString, F.PATH -> E.SERVER_PATH_NOT_DIRECTORY)
    refusedAs("Another", tooLong, F.PATH -> "Path limit is 2,600 bytes.")
    refusedAs("Another", s"$free\n2026-12-16 WARN Forged", F.PATH -> E.CONTROL_CHARACTERS)

    val longest = Api.Constraints.MAX_FOLDER_NAME_LENGTH
    refusedAs("  ", free.toString, F.NAME -> E.VALUE_REQUIRED)
    refusedAs("a" * (longest + 1), free.toString, F.NAME -> E.VALUE_TOO_LONG.format(longest))
    refusedAs("Arch\nive", free.toString, F.NAME -> E.CONTROL_CHARACTERS)
    refusedAs("", "relative", F.NAME -> E.VALUE_REQUIRED, F.PATH -> E.SERVER_PATH_RELATIVE)

    listed shouldBe List(("Archive", dir.toString))
    tree shouldBe Set(("Archive", false, false, true))
  }

  test("A conflicting live top-level folder name is rejected and the existing folder is left intact") {

    /**
     * Setup:
     *
     * An External folder "Archive", a folder "Trips", and a Triaged folder "Sorting", all at the top level.
     *
     * Assertions:
     *
     * An add and an edit under the name of either folder, in another case too, are refused on the name's field, the Triaged
     * folder's with the words that say it is one. An add under "Archive" is refused as well, in words of its own. Nothing is
     * added, and every folder is as it was: the Triaged one is still triaged, and neither is of an External folder.
     *
     * Edge cases:
     *
     * A refused path and a taken name are both named. An edit under the External folder's own name is accepted. A folder below
     * the top level does not reserve its name.
     */
    val dir = directory()
    val archive = external(dir)
    val trips = folders.add("Trips")
    folders.add("Sorting", fromTriage = true)
    folders.add("Lisbon", trips.id)
    val before = tree

    def refusedAs(name: String, expected: String): Unit = withClue(s"[$name]: ") {
      refusal(external(directory(), name)) shouldBe Map(F.NAME -> expected)
      refusal(edit(archive, name, dir)) shouldBe Map(F.NAME -> expected)
    }

    refusedAs("Trips", E.FOLDER_NAME_EXISTS)
    refusedAs("TRIPS", E.FOLDER_NAME_EXISTS)
    refusedAs("Sorting", E.FOLDER_NAME_TRIAGED)
    refusal(external(directory())) shouldBe Map(F.NAME -> E.FOLDER_NAME_EXTERNAL)
    refusal(externalFolders.add(ExternalFolderSpec("Trips", "relative"))) shouldBe
      Map(F.NAME -> E.FOLDER_NAME_EXISTS, F.PATH -> E.SERVER_PATH_RELATIVE)
    tree shouldBe before

    edit(archive, "Archive", dir): Unit
    external(directory(), "Lisbon"): Unit
    tree shouldBe before + (("Lisbon", false, false, true))
  }

  test("Adding an External folder can reclaim a deleted folder's name without restoring it") {

    /**
     * Setup:
     *
     * The folders "Archive" and "Scans" at the top level, the first with an asset, both deleted.
     *
     * Assertions:
     *
     * An External folder added as "Archive", and then renamed "Scans", has a top folder of its own each time, not the deleted
     * one's. The deleted folders stay in the Trash under their names.
     *
     * Edge cases:
     *
     * Restoring the asset brings its folder back, as a folder of the Library's own: its name is free again by then.
     */
    val deleted = folders.add("Archive")
    val asset = testContext.persistAsset(user = Some(admin), folder = Some(deleted))
    val scans = folders.add("Scans")
    List(deleted, scans).foreach(folder => testApp.service.library.deleteFolderById(folder.persistedId))
    val dir = directory()

    val archive = external(dir)
    topOf(archive).name shouldBe "Archive"
    archive.folderId should not be deleted.persistedId
    tree shouldBe Set(("Archive", true, false, false), ("Scans", true, false, false), ("Archive", false, false, true))

    edit(archive, "Scans", dir).folderId shouldBe archive.folderId
    tree shouldBe Set(("Archive", true, false, false), ("Scans", true, false, false), ("Scans", false, false, true))

    testApp.service.library.restoreRecycledAssets(Set(asset.persistedId)): Unit
    val restored = folders.getById(deleted.persistedId)
    (restored.name, restored.isRecycled, restored.externalFolderId) shouldBe ("Archive", false, None)
  }

  test("External folders cannot overlap within a Library, while different Libraries can use the same directory") {

    /**
     * Setup:
     *
     * An External folder "Archive" on a directory that has a subdirectory, in the first Library, and a second Library.
     *
     * Assertions:
     *
     * In the first Library, an External folder on the same directory, its subdirectory or its parent is refused on the path's
     * field, naming "Archive". In the second, one on the same directory is accepted, and one of its own on the subdirectory is
     * then refused, naming the second Library's alone.
     *
     * Edge cases:
     *
     * A path reaching any of these through a symbolic link is refused the same way. A sibling of the directory is accepted, and
     * an edit that moves it onto the directory is refused. An edit of "Archive" is not refused for its own path.
     */
    val parent = directory("parent")
    val shown = Files.createDirectory(parent.resolve("shown"))
    val inside = Files.createDirectories(shown.resolve("2026/trip"))
    val sibling = Files.createDirectory(parent.resolve("sibling"))
    val linkToShown = symbolicLink(parent.resolve("link-to-shown"), shown)
    val linkInside = symbolicLink(parent.resolve("link-inside"), inside)
    val firstLibrary = testContext.repository
    val archive = external(shown)

    def refusedAs(path: Path, expected: String): Unit = withClue(s"[$path]: ") {
      refusal(external(path, name = "Another")) shouldBe Map(F.PATH -> expected)
    }

    refusedAs(shown, E.EXTERNAL_PATH_SAME.format("Archive", ""))
    refusedAs(linkToShown, E.EXTERNAL_PATH_SAME.format("Archive", ""))
    refusedAs(inside, E.EXTERNAL_PATH_INSIDE.format("Archive", shown, ""))
    refusedAs(linkInside, E.EXTERNAL_PATH_INSIDE.format("Archive", shown, ""))
    refusedAs(parent, E.EXTERNAL_PATH_CONTAINS.format("Archive", shown, ""))

    val beside = external(sibling, name = "Sibling")
    refusal(edit(beside, "Sibling", linkToShown)) shouldBe Map(F.PATH -> E.EXTERNAL_PATH_SAME.format("Archive", ""))
    edit(archive, "Archive", shown).path shouldBe shown.toString
    listed shouldBe List(("Archive", shown.toString), ("Sibling", sibling.toString)).sortBy(_._2)

    switchContextRepo(addLibrary())
    external(shown, name = "Shared").path shouldBe shown.toString
    refusedAs(inside, E.EXTERNAL_PATH_INSIDE.format("Shared", shown, ""))
    listed shouldBe List(("Shared", shown.toString))
    switchContextRepo(firstLibrary)
  }

  test("An External folder cannot overlap any Library's Watch folder, the Data directory or the Backups' destination") {

    /**
     * Setup:
     *
     * A Watch folder "Phone sync" on a directory that has a subdirectory, in the first Library, an External folder of it on
     * another directory, and a second Library. The Backups go to a third directory.
     *
     * Assertions:
     *
     * In either Library, an External folder on the watched directory, its subdirectory or its parent is refused on the path's
     * field, naming "Phone sync" (and, from the second Library, the first). The data directory and the Backups' destination, a
     * directory inside either and the parent of either are refused as overlapping the app's own directories. Nothing is added.
     *
     * Edge cases:
     *
     * A path reaching the watched directory through a symbolic link is refused the same way, and so is an edit that moves the
     * External folder there.
     */
    val parent = directory("parent")
    val watched = Files.createDirectory(parent.resolve("watched"))
    val inside = Files.createDirectory(watched.resolve("inside"))
    val link = symbolicLink(parent.resolve("link"), watched)
    val data = Path.of(testApp.dataPath).toRealPath()
    val firstLibrary = testContext.repository
    watch(watched)
    val dir = directory()
    val archive = external(dir)
    val backups = Files.createDirectory(directory("volume").resolve("backups"))
    val inBackups = Files.createDirectory(backups.resolve("files"))
    backUpTo(backups)

    def refusedEverywhere(library: String): Unit =
      List(
        watched -> E.WATCH_PATH_SAME.format("Phone sync", library),
        link -> E.WATCH_PATH_SAME.format("Phone sync", library),
        inside -> E.WATCH_PATH_INSIDE.format("Phone sync", watched, library),
        parent -> E.WATCH_PATH_CONTAINS.format("Phone sync", watched, library),
        data -> E.SERVER_PATH_OVERLAPS_DATA,
        Files.createDirectories(data.resolve("staging")) -> E.SERVER_PATH_OVERLAPS_DATA,
        data.getParent -> E.SERVER_PATH_OVERLAPS_DATA,
        backups -> E.SERVER_PATH_OVERLAPS_DATA,
        inBackups -> E.SERVER_PATH_OVERLAPS_DATA,
        backups.getParent -> E.SERVER_PATH_OVERLAPS_DATA
      ).foreach {
        (path, expected) => withClue(s"[$path]: ")(refusal(external(path, name = "Another")) shouldBe Map(F.PATH -> expected))
      }

    refusedEverywhere(library = "")
    refusal(edit(archive, "Archive", link)) shouldBe Map(F.PATH -> E.WATCH_PATH_SAME.format("Phone sync", ""))
    listed shouldBe List(("Archive", dir.toString))

    switchContextRepo(addLibrary())
    refusedEverywhere(library = E.SERVER_PATH_OTHER_LIBRARY.format(firstLibrary.name))
    listed shouldBe empty
    tree shouldBe empty
    switchContextRepo(firstLibrary)
  }

  test("External folders and Watch folders cannot overlap other directories the app writes to or clears") {

    /**
     * Setup:
     *
     * The JVM's temp folder named as a directory of the suite's own and said to be the server's own (`altitude.tmpdir.own`), as
     * the image starts the server, with a directory in it.
     *
     * Assertions:
     *
     * An External folder and a Watch folder on the temp folder, on the directory in it and on its parent are refused, as
     * overlapping the app's own directories, which a start empties. The app's own directories hold the model files' directory
     * too, and with face debug on, the directory that the face detection empties (`FaceDetectionService.debugDir`). Nothing is
     * added.
     *
     * Edge cases:
     *
     * Without the property the temp folder is not one of the app's own directories, and both are added in it.
     */
    val temp = directory("temp")
    val List(photos, inbox) = List("photos", "inbox").map(name => Files.createDirectory(temp.resolve(name))): @unchecked
    val saved = List("java.io.tmpdir", TempFolder.OWN).map(key => key -> sys.props.get(key))
    try {
      sys.props("java.io.tmpdir") = temp.toString
      sys.props(TempFolder.OWN) = "true"
      for (path <- List(temp, photos, temp.getParent)) withClue(s"[$path]: ") {
        refusal(external(path, name = "Another")) shouldBe Map(F.PATH -> E.SERVER_PATH_OVERLAPS_DATA)
        refusal(watch(path)) shouldBe Map(FieldConst.WatchFolder.PATH -> E.SERVER_PATH_OVERLAPS_DATA)
      }
      listed shouldBe empty
      watchFolders.cards() shouldBe empty

      sys.props.remove(TempFolder.OWN)
      external(photos, name = "Photos").path shouldBe photos.toString
      watch(inbox).path shouldBe inbox.toString
    } finally saved.foreach((key, value) => value.fold(sys.props.remove(key): Unit)(sys.props(key) = _))

    OwnDirectories.of(testApp).at(testApp.models.root) should not be empty
    val debug = ConfigFactory.parseString(s"${Const.Conf.FACE_DEBUG_ENABLED} = true")
    FaceDetectionService.debugDir(debug) shouldBe Some(Path.of(Environment.ROOT_PATH, "debug"))
    val off = debug.withValue(Const.Conf.FACE_DEBUG_ENABLED, ConfigValueFactory.fromAnyRef(false))
    FaceDetectionService.debugDir(off) shouldBe None
  }

  test("External folders cannot overlap a Watch folder or a folder in the same Library through an alternate path") {

    /**
     * Setup:
     *
     * A Watch folder "Phone sync" and an External folder "Archive", each on a directory that has a subdirectory and a parent of
     * its own, and a second real path to each directory, as a volume mounted twice gives.
     *
     * Assertions:
     *
     * An External folder on the second path to either directory, to its subdirectory or to its parent is refused on the path's
     * field, in the words of what it overlaps. An edit of "Archive" that gives its own directory by the second path is accepted.
     */
    val (parent, otherParent) = (directory("parent"), directory("other-parent"))
    val watched = Files.createDirectory(parent.resolve("watched"))
    val shown = Files.createDirectory(otherParent.resolve("shown"))
    val List(inWatched, inShown) = List(watched, shown).map(dir => Files.createDirectory(dir.resolve("inside"))): @unchecked
    watch(watched)
    val archive = external(shown)

    List(
      watched -> E.WATCH_PATH_SAME.format("Phone sync", ""),
      inWatched -> E.WATCH_PATH_INSIDE.format("Phone sync", watched, ""),
      parent -> E.WATCH_PATH_CONTAINS.format("Phone sync", watched, ""),
      shown -> E.EXTERNAL_PATH_SAME.format("Archive", ""),
      inShown -> E.EXTERNAL_PATH_INSIDE.format("Archive", shown, ""),
      otherParent -> E.EXTERNAL_PATH_CONTAINS.format("Archive", shown, "")
    ).foreach {
      (path, expected) =>
        // Outside `refusal`, whose intercept would turn the cancel off macOS into a failure
        val second = secondPathOf(path)
        withClue(s"[$path]: ")(refusal(external(second, name = "Another")) shouldBe Map(F.PATH -> expected))
    }
    edit(archive, "Archive", secondPathOf(shown)).path shouldBe secondPathOf(shown).toString
  }

  test("An unresponsive Watch folder or Backup destination does not block adding, editing or restoring an External folder") {

    /**
     * Setup:
     *
     * The Watch folder "Phone sync", on a directory that never answers with its real path, and an External folder "Archive". Then
     * the directory that the Backups go to is the one that does not answer. The test's services wait for a directory only a
     * moment, or long enough to check what is written.
     *
     * Assertions:
     *
     * An add of another External folder, and an edit and a Restore of the first, commit. Each asks the directory before its
     * transaction: while it waits, the paths' turn, and on SQLite the one write connection, is free, so another transaction takes
     * them and finds nothing written yet.
     *
     * Edge cases:
     *
     * An External folder on a directory inside the one that does not answer is refused as before, by the path as it is written.
     */
    val hung = directory()
    val inside = Files.createDirectory(hung.resolve("inside"))
    watch(hung)
    val dir = directory()
    val archive = external(dir)
    val destination = directory("backups")
    backUpTo(destination)
    val release = new CountDownLatch(1)
    val written = new ConcurrentLinkedQueue[List[String]]()

    def names: List[String] = testApp.txManager.asReadOnly(testApp.DAO.externalFolder.everywhere().map(_.name).sorted)

    def over(hanging: RealPaths): ExternalFolderService =
      new ExternalFolderService(testApp) { override protected def realPaths: RealPaths = hanging }
    def waitingBriefly: ExternalFolderService = over(hangingAt(hung, release, 100.millis)(()))

    /** The External folders over a file system that notes which of them are written as the directory is asked, while they wait */
    def notingAt(hanging: Path): ExternalFolderService = over(hangingAt(hanging, release, 2.seconds) {
      testApp.txManager.withTransaction {
        testApp.DAO.watchFolder.lockPaths()
        written.add(names): Unit
      }
    })

    try {
      for ((hanging, n) <- List(hung, destination).zipWithIndex) withClue(s"[$hanging]: ") {
        written.clear()
        val before = names
        notingAt(hanging).add(ExternalFolderSpec(s"Scans $n", directory().toString))
        val added = names
        notingAt(hanging).update(archive.persistedId, ExternalFolderSpec(s"Old photos $n", dir.toString))
        externalFolders.remove(archive.persistedId)
        val removed = names
        notingAt(hanging).restore(archive.persistedId)
        written.asScala.toList shouldBe List(before, added, removed)
      }
      listed.map(_._1).toSet shouldBe Set("Old photos 1", "Scans 0", "Scans 1")

      refusal(waitingBriefly.add(ExternalFolderSpec("Inside", inside.toString))) shouldBe
        Map(F.PATH -> E.WATCH_PATH_INSIDE.format("Phone sync", hung, ""))
    } finally release.countDown()
  }

  test("Concurrently adding an External folder and a Watch folder with overlapping paths rejects the second") {

    /**
     * Setup:
     *
     * Two directories, each with a subdirectory. Over the first, one transaction adds a Watch folder on the directory and stays
     * open while another adds an External folder on the subdirectory. Over the second, the External folder is added first and the
     * Watch folder while it is open.
     *
     * Assertions:
     *
     * Each time the second add waits for the first and is then refused as inside it, so the Library has the first of each pair
     * alone, and no folder of the refused External folder.
     */
    val List(one, two) = List(directory(), directory()): @unchecked
    val List(inOne, inTwo) = List(one, two).map(dir => Files.createDirectory(dir.resolve("inside"))): @unchecked
    val repository = testContext.repository

    def refusedWhile(first: => Unit)(second: => Unit): Option[Map[String, String]] = {
      var refused: Option[Map[String, String]] = None
      contend(
        asAdmin(repository)(first),
        asAdmin(repository) {
          try second
          catch { case ex: ValidationException => refused = Some(ex.errors.toMap) }
        }
      )
      refused
    }

    refusedWhile(watch(one, name = "Watched"): Unit)(external(inOne, name = "Inner"): Unit) shouldBe
      Some(Map(F.PATH -> E.WATCH_PATH_INSIDE.format("Watched", one, "")))
    refusedWhile(external(two, name = "Shown"): Unit)(watch(inTwo, name = "Inner"): Unit) shouldBe
      Some(Map(F.PATH -> E.EXTERNAL_PATH_INSIDE.format("Shown", two, "")))

    watchFolders.cards().map(_.watchFolder.name) shouldBe List("Watched")
    listed shouldBe List(("Shown", two.toString))
    tree shouldBe Set(("Shown", false, false, true))
  }

  test("Concurrently adding an External folder and a regular folder with the same name rejects the second") {

    /**
     * Setup:
     *
     * One transaction adds the folder "Trips" and stays open while another adds an External folder of that name. Then an External
     * folder "Archive" is added first, and the folder while it is open.
     *
     * Assertions:
     *
     * Each time the second waits for the first and is refused for the name, so there is one folder of each name.
     */
    val repository = testContext.repository
    var taken: Option[Map[String, String]] = None
    var duplicate = false

    contend(
      asAdmin(repository)(folders.add("Trips"): Unit),
      asAdmin(repository) {
        try external(directory(), name = "Trips"): Unit
        catch { case ex: ValidationException => taken = Some(ex.errors.toMap) }
      }
    )
    contend(
      asAdmin(repository)(external(directory()): Unit),
      asAdmin(repository) {
        try folders.add("Archive"): Unit
        catch { case _: DuplicateException => duplicate = true }
      }
    )

    taken shouldBe Some(Map(F.NAME -> E.FOLDER_NAME_EXISTS))
    duplicate shouldBe true
    tree shouldBe Set(("Trips", false, false, false), ("Archive", false, false, true))
  }

  test("Editing updates the name, path and owner and clears the status reason") {

    /**
     * Setup:
     *
     * An External folder of a second Admin, unavailable for a reason, and another they own, paused because they were deactivated.
     *
     * Assertions:
     *
     * The suite's Admin edits the name and the path of the first: its top folder is the same folder under the new name, and it
     * has the new path, no reason and the editor as its owner.
     *
     * Edge cases:
     *
     * An edit of the paused one leaves it paused, its reason cleared, since its owner can own it now.
     */
    val owner = testContext.persistAdmin()
    switchContextUser(owner)
    val archive = external(directory())
    val paused = external(directory(), name = "Paused")
    switchContextUser(admin)
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setStatusReason(
        archive.persistedId,
        archive.path,
        Some(Const.ScannedDirectory.PATH_MISSING)) shouldBe 1
    }
    pausedFor(paused, Const.ScannedDirectory.OWNER_DEACTIVATED)
    val moved = directory()

    val edited = edit(archive, " Old photos ", moved)

    edited.statusReason shouldBe None
    val now = stored(archive)
    (now.path, now.accountId, now.isPaused, now.statusReason) shouldBe (moved.toString, admin.persistedId, false, None)
    now.folderId shouldBe archive.folderId
    val top = topOf(archive)
    (top.name, top.externalFolderId, top.isRecycled) shouldBe ("Old photos", archive.id, false)

    edit(paused, "Paused", Path.of(paused.path)): Unit
    val stillPaused = stored(paused)
    (stillPaused.accountId, stillPaused.isPaused, stillPaused.statusReason) shouldBe (admin.persistedId, true, None)
  }

  test("Editing an External folder requires an active Admin and leaves it unchanged on refusal") {

    /**
     * Setup:
     *
     * An External folder of the suite's Admin, a second Admin deactivated since their login, and a User.
     *
     * Assertions:
     *
     * An edit and a resume by either are refused, since each may make the account the owner, who must be an active Admin. The
     * External folder is as it was, its top folder's name included.
     */
    val archive = external(directory())
    externalFolders.pause(archive.persistedId)
    val before = stored(archive)
    val deactivated = testContext.persistAdmin()
    testApp.service.user.deactivate(admin.persistedId, deactivated.persistedId)
    val user = testContext.persistUser()

    for (account <- List(deactivated, user)) withClue(s"${account.accountType}: ") {
      switchContextUser(account)
      intercept[ForbiddenException](edit(archive, "Theirs", directory()))
      intercept[ForbiddenException](externalFolders.resume(archive.persistedId))
    }

    switchContextUser(admin)
    stored(archive) shouldBe before
    topOf(archive).name shouldBe "Archive"
  }

  test("Adding an External folder fails if its Admin is concurrently demoted, deactivated or deleted") {

    /**
     * Setup:
     *
     * Three Admins. The suite's Admin demotes the first to a User, deactivates the second and deletes the third, and each time
     * the transaction stays open while the Admin concerned adds an External folder.
     *
     * Assertions:
     *
     * Each add waits for the change of its account and is then refused, as its account is no longer an active Admin: no External
     * folder or folder of one is added.
     *
     * Edge cases:
     *
     * An add that did not lock its account first would leave an External folder that runs for an owner who may not own one, or,
     * for a deleted account, fail its foreign key, a raw `SQLException`.
     */
    val users = testApp.service.user
    val changes: List[(String, User => Unit)] = List(
      "demoted" -> (adder => demote(admin, adder)),
      "deactivated" -> (adder => users.deactivate(admin.persistedId, adder.persistedId)),
      "deleted" -> (adder => users.delete(admin.persistedId, adder.persistedId): Unit)
    )

    for ((change, changed) <- changes) withClue(s"[$change]: ") {
      val adder = testContext.persistAdmin()
      intercept[ForbiddenException](contend(changed(adder), externalOf(adder): Unit))
      listed shouldBe empty
      tree shouldBe empty
    }
  }

  test("External folder status reflects its latest available, on hold, unavailable or paused state") {

    /**
     * Setup:
     *
     * Five External folders: one whose directory was found available, one whose directory was found missing, one an Admin paused,
     * one paused because its owner was deactivated, which has a reason as the second has, and one on a Removal hold. A sixth is
     * in another Library.
     *
     * Assertions:
     *
     * The first is available, the second unavailable, the third and the fourth paused, and the fifth on hold, each by the ID of
     * its top folder. The folder tree and the five statuses, which its JSON takes together, are read by three statements.
     *
     * Edge cases:
     *
     * The other Library's is not among them, though it shows the first one's directory. Once paused, the second is no longer
     * unavailable, and once resumed it is available until a scan finds its directory missing again. The one on hold is
     * unavailable while its directory is missing, paused once it is paused, and on hold again once it is resumed. With no
     * External folder there is no status.
     */
    externalFolders.statuses() shouldBe empty

    val owner = testContext.persistAdmin()
    val (found, missing, paused) =
      (external(directory(), "Found"), external(directory(), "Missing"), external(directory(), "Paused"))
    val ofDeactivated = externalOf(owner, name = "Deactivated")
    val held = external(directory(), "Held")
    asAdmin(addLibrary())(external(Path.of(found.path), "Found"))
    switchContextRepo(testContext.repository)
    def foundMissing(externalFolder: ExternalFolder): Unit = testApp.txManager.withTransaction {
      val reason = Some(Const.ScannedDirectory.PATH_MISSING)
      testApp.DAO.externalFolder.setStatusReason(externalFolder.persistedId, externalFolder.path, reason) shouldBe 1
    }
    foundMissing(missing)
    testApp.txManager.withTransaction(testApp.DAO.externalFolder.setHeld(held.persistedId, Some(Util.utcNow)) shouldBe 1)
    externalFolders.pause(paused.persistedId)
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)

    def expected(ofMissing: ExternalFolderStatus): Map[String, ExternalFolderStatus] =
      Map(
        found.folderId -> ExternalFolderStatus.Available,
        missing.folderId -> ofMissing,
        paused.folderId -> ExternalFolderStatus.Paused,
        ofDeactivated.folderId -> ExternalFolderStatus.Paused,
        held.folderId -> ExternalFolderStatus.OnHold
      )
    externalFolders.statuses() shouldBe expected(ExternalFolderStatus.Unavailable)
    testApp.txManager
      .asReadOnly {
        StatementCall.during {
          folders.getTree()
          externalFolders.statuses()
        }
      }
      .count(_.isRun) shouldBe 3

    externalFolders.pause(missing.persistedId)
    externalFolders.statuses() shouldBe expected(ExternalFolderStatus.Paused)
    externalFolders.resume(missing.persistedId)
    externalFolders.statuses() shouldBe expected(ExternalFolderStatus.Available)

    def ofHeld: ExternalFolderStatus = externalFolders.statuses()(held.folderId)
    foundMissing(held)
    ofHeld shouldBe ExternalFolderStatus.Unavailable
    externalFolders.pause(held.persistedId)
    ofHeld shouldBe ExternalFolderStatus.Paused
    externalFolders.resume(held.persistedId)
    ofHeld shouldBe ExternalFolderStatus.OnHold
  }

  test("Resuming a folder with a missing owner preserves the owner assigned by a concurrent edit") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder of an Admin who is deactivated, paused for that. A third Admin's edit of it is held open
     * while the suite's Admin resumes it.
     *
     * Assertions:
     *
     * The resume waits for the edit and then decides on the row as the edit left it: unpaused, and owned by the editor, not the
     * resuming Admin.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val (owner, editor) = (testContext.persistAdmin(), testContext.persistAdmin())
    switchContextUser(owner)
    val archive = external(directory())
    switchContextUser(admin)
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)

    contend(
      RequestContext.account.withValue(Some(editor))(edit(archive, "Edited", Path.of(archive.path)): Unit),
      externalFolders.resume(archive.persistedId)
    )

    val now = stored(archive)
    (now.isPaused, now.accountId) shouldBe (false, editor.persistedId)
  }

  test("Editing an External folder waits for the folder tree before locking the folder row") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder. The folder tree's turn is held while an edit that renames it starts, and waits for it;
     * then its editor's account, its row and its top folder are each locked for a write, and let go, before the turn is
     * (`whileHolding`).
     *
     * Assertions:
     *
     * No lock waits, so the edit holds none of those rows; once it has the turn, it commits.
     *
     * Edge cases:
     *
     * A turn comes before any row (**Lock order**): an import's completion holds its owner's row as it waits for the same turn,
     * and an account's write can wait on rows that a holder of the turn has.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val dir = directory()
    val archive = external(dir)

    whileHolding(folders.lockTree())(
      () => edit(archive, "Edited", dir): Unit,
      ends(locked("account", admin.persistedId)),
      ends(locked("external_folder", archive.persistedId)),
      ends(locked("folder", archive.folderId))
    )

    topOf(archive).name shouldBe "Edited"
  }

  test("An External folder edit is rejected once the editing Admin's demotion commits") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder of the suite's Admin, and a second Admin who owns another. A third transaction holds the
     * second's External folder while a third Admin's demotion of the second to a User locks their account and waits on it to
     * pause it; then the second edits the first External folder, which would make them its owner, and waits; then the one held is
     * let go (`whileHolding`).
     *
     * Assertions:
     *
     * The demotion commits and the edit is refused, as its account is no longer an Admin's: the External folder and its top
     * folder are as they were.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val archive = external(directory())
    val before = stored(archive)
    val (editor, demoter) = (testContext.persistAdmin(), testContext.persistAdmin())
    val theirs = externalOf(editor, name = "Theirs")

    intercept[ForbiddenException] {
      whileHolding(locked("external_folder", theirs.persistedId))(
        () => demote(demoter, editor),
        () => RequestContext.account.withValue(Some(editor))(edit(archive, "Edited", directory()): Unit)
      )
    }

    stored(archive) shouldBe before
    topOf(archive).name shouldBe "Archive"
    ownership(theirs) shouldBe (true, Some(Const.ScannedDirectory.OWNER_DEMOTED), editor.persistedId)
  }

  test("Demotion or deactivation pauses External folders, deletion transfers them, and manual pauses have no reason") {

    /**
     * Setup:
     *
     * Three Admins besides the acting one, each owning an External folder in each of two Libraries, the two of one Admin on one
     * directory. The acting Admin, who owns one too, deactivates the first, demotes the second to a User, and deletes the third.
     *
     * Assertions:
     *
     * The deactivated and the demoted Admins' External folders are paused in both Libraries, each with its reason, and keep their
     * owners. The deleted Admin's pass to the acting Admin in both, unpaused.
     *
     * Edge cases:
     *
     * The acting Admin's own is left as it was. A paused one becomes the acting Admin's once they resume it, and the other
     * Library's stays paused and its owner's. Paused again by the acting Admin, it has no reason, as with any Admin's pause, and
     * resumed again it stays theirs. The other Library's stays paused even once its owner is reactivated, and resumed then, it
     * stays its owner's. A pause, a resume or a read of an unknown ID is not found.
     */
    val users = testApp.service.user
    val secondLibrary = addLibrary()
    switchContextRepo(testContext.repository)
    val List(deactivated, demoted, deleted) = List.fill(3)(testContext.persistAdmin()): @unchecked
    val own = external(directory(), name = "Own")

    /** The account's External folder in the first Library, and the one in the second */
    def inEach(owner: User, name: String): List[ExternalFolder] = {
      val dir = directory()
      List(externalOf(owner, dir, name), asAdmin(secondLibrary)(externalOf(owner, dir, name)))
    }
    def now(owned: List[ExternalFolder]): List[(Boolean, Option[String], String)] =
      List(ownership(owned.head), asAdmin(secondLibrary)(ownership(owned.last)))
    val ofDeactivated = inEach(deactivated, "Deactivated")
    val ofDemoted = inEach(demoted, "Demoted")
    val ofDeleted = inEach(deleted, "Deleted")

    users.deactivate(admin.persistedId, deactivated.persistedId)
    demote(admin, demoted)
    users.delete(admin.persistedId, deleted.persistedId): Unit

    val pausedOfDeactivated = (true, Some(Const.ScannedDirectory.OWNER_DEACTIVATED), deactivated.persistedId)
    val pausedOfDemoted = (true, Some(Const.ScannedDirectory.OWNER_DEMOTED), demoted.persistedId)
    val running = (false, None, admin.persistedId)
    now(ofDeactivated) shouldBe List(pausedOfDeactivated, pausedOfDeactivated)
    now(ofDemoted) shouldBe List(pausedOfDemoted, pausedOfDemoted)
    now(ofDeleted) shouldBe List(running, running)
    ownership(own) shouldBe running

    externalFolders.resume(ofDeactivated.head.persistedId)
    now(ofDeactivated) shouldBe List(running, pausedOfDeactivated)
    externalFolders.pause(ofDeactivated.head.persistedId)
    now(ofDeactivated) shouldBe List((true, None, admin.persistedId), pausedOfDeactivated)
    externalFolders.resume(ofDeactivated.head.persistedId)
    now(ofDeactivated) shouldBe List(running, pausedOfDeactivated)

    users.reactivate(admin.persistedId, deactivated.persistedId)
    now(ofDeactivated) shouldBe List(running, pausedOfDeactivated)
    asAdmin(secondLibrary)(externalFolders.resume(ofDeactivated.last.persistedId))
    now(ofDeactivated) shouldBe List(running, (false, None, deactivated.persistedId))

    val unknown = UUID.randomUUID.toString
    intercept[NotFoundException](externalFolders.pause(unknown))
    intercept[NotFoundException](externalFolders.resume(unknown))
    intercept[NotFoundException](externalFolders.getById(unknown))
  }

  test("An edit and demotion of the External folder's current owner leave it owned by the editor in either order") {

    /**
     * Setup:
     *
     * Two External folders of two Admins. The suite's Admin edits the first while its owner is demoted to a User, the edit first
     * and held open until the demotion waits for it; and the second as its owner is demoted, the demotion first (`contend`).
     *
     * Assertions:
     *
     * Both commit each time. The first is the editor's and not paused, since by then it is no longer the demoted Admin's. The
     * second is the editor's, and paused as the demotion left it, with no reason, since its owner can own it now.
     */
    val List(firstOwner, secondOwner, demoter) = List.fill(3)(testContext.persistAdmin()): @unchecked
    val (first, second) = (externalOf(firstOwner, name = "First"), externalOf(secondOwner, name = "Second"))

    contend(edit(first, "First", Path.of(first.path)): Unit, demote(demoter, firstOwner))
    contend(demote(demoter, secondOwner), edit(second, "Second", Path.of(second.path)): Unit)

    ownership(first) shouldBe (false, None, admin.persistedId)
    ownership(second) shouldBe (true, None, admin.persistedId)
    for (owner <- List(firstOwner, secondOwner))
      testApp.service.user.getById(owner.persistedId).accountType shouldBe AccountType.User
  }

  test("Editing an External folder can commit concurrently with deleting its owner") {

    /**
     * Setup:
     *
     * On PostgreSQL, an Admin who owns an External folder and an asset, and a second Admin who deletes them. A third transaction
     * holds the asset while the delete waits on it to pass it on; then the suite's Admin edits the External folder, which makes
     * them its owner, and ends (`ends`); then the asset is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails. The owner is gone, their asset is the deleting Admin's, and the External folder is the editor's, as edited.
     *
     * Edge cases:
     *
     * The delete holds no External folder while it waits for an asset, nor does its lock of the Admins stop the edit's share lock
     * of its editor, who is one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val (owner, deleter) = (testContext.persistAdmin(), testContext.persistAdmin())
    val archive = externalOf(owner)
    val theirAsset = testContext.insertAsset(testContext.makeAsset(user = Some(owner)))

    whileHolding(locked("asset", theirAsset.persistedId))(
      () => testApp.service.user.delete(deleter.persistedId, owner.persistedId): Unit,
      ends(edit(archive, "Edited", Path.of(archive.path)): Unit)
    )

    testApp.service.asset.getById(theirAsset.persistedId).ownerUserId shouldBe deleter.persistedId
    ownership(archive) shouldBe (false, None, admin.persistedId)
    topOf(archive).name shouldBe "Edited"
  }

  test("Demoting or deleting an account writes assets, Watch folders, External folders and Imports in that order") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each of the two writes and each of an asset, a Watch folder and an External folder: an Admin of their
     * own, who owns one of each and delivered an Import. A transaction holds the one while the write, the demotion renaming the
     * account too, waits for it; then each of those after it is locked for a write, and let go, before that one is
     * (`whileHolding`).
     *
     * Assertions:
     *
     * No lock waits, so the write holds nothing of a later kind while it waits for an earlier one. It commits once it is let go.
     *
     * Edge cases:
     *
     * Both writes keep to the one order (**Lock order**), so neither can wait in a cycle with a transaction that takes two of the
     * kinds in it.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val actor = testContext.persistAdmin()
    val writes = List[(String, User => Unit)](
      "demotion" -> (owner => demote(actor, owner.copy(name = "Renamed"))),
      "delete" -> (owner => testApp.service.user.delete(actor.persistedId, owner.persistedId): Unit)
    )

    for ((name, write) <- writes; held <- 0 to 2) {
      val owner = testContext.persistAdmin()
      switchContextUser(owner)
      val delivered = testApp.service.imports.open(ImportSource.Upload)
      testApp.service.imports.close(delivered.persistedId)
      val rows = List(
        "asset" -> testContext.insertAsset(testContext.makeAsset(user = Some(owner))),
        "import_watch_folder" -> watch(directory()),
        "external_folder" -> external(directory(), name = s"$name $held"),
        "import" -> delivered
      ).map((table, row) => (table, row.persistedId))
      switchContextUser(admin)

      withClue(s"A $name that waits for the ${rows(held)._1}: ") {
        whileHolding(locked(rows(held)._1, rows(held)._2))(
          (() => write(owner)) :: rows.drop(held + 1).map((table, id) => ends(locked(table, id)))*)
      }
    }
  }

  test("Folder operations cannot add, rename, move or delete a subfolder in an External folder") {

    /**
     * Setup:
     *
     * The External folder "Archive", with "2026" in it and "Lisbon" in that. Of the Library's own, the folder "Trips" with "Rome"
     * in it.
     *
     * Assertions:
     *
     * Each of Archive's three folders refuses, in the same words: an add in it, of one name and of several, in Browse and in
     * Triage, and the check of one; a rename; a move of it to Trips and to the top level; a move of Rome into it; and its delete.
     * No row changes.
     *
     * Edge cases:
     *
     * A rename to the name the folder has already, and a move to where it is, are refused too. Beside Archive, the Library's own
     * folders are added, renamed, moved and deleted as ever.
     */
    val archive = archiveOfThree()
    val trips = folders.add("Trips")
    val rome = folders.add("Rome", trips.id)
    val root = testContext.repository.rootFolderId

    for (folder <- archive) withClue(s"[${folder.name}]: ") {
      for (fromTriage <- List(false, true)) {
        refusesExternal(folders.add("New", folder.id, fromTriage))
        refusesExternal(folders.addAll(List("New", "Newer"), folder.id, fromTriage))
        refusesExternal(folders.requireAddable(List("New"), folder.id, fromTriage))
      }
      refusesExternal(folders.rename(folder.persistedId, "Renamed"))
      refusesExternal(folders.rename(folder.persistedId, folder.name))
      for (destination <- List(trips.persistedId, root)) refusesExternal(folders.move(folder.persistedId, destination))
      refusesExternal(folders.move(rome.persistedId, folder.persistedId))
      refusesExternal(testApp.service.library.deleteFolderById(folder.persistedId))
    }

    folders.add("New"): Unit
    folders.move(rome.persistedId, root): Unit
    folders.rename(rome.persistedId, "Roma"): Unit
    testApp.service.library.deleteFolderById(trips.persistedId)
    tree shouldBe Set(
      ("Archive", false, false, true),
      ("2026", false, false, true),
      ("Lisbon", false, false, true),
      ("New", false, false, false),
      ("Roma", false, false, false),
      ("Trips", true, false, false)
    )
  }

  test("Moves, Imports and Watch folders cannot put assets inside External folders") {

    /**
     * Setup:
     *
     * The External folder "Archive", with "2026" in it and "Lisbon" in that. Of the Library's own, a sorted asset, a triaged one
     * and one in the Trash, and a Watch folder into the folder "Scans".
     *
     * Assertions:
     *
     * Each of Archive's three folders refuses, in the same words: a move of the assets into it, picked or as a whole search, and
     * into a new folder in it; and an Import into it, an upload's or another. A Watch folder is refused it as its destination on
     * the destination's field, on an add and on an edit, in its own words for an import destination. No row changes.
     *
     * Edge cases:
     *
     * Even a move that names no asset of the Library is refused for its destination.
     */
    val library = testApp.service.library
    val archive = archiveOfThree()
    val scans = folders.add("Scans")
    val scanner = watchFolders.add(WatchFolderSpec("Scanner", directory().toString, scans.id))
    val (sorted, triaged, recycled) = (asset(), asset(isTriaged = true), asset())
    library.recycleAssets(Set(recycled.persistedId)): Unit
    val picked = Set(sorted, triaged, recycled).map(_.persistedId)
    val everything = new SearchQuery(params = SearchQuery.viewOf(CountedAssets.All))

    for (folder <- archive) withClue(s"[${folder.name}]: ") {
      val id = folder.persistedId
      for (assetIds <- List(picked, Set(UUID.randomUUID.toString))) refusesExternal(library.moveAssetsToFolder(assetIds, id))
      refusesExternal(library.moveMatching(everything, None, id))
      refusesExternal(library.moveAssetsToNewFolder(picked, "New", id, fromTriage = false, isRecycled = None))
      refusesExternal(library.moveMatchingToNewFolder(everything, None, "New", id))

      refusesExternal(testApp.service.imports.open(ImportSource.Upload, destFolderId = folder.id))
      refusesExternal(testApp.service.imports.openUpload(destFolderId = folder.id))

      val intoIt = Map(FieldConst.WatchFolder.DEST_FOLDER_ID -> E.WATCH_DESTINATION_EXTERNAL)
      refused[ValidationException](
        watchFolders.add(WatchFolderSpec("New", directory().toString, folder.id))).errors.toMap shouldBe
        intoIt
      refused[ValidationException](
        watchFolders.update(scanner.persistedId, WatchFolderSpec("Scanner", scanner.path, folder.id))).errors.toMap shouldBe
        intoIt
    }
  }

  test("An External folder reserves its top-level name against folder creation, rename and move") {

    /**
     * Setup:
     *
     * The External folder "Archive", with "2026" in it and "Lisbon" in that. Of the Library's own, the folder "Trips" with a
     * folder "archive" in it, and the Triaged folder "Drafts".
     *
     * Assertions:
     *
     * At the top level an add under Archive's name in another case, alone or with others, in Browse and in Triage, a new folder
     * made with a move, a rename of Trips or of Drafts and a move of Trips' folder there are duplicates, in words that say an
     * External folder has the name. Of several names that one alone is refused. No row changes.
     *
     * Edge cases:
     *
     * The names of the folders below Archive are free at the top level.
     */
    val archive = archiveOfThree()
    val root = testContext.repository.rootFolderId
    val trips = folders.add("Trips")
    val below = folders.add("archive", trips.id)
    val drafts = folders.add("Drafts", fromTriage = true)
    def taken(write: => Any): Unit =
      refused[DuplicateException](write).message shouldBe Some(E.FOLDER_NAME_EXTERNAL)

    for (fromTriage <- List(false, true)) withClue(s"[in Triage: $fromTriage]: ") {
      taken(folders.add("ARCHIVE", fromTriage = fromTriage))
      taken(testApp.service.library.moveAssetsToNewFolder(Set.empty, "Archive", root, fromTriage = fromTriage, isRecycled = None))
      for (adding <- List(folders.addAll, folders.requireAddable)) {
        val names = refused[FolderNamesRefusedException](adding(List("Oslo", "archive", "Bergen"), None, fromTriage)).refusals
        names shouldBe Map(1 -> DuplicateException(Some(E.FOLDER_NAME_EXTERNAL)))
      }
    }
    for (folder <- List(trips, drafts)) taken(folders.rename(folder.persistedId, "Archive"))
    taken(folders.move(below.persistedId, root))

    folders.add("Lisbon").externalFolderId shouldBe None
  }

  test("A deleted External folder releases its name for other folder operations without being restored") {

    /**
     * Setup:
     *
     * For each way to give a folder a name at the top level, an External folder of a name of its own, with "2026" in it, the two
     * put in the Trash by their rows alone. The ways are: an add in Browse and one in Triage, an add of several names, a new
     * folder made with a move, a rename, a move, a path of the Library's own that starts at the root and goes on to "2026", and
     * another External folder.
     *
     * Assertions:
     *
     * Each takes the name with a folder of its own: a new one, or the one it renames or moves. The External folder's two stay in
     * the Trash, in their External folder and under their names. The check of an add refuses nothing.
     *
     * Edge cases:
     *
     * A deleted folder of the Library's own that gave the name up to the External folder has it back once an asset of it is
     * restored, since the holder is in the Trash.
     */
    val library = testApp.service.library
    val root = testContext.repository.rootFolderId
    val writers: List[(String, String => Folder)] = List(
      "an add" -> (name => folders.add(name)),
      "an add in Triage" -> (name => folders.add(name, fromTriage = true)),
      "an add of several" -> (name => folders.addAll(List(s"Beside $name", name)).last.row),
      "a new folder of a move" ->
        (
          name =>
            library.moveAssetsToNewFolder(Set(asset().persistedId), name, root, fromTriage = false, isRecycled = None)._1.row),
      "a rename" -> (name => folders.rename(folders.add(s"Old $name").persistedId, name)),
      "a move" -> (name => folders.move(folders.add(name, folders.add(s"Above $name").id).persistedId, root)._1),
      "a path" -> (name => folders.getPath(folders.ensurePath(root, Seq(name, "2026")).persistedId).head),
      "an External folder" -> (name => topOf(external(directory(), name)))
    )

    for (((writer, take), index) <- writers.zipWithIndex) withClue(s"[$writer]: ") {
      val name = s"Archive $index"
      val past = external(directory(), name)
      val below = mirrored(past, "2026")
      List(below, topOf(past)).foreach(intoTheTrash)
      folders.requireAddable(List(name))

      val taker = folders.getById(take(name).persistedId)

      taker.persistedId should not be past.folderId
      (taker.name, taker.parentId, taker.isRecycled) shouldBe (name, root, false)
      taker.externalFolderId should not be past.id
      for ((folder, itsName) <- List(past.folderId -> name, below.persistedId -> "2026")) {
        val aside = folders.getById(folder)
        (aside.name, aside.isRecycled, aside.externalFolderId) shouldBe (itsName, true, past.id)
      }
    }

    val own = folders.add("Archive")
    val kept = asset(Some(own))
    library.deleteFolderById(own.persistedId)
    intoTheTrash(topOf(external(directory())))
    library.restoreRecycledAssets(Set(kept.persistedId)).restored shouldBe Set(kept.persistedId)
    val restored = folders.getById(own.persistedId)
    (restored.name, restored.isRecycled) shouldBe ("Archive", false)
  }

  test("Resolving a folder path stays inside its External folder or entirely outside all External folders") {

    /**
     * Setup:
     *
     * The External folders "Archive", with "2026" in it and "Lisbon" in that, and "Other". Of the Library's own, the folder
     * "Trips".
     *
     * Assertions:
     *
     * A path ensured for Archive reuses its folders by name and adds the missing one, which is in Archive too, live and not
     * triaged. A path of the Library's own is refused where it starts at a folder of Archive, and where it comes to Archive's
     * name at the top level, as a name an External folder has. A path for Archive is refused where it starts at the root, at
     * Trips or at Other's folder. A refused path changes no row.
     *
     * Edge cases:
     *
     * A folder of Archive in the Trash is restored by a path for it, alone, and still in Archive. Two names of one Name key are
     * one folder. A folder of the Library's own that got below Archive, which no write does, is not entered by a path for Archive
     * either: live, it refuses the path, and in the Trash it gives its name up to a new folder of Archive.
     */
    val archive = external(directory())
    val other = external(directory(), name = "Other")
    val lisbon = mirrored(archive, "2026", "Lisbon")
    val trips = folders.add("Trips")
    val root = testContext.repository.rootFolderId

    val alfama = mirrored(archive, "2026", "LISBON", "Alfama")
    (alfama.parentId, alfama.externalFolderId, alfama.isTriaged) shouldBe (lisbon.persistedId, archive.id, false)
    val stored = folders.getById(alfama.persistedId)
    (stored.externalFolderId, stored.isRecycled, stored.isTriaged) shouldBe (archive.id, false, false)
    folders.getPath(alfama.persistedId).map(_.externalFolderId).distinct shouldBe List(archive.id)
    mirrored(archive).persistedId shouldBe archive.folderId

    for (start <- List(archive.folderId, lisbon.persistedId); names <- List(Nil, Seq("New")))
      refusesExternal(folders.ensurePath(start, names))
    for (names <- List(Seq("Archive"), Seq("ARCHIVE", "2026")))
      refused[DuplicateException](folders.ensurePath(root, names)).message shouldBe Some(E.FOLDER_NAME_EXTERNAL)
    for (start <- List(root, trips.persistedId, other.folderId); names <- List(Nil, Seq("2026")))
      refused[IllegalOperationException](folders.ensurePath(start, names, archive.id)): Unit

    List(alfama, lisbon).foreach(intoTheTrash)
    mirrored(archive, "2026", "Lisbon").persistedId shouldBe lisbon.persistedId
    val restored = folders.getById(lisbon.persistedId)
    (restored.isRecycled, restored.externalFolderId) shouldBe (false, archive.id)
    folders.getById(alfama.persistedId).isRecycled shouldBe true

    val astray = folders.add(Folder(name = "Astray", parentId = archive.folderId))
    refused[DuplicateException](mirrored(archive, "Astray")): Unit
    intoTheTrash(astray)
    val taker = folders.getById(mirrored(archive, "Astray", "Deeper").parentId)
    taker.persistedId should not be astray.persistedId
    (taker.name, taker.externalFolderId) shouldBe ("Astray", archive.id)
    val aside = folders.getById(astray.persistedId)
    (aside.name, aside.isRecycled, aside.externalFolderId) shouldBe ("Astray", true, None)
  }

  test("Importing a file under an External folder's name fails with a clear reason and leaves that folder unchanged") {

    /**
     * Setup:
     *
     * The External folder "Archive", and an Import into the root folder of two files that have gone through the pipeline up to
     * their completion: "archive/2026/sea.jpg" and "Beach/sand.jpg".
     *
     * Assertions:
     *
     * The first file's completion fails as one whose folder cannot be created, with the reason that an External folder has the
     * name, which is what the Import history shows. It changes no row: the asset is unfinished and in no folder, and Archive has
     * no folder of its own.
     *
     * Edge cases:
     *
     * The second file is sorted into a new folder of the Library's own, as ever.
     */
    val archive = external(directory())
    val library = testApp.service.library
    val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = Some(testContext.repository.rootFolderId))
    def completed(folderPath: String*): Asset = {
      val file = testApp.service.imports.addFile(opened.persistedId, (folderPath :+ "photo.jpg").mkString("/"), sizeBytes = 10)
      library.completeImport(
        library.persistAndIndex(testContext.makeAsset(user = Some(admin), isTriaged = true)),
        Some(ImportOrigin(file.persistedId, folderPath)))
    }

    intercept[ImportDestinationException](completed("archive", "2026")).getMessage shouldBe
      E.DESTINATION_FOLDER_NAME.format(E.FOLDER_NAME_EXTERNAL)
    tree shouldBe Set(("Archive", false, false, true))
    testApp.service.asset.getIdsInFolders(Set(archive.folderId)) shouldBe empty

    val sand = completed("Beach")
    val beach = folders.getById(sand.folderId)
    (beach.name, beach.externalFolderId, sand.isTriaged) shouldBe ("Beach", None, false)
  }

  test("An incoming file under an External folder's name is rejected before it is read") {

    /**
     * Setup:
     *
     * The External folder "Archive" and the folder "Trips". Three uploads: into the root folder, into Trips and into Triage. A
     * staged file, and an import queue that takes no file.
     *
     * Assertions:
     *
     * In the upload into the root folder, a file under "Archive" is failed on arrival, by its path and size alone, with the
     * reason the completion would give. A staged one is failed the same way, deleted, and never offered to the queue. The
     * Import's files list both.
     *
     * Edge cases:
     *
     * The name is taken in another case and with spaces around it too, as the folder of the file would be found. Nothing is
     * failed on arrival for a file named "Archive" itself, a folder "Archive" further down the path, or a path under "Archive" in
     * the other two uploads, which no External folder is in the way of; nor once Archive's top folder is in the Trash.
     */
    val imports = testApp.service.imports
    val archive = external(directory())
    val trips = folders.add("Trips")
    val List(intoRoot, intoTrips) = List(testContext.repository.rootFolderId, trips.persistedId)
      .map(folderId => imports.openUpload(destFolderId = Some(folderId)).persistedId): @unchecked
    val toTriage = imports.openUpload().persistedId
    val closed = ImportPipelineService(testApp)
    closed.shutdown()
    val why = E.DESTINATION_FOLDER_NAME.format(E.FOLDER_NAME_EXTERNAL)
    def failed(importId: String, path: String): Option[Option[String]] =
      imports.failOnArrival(importId, path, sizeBytes = 10).map(_.reason)

    failed(intoRoot, "Archive/sea.jpg") shouldBe Some(Some(why))
    failed(intoRoot, " ARCHIVE /2026/sand.jpg") shouldBe Some(Some(why))
    val staged = testApp.service.staging.stage(new ByteArrayInputStream(Array[Byte](1, 2, 3)))
    val uploaded = imports.upload(intoRoot, "archive/shell.jpg", staged, closed)
    (uploaded.outcome, uploaded.reason) shouldBe (ImportOutcome.Failed, Some(why))
    Files.exists(staged) shouldBe false
    testContext.importFiles(intoRoot).map(file => (file.relPath, file.outcome, file.reason)).toSet shouldBe
      List(" ARCHIVE /2026/sand.jpg", "Archive/sea.jpg", "archive/shell.jpg").map((_, ImportOutcome.Failed, Some(why))).toSet

    failed(intoRoot, "Archive") shouldBe None
    failed(intoRoot, "Beach/Archive/sea.jpg") shouldBe None
    for (importId <- List(intoTrips, toTriage)) failed(importId, "Archive/sea.jpg") shouldBe None
    intoTheTrash(topOf(archive))
    failed(intoRoot, "Archive/sea.jpg") shouldBe None
  }

  test("Restore cannot put assets into an External folder") {

    /**
     * Setup:
     *
     * The folder "Archive" of the Library's own, with an asset, is deleted, and an External folder "Archive" is then added.
     * Another asset of the Library's own is given a folder of that one by its row alone, where no write puts it, and is put in
     * the Trash with the folder.
     *
     * Assertions:
     *
     * Restoring the asset in the External folder is refused, in the words of any write to one, and changes no row. Restoring the
     * first brings its folder back beside the External one, under the first free numbered name.
     */
    val library = testApp.service.library
    val deleted = folders.add("Archive")
    val own = asset(Some(deleted))
    library.deleteFolderById(deleted.persistedId)
    val archive = external(directory())
    val lisbon = mirrored(archive, "Lisbon")
    val astray = asset(Some(lisbon))
    testApp.txManager.withTransaction(testApp.DAO.asset.setRecycled(Set(astray.persistedId), Some(Util.utcNow)): Unit)
    intoTheTrash(lisbon)

    refusesExternal(library.restoreRecycledAssets(Set(astray.persistedId)))

    library.restoreRecycledAssets(Set(own.persistedId)).restored shouldBe Set(own.persistedId)
    val restored = folders.getById(deleted.persistedId)
    (restored.name, restored.isRecycled, restored.externalFolderId) shouldBe ("Archive (2)", false, None)
    topOf(archive).name shouldBe "Archive"
  }

  test("Destination lists omit External folders and their subfolders, while other lists include them") {

    /**
     * Setup:
     *
     * The External folder "Archive", with "2026" in it and "Lisbon" in that, which holds an asset. Of the Library's own, the
     * folder "Trips" with an empty folder "Lisbon" in it, and the Triaged folder "Drafts".
     *
     * Assertions:
     *
     * The tree a move's folder is chosen from has only the root folder, Trips and its Lisbon, and Drafts where triaged assets are
     * in scope. The options of a field that picks a destination, typed or not, are the same without Drafts. The explorer's tree
     * has Archive's folders too, and the options of a field to search in offer them, as they hold an asset.
     *
     * Edge cases:
     *
     * The root of the tree a folder is chosen from says it has the one child it lists.
     */
    val List(top, year, lisbon) = archiveOfThree(): @unchecked
    asset(Some(lisbon)): Unit
    val trips = folders.add("Trips")
    val ownLisbon = folders.add("Lisbon", trips.id)
    val drafts = folders.add("Drafts", fromTriage = true)

    def listed(folder: Folder): List[Folder] = folder.children.flatMap(child => child :: listed(child))
    val own = List(trips, ownLisbon)

    val destinations = folders.getDestinationTree(showTriaged = false)
    listed(destinations) shouldBe own
    destinations.numOfChildren shouldBe 1
    listed(folders.getDestinationTree(showTriaged = true)) shouldBe drafts :: own
    listed(folders.getTree()) shouldBe List(top, year, lisbon) ::: own

    val search = testApp.service.search
    search.destinationOptions("").map(_.id) shouldBe own.map(_.persistedId)
    search.destinationOptions("lisbon").map(_.id) shouldBe List(ownLisbon.persistedId)
    search.destinationOptions("archive") shouldBe empty
    search.folderOptions("", CountedAssets.Sorted).map(_.id) shouldBe List(top, year, lisbon).map(_.persistedId)
  }

  test("Deleting a Library removes its External folders and subfolders and preserves those of other Libraries") {

    /**
     * Setup:
     *
     * Two Libraries, each with an External folder on the same directory, which shows its one image as an asset of each, a folder
     * of its own and a Watch folder into it.
     *
     * Assertions:
     *
     * Deleting the second Library's row deletes its External folder, the asset and what is remembered of its file, its Import,
     * its Watch folder and every folder of it, though the External folder and its top folder refer to each other. Every row of
     * the first Library is as it was.
     */
    val first = testContext.repository
    val second = addLibrary()
    val dir = directory()
    image(dir, "2026/beach.png")
    for (library <- List(first, second)) {
      switchContextRepo(library)
      testContext.importExternal(external(dir), "2026/beach.png").map(_.isLeft) shouldBe List(true)
      val own = folders.add("Scans")
      watchFolders.add(WatchFolderSpec("Scanner", directory().toString, own.id))
    }
    switchContextRepo(first)
    val before = testContext.rowsOf(first)

    testApp.txManager.withTransaction(update("DELETE FROM repository WHERE id = ?", second.persistedId))

    testContext.rowsOf(second).values.flatten shouldBe empty
    testContext.rowsOf(first) shouldBe before
  }
}
