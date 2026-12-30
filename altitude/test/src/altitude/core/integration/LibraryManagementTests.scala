package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.ForbiddenException
import altitude.core.LibraryBusyException
import altitude.core.NotFoundException
import altitude.core.StorageException
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.AuditEventType
import altitude.core.models.CustomFieldType
import altitude.core.models.Feature
import altitude.core.models.Person
import altitude.core.models.Repository
import altitude.core.models.WatchFolderSpec
import altitude.core.service.LibraryRemovalService
import altitude.core.service.RepositoryService
import altitude.core.util.Util

/** An Admin's rename and delete of a Library, with all that the server keeps of it */
@DoNotDiscover class LibraryManagementTests(override val testApp: Altitude) extends ExternalDirectories with Stacks {

  private def libraries = testApp.service.repository

  /** Renames the context's Library as the test's Admin */
  private def rename(name: String): Unit = libraries.rename(name, admin.persistedId)

  /** The types and details of the audit events that name the Library, in no order */
  private def auditOf(library: Repository): List[(AuditEventType, ujson.Obj)] =
    testApp.txManager.asReadOnly {
      query("SELECT id FROM audit_event")
        .map(row => testApp.DAO.auditEvent.getById(row("id").toString.trim))
        .filter(_.detail.value.get("library").contains(ujson.Str(library.persistedId)))
        .map(event => event.event -> event.detail)
    }

  test("A renamed Library is read under its new name, and its old name is free") {

    /**
     * Setup:
     *
     * A Library that has been read before, renamed to a name with spaces around it, then to the same name in capitals. Another
     * Library is then renamed to the first one's old name.
     *
     * Assertions:
     *
     * Each rename shows at the next read by ID and in the list, with the name normalized. An audit event records each with the
     * old and the new name. The other Library takes the old name.
     */
    val library = testContext.repository
    libraries.getById(library.persistedId).name shouldBe library.name
    val name = s"Renamed ${Util.randomStr()}"

    for ((typed, expected) <- List(s"  $name " -> name, name.toUpperCase -> name.toUpperCase)) {
      rename(typed)
      libraries.getById(library.persistedId).name shouldBe expected
      libraries.getAll.find(_.persistedId == library.persistedId).map(_.name) shouldBe Some(expected)
    }
    auditOf(library).filter(_._1 == AuditEventType.LibraryRenamed).map(_._2) should contain theSameElementsAs List(
      ujson.Obj("library" -> library.persistedId, "from" -> library.name, "to" -> name),
      ujson.Obj("library" -> library.persistedId, "from" -> name, "to" -> name.toUpperCase)
    )

    val other = testContext.persistRepository()
    switchContextRepo(other)
    rename(library.name)
    libraries.getById(other.persistedId).name shouldBe library.name
  }

  test("A rename to an invalid or taken name, or by an account that is no Admin, changes nothing") {

    /**
     * Setup:
     *
     * Two Libraries. The first is renamed to an empty name, to the second's name in other capitals, and by a User who holds every
     * Permission in it.
     *
     * Assertions:
     *
     * The first is refused at the name field, the second as a duplicate, the third as forbidden. The Library keeps its name, and
     * neither an audit event nor the Library history records a rename.
     */
    val library = testContext.repository
    val user = testContext.persistUser()
    testContext.grant(user, library)
    val other = testContext.persistRepository()
    switchContextRepo(library)

    intercept[ValidationException](rename(" ")).errors.keySet shouldBe Set(FieldConst.Repository.NAME)
    intercept[DuplicateException](rename(other.name.toUpperCase))
    intercept[ForbiddenException](libraries.rename("By a User", user.persistedId))

    libraries.getById(library.persistedId).name shouldBe library.name
    auditOf(library).map(_._1) should not contain AuditEventType.LibraryRenamed
    testContext.historyEntries shouldBe empty
  }

  test("Of two renames of a Library at once, the second is recorded from the name that the first gave it") {

    /**
     * Setup:
     *
     * A rename whose transaction stays open while another thread renames the same Library, and commits once the second waits.
     *
     * Assertions:
     *
     * Both succeed, and the Library has the second name. The Library history goes from the original name to the first and from
     * the first to the second.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val library = testContext.repository
    val List(first, second) = List.fill(2)(s"Renamed ${Util.randomStr()}"): @unchecked
    val (holding, release) = (new CountDownLatch(1), new CountDownLatch(1))
    @volatile var backend: AnyRef = null
    val (holder, firstFailure) = onAnotherThread(testApp.txManager.withTransaction {
      rename(first)
      backend = backendPid()
      holding.countDown()
      holdUntil(release)
    })
    holding.await(10, TimeUnit.SECONDS) shouldBe true
    val (waiting, secondFailure) = onAnotherThread(rename(second))
    try eventually(backendsWaitingOn(backend) shouldBe 1)
    finally release.countDown()
    List(holder, waiting).foreach(joined)

    List(firstFailure, secondFailure).map(_.get) shouldBe List(None, None)
    libraries.getById(library.persistedId).name shouldBe second
    testContext.historyEntries.map(_.detail.names) should contain theSameElementsAs
      List(List(library.name, first), List(first, second))
  }

  /** Deletes the context's Library as the test's Admin */
  private def delete(library: Repository): Unit = libraries.delete(library.name, admin.persistedId)

  /** An asset of the test's Admin with no file, in the one Library there is */
  private def inserted(): Asset = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))

  private def isStored(library: Repository): Boolean =
    testApp.txManager.asReadOnly(query("SELECT id FROM repository WHERE id = ?", library.persistedId)).nonEmpty

  private def filesOf(library: Repository): Path =
    Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES, library.persistedId)

  private def regularFilesOf(library: Repository): List[Path] =
    Using.resource(Files.walk(filesOf(library)))(_.iterator.asScala.filter(Files.isRegularFile(_)).toList)

  test("Deleting a Library removes its rows and files, and nothing of another Library or of an External folder's directory") {

    /**
     * Setup:
     *
     * A Library with a stored photo in an album and a folder, a Face, a Custom field value, a Stack whose primary has the highest
     * ID, one whose primary has the lowest, an asset in the Trash, an External folder with two photos, a Watch folder, and an
     * override of a Setting. A User has a grant in it. Another Library has a stored photo.
     *
     * Assertions:
     *
     * As soon as the delete returns, the Library is in no list, its name and the Watch folder's path can be used again, and a
     * store of a file in it is refused. Then its row, all rows that name it and its directory are gone. An audit event names it.
     * The other Library's rows and files, and the directories of the External folder and the Watch folder, are as they were.
     */
    val library = testContext.repository
    val (dir, watched) = (directory(), directory())
    withImages(dir, numbered(1 to 2))
    image(watched, "waiting.png")
    val photo = testContext.persistAsset(user = Some(admin), folder = Some(testApp.service.folder.add("Trips")))
    val album = testApp.service.album.add("Best")
    testApp.service.album.addAssets(album.persistedId, Set(photo.persistedId))
    val face =
      testContext.addTestFace(testApp.service.person.addPerson(Person()), photo, TestContext.unitVector(1), withFiles = true)
    testContext.hasFaceImage(face.persistedId) shouldBe true
    val field = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "Calm")
    testApp.service.customFieldValue.add(Set(photo.persistedId), field, Seq("Calm"))
    for (primaryFirst <- List(true, false)) {
      val frames = List.fill(3)(inserted()).sortBy(_.persistedId)
      stacked((if (primaryFirst) frames else frames.reverse)*)
    }
    testApp.service.library.recycleAssets(Set(inserted().persistedId))
    testApp.service.watchFolder.add(WatchFolderSpec("Phone", watched.toString, None, deletesImported = false))
    testApp.settings.saveOverrides(Map(Feature.People.setting -> Some("false")))
    val user = testContext.persistUser()
    testContext.grant(user, library)

    val other = testContext.persistRepository()
    switchContextRepo(other)
    testContext.persistAsset(repository = Some(other), user = Some(admin))
    val before = (testContext.rowsOf(other), contentsOf(filesOf(other)), aged(dir), aged(watched))

    switchContextRepo(library)
    regularFilesOf(library) should not be empty
    delete(library)

    libraries.getAll.map(_.persistedId) should not contain library.persistedId
    libraries.getAccessibleTo(user) shouldBe empty
    intercept[NotFoundException](libraries.getById(library.persistedId))
    intercept[StorageException](testApp.service.fileStore)
    testApp.settings.overrides shouldBe empty

    eventually(isStored(library) shouldBe false)
    testContext.rowsOf(library).filter(_._2.nonEmpty) shouldBe empty
    testContext.grantOf(user, library.persistedId) shouldBe None
    eventually(Files.exists(filesOf(library)) shouldBe false)
    auditOf(library).filter(_._1 == AuditEventType.LibraryDeleted).map(_._2) shouldBe
      List(ujson.Obj("library" -> library.persistedId, "name" -> library.name))

    switchContextRepo(other)
    (testContext.rowsOf(other), contentsOf(filesOf(other)), contentsOf(dir), contentsOf(watched)) shouldBe before
  }

  test("A delete with another name than the Library's, or by an account that is no Admin, deletes nothing") {

    /**
     * Setup:
     *
     * A Library with an asset. An Admin types nothing, a part of its name, and its name in other capitals. A User with every
     * Permission in it types its name.
     *
     * Assertions:
     *
     * The Admin is refused at the name field, the User as forbidden. The Library is listed with all its rows.
     */
    val library = testContext.repository
    inserted()
    val user = testContext.persistUser()
    testContext.grant(user, library)
    val before = testContext.rowsOf(library)

    for (typed <- List("", library.name.take(4), library.name.toUpperCase)) withClue(s"[$typed]: ") {
      intercept[ValidationException](libraries.delete(typed, admin.persistedId)).errors.keySet shouldBe
        Set(FieldConst.Repository.NAME)
    }
    intercept[ForbiddenException](libraries.delete(library.name, user.persistedId))

    libraries.getAll.map(_.persistedId) should contain(library.persistedId)
    testContext.rowsOf(library) shouldBe before
  }

  test("While a backup copies files, a deleted Library is hidden at once and its files stay until the backup ends") {

    /**
     * Setup:
     *
     * A Library with a stored photo and a Watch folder, deleted while the purge queue is held, as a backup holds it.
     *
     * Assertions:
     *
     * Its name and the Watch folder's path can be used in another Library while it is held, and its files are still there. They
     * are gone once it is no longer held.
     */
    val library = testContext.repository
    testContext.persistAsset(user = Some(admin))
    val watched = directory()
    def watchIt(): Unit =
      testApp.service.watchFolder.add(WatchFolderSpec("Phone", watched.toString, None, deletesImported = false)): Unit
    watchIt()
    val before = regularFilesOf(library)

    testApp.service.purgePipeline.holding {
      delete(library)

      switchContextRepo(testContext.persistRepository())
      rename(library.name)
      watchIt()
      // Nothing signals that a removal does not begin; one that is not held is over well within this
      Thread.sleep(500)
      isStored(library) shouldBe true
      regularFilesOf(library) shouldBe before
    }

    eventually(Files.exists(filesOf(library)) shouldBe false)
    isStored(library) shouldBe false
  }

  test("A removal that fails keeps the Library hidden, and a later start finishes it") {

    /**
     * Setup:
     *
     * A deleted Library with an asset whose row cannot be deleted. Then the row can be, and a new instance's service resumes, as
     * at a start.
     *
     * Assertions:
     *
     * The failure is logged as an error. The Library is still stored, and in no list. After the resume it is gone.
     */
    val library = testContext.repository
    val asset = testContext.persistAsset(user = Some(admin))
    val allowed = refuse("DELETE", "asset", asset.persistedId)
    try {
      LoggedLine.capturing {
        lines =>
          delete(library)
          eventually(
            lines().exists(line => line.level == Level.ERROR && line.message.contains(library.persistedId)) shouldBe true)
      }
      isStored(library) shouldBe true
      libraries.getAll.map(_.persistedId) should not contain library.persistedId
    } finally allowed()

    val restarted = new LibraryRemovalService(
      testApp.txManager,
      testApp.DAO.repository,
      testApp.DAO.asset,
      testApp.DAO.watchFolder,
      testApp.service.fileStores,
      testApp.service.purgePipeline,
      testApp.actorSystem
    )
    try {
      restarted.resume()
      eventually(isStored(library) shouldBe false)
    } finally restarted.shutdown()
  }

  test("A Library is removed even if the paths of its Watch folders could not be freed first") {

    /**
     * Setup:
     *
     * A Library with a Watch folder whose row refuses every update. The Library is deleted.
     *
     * Assertions:
     *
     * The Library's row goes, and the Watch folder's with it.
     */
    val library = testContext.repository
    val watched = testApp.service.watchFolder.add(WatchFolderSpec("Phone", directory().toString))
    val allowed = refuse("UPDATE", "import_watch_folder", watched.persistedId)
    try {
      delete(library)
      eventually(isStored(library) shouldBe false)
    } finally allowed()
  }

  test("A rename or a delete that waits too long for another write is refused, and changes nothing") {

    /**
     * Setup:
     *
     * A Library with a stored photo. Another thread's transaction has stored an asset in it, and stays open while an Admin
     * renames the Library and deletes it, each with half a second to wait.
     *
     * Assertions:
     *
     * Both are refused as busy. The Library keeps its name, is listed, and its files can still be read. No audit event records a
     * rename or a delete. Once the other transaction has ended, the delete succeeds.
     */
    val library = testContext.repository
    val photo = testContext.persistAsset(user = Some(admin))
    val impatient = new RepositoryService(testApp, Duration.ofMillis(500))
    val (holding, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val (holder, failure) = onAnotherThread(testApp.txManager.withTransaction {
      inserted()
      holding.countDown()
      holdUntil(release)
    })
    holding.await(10, TimeUnit.SECONDS) shouldBe true
    try {
      intercept[LibraryBusyException](impatient.rename("Too late", admin.persistedId))
      intercept[LibraryBusyException](impatient.delete(library.name, admin.persistedId))
    } finally release.countDown()
    joined(holder)
    failure.get shouldBe None

    libraries.getById(library.persistedId).name shouldBe library.name
    libraries.getAll.map(_.persistedId) should contain(library.persistedId)
    testApp.service.fileStore.namesOf(photo.persistedId, Const.DataStore.FILES) should not be empty
    auditOf(library).map(_._1) should contain noneOf (AuditEventType.LibraryRenamed, AuditEventType.LibraryDeleted)

    testContext.persistRepository()
    switchContextRepo(library)
    impatient.delete(library.name, admin.persistedId)
    eventually(isStored(library) shouldBe false)
  }
}
