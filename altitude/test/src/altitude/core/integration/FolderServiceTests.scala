package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.StatementCall
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.concurrent.Signaler
import org.scalatest.concurrent.TimeLimits.failAfter
import org.scalatest.matchers.must.Matchers.contain
import org.scalatest.matchers.should.Matchers.{ include, should, shouldBe, shouldEqual, shouldNot }
import org.scalatest.tagobjects.Slow
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.language.reflectiveCalls

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.FolderNamesRefusedException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.QueryTimeoutException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.search.SearchQueries
import altitude.core.models.Asset
import altitude.core.models.CountedAssets
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.Folder
import altitude.core.models.ImportSource
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.WatchFolderSpec
import altitude.core.util.NameKey
import altitude.core.util.SearchQuery

@DoNotDiscover class FolderServiceTests(override val testApp: Altitude) extends IntegrationTestCore with SearchPlans {

  /** The standard folder tree, drawn below */
  def folderHierarchyFixture: Object {
    val folder1: Folder
    val folder1_1: Folder
    val folder1_1_1: Folder
    val folder1_1_1_1: Folder
    val folder1_1_1_2: Folder
    val folder1_2: Folder
    val folder2: Folder
    val folder2_1: Folder
  } = new {
    /*
    folder1
      folder1_1
        folder1_1_1
          folder1_1_1_1
          folder1_1_1_2
      folder1_2
    folder2
      folder2_1
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    val folder2: Folder = testApp.service.folder.add("folder2")
    val folder2_1: Folder = testApp.service.folder.add("folder2_1", parentId = folder2.id)

    val folder1_1: Folder = testApp.service.folder.add(name = "folder1_1", parentId = folder1.id)

    val folder1_1_1: Folder = testApp.service.folder.add(name = "folder1_1_1", parentId = folder1_1.id)

    val folder1_1_1_1: Folder = testApp.service.folder.add(name = "folder1_1_1_1", parentId = folder1_1_1.id)

    val folder1_1_1_2: Folder = testApp.service.folder.add(name = "folder1_1_1_2", parentId = folder1_1_1.id)

    val folder1_2: Folder = testApp.service.folder.add(name = "folder1_2", parentId = folder1.id)
  }

  /** The names of the context repository's Triaged folders, live or recycled */
  private def triaged: Set[String] = testApp.service.folder.getAll.filter(_.isTriaged).map(_.name).toSet

  /** The names of the context repository's folders in the Trash */
  private def recycled: Set[String] = testApp.service.folder.getAll.filter(_.isRecycled).map(_.name).toSet

  test("Invalid folder names should fail") {

    /**
     * Setup:
     *
     * Folder names that are empty or only whitespace, line breaks and tabs included.
     *
     * Assertions:
     *
     * Each is rejected as invalid.
     */
    intercept[ValidationException] {
      testApp.service.folder.add("")
    }
    intercept[ValidationException] {
      testApp.service.folder.add(" ")
    }
    intercept[ValidationException] {
      testApp.service.folder.add(" \r\n ")
    }
    intercept[ValidationException] {
      testApp.service.folder.add("\t \t   ")
    }
  }

  test("New folders should be free of user-entered space characters") {

    /**
     * Setup:
     *
     * Two folders whose names are padded with spaces, one with a trailing newline.
     *
     * Assertions:
     *
     * Both are stored trimmed, the inner space kept.
     */
    val folder1: Folder = testApp.service.folder.add(" folder  ")
    folder1.name shouldEqual "folder"

    val folder2: Folder = testApp.service.folder.add(" Folder one \n")
    folder2.name shouldEqual "Folder one"
  }

  test("A folder is stored with its triaged flag, off unless the folder carries it") {

    /**
     * Setup:
     *
     * A folder added by name, and under it a folder added as a model that carries the triaged flag.
     *
     * Assertions:
     *
     * The first is read back not triaged and the second triaged, each by its ID and in the list of every folder, so the two reads
     * of a folder row agree.
     *
     * Edge cases:
     *
     * The repository's root folder is not triaged.
     */
    val folders = testApp.service.folder
    val plain: Folder = folders.add("Plain")
    val triaged: Folder = folders.add(Folder(name = "Triaged", parentId = plain.persistedId, isTriaged = true))

    val listed = folders.getAll.map(folder => folder.persistedId -> folder.isTriaged).toMap

    plain.isTriaged shouldBe false
    folders.getById(plain.persistedId).isTriaged shouldBe false
    listed(plain.persistedId) shouldBe false
    listed(testContext.repository.rootFolderId) shouldBe false

    triaged.isTriaged shouldBe true
    folders.getById(triaged.persistedId).isTriaged shouldBe true
    listed(triaged.persistedId) shouldBe true
  }

  test("A folder added in Triage is a Triaged folder, and one added in Browse is not") {

    /**
     * Setup:
     *
     * Trips added in Triage with Beach added in Triage under it, Work added in Browse with Drafts added in Triage under it, and
     * Archive added with no word of where it is added from.
     *
     * Assertions:
     *
     * Trips, Beach and Drafts are answered and stored triaged; Work and Archive are not, so an add that says nothing is Browse's.
     *
     * Edge cases:
     *
     * A Triaged folder under a folder of Browse leaves that folder as it is: Work stays out of Triage's alone.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val beach = folders.add("Beach", trips.id, fromTriage = true)
    val work = folders.add("Work", fromTriage = false)
    val drafts = folders.add("Drafts", work.id, fromTriage = true)
    val archive = folders.add("Archive")

    for (folder <- List(trips, beach, drafts)) withClue(s"${folder.name}: ") {
      folder.isTriaged shouldBe true
      folders.getById(folder.persistedId).isTriaged shouldBe true
    }

    for (folder <- List(work, archive)) withClue(s"${folder.name}: ") {
      folder.isTriaged shouldBe false
      folders.getById(folder.persistedId).isTriaged shouldBe false
    }
  }

  test("A folder added in Browse under the name of a Triaged folder is that folder, in Browse with the folders above it") {

    /**
     * Setup:
     *
     * Trips, 2024 under it and Beach under 2024, all added in Triage, with a second Triaged folder, Notes, under Trips. BEACH is
     * then added in Browse under 2024.
     *
     * Assertions:
     *
     * The add answers Beach itself as adopted, under its own name and no longer triaged, and adds no folder. 2024 and Trips are
     * no longer triaged either, so nothing of Browse is under a Triaged folder.
     *
     * Edge cases:
     *
     * Notes, which is not above Beach, stays triaged. Adding the name in Browse once more is a plain duplicate, with no word of
     * Triage.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val beach = folders.add("Beach", year.id, fromTriage = true)
    val notes = folders.add("Notes", trips.id, fromTriage = true)
    val before = folders.getAll.size

    val added = folders.addOrAdopt("BEACH", year.id)

    added.adopted shouldBe true
    added.row.persistedId shouldBe beach.persistedId
    added.row.name shouldBe "Beach"
    added.row.isTriaged shouldBe false
    folders.getAll.size shouldBe before
    for (folder <- List(beach, year, trips)) withClue(s"${folder.name}: ") {
      folders.getById(folder.persistedId).isTriaged shouldBe false
    }
    folders.getById(notes.persistedId).isTriaged shouldBe true

    intercept[DuplicateException](folders.addOrAdopt("Beach", year.id)).message shouldBe None
  }

  test("A name a live folder holds is a duplicate in Triage, and in Browse unless the holder is a Triaged folder") {

    /**
     * Setup:
     *
     * Work, added in Browse, and Drafts, added in Triage, at the top level.
     *
     * Assertions:
     *
     * Adding either name in Triage, which lists both, is a duplicate, and so is adding Work's in Browse; the refusal for Drafts'
     * name says a Triaged folder holds it, and the one for Work's says nothing of Triage. An add that is not adopted says so: a
     * new folder in Browse is answered as not adopted.
     *
     * Edge cases:
     *
     * The names differ from the holders' by case. Drafts is still triaged after its name was refused in Triage, and no folder was
     * added.
     */
    val folders = testApp.service.folder
    folders.add("Work")
    val drafts = folders.add("Drafts", fromTriage = true)

    intercept[DuplicateException](folders.add("WORK", fromTriage = true)).message shouldBe None
    intercept[DuplicateException](folders.add("WORK")).message shouldBe None
    intercept[DuplicateException](folders.add("DRAFTS", fromTriage = true)).message shouldBe
      Some(Const.Msg.Err.FOLDER_NAME_TRIAGED)

    folders.getById(drafts.persistedId).isTriaged shouldBe true
    folders.addOrAdopt("New").adopted shouldBe false
    folders.getTree(showTriaged = true).children.map(_.name) shouldBe List("Drafts", "New", "Work")
  }

  test("A deleted folder added again by name keeps its triaged flag in Triage and enters Browse when added in Browse") {

    /**
     * Setup:
     *
     * Trips, added in Triage, holding Beach and Hills, both added in Triage and then deleted, and Work, added in Browse and then
     * deleted. Beach is added again in Triage, Hills in Browse and Work in Triage.
     *
     * Assertions:
     *
     * Each add answers the deleted folder restored, none as adopted, since none was listed anywhere but the Trash. Beach is still
     * a Triaged folder, and Trips with it. Hills is no longer triaged, and neither is Trips above it from then on.
     *
     * Edge cases:
     *
     * Work, a folder of Browse before its delete, is not triaged for being restored from Triage: the flag is only ever set on a
     * new folder.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val beach = folders.add("Beach", trips.id, fromTriage = true)
    val hills = folders.add("Hills", trips.id, fromTriage = true)
    val work = folders.add("Work")
    for (folder <- List(beach, hills, work)) testApp.service.library.deleteFolderById(folder.persistedId)

    val beachAgain = folders.addOrAdopt("Beach", trips.id, fromTriage = true)

    beachAgain.adopted shouldBe false
    beachAgain.row.persistedId shouldBe beach.persistedId
    beachAgain.row.isTriaged shouldBe true
    folders.getById(beach.persistedId).isRecycled shouldBe false
    folders.getById(beach.persistedId).isTriaged shouldBe true
    folders.getById(trips.persistedId).isTriaged shouldBe true

    val hillsAgain = folders.addOrAdopt("Hills", trips.id)

    hillsAgain.adopted shouldBe false
    hillsAgain.row.persistedId shouldBe hills.persistedId
    hillsAgain.row.isTriaged shouldBe false
    folders.getById(hills.persistedId).isRecycled shouldBe false
    folders.getById(hills.persistedId).isTriaged shouldBe false
    folders.getById(trips.persistedId).isTriaged shouldBe false
    folders.getById(beach.persistedId).isTriaged shouldBe true

    val workAgain = folders.addOrAdopt("Work", fromTriage = true)

    workAgain.adopted shouldBe false
    workAgain.row.persistedId shouldBe work.persistedId
    workAgain.row.isTriaged shouldBe false
    folders.getById(work.persistedId).isTriaged shouldBe false
  }

  /** Why each refused name of an add of several is, by its place among them; a name a folder of Browse holds is "taken" */
  private def refusalsOf(add: => Any): Map[Int, String] =
    intercept[FolderNamesRefusedException](add).refusals.map {
      case (place, invalid: ValidationException) => place -> invalid.message
      case (place, duplicate: DuplicateException) => place -> duplicate.message.getOrElse("taken")
    }

  test("Several names added at once are as many folders of one parent, each a Triaged folder when they are added in Triage") {

    /**
     * Setup:
     *
     * Trips, a folder of Browse, and Drafts, a Triaged folder. The same five names, one with spaces around it, are added at once
     * under Trips in Browse, at the top level with no parent named, and under Drafts in Triage.
     *
     * Assertions:
     *
     * Each add answers five folders in the order of the names, none adopted, their names trimmed, and they are the folders its
     * parent has more than before. Those added in Browse are not triaged and those added in Triage are, as Drafts still is.
     *
     * Edge cases:
     *
     * No name at all adds nothing and is not refused, and leaves the Triaged folder it is added under as it is.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val drafts = folders.add("Drafts", fromTriage = true)
    val names = List("Rome", " Athens ", "Oslo", "Bern", "Cork")

    for ((parent, fromTriage) <- List(Some(trips) -> false, None -> false, Some(drafts) -> true))
      withClue(s"${parent.map(_.name)}: ") {
        val parentId = parent.map(_.persistedId).getOrElse(rootFolderId)
        val before = childrenOf(parentId).map(_.name)

        val added = folders.addAll(names, parent.map(_.persistedId), fromTriage)

        added.map(_.row.name) shouldBe names.map(_.trim)
        added.map(_.adopted).toSet shouldBe Set(false)
        for (folder <- added.map(_.row)) {
          folder.isTriaged shouldBe fromTriage
          val stored = folders.getById(folder.persistedId)
          (stored.name, stored.parentId, stored.isTriaged) shouldBe (folder.name, parentId, fromTriage)
        }
        childrenOf(parentId).map(_.name) shouldBe (before ++ names.map(_.trim)).sorted
      }

    folders.addAll(Nil, drafts.id) shouldBe Nil
    folders.getById(drafts.persistedId).isTriaged shouldBe true
  }

  test("Of several names added at once one that is refused adds none, and each refused one says why at its place") {

    /**
     * Setup:
     *
     * Trips holding Rome, a folder of Browse, and Drafts, a Triaged folder. Names are added under Trips at once, and checked as
     * an add of them would be.
     *
     * Assertions:
     *
     * With one name a live folder holds among five, with one that is given twice and with several that are refused, the add is
     * refused as a whole with the place of each refused name and its own reason, and nothing of the Library changes. The check
     * refuses the same names with the same reasons, and one of names that can be added refuses and adds nothing.
     *
     * Edge cases:
     *
     * Of two names alike the first is not refused for it, also when they differ by case, by spaces around them or by an accent
     * that is a character of its own, and the second is refused as given twice even where a folder holds the name. An empty name
     * is refused. In Triage a Triaged folder's name is refused, in words that say so.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    folders.add("Rome", trips.id)
    folders.add("Drafts", trips.id, fromTriage = true)
    val max = Api.Constraints.MAX_FOLDER_NAME_LENGTH
    val repeated = Const.Msg.Err.FOLDER_NAME_REPEATED
    val refused = List(
      (List("Athens", "Oslo", "ROME", "Bern", "Cork"), false, Map(2 -> "taken")),
      (List("Athens", "Oslo", "Bern", " OSLO ", "Cork"), false, Map(3 -> repeated)),
      (List("Sa\u0303o Paulo", "S\u00E3o Paulo"), false, Map(1 -> repeated)),
      (
        List("Rome", "rome", "a\u0007b", "x" * (max + 1), "Oslo"),
        false,
        Map(0 -> "taken", 1 -> repeated, 2 -> Const.Msg.Err.CONTROL_CHARACTERS, 3 -> Const.Msg.Err.VALUE_TOO_LONG.format(max))
      ),
      (List("", "Oslo"), false, Map(0 -> "Folder name cannot be empty")),
      (List("Oslo", "DRAFTS", "Rome"), true, Map(1 -> Const.Msg.Err.FOLDER_NAME_TRIAGED, 2 -> "taken"))
    )
    val before = testContext.rowsOf(testContext.repository)

    for ((names, fromTriage, reasons) <- refused) withClue(s"$names: ") {
      refusalsOf(folders.addAll(names, trips.id, fromTriage)) shouldBe reasons
      refusalsOf(folders.requireAddable(names, trips.id, fromTriage)) shouldBe reasons
      testContext.rowsOf(testContext.repository) shouldBe before
    }

    folders.requireAddable(List("Oslo", "Drafts"), trips.id)
    testContext.rowsOf(testContext.repository) shouldBe before
  }

  test("Names added at once restore the deleted folders and, in Browse, adopt the Triaged folders that hold them") {

    /**
     * Setup:
     *
     * Trips and 2024 under it, both added in Triage. 2024 holds Beach, a Triaged folder, and Hills, a Triaged folder that was
     * then deleted. Oslo, HILLS, BEACH and Bern are added under 2024 at once in Browse. Then Drafts, a Triaged folder holding
     * Notes, a Triaged folder that was deleted, under which Notes and Scans are added at once in Triage.
     *
     * Assertions:
     *
     * The first add answers the four in the order of the names: Oslo and Bern new, Hills restored under the name as given, and
     * Beach under its own name, the only one adopted. All four are live and in Browse, and so are 2024 and Trips above them.
     *
     * Edge cases:
     *
     * The second add restores Notes as the Triaged folder it was, and Drafts stays one.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val beach = folders.add("Beach", year.id, fromTriage = true)
    val hills = folders.add("Hills", year.id, fromTriage = true)
    testApp.service.library.deleteFolderById(hills.persistedId)

    val added = folders.addAll(List("Oslo", "HILLS", "BEACH", "Bern"), year.id)

    added.map(_.row.name) shouldBe List("Oslo", "HILLS", "Beach", "Bern")
    added.map(_.adopted) shouldBe List(false, false, true, false)
    added.map(_.row.persistedId).slice(1, 3) shouldBe List(hills, beach).map(_.persistedId)
    added.map(_.row.isTriaged).toSet shouldBe Set(false)
    for (folder <- added.map(_.row) ++ List(year, trips)) withClue(s"${folder.name}: ") {
      val stored = folders.getById(folder.persistedId)
      (stored.isTriaged, stored.isRecycled) shouldBe (false, false)
    }
    childrenOf(year.persistedId).map(_.name) shouldBe List("Beach", "Bern", "HILLS", "Oslo")

    val drafts = folders.add("Drafts", fromTriage = true)
    val notes = folders.add("Notes", drafts.id, fromTriage = true)
    testApp.service.library.deleteFolderById(notes.persistedId)

    val inTriage = folders.addAll(List("Notes", "Scans"), drafts.id, fromTriage = true)

    inTriage.head.row.persistedId shouldBe notes.persistedId
    inTriage.map(_.adopted) shouldBe List(false, false)
    for (folder <- drafts :: inTriage.map(_.row)) withClue(s"${folder.name}: ") {
      val stored = folders.getById(folder.persistedId)
      (stored.isTriaged, stored.isRecycled) shouldBe (true, false)
    }
  }

  test("A deleted folder and a Triaged folder named beside a refused name are neither restored nor adopted") {

    /**
     * Setup:
     *
     * Drafts, a Triaged folder, holding Beach, a Triaged folder, and Hills, a Triaged folder that was then deleted. The names of
     * Hills and Beach are added under Drafts at once in Browse, with Oslo and one that holds a control character after them.
     *
     * Assertions:
     *
     * The add is refused for that name alone, the last one, and every row of the Library is as it was: Hills is still in the
     * Trash and Beach and Drafts are still Triaged folders.
     */
    val folders = testApp.service.folder
    val drafts = folders.add("Drafts", fromTriage = true)
    folders.add("Beach", drafts.id, fromTriage = true)
    val hills = folders.add("Hills", drafts.id, fromTriage = true)
    testApp.service.library.deleteFolderById(hills.persistedId)
    val before = testContext.rowsOf(testContext.repository)

    val refusals = refusalsOf(folders.addAll(List("Hills", "Beach", "Oslo", "a\u0007b"), drafts.id))

    refusals shouldBe Map(3 -> Const.Msg.Err.CONTROL_CHARACTERS)
    testContext.rowsOf(testContext.repository) shouldBe before
    recycled shouldBe Set("Hills")
    triaged shouldBe Set("Drafts", "Beach", "Hills")
  }

  test("Several names are added neither under a folder in the Trash nor under one that does not exist") {

    /**
     * Setup:
     *
     * Trips, deleted, and the ID of no folder. Two names are added at once under each, and checked as an add of them would be.
     *
     * Assertions:
     *
     * Under Trips both are illegal operations that say the parent is in the Trash, and the unknown folder is not found. Nothing
     * of the Library changes.
     *
     * Edge cases:
     *
     * One of the names would be refused too: the parent is refused first, and no name is.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    testApp.service.library.deleteFolderById(trips.persistedId)
    val names = List("Oslo", "a\u0007b")
    val before = testContext.rowsOf(testContext.repository)
    val ways =
      List[(String, Option[String] => Any)]("add" -> (folders.addAll(names, _)), "check" -> (folders.requireAddable(names, _)))

    for ((way, adding) <- ways) withClue(s"$way: ") {
      intercept[IllegalOperationException](adding(trips.id)).msg shouldBe Const.Msg.Err.PARENT_FOLDER_IN_TRASH
      intercept[NotFoundException](adding(Some(java.util.UUID.randomUUID.toString)))
      testContext.rowsOf(testContext.repository) shouldBe before
    }
  }

  test("Of two adds at once of several names that share one, the second is refused as a whole") {

    /**
     * Setup:
     *
     * An empty folder Trips. An add of Rome and Oslo under it is held open until one of Bern and OSLO waits on it.
     *
     * Assertions:
     *
     * The second add is refused for OSLO, which the first has added, and adds no Bern either: Trips holds Oslo and Rome alone.
     *
     * Edge cases:
     *
     * Without the turn-taking on PostgreSQL the second would check its names before the first commits, and then fail on the
     * sibling-name unique index.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")

    contend(
      first = folders.addAll(List("Rome", "Oslo"), trips.id): Unit,
      second = (refusalsOf(folders.addAll(List("Bern", "OSLO"), trips.id)) shouldBe Map(1 -> "taken")): Unit
    )

    childrenOf(trips.persistedId).map(_.name) shouldBe List("Oslo", "Rome")
  }

  test("A check of the names to add is answered while an add holds the folder tree") {

    /**
     * Setup:
     *
     * Trips holding Rome. An add of Oslo under it is held open, with the turns on the tree and on that name, and on SQLite with
     * the one write connection. Meanwhile Bern, Rome and Oslo are checked under Trips, and again once the add has committed.
     *
     * Assertions:
     *
     * The first check ends before the add does and refuses Rome alone, since Oslo is not there yet. The second refuses both.
     *
     * Edge cases:
     *
     * A check that took a turn, or a write transaction, would still be waiting when the test gives up on it.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    folders.add("Rome", trips.id)
    def check = refusalsOf(folders.requireAddable(List("Bern", "Rome", "Oslo"), trips.id))

    val holding = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val (holder, holderFailure) = onAnotherThread {
      testApp.txManager.withTransaction {
        folders.add("Oslo", trips.id)
        holding.countDown()
        holdUntil(release)
      }
    }
    try {
      holding.await(30, TimeUnit.SECONDS) shouldBe true
      val (checking, checkFailure) = onAnotherThread(check shouldBe Map(1 -> "taken"))
      joined(checking)
      checkFailure.get.foreach(throw _)
    } finally {
      release.countDown()
      joined(holder)
    }
    holderFailure.get.foreach(throw _)

    check shouldBe Map(1 -> "taken", 2 -> "taken")
  }

  test("A folder renamed or moved onto the name of a Triaged folder is refused, and the refusal says so") {

    /**
     * Setup:
     *
     * At the top level Work and Box, added in Browse, and Drafts, added in Triage; under Box a folder Work added in Triage.
     *
     * Assertions:
     *
     * Renaming the top-level Work to Drafts' name, and moving it into Box, where the Triaged folder Work holds its name, are
     * duplicates whose message says a Triaged folder holds the name. Nothing is renamed, moved or adopted: both holders are still
     * triaged.
     *
     * Edge cases:
     *
     * Renaming Work to Box's name, a folder of Browse, is a duplicate that says nothing of Triage. Drafts takes another case of
     * its own name and stays triaged.
     */
    val folders = testApp.service.folder
    val work = folders.add("Work")
    val box = folders.add("Box")
    val drafts = folders.add("Drafts", fromTriage = true)
    val boxed = folders.add("Work", box.id, fromTriage = true)
    val heldInTriage = Some(Const.Msg.Err.FOLDER_NAME_TRIAGED)

    intercept[DuplicateException](folders.rename(work.persistedId, "drafts")).message shouldBe heldInTriage
    intercept[DuplicateException](folders.move(work.persistedId, box.persistedId)).message shouldBe heldInTriage
    intercept[DuplicateException](folders.rename(work.persistedId, "BOX")).message shouldBe None

    folders.getById(work.persistedId).name shouldBe "Work"
    folders.getById(work.persistedId).parentId shouldBe testContext.repository.rootFolderId
    folders.getById(drafts.persistedId).isTriaged shouldBe true
    folders.getById(boxed.persistedId).isTriaged shouldBe true

    folders.rename(drafts.persistedId, "DRAFTS")
    folders.getById(drafts.persistedId).name shouldBe "DRAFTS"
    folders.getById(drafts.persistedId).isTriaged shouldBe true
  }

  test("Entering Browse clears the triaged flag of the folders and of every folder above them, writing only flagged ones") {

    /**
     * Setup:
     *
     * Added in Triage: Trips holding 2024 holding Beach, Notes beside 2024, and Loose at the top level. Added in Browse: Work,
     * holding Drafts added in Triage. A second repository holds a Triaged folder of its own. Beach and Drafts enter Browse.
     *
     * Assertions:
     *
     * Four folders are written and are no longer triaged: Beach, 2024 and Trips above it, and Drafts. Work, never triaged, is not
     * counted. Notes and Loose, neither named nor above a named folder, stay triaged.
     *
     * Edge cases:
     *
     * Entering again writes nothing, as do no folders at all, an unknown ID and the other repository's folder, which stays
     * triaged.
     */
    val folders = testApp.service.folder
    val firstRepo: Repository = testContext.repository
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val beach = folders.add("Beach", year.id, fromTriage = true)
    val notes = folders.add("Notes", trips.id, fromTriage = true)
    val loose = folders.add("Loose", fromTriage = true)
    val work = folders.add("Work")
    val drafts = folders.add("Drafts", work.id, fromTriage = true)

    val secondRepo: Repository = testContext.persistRepository()
    switchContextRepo(secondRepo)
    val foreign = folders.add("Foreign", fromTriage = true)
    switchContextRepo(firstRepo)

    val entering = Set(beach.persistedId, drafts.persistedId)
    folders.enterBrowse(entering) shouldBe 4

    triaged shouldBe Set("Notes", "Loose")
    folders.getById(work.persistedId).isTriaged shouldBe false

    folders.enterBrowse(entering) shouldBe 0
    folders.enterBrowse(Set.empty) shouldBe 0
    folders.enterBrowse(Set(java.util.UUID.randomUUID.toString, foreign.persistedId)) shouldBe 0
    triaged shouldBe Set("Notes", "Loose")

    switchContextRepo(secondRepo)
    folders.getById(foreign.persistedId).isTriaged shouldBe true
  }

  test("Entering Browse ends on a cycle stored in the tree") {

    /**
     * Setup:
     *
     * Alpha holding Beta, both added in Triage, with Alpha's parent then set to Beta in the database, so the two are each other's
     * parent; Alpha's parent is put back afterwards, as the bundle's database outlives the test.
     *
     * Assertions:
     *
     * Beta enters Browse and the write ends: both folders are written once and are no longer triaged.
     */
    val folders = testApp.service.folder
    val alpha = folders.add("Alpha", fromTriage = true)
    val beta = folders.add("Beta", alpha.id, fromTriage = true)
    def parentOfAlpha(parentId: String): Unit =
      testApp.txManager.withTransaction(update("UPDATE folder SET parent_id = ? WHERE id = ?", parentId, alpha.persistedId))
    parentOfAlpha(beta.persistedId)

    try {
      endingWrite(folders.enterBrowse(Set(beta.persistedId))) shouldBe 2
      folders.getAll.filter(_.isTriaged) shouldBe Nil
    } finally parentOfAlpha(alpha.parentId)
  }

  test("A folder added in Browse under a Triaged folder takes it and every folder above it into Browse") {

    /**
     * Setup:
     *
     * Trips holding 2024 and Notes, all added in Triage. Beach is added in Triage under 2024, and then Hills in Browse under
     * 2024.
     *
     * Assertions:
     *
     * Hills is a folder of Browse, and 2024 and Trips above it are no longer triaged, so nothing of Browse is under a Triaged
     * folder.
     *
     * Edge cases:
     *
     * The add made in Triage took nothing into Browse: Trips, 2024, Notes and Beach were all still triaged after it. Beach and
     * Notes, which are not above Hills, stay triaged, and the root folder is never triaged.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    folders.add("Notes", trips.id, fromTriage = true)

    folders.add("Beach", year.id, fromTriage = true)
    triaged shouldBe Set("Trips", "2024", "Notes", "Beach")

    val hills = folders.add("Hills", year.id)

    hills.isTriaged shouldBe false
    triaged shouldBe Set("Notes", "Beach")
    folders.getById(testContext.repository.rootFolderId).isTriaged shouldBe false
  }

  test("A folder of Browse moved under a Triaged folder takes it and the folders above it into Browse") {

    /**
     * Setup:
     *
     * Trips holding 2024, and Loose at the top level, all added in Triage; Archive and Work at the top level, added in Browse.
     * Loose is moved into Archive and then into 2024. A second Loose is added in Browse at the top level and moved into 2024.
     * Work is then moved into 2024.
     *
     * Assertions:
     *
     * Work's move takes 2024 and Trips into Browse: neither is triaged after it, and Work is under 2024.
     *
     * Edge cases:
     *
     * A Triaged folder moved stays triaged and takes nothing into Browse: after Loose's two moves Loose, 2024 and Trips are still
     * triaged, and Archive, a folder of Browse, held a Triaged folder meanwhile. The second Loose's move is refused, as the
     * Triaged folder Loose holds its name in 2024, and a refused move takes nothing into Browse either. Loose is still triaged
     * under 2024 once 2024 is in Browse.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val loose = folders.add("Loose", fromTriage = true)
    val archive = folders.add("Archive")
    val work = folders.add("Work")

    folders.move(loose.persistedId, archive.persistedId)
    triaged shouldBe Set("Trips", "2024", "Loose")
    folders.move(loose.persistedId, year.persistedId)
    triaged shouldBe Set("Trips", "2024", "Loose")

    val secondLoose = folders.add("Loose")
    intercept[DuplicateException](folders.move(secondLoose.persistedId, year.persistedId)).message shouldBe
      Some(Const.Msg.Err.FOLDER_NAME_TRIAGED)
    triaged shouldBe Set("Trips", "2024", "Loose")

    folders.move(work.persistedId, year.persistedId)

    folders.getById(work.persistedId).parentId shouldBe year.persistedId
    triaged shouldBe Set("Loose")
    folders.getById(loose.persistedId).isTriaged shouldBe true
    folders.getById(secondLoose.persistedId).isTriaged shouldBe false
  }

  test("Ensuring a path takes the folder it ends at and every folder above it into Browse") {

    /**
     * Setup:
     *
     * Added in Triage: Trips holding 2024 and Notes, and 2024 holding Beach, which holds Dunes, and Hills, which is then deleted.
     * The path 2024 / Hills / Ridge is ensured under Trips, then no names under Beach, and then a path with a name the folder
     * rule refuses under Dunes.
     *
     * Assertions:
     *
     * The first path reuses 2024, restores Hills and adds Ridge, a folder of Browse: Hills, 2024 and Trips are no longer triaged.
     * Ensuring no names under Beach answers Beach itself, which enters Browse, as an import sorts its file into it.
     *
     * Edge cases:
     *
     * Notes, Beach and Dunes, none of them on the first path, were still triaged after it, and Dunes, below Beach, stays triaged
     * after the second. The refused path adds nothing and leaves Dunes triaged.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    folders.add("Notes", trips.id, fromTriage = true)
    val beach = folders.add("Beach", year.id, fromTriage = true)
    val dunes = folders.add("Dunes", beach.id, fromTriage = true)
    val hills = folders.add("Hills", year.id, fromTriage = true)
    testApp.service.library.deleteFolderById(hills.persistedId)

    val ridge = folders.ensurePath(trips.persistedId, Seq("2024", "Hills", "Ridge"))

    ridge.isTriaged shouldBe false
    folders.getPath(ridge.persistedId).map(_.name) shouldBe List("Trips", "2024", "Hills", "Ridge")
    folders.getById(hills.persistedId).isRecycled shouldBe false
    triaged shouldBe Set("Notes", "Beach", "Dunes")

    val ended = folders.ensurePath(beach.persistedId, Nil)

    (ended.persistedId, ended.isTriaged) shouldBe (beach.persistedId, false)
    triaged shouldBe Set("Notes", "Dunes")

    val before = folders.getAll.size
    intercept[ValidationException](folders.ensurePath(dunes.persistedId, Seq("Shells", "  ")))
    folders.getAll.size shouldBe before
    triaged shouldBe Set("Notes", "Dunes")
  }

  test("Deleting a folder should also recycle all children") {

    /**
     * Setup:
     *
     * The standard folder tree, with folder1 deleted.
     *
     * Assertions:
     *
     * folder1 and every folder below it read back as recycled.
     */
    val f = folderHierarchyFixture

    testApp.service.library.deleteFolderById(f.folder1.persistedId)

    List(
      f.folder1.persistedId,
      f.folder1_1.persistedId,
      f.folder1_1_1.persistedId,
      f.folder1_1_1_1.persistedId,
      f.folder1_1_1_2.persistedId,
      f.folder1_2.persistedId
    ).foreach {
      id =>
        val recycledFolder: Folder = testApp.service.folder.getById(id)
        recycledFolder.isRecycled shouldBe true
    }
  }

  test("Deleting a non-existing folder should fail with a NOT FOUND") {

    /**
     * Setup:
     *
     * A folder ID that does not exist.
     *
     * Assertions:
     *
     * Deleting it fails as not found.
     */
    intercept[NotFoundException] {
      testApp.service.library.deleteFolderById("bogus")
    }
  }

  test("Deleting the root folder should fail") {

    /**
     * Setup:
     *
     * The context repository's root folder.
     *
     * Assertions:
     *
     * Deleting it is refused as an illegal operation.
     */
    intercept[IllegalOperationException] {
      testApp.service.library.deleteFolderById(RequestContext.getRepository.rootFolderId)
    }
  }

  test("Moving a folder to another folder should work") {

    /**
     * Setup:
     *
     * The standard folder tree, with folder1_1_1 moved under folder2.
     *
     * Assertions:
     *
     * folder2 goes from one child to two, folder1_1 from one to none.
     */
    val f = folderHierarchyFixture

    childrenOf(f.folder2.persistedId).length shouldBe 1
    childrenOf(f.folder1_1.persistedId).length shouldBe 1

    testApp.service.folder.move(f.folder1_1_1.persistedId, f.folder2.persistedId)
    childrenOf(f.folder2.persistedId).length shouldBe 2
    childrenOf(f.folder1_1.persistedId).length shouldBe 0
  }

  test("Moving a folder to repository root should work") {

    /**
     * Setup:
     *
     * The standard folder tree, with folder1_1_1 and then its former parent folder1_1 moved to the root.
     *
     * Assertions:
     *
     * The root's child count grows by one with each move, from two to four.
     */
    val f = folderHierarchyFixture

    childrenOf(RequestContext.getRepository.rootFolderId).length shouldBe 2

    testApp.service.folder.move(f.folder1_1_1.persistedId, RequestContext.getRepository.rootFolderId)
    childrenOf(RequestContext.getRepository.rootFolderId).length shouldBe 3

    testApp.service.folder.move(f.folder1_1.persistedId, RequestContext.getRepository.rootFolderId)
    childrenOf(RequestContext.getRepository.rootFolderId).length shouldBe 4
  }

  test("Can traverse the folder hierarchy") {

    /**
     * Setup:
     *
     * Three top-level folders: folder1 with a chain of three nested descendants, folder2 with four children added in reverse name
     * order, and folder3 with one child.
     *
     * Assertions:
     *
     * The root's children exclude the root itself, children come sorted by name, a deep folder's ancestors are every folder above
     * it short of the root, and a folder's recursive children are its whole subtree.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    val folder1_1: Folder = testApp.service.folder.add(name = "folder1_1", parentId = folder1.id)

    val folder1_1_1: Folder = testApp.service.folder.add(name = "folder1_1_1", parentId = folder1_1.id)

    val folder1_1_1_1: Folder = testApp.service.folder.add(name = "folder1_1_1_1", parentId = folder1_1_1.id)

    val folder2: Folder = testApp.service.folder.add("folder2")
    val folder2_4: Folder = testApp.service.folder.add("folder2_4", parentId = folder2.id)
    val folder2_3: Folder = testApp.service.folder.add("folder2_3", parentId = folder2.id)
    val folder2_2: Folder = testApp.service.folder.add("folder2_2", parentId = folder2.id)
    val folder2_1: Folder = testApp.service.folder.add("folder2_1", parentId = folder2.id)

    val folder3: Folder = testApp.service.folder.add("folder3")
    testApp.service.folder.add("folder3_1", parentId = folder3.id)

    val childrenOfRoot = childrenOf(RequestContext.getRepository.rootFolderId)
    childrenOfRoot.size shouldEqual 3
    childrenOfRoot.map(_.persistedId) shouldNot contain(RequestContext.getRepository.rootFolderId)

    val childrenOf1: List[Folder] = childrenOf(folder1.persistedId)
    childrenOf1.size shouldEqual 1
    childrenOf1.head.name shouldEqual folder1_1.name

    val childrenOf2: List[Folder] = childrenOf(folder2.persistedId)
    childrenOf2.size shouldEqual 4

    childrenOf2.map(_.persistedId) shouldEqual List(
      folder2_1.persistedId,
      folder2_2.persistedId,
      folder2_3.persistedId,
      folder2_4.persistedId)

    val ancestorsOf1_1_1_1: List[Folder] = testApp.service.folder.getAncestors(folder1_1_1_1.persistedId)
    ancestorsOf1_1_1_1.size shouldEqual 3
    (ancestorsOf1_1_1_1.map(_.persistedId) should contain)
      .allOf(folder1.persistedId, folder1_1.persistedId, folder1_1_1.persistedId)

    val allChildrenOf1: List[Folder] = testApp.service.folder.getChildrenRecursive(folder1.persistedId)
    allChildrenOf1.size shouldEqual 3
    val allChildrenOf1Ids = allChildrenOf1.map(_.persistedId)

    (allChildrenOf1Ids should contain).allOf(folder1_1.persistedId, folder1_1_1.persistedId, folder1_1_1_1.persistedId)
  }

  test("Folder counts should be accurate") {

    /**
     * Setup:
     *
     * The standard folder tree.
     *
     * Assertions:
     *
     * Child counts match the tree: the root has two children, folder1 two, folder1_1 one and folder1_2 none.
     */
    val f = folderHierarchyFixture

    val rootFolderChildren = childrenOf(RequestContext.getRepository.rootFolderId)
    rootFolderChildren.size shouldEqual 2

    val rootFolder: Folder = testApp.service.folder.getById(RequestContext.getRepository.rootFolderId)
    rootFolder.numOfChildren shouldEqual 2

    val folder1Children = childrenOf(f.folder1.persistedId)
    folder1Children.size shouldEqual 2
    folder1Children.head.numOfChildren shouldEqual 1
    folder1Children.last.numOfChildren shouldEqual 0
  }

  test("Illegal folder move actions should throw") {

    /**
     * Setup:
     *
     * The standard folder tree, plus a second folder named folder1_1_1 under folder2.
     *
     * Assertions:
     *
     * Moving a folder into itself or into its own descendant is an illegal operation; moving it into a parent that already has a
     * child of the same name is a duplicate.
     *
     * Edge cases:
     *
     * The descendant is two levels below the moved folder.
     */
    val f = folderHierarchyFixture

    testApp.service.folder.add(name = "folder1_1_1", parentId = f.folder2.id)

    intercept[IllegalOperationException] {
      testApp.service.folder.move(f.folder1.persistedId, f.folder1.persistedId)
    }

    intercept[IllegalOperationException] {
      testApp.service.folder.move(f.folder1.persistedId, f.folder1_1_1.persistedId)
    }

    intercept[DuplicateException] {
      testApp.service.folder.move(f.folder1_1_1.persistedId, f.folder2.persistedId)
    }
  }

  test("Duplicate folder name moves should throw") {

    /**
     * Setup:
     *
     * Two top-level folders, each with one child whose names differ only by case.
     *
     * Assertions:
     *
     * Moving one child under the other's parent is a duplicate, since folder names compare case-insensitively.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    val folder1_1: Folder = testApp.service.folder.add(name = "child", parentId = folder1.id)

    val folder2: Folder = testApp.service.folder.add("folder2")

    testApp.service.folder.add(name = "CHILD", parentId = folder2.id)

    intercept[DuplicateException] {
      testApp.service.folder.move(folder1_1.persistedId, folder2.persistedId)
    }
  }

  test("Moving into a folder that does not exist should throw") {

    /**
     * Setup:
     *
     * A top-level folder and a destination folder ID that does not exist.
     *
     * Assertions:
     *
     * The move is rejected as invalid.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    intercept[ValidationException] {
      testApp.service.folder.move(folder1.persistedId, "bogus-id")
    }
  }

  test("Rename a folder") {

    /**
     * Setup:
     *
     * A folder named "folder", renamed to "newName".
     *
     * Assertions:
     *
     * The folder reads back under its new name.
     */
    val folder1: Folder = testApp.service.folder.add("folder")

    testApp.service.folder.rename(folder1.persistedId, "newName")

    val renamedFolder: Folder = testApp.service.folder.getById(folder1.persistedId)
    renamedFolder.name shouldEqual "newName"
  }

  test("Folder name casing can be changed") {

    /**
     * Setup:
     *
     * A folder named "folder", renamed to "Folder".
     *
     * Assertions:
     *
     * Recasing its own name is not a duplicate, and the new casing is stored.
     */
    val folder1: Folder = testApp.service.folder.add("folder")

    testApp.service.folder.rename(folder1.persistedId, "Folder")

    val renamedFolder: Folder = testApp.service.folder.getById(folder1.persistedId)
    renamedFolder.name shouldEqual "Folder"
  }

  test("Duplicate folder rename actions should throw") {

    /**
     * Setup:
     *
     * Two sibling folders at the root.
     *
     * Assertions:
     *
     * Renaming one to the other's name is a duplicate.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")
    val folder2: Folder = testApp.service.folder.add("folder2")

    intercept[DuplicateException] {
      testApp.service.folder.rename(folder1.persistedId, folder2.name)
    }
  }

  test("Sibling folder names that differ only by case fold, canonical form or compatibility form are duplicates") {

    /**
     * Setup:
     *
     * Folders "Straße", "Café" (precomposed) and "Summer" at the root, "Other" to rename, and an empty folder "Parent".
     *
     * Assertions:
     *
     * Adding a sibling, or renaming "Other", to "STRASSE" (case fold), to "Café" with a combining accent (canonical form) or to
     * "Ｓummer" with a full-width "S" (compatibility form) is a duplicate.
     *
     * Edge cases:
     *
     * Each of those names is free under "Parent", and a folder can be renamed to another form of its own name.
     */
    val other: Folder = testApp.service.folder.add("Other")
    val parent: Folder = testApp.service.folder.add("Parent")
    val clashes = List("Stra\u00DFe" -> "STRASSE", "Caf\u00E9" -> "Cafe\u0301", "Summer" -> "\uFF33ummer")

    for ((name, clash) <- clashes) withClue(s"[$clash]: ") {
      val folder: Folder = testApp.service.folder.add(name)
      intercept[DuplicateException](testApp.service.folder.add(clash))
      intercept[DuplicateException](testApp.service.folder.rename(other.persistedId, clash))

      testApp.service.folder.add(clash, parentId = parent.id)
      testApp.service.folder.rename(folder.persistedId, clash)
    }
  }

  test("A folder name is stored in NFC, and its key does not depend on the default locale") {

    /**
     * Setup:
     *
     * A folder added as "Café" and one renamed to "Crème", both with a combining accent; "Istanbul" added under a Turkish default
     * locale.
     *
     * Assertions:
     *
     * Both names read back precomposed. Adding "Istanbul" again under the root locale is a duplicate: the Turkish dotless "ı"
     * never reaches the key.
     *
     * Edge cases:
     *
     * A name with a full-width letter keeps it: the stored name is not folded.
     */
    val added: Folder = testApp.service.folder.add("Cafe\u0301")
    val renamed: Folder = testApp.service.folder.add("before")
    testApp.service.folder.rename(renamed.persistedId, "Cre\u0300me")

    added.name shouldBe "Caf\u00E9"
    testApp.service.folder.getById(added.persistedId).name shouldBe "Caf\u00E9"
    testApp.service.folder.getById(renamed.persistedId).name shouldBe "Cr\u00E8me"

    withDefaultLocale(Locale.forLanguageTag("tr"))(testApp.service.folder.add("Istanbul"))
    withDefaultLocale(Locale.ROOT) {
      intercept[DuplicateException](testApp.service.folder.add("Istanbul"))
    }

    testApp.service.folder.add("\uFF33ummer").name shouldBe "\uFF33ummer"
  }

  test("A folder name with a control character, longer than 250 characters once in NFC, or of too long a name key, is refused") {

    /**
     * Setup:
     *
     * A folder "Existing" at the root.
     *
     * Assertions:
     *
     * Adding a folder, or renaming "Existing", to 250 of U+FB2C (750 code points in NFC) fails with the too-long error, and to
     * 100 of U+FDFA (a 3300-byte name key) with the name key error, and to a name holding a NUL with the control character error,
     * which PostgreSQL would otherwise refuse as a raw `SQLException`. "Existing" keeps its name.
     *
     * Edge cases:
     *
     * 250 emoji, each two UTF-16 units, are accepted: the length counts code points, as the column does.
     */
    val max = Api.Constraints.MAX_FOLDER_NAME_LENGTH
    val existing: Folder = testApp.service.folder.add("Existing")
    val tooLong = Const.Msg.Err.VALUE_TOO_LONG.format(max)

    refusesName(Api.Field.Folder.NAME, tooLong)(testApp.service.folder.add(lengthenedByNfc(max)))
    refusesName(Api.Field.Folder.NAME, tooLong)(testApp.service.folder.rename(existing.persistedId, lengthenedByNfc(max)))
    refusesName(Api.Field.Folder.NAME, Const.Msg.Err.NAME_KEY_TOO_LONG)(testApp.service.folder.add(longKeyName(100)))
    refusesName(Api.Field.Folder.NAME, Const.Msg.Err.NAME_KEY_TOO_LONG) {
      testApp.service.folder.rename(existing.persistedId, longKeyName(100))
    }
    val withNul = "Before\u0000after"
    refusesName(Api.Field.Folder.NAME, Const.Msg.Err.CONTROL_CHARACTERS)(testApp.service.folder.add(withNul))
    refusesName(Api.Field.Folder.NAME, Const.Msg.Err.CONTROL_CHARACTERS) {
      testApp.service.folder.rename(existing.persistedId, withNul)
    }
    testApp.service.folder.getById(existing.persistedId).name shouldBe "Existing"

    val emoji = "\uD83D\uDE00" * max
    testApp.service.folder.add(emoji).name shouldBe emoji
  }

  test("Illegal folder rename actions should throw") {

    /**
     * Setup:
     *
     * The repository's root folder.
     *
     * Assertions:
     *
     * Renaming it is an illegal operation.
     */
    val folder1: Folder = testApp.service.folder.add("folder")

    intercept[IllegalOperationException] {
      testApp.service.folder.rename(RequestContext.getRepository.rootFolderId, folder1.name)
    }
  }

  /** A tree's recursive asset counts by folder ID */
  private def assetCounts(tree: Folder): Map[String, Int] =
    tree.children.flatMap(assetCounts).toMap + (tree.persistedId -> tree.numOfAssets)

  private def treeCounts: Map[String, Int] = assetCounts(testApp.service.folder.getTree())

  private def rootFolderId: String = RequestContext.getRepository.rootFolderId

  test("Folder tree is assembled from the root with children sorted by name") {

    /**
     * Setup:
     *
     * The standard folder tree, plus a top-level folder that is deleted.
     *
     * Assertions:
     *
     * The tree starts at the root, lists children sorted by name with their child counts, and leaves the deleted folder out.
     */
    val f = folderHierarchyFixture
    val deleted: Folder = testApp.service.folder.add("deleted")
    testApp.service.library.deleteFolderById(deleted.persistedId)

    val tree: Folder = testApp.service.folder.getTree()
    tree.persistedId shouldEqual rootFolderId
    tree.children.map(_.name) shouldEqual List(f.folder1.name, f.folder2.name)
    tree.numOfChildren shouldEqual 2

    val folder1 = tree.children.head
    folder1.children.map(_.name) shouldEqual List(f.folder1_1.name, f.folder1_2.name)
    folder1.numOfChildren shouldEqual 2
    folder1.children.last.numOfChildren shouldEqual 0

    assetCounts(tree).keySet shouldNot contain(deleted.persistedId)
  }

  test("The folder tree leaves out the Triaged folders, each with the folders below it, unless it is asked for them") {

    /**
     * Setup:
     *
     * Archive, a folder of Browse. Work, a folder of Browse, holding Plans, added in Browse, and Drafts, added in Triage. Solo, a
     * folder of Browse whose one folder, Notes, was added in Triage. Trips, added in Triage, with Beach below it and Dunes below
     * Beach, both added in Triage.
     *
     * Assertions:
     *
     * The tree asked for nothing lists Archive, Solo and Work with Plans alone below Work: Drafts, Notes and Trips with its whole
     * subtree are left out, and each folder's number of children is of those listed. Asked for the triaged ones, the tree lists
     * every folder, each node carrying its triaged flag, and each number of children is of them all.
     *
     * Edge cases:
     *
     * Solo, whose only folder is a Triaged folder, lists with no children at all. The root folder is listed either way.
     */
    val folders = testApp.service.folder
    folders.add("Archive")
    val work = folders.add("Work")
    folders.add("Plans", work.id)
    folders.add("Drafts", work.id, fromTriage = true)
    val solo = folders.add("Solo")
    folders.add("Notes", solo.id, fromTriage = true)
    val trips = folders.add("Trips", fromTriage = true)
    val beach = folders.add("Beach", trips.id, fromTriage = true)
    folders.add("Dunes", beach.id, fromTriage = true)

    /** Each folder of the tree by its path, with its number of children and whether it is a Triaged folder */
    def listed(node: Folder, path: String = ""): Map[String, (Int, Boolean)] =
      node.children.flatMap(child => listed(child, s"$path/${child.name}")).toMap + (path -> (node.numOfChildren, node.isTriaged))

    listed(folders.getTree()) shouldBe Map(
      "" -> (3, false),
      "/Archive" -> (0, false),
      "/Solo" -> (0, false),
      "/Work" -> (1, false),
      "/Work/Plans" -> (0, false))
    folders.getTree(showTriaged = false) shouldBe folders.getTree()

    listed(folders.getTree(showTriaged = true)) shouldBe Map(
      "" -> (4, false),
      "/Archive" -> (0, false),
      "/Solo" -> (1, false),
      "/Solo/Notes" -> (0, true),
      "/Trips" -> (1, true),
      "/Trips/Beach" -> (1, true),
      "/Trips/Beach/Dunes" -> (0, true),
      "/Work" -> (2, false),
      "/Work/Drafts" -> (0, true),
      "/Work/Plans" -> (0, false)
    )
    folders.getTree(showTriaged = true).children.map(_.name) shouldBe List("Archive", "Solo", "Trips", "Work")
  }

  /** Inserts a triaged asset and moves it into `folder`, where it stays triaged */
  private def triagedIn(folder: Folder): Asset = {
    val asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), folder.persistedId): Unit
    asset
  }

  test("A Triaged folder's assets count in the folders above it only in a tree asked for the triaged folders") {

    /**
     * Setup:
     *
     * Work, a folder of Browse, holding one sorted asset, with Drafts, added in Triage, below it; Trips, added in Triage. Two
     * triaged assets moved into Drafts and one into Trips, which leaves all three triaged and both folders Triaged folders.
     *
     * Assertions:
     *
     * The tree asked for nothing lists Work alone, counting its one sorted asset, and the root counts one: a Triaged folder holds
     * no sorted asset, so the folders it leaves out add nothing. Asked for the triaged folders, the tree counts every live asset:
     * two in Drafts, one in Trips, three in Work and four in the root.
     */
    val folders = testApp.service.folder
    val work = folders.add("Work")
    val drafts = folders.add("Drafts", work.id, fromTriage = true)
    val trips = folders.add("Trips", fromTriage = true)
    testContext.insertAsset(testContext.makeAsset(folder = Some(work)))
    triagedIn(drafts)
    triagedIn(drafts)
    triagedIn(trips)
    triaged shouldBe Set("Drafts", "Trips")

    val hidden = folders.getTree()
    hidden.children.map(_.name) shouldBe List("Work")
    hidden.children.head.children shouldBe Nil
    assetCounts(hidden) shouldBe Map(rootFolderId -> 1, work.persistedId -> 1)

    assetCounts(folders.getTree(showTriaged = true)) shouldBe
      Map(rootFolderId -> 4, work.persistedId -> 3, drafts.persistedId -> 2, trips.persistedId -> 1)
  }

  test("Folder counts leave the triaged assets out unless the tree is asked for them, and never count a recycled asset") {

    /**
     * Setup:
     *
     * The standard folder tree, every folder of Browse. In folder1_1 a sorted asset and a triaged one moved in; in folder1 a
     * triaged asset moved in; in folder2_1 a sorted asset and a triaged one moved in, both then recycled; a triaged asset in no
     * folder.
     *
     * Assertions:
     *
     * The tree asked for nothing counts the sorted assets alone, what Browse finds with the triaged items hidden: one in
     * folder1_1, folder1 and the root. Asked for the triaged folders, it counts the triaged assets too, what Browse finds with
     * them shown: two in folder1_1, three in folder1 and the root. Each folder counts its own assets and those of every folder
     * below it.
     *
     * Edge cases:
     *
     * The recycled assets, sorted and triaged, count nowhere either way. The triaged asset in no folder counts in no folder, not
     * even the root.
     */
    val f = folderHierarchyFixture
    testContext.persistAsset(folder = Some(f.folder1_1))
    triagedIn(f.folder1_1)
    triagedIn(f.folder1)
    val recycledSorted = testContext.persistAsset(folder = Some(f.folder2_1))
    val recycledTriaged = triagedIn(f.folder2_1)
    testApp.service.library.recycleAssets(Set(recycledSorted.persistedId, recycledTriaged.persistedId))
    testContext.persistAsset(isTriaged = true)

    /** The counts of the folders that hold any of the assets, and of the root */
    def countsOf(tree: Folder): List[Int] = {
      val counts = assetCounts(tree)
      List(f.folder1_1, f.folder1, f.folder2_1, f.folder2).map(folder => counts(folder.persistedId)) :+ counts(rootFolderId)
    }

    countsOf(testApp.service.folder.getTree()) shouldBe List(1, 1, 0, 0, 1)
    countsOf(testApp.service.folder.getTree(showTriaged = true)) shouldBe List(2, 3, 0, 0, 3)
  }

  test("Folder tree asset counts roll up recursively") {

    /**
     * Setup:
     *
     * The standard folder tree plus an empty folder3, with eight assets spread over leaf folders and the root.
     *
     * Assertions:
     *
     * Each folder counts its own assets plus its whole subtree's, up to the root counting all eight.
     *
     * Edge cases:
     *
     * Folders with assets only below them, and a folder with none at all.
     */
    val f = folderHierarchyFixture
    val folder3: Folder = testApp.service.folder.add("folder3")

    testContext.persistAsset(folder = Some(f.folder1_1_1_1))
    testContext.persistAsset(folder = Some(f.folder1_1_1_1))
    testContext.persistAsset(folder = Some(f.folder1_1_1_2))
    testContext.persistAsset(folder = Some(f.folder1_2))
    testContext.persistAsset(folder = Some(f.folder2_1))
    testContext.persistAsset(folder = Some(f.folder2_1))
    testContext.persistAsset(folder = Some(f.folder2_1))
    testContext.persistAsset()

    val counts = treeCounts
    counts(f.folder1_1_1_1.persistedId) shouldEqual 2
    counts(f.folder1_1_1_2.persistedId) shouldEqual 1
    counts(f.folder1_1_1.persistedId) shouldEqual 3
    counts(f.folder1_1.persistedId) shouldEqual 3
    counts(f.folder1_2.persistedId) shouldEqual 1
    counts(f.folder1.persistedId) shouldEqual 4
    counts(f.folder2_1.persistedId) shouldEqual 3
    counts(f.folder2.persistedId) shouldEqual 3
    counts(folder3.persistedId) shouldEqual 0
    counts(rootFolderId) shouldEqual 8
  }

  test("Triaged assets do not count toward any folder") {

    /**
     * Setup:
     *
     * Two triaged assets, which have no folder.
     *
     * Assertions:
     *
     * The root's recursive asset count stays at zero.
     */
    testContext.persistAsset(isTriaged = true)
    testContext.persistAsset(isTriaged = true)

    treeCounts(rootFolderId) shouldEqual 0
  }

  test("Recycling and restoring an asset updates folder counts") {

    /**
     * Setup:
     *
     * The standard folder tree, with one asset in folder1_1 recycled, then restored.
     *
     * Assertions:
     *
     * folder1_1 and its ancestors count zero while the asset is recycled and one once it is restored.
     */
    val f = folderHierarchyFixture
    val asset: Asset = testContext.persistAsset(folder = Some(f.folder1_1))

    treeCounts(f.folder1_1.persistedId) shouldEqual 1

    testApp.service.library.recycleAssets(Set(asset.persistedId))
    val recycledCounts = treeCounts
    recycledCounts(f.folder1_1.persistedId) shouldEqual 0
    recycledCounts(f.folder1.persistedId) shouldEqual 0
    recycledCounts(rootFolderId) shouldEqual 0

    testApp.service.library.restoreRecycledAssets(Set(asset.persistedId))
    val restoredCounts = treeCounts
    restoredCounts(f.folder1_1.persistedId) shouldEqual 1
    restoredCounts(f.folder1.persistedId) shouldEqual 1
    restoredCounts(rootFolderId) shouldEqual 1
  }

  test("Moving an asset between folders updates folder counts") {

    /**
     * Setup:
     *
     * The standard folder tree, with an asset moved from folder1_2 to folder2_1.
     *
     * Assertions:
     *
     * The source branch loses the asset, the destination branch gains it, and the root's total is unchanged.
     */
    val f = folderHierarchyFixture
    val asset: Asset = testContext.persistAsset(folder = Some(f.folder1_2))

    testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), f.folder2_1.persistedId)

    val counts = treeCounts
    counts(f.folder1_2.persistedId) shouldEqual 0
    counts(f.folder1.persistedId) shouldEqual 0
    counts(f.folder2_1.persistedId) shouldEqual 1
    counts(f.folder2.persistedId) shouldEqual 1
    counts(rootFolderId) shouldEqual 1
  }

  test("Sorting a triaged asset into a folder updates folder counts") {

    /**
     * Setup:
     *
     * The standard folder tree, with a triaged asset in no folder that is moved into folder1 and sorted.
     *
     * Assertions:
     *
     * The asset counts nowhere while triaged and in no folder, then in folder1 and the root.
     */
    val f = folderHierarchyFixture
    val asset: Asset = testContext.persistAsset(isTriaged = true)

    treeCounts(rootFolderId) shouldEqual 0

    sortIntoFolder(Set(asset.persistedId), f.folder1.persistedId)

    val counts = treeCounts
    counts(f.folder1.persistedId) shouldEqual 1
    counts(rootFolderId) shouldEqual 1
  }

  test("Moving a folder subtree carries its asset counts") {

    /**
     * Setup:
     *
     * The standard folder tree, with three assets in folder1_1's subtree and one in folder2; folder1_1 is moved under folder2.
     *
     * Assertions:
     *
     * The moved subtree keeps its three assets, folder1 drops to zero, folder2 counts four, and so does the root.
     */
    val f = folderHierarchyFixture
    testContext.persistAsset(folder = Some(f.folder1_1))
    testContext.persistAsset(folder = Some(f.folder1_1_1))
    testContext.persistAsset(folder = Some(f.folder1_1_1_1))
    testContext.persistAsset(folder = Some(f.folder2))

    testApp.service.folder.move(f.folder1_1.persistedId, f.folder2.persistedId)

    val counts = treeCounts
    counts(f.folder1.persistedId) shouldEqual 0
    counts(f.folder1_1.persistedId) shouldEqual 3
    counts(f.folder2.persistedId) shouldEqual 4
    counts(rootFolderId) shouldEqual 4
  }

  test("Deleting a folder drops its subtree from the counts") {

    /**
     * Setup:
     *
     * The standard folder tree, with three assets in folder1_1's subtree and one in folder1_2; folder1_1 is deleted.
     *
     * Assertions:
     *
     * folder1_1 leaves the tree, and folder1 and the root count only the asset in folder1_2.
     */
    val f = folderHierarchyFixture
    testContext.persistAsset(folder = Some(f.folder1_1))
    testContext.persistAsset(folder = Some(f.folder1_1_1))
    testContext.persistAsset(folder = Some(f.folder1_1_1_2))
    testContext.persistAsset(folder = Some(f.folder1_2))

    testApp.service.library.deleteFolderById(f.folder1_1.persistedId)

    val counts = treeCounts
    counts.keySet shouldNot contain(f.folder1_1.persistedId)
    counts(f.folder1.persistedId) shouldEqual 1
    counts(rootFolderId) shouldEqual 1
  }

  test("Purging recycled assets leaves folder counts unchanged") {

    /**
     * Setup:
     *
     * The standard folder tree, with two assets in folder1_1, one recycled, then purged.
     *
     * Assertions:
     *
     * Recycling already took the asset out of the counts, so purging changes none.
     */
    val f = folderHierarchyFixture
    testContext.persistAsset(folder = Some(f.folder1_1))
    val asset: Asset = testContext.persistAsset(folder = Some(f.folder1_1))

    testApp.service.library.recycleAssets(Set(asset.persistedId))
    val countsBefore = treeCounts
    countsBefore(f.folder1_1.persistedId) shouldEqual 1

    testApp.service.library.purgeSelectedAssets(Set(asset.persistedId))
    treeCounts shouldEqual countsBefore
  }

  test("Assets not yet through the pipeline do not count toward any folder") {

    /**
     * Setup:
     *
     * The standard folder tree, with an asset in folder1 whose is_pipeline_processed flag is then cleared.
     *
     * Assertions:
     *
     * An asset the import pipeline has not finished counts neither in its folder nor in the root.
     */
    val f = folderHierarchyFixture
    val asset: Asset = testContext.persistAsset(folder = Some(f.folder1))
    treeCounts(f.folder1.persistedId) shouldEqual 1

    // Raw SQL bypasses the DAO, so the engine's own boolean literal is required
    val nativeFalse: Any = testApp.dataSourceType match {
      case Const.DbEngineName.POSTGRES => false
      case Const.DbEngineName.SQLITE => 0
    }
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_pipeline_processed = ? WHERE id = ?", nativeFalse, asset.persistedId)
    }

    val counts = treeCounts
    counts(f.folder1.persistedId) shouldEqual 0
    counts(rootFolderId) shouldEqual 0
  }

  test("Folder counts are read from a capture-day index alone", Slow) {

    /**
     * Setup:
     *
     * The folder-count statement, of the sorted assets, of those and the triaged ones, and of the triaged ones alone, explained
     * over an asset seeded into 5,000 copies across 500 folders, rolled back afterwards.
     *
     * Assertions:
     *
     * The first two read `asset_search_date_taken`, which carries the folder and the triage flag, and the third the partial index
     * of the triaged assets that carries the folder, `asset_triage_date_taken`. None reads the table: an index-only scan on
     * PostgreSQL, a covering index on SQLite.
     */
    val folder: Folder = testApp.service.folder.add("Trips")
    val template = testContext.persistAsset(folder = Some(folder))
    val engine = searchDialect
    def counts(counted: CountedAssets) =
      Db.render(SearchQueries.folderCounts(engine, RequestContext.getRepository.persistedId, counted), engine.dialect)
        .withCompleteQuery(false)
    val indexes = List(
      CountedAssets.Sorted -> "asset_search_date_taken",
      CountedAssets.All -> "asset_search_date_taken",
      CountedAssets.Triaged -> "asset_triage_date_taken")

    val plans = atScale(seedCopies(template.persistedId, copies = 5000, folders = 500)) {
      indexes.map((counted, _) => indexOnlyPlanOf(counts(counted), "asset"))
    }

    for (((counted, index), plan) <- indexes.zip(plans)) withClue(s"$counted: $plan") {
      plan should include(if (isPostgres) s"Index Only Scan using $index" else s"USING COVERING INDEX $index")
    }
  }

  test("Folder counts are scoped to the context repository") {

    /**
     * Setup:
     *
     * One asset in the first repository, then a second repository with two assets of its own.
     *
     * Assertions:
     *
     * Each repository's root counts only its own assets.
     */
    val firstRepo: Repository = testContext.repository
    testContext.persistAsset()

    val secondRepo: Repository = testContext.persistRepository()
    switchContextRepo(secondRepo)
    testContext.persistAsset(repository = Some(secondRepo))
    testContext.persistAsset(repository = Some(secondRepo))
    treeCounts(secondRepo.rootFolderId) shouldEqual 2

    switchContextRepo(firstRepo)
    treeCounts(firstRepo.rootFolderId) shouldEqual 1
  }

  test("A folder's ancestors come root first") {

    /**
     * Setup:
     *
     * A chain of three folders under a top-level folder.
     *
     * Assertions:
     *
     * The deepest folder's ancestors run from the top-level folder down to its parent, without the repository root.
     */
    val top: Folder = testApp.service.folder.add("top")
    val middle: Folder = testApp.service.folder.add(name = "middle", parentId = top.id)
    val lower: Folder = testApp.service.folder.add(name = "lower", parentId = middle.id)
    val leaf: Folder = testApp.service.folder.add(name = "leaf", parentId = lower.id)

    val ancestors = testApp.service.folder.getAncestors(leaf.persistedId)
    ancestors.map(_.persistedId) shouldEqual List(top.persistedId, middle.persistedId, lower.persistedId)
  }

  test("A folder's path is its ancestors and then the folder itself") {

    /**
     * Setup:
     *
     * A chain of three folders under the repository root.
     *
     * Assertions:
     *
     * The deepest folder's path runs from the top-level folder to the folder itself, without the root; a top-level folder's path
     * is the folder alone.
     *
     * Edge cases:
     *
     * The root's path is the root alone, and an ID that names no folder has no path.
     */
    val top: Folder = testApp.service.folder.add("top")
    val middle: Folder = testApp.service.folder.add(name = "middle", parentId = top.id)
    val leaf: Folder = testApp.service.folder.add(name = "leaf", parentId = middle.id)
    val folders = testApp.service.folder

    folders.getPath(leaf.persistedId).map(_.persistedId) shouldEqual List(top.persistedId, middle.persistedId, leaf.persistedId)
    folders.getPath(top.persistedId).map(_.persistedId) shouldEqual List(top.persistedId)
    folders.getPath(testContext.repository.rootFolderId).map(_.persistedId) shouldEqual List(testContext.repository.rootFolderId)
    folders.getPath(java.util.UUID.randomUUID.toString) shouldEqual Nil
  }

  test("The paths of several folders are read in one statement") {

    /**
     * Setup:
     *
     * Trips holding 2024, which holds Lisbon and Porto, and Work beside Trips. Porto is deleted.
     *
     * Assertions:
     *
     * Asked for Trips, Lisbon, Porto, Work and the root, one statement answers each one's path by its ID, the top-level folder
     * first and the folder itself last: Lisbon's and Porto's both go through Trips and 2024, and Porto's is there though it is in
     * the Trash. The root's is the root alone. Each is the path `getPath` gives for that folder alone.
     *
     * Edge cases:
     *
     * An ID that names no folder has no entry, and no ID at all runs no statement.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val year = folders.add("2024", trips.id)
    val List(lisbon, porto) = List("Lisbon", "Porto").map(folders.add(_, year.id)): @unchecked
    val work = folders.add("Work")
    testApp.service.library.deleteFolderById(porto.persistedId)
    val root = testContext.repository.rootFolderId
    val asked = Set(root) ++ List(trips, lisbon, porto, work).map(_.persistedId)

    val (paths, calls) = testApp.txManager.asReadOnly {
      var read = Map.empty[String, List[Folder]]
      val calls = StatementCall.during { read = folders.getPaths(asked + java.util.UUID.randomUUID.toString) }
      (read, calls)
    }

    calls.count(_.isRun) shouldBe 1
    def named(path: Folder*) = path.toList.map(folder => (folder.persistedId, folder.name))
    paths.view.mapValues(named(_*)).toMap shouldBe Map(
      root -> List((root, FieldConst.Folder.Name.ROOT)),
      trips.persistedId -> named(trips),
      lisbon.persistedId -> named(trips, year, lisbon),
      porto.persistedId -> named(trips, year, porto),
      work.persistedId -> named(work)
    )
    for (id <- asked) paths(id) shouldBe folders.getPath(id)

    testApp.txManager.asReadOnly(StatementCall.during(folders.getPaths(Set.empty) shouldBe Map())).count(_.isRun) shouldBe 0
  }

  test("A read of the folders past PostgreSQL's time limit is a query timeout") {

    /**
     * Setup:
     *
     * On PostgreSQL alone: the folder "Trips" holding "Lisbon", a read statement timeout of one second, and another connection
     * holding the `folder` table under an exclusive lock.
     *
     * Assertions:
     *
     * The read of Lisbon's path is cancelled at the time limit and fails with a `QueryTimeoutException`, which the results answer
     * as a search that took too long. So does a search of Trips, which reads the folders below it first.
     */
    // Only PostgreSQL cancels a read at its time limit
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val trips = testApp.service.folder.add("Trips")
    val lisbon = testApp.service.folder.add("Lisbon", trips.id)

    withSetting(Settings.DB_POSTGRES_READ_STATEMENT_TIMEOUT, "1") {
      testApp.txManager.withConnection(readOnly = false) {
        locking =>
          try {
            val stmt = locking.createStatement()
            try stmt.execute("LOCK TABLE folder IN ACCESS EXCLUSIVE MODE")
            finally stmt.close()

            intercept[QueryTimeoutException](testApp.service.folder.getPaths(Set(lisbon.persistedId)))
            intercept[QueryTimeoutException] {
              testApp.service.library.search(new SearchQuery(folderIds = Set(trips.persistedId)))
            }
          } finally locking.rollback()
      }
    }
  }

  test("Ensuring a path reuses the folders that exist, restores the recycled ones and adds the missing ones") {

    /**
     * Setup:
     *
     * Clients / Wedding / Ceremony / Vows, with Ceremony and Vows deleted.
     *
     * Assertions:
     *
     * Ensuring Wedding / Ceremony / Portraits under Clients reuses Wedding, restores Ceremony and adds Portraits. Ensuring it
     * again adds nothing, and ensuring no names gives the parent itself.
     *
     * Edge cases:
     *
     * A name differing only by case and surrounding spaces is the existing folder. Vows stays recycled.
     */
    val folders = testApp.service.folder
    val clients = folders.add("Clients")
    val wedding = folders.add("Wedding", clients.id)
    val ceremony = folders.add("Ceremony", wedding.id)
    val vows = folders.add("Vows", ceremony.id)
    testApp.service.library.deleteFolderById(ceremony.persistedId)
    folders.getById(ceremony.persistedId).isRecycled shouldBe true
    val before = folders.getAll.size

    val portraits = folders.ensurePath(clients.persistedId, Seq(" wedding ", "CEREMONY", "Portraits"))

    portraits.name shouldBe "Portraits"
    portraits.parentId shouldBe ceremony.persistedId
    folders.getPath(portraits.persistedId).map(_.persistedId) shouldBe List(
      clients.persistedId,
      wedding.persistedId,
      ceremony.persistedId,
      portraits.persistedId)
    folders.getById(ceremony.persistedId).isRecycled shouldBe false
    folders.getById(vows.persistedId).isRecycled shouldBe true
    folders.getAll.size shouldBe before + 1

    folders.ensurePath(clients.persistedId, Seq("Wedding", "Ceremony", "Portraits")).persistedId shouldBe portraits.persistedId
    folders.getAll.size shouldBe before + 1
    folders.ensurePath(clients.persistedId, Nil).persistedId shouldBe clients.persistedId
  }

  test("Ensuring a path refuses a name the folder rule refuses, and a parent that is no folder of the repository") {

    /**
     * Setup:
     *
     * A folder Clients.
     *
     * Assertions:
     *
     * A path with a name too long or of spaces alone fails validation, and nothing of it is added, not even the valid name
     * before. A parent that does not exist is not found.
     */
    val folders = testApp.service.folder
    val clients = folders.add("Clients")
    val before = folders.getAll.size

    intercept[ValidationException] {
      folders.ensurePath(clients.persistedId, Seq("Wedding", "x" * (Api.Constraints.MAX_FOLDER_NAME_LENGTH + 1)))
    }
    intercept[ValidationException] {
      folders.ensurePath(clients.persistedId, Seq("Wedding", "  "))
    }
    folders.getAll.size shouldBe before

    intercept[NotFoundException] {
      folders.ensurePath(java.util.UUID.randomUUID.toString, Seq("Wedding"))
    }
  }

  test("Two transactions ensuring one missing folder at once end up with one folder") {

    /**
     * Setup:
     *
     * An empty folder Clients. Two transactions ensure Wedding / Ceremony under it, the first held open until the second waits on
     * the name's lock.
     *
     * Assertions:
     *
     * Both return the same Ceremony under one Wedding: the second finds what the first created.
     *
     * Edge cases:
     *
     * Without the turn-taking the second would add Wedding itself and fail on the sibling-name unique index.
     */
    val folders = testApp.service.folder
    val clients = folders.add("Clients")
    val ensured = new java.util.concurrent.ConcurrentLinkedQueue[String]()

    def ensure(): Unit = ensured.add(folders.ensurePath(clients.persistedId, Seq("Wedding", "Ceremony")).persistedId): Unit

    contend(first = ensure(), second = ensure())

    ensured.size shouldBe 2
    ensured.toArray.distinct.length shouldBe 1
    childrenOf(clients.persistedId).map(_.name) shouldBe List("Wedding")
  }

  test("A folder renamed or moved into a name while a path through that name is ensured is the folder the path finds") {

    /**
     * Setup:
     *
     * Clients holding Draft, and Portraits elsewhere. A rename of Draft to Party is held open until an ensure of Party under
     * Clients waits on the name's lock; then the same with a move of Portraits into Clients against an ensure of Portraits.
     *
     * Assertions:
     *
     * Each ensured path is the renamed or moved folder, and Clients holds those two alone.
     *
     * Edge cases:
     *
     * Without the rename and move taking their turn on the name, the ensure would add a folder itself and fail on the
     * sibling-name unique index.
     */
    val folders = testApp.service.folder
    val clients = folders.add("Clients")
    val draft = folders.add("Draft", clients.id)
    val elsewhere = folders.add("Elsewhere")
    val portraits = folders.add("Portraits", elsewhere.id)
    val ensured = new java.util.concurrent.ConcurrentLinkedQueue[String]()

    def ensure(name: String): Unit = ensured.add(folders.ensurePath(clients.persistedId, Seq(name)).persistedId): Unit

    contend(first = folders.rename(draft.persistedId, "Party"): Unit, second = ensure("Party"))
    contend(first = folders.move(portraits.persistedId, clients.persistedId): Unit, second = ensure("Portraits"))

    ensured.toArray.toList shouldBe List(draft.persistedId, portraits.persistedId)
    childrenOf(clients.persistedId).map(_.name) shouldBe List("Party", "Portraits")
  }

  test("Two opposite moves of sibling folders at once leave no cycle: the second is refused") {

    /**
     * Setup:
     *
     * Two sibling folders, Alpha and Beta. A move of Alpha into Beta is held open until a move of Beta into Alpha waits on the
     * folder tree's lock.
     *
     * Assertions:
     *
     * The second move is refused as a move into the folder's own descendant, and the tree is Beta holding Alpha.
     *
     * Edge cases:
     *
     * Without the turn-taking on PostgreSQL, each move's ancestor check reads the tree before the other's write, both commit, and
     * the two folders are each other's parent.
     */
    val folders = testApp.service.folder
    val alpha = folders.add("Alpha")
    val beta = folders.add("Beta")

    contend(
      first = folders.move(alpha.persistedId, beta.persistedId): Unit,
      second = intercept[IllegalOperationException](folders.move(beta.persistedId, alpha.persistedId)): Unit
    )

    folders.getById(alpha.persistedId).parentId shouldBe beta.persistedId
    folders.getById(beta.persistedId).parentId shouldBe testContext.repository.rootFolderId
  }

  test("The recursive folder reads end on a cycle stored in the tree") {

    /**
     * Setup:
     *
     * Alpha holding Beta, with Alpha's parent then set to Beta in the database, so the two are each other's parent; Alpha's
     * parent is put back afterwards, as the bundle's database outlives the test.
     *
     * Assertions:
     *
     * Alpha's ancestors are Beta, its path Beta and then Alpha, alone and read with Beta's, and its folders all the way down Beta
     * and Alpha, each once: every read stops where the cycle closes.
     */
    val folders = testApp.service.folder
    val alpha = folders.add("Alpha")
    val beta = folders.add("Beta", alpha.id)
    def parentOfAlpha(parentId: String): Unit =
      testApp.txManager.withTransaction(update("UPDATE folder SET parent_id = ? WHERE id = ?", parentId, alpha.persistedId))
    parentOfAlpha(beta.persistedId)

    try {
      ending(folders.getAncestors(alpha.persistedId)).map(_.persistedId) shouldBe List(beta.persistedId)
      ending(folders.getPath(alpha.persistedId)).map(_.persistedId) shouldBe List(beta.persistedId, alpha.persistedId)
      ending(folders.getPaths(Set(alpha.persistedId, beta.persistedId))).view.mapValues(_.map(_.name)).toMap shouldBe
        Map(alpha.persistedId -> List("Beta", "Alpha"), beta.persistedId -> List("Alpha", "Beta"))
      ending(folders.getChildrenRecursive(alpha.persistedId)).map(_.persistedId).sorted shouldBe
        List(alpha.persistedId, beta.persistedId).sorted
    } finally parentOfAlpha(alpha.parentId)
  }

  test("A folder is neither added nor moved under a folder in the Trash") {

    /**
     * Setup:
     *
     * A deleted folder Trips, and a live folder Beach at the top level.
     *
     * Assertions:
     *
     * Adding a folder under Trips and moving Beach into it are both refused as illegal operations, and Beach stays where it was.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val beach = folders.add("Beach")
    testApp.service.library.deleteFolderById(trips.persistedId)

    intercept[IllegalOperationException](folders.add("Summer", trips.id))
    intercept[IllegalOperationException](folders.move(beach.persistedId, trips.persistedId))

    folders.getById(beach.persistedId).parentId shouldBe testContext.repository.rootFolderId
    folders.getAll.map(_.name) shouldNot contain("Summer")
  }

  test("The root's folders all the way down are every other folder, each once") {

    /**
     * Setup:
     *
     * The standard folder tree.
     *
     * Assertions:
     *
     * The root's recursive children are the tree's eight folders, without the root, each listed once.
     */
    val f = folderHierarchyFixture

    val all = testApp.service.folder.getChildrenRecursive(testContext.repository.rootFolderId).map(_.persistedId)

    all.sorted shouldBe List(
      f.folder1,
      f.folder1_1,
      f.folder1_1_1,
      f.folder1_1_1_1,
      f.folder1_1_1_2,
      f.folder1_2,
      f.folder2,
      f.folder2_1).map(_.persistedId).sorted
  }

  test("A folder added under the name of a deleted sibling is that sibling, restored") {

    /**
     * Setup:
     *
     * A folder Trips holding Beach, deleted, then a folder TRIPS added at the same level.
     *
     * Assertions:
     *
     * The add is Trips restored under the name as typed, not a duplicate: one live folder TRIPS at that level, with Trips' ID.
     *
     * Edge cases:
     *
     * Beach stays in the Trash: the restore is of the folder alone, as an import's is. Adding the name again is a duplicate.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val beach = folders.add("Beach", trips.id)
    testApp.service.library.deleteFolderById(trips.persistedId)

    val again = folders.add("TRIPS")

    again.persistedId shouldBe trips.persistedId
    again.isRecycled shouldBe false
    folders.getById(trips.persistedId).isRecycled shouldBe false
    folders.getById(trips.persistedId).name shouldBe "TRIPS"
    folders.getById(beach.persistedId).isRecycled shouldBe true
    folders.getTree().children.map(_.name) shouldBe List("TRIPS")

    intercept[DuplicateException](folders.add("Trips"))
  }

  test("A folder renamed or moved to the name of a deleted sibling takes it, and the sibling keeps its name in the Trash") {

    /**
     * Setup:
     *
     * Two top-level folders, Trips and Summer, both deleted; a live folder Holiday beside them, and Elsewhere holding a folder
     * SUMMER.
     *
     * Assertions:
     *
     * Holiday renamed to "trips" and SUMMER moved to the top level both succeed, and the top level shows the two folders with
     * their own IDs. The deleted Trips and Summer stay in the Trash under their names.
     *
     * Edge cases:
     *
     * Renaming Elsewhere to "Trips" afterwards is a duplicate: the live folder holds the name.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val summer = folders.add("Summer")
    val holiday = folders.add("Holiday")
    val elsewhere = folders.add("Elsewhere")
    val summerElsewhere = folders.add("SUMMER", elsewhere.id)
    testApp.service.library.deleteFolderById(trips.persistedId)
    testApp.service.library.deleteFolderById(summer.persistedId)

    folders.rename(holiday.persistedId, "trips")
    folders.move(summerElsewhere.persistedId, testContext.repository.rootFolderId)

    childrenOf(testContext.repository.rootFolderId).map(f => (f.persistedId, f.name)) shouldBe List(
      elsewhere.persistedId -> "Elsewhere",
      summerElsewhere.persistedId -> "SUMMER",
      holiday.persistedId -> "trips")
    List(trips -> "Trips", summer -> "Summer").foreach {
      case (deleted, name) =>
        val stored = folders.getById(deleted.persistedId)
        stored.isRecycled shouldBe true
        stored.name shouldBe name
    }

    intercept[DuplicateException](folders.rename(elsewhere.persistedId, "Trips"))
  }

  test("A folder that gave its name away comes back from the Trash under it when free, and numbered when not") {

    /**
     * Setup:
     *
     * A top-level folder Trips holding an asset, deleted, and a folder Holiday holding an asset, renamed to "Trips", which moves
     * the deleted Trips aside.
     *
     * Assertions:
     *
     * With the live folder renamed back to Holiday, restoring the first asset brings the first Trips back under its name. With
     * that Trips deleted again, Holiday renamed to "Trips" and deleted too, restoring the first asset brings the first Trips back
     * under its name once more, moving the deleted holder of the name aside. Restoring the second asset then brings Holiday's
     * folder back as "Trips (2)" beside the live Trips, with its asset in it. After each restore the restored folder holds its
     * name: adding the name again is a duplicate.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val root = testContext.repository.rootFolderId

    val first = folders.add("Trips")
    val firstAsset = testContext.persistAsset(folder = Some(first))
    library.deleteFolderById(first.persistedId)
    val second = folders.add("Holiday")
    val secondAsset = testContext.persistAsset(folder = Some(second))
    folders.rename(second.persistedId, "Trips")

    // The name free: the first Trips gets it back
    folders.rename(second.persistedId, "Holiday")
    library.restoreRecycledAssets(Set(firstAsset.persistedId))
    folders.getById(first.persistedId).name shouldBe "Trips"
    folders.getById(first.persistedId).isRecycled shouldBe false
    intercept[DuplicateException](folders.add("trips"))

    // The name held by a folder in the Trash: the restored folder takes it, the deleted holder moves aside
    library.deleteFolderById(first.persistedId)
    folders.rename(second.persistedId, "Trips")
    library.deleteFolderById(second.persistedId)
    library.restoreRecycledAssets(Set(firstAsset.persistedId))
    folders.getById(first.persistedId).name shouldBe "Trips"
    intercept[DuplicateException](folders.add("trips"))

    // The name held by a live folder: the restored folder comes back numbered
    library.restoreRecycledAssets(Set(secondAsset.persistedId))
    val restored = folders.getById(second.persistedId)
    restored.name shouldBe "Trips (2)"
    restored.isRecycled shouldBe false
    childrenOf(root).map(f => (f.persistedId, f.name)) shouldBe List(
      first.persistedId -> "Trips",
      second.persistedId -> "Trips (2)")
    testApp.service.asset.getById(secondAsset.persistedId).folderId shouldBe second.persistedId
    intercept[DuplicateException](folders.add("TRIPS (2)"))
  }

  test("Two restores at once of assets in a folder that gave its name away number it once") {

    /**
     * Setup:
     *
     * A top-level folder Trips holding two assets, deleted, and a folder Holiday renamed to "Trips", taking the name. A restore
     * of the first asset is held open until a restore of the second waits on it.
     *
     * Assertions:
     *
     * The deleted Trips comes back once, as "Trips (2)", holding both assets.
     *
     * Edge cases:
     *
     * Without the second restore waiting its turn and reading the folder again, it would number the folder the first had just
     * numbered once more, as "Trips (3)".
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips")
    val assets = List.fill(2)(testContext.persistAsset(folder = Some(trips)))
    library.deleteFolderById(trips.persistedId)
    val holiday = folders.add("Holiday")
    folders.rename(holiday.persistedId, "Trips")

    contend(
      first = library.restoreRecycledAssets(Set(assets.head.persistedId)): Unit,
      second = library.restoreRecycledAssets(Set(assets.last.persistedId)): Unit)

    childrenOf(testContext.repository.rootFolderId).map(f => (f.persistedId, f.name)) shouldBe List(
      holiday.persistedId -> "Trips",
      trips.persistedId -> "Trips (2)")
    assets.foreach(asset => testApp.service.asset.getById(asset.persistedId).isRecycled shouldBe false)
  }

  test("A restore under a folder deleted at the same time brings that folder back too") {

    /**
     * Setup:
     *
     * A top-level folder Trips holding a folder Beach, deleted alone with its asset. A delete of Trips is held open until a
     * restore of the asset waits on it.
     *
     * Assertions:
     *
     * The restore sees Trips in the Trash and brings it back with Beach and the asset, so no live folder is left under a folder
     * in the Trash.
     *
     * Edge cases:
     *
     * Without the restore taking the tree's turn, on PostgreSQL it reads Trips live before the delete commits, and Beach and the
     * asset come back under a Trips in the Trash.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips")
    val beach = folders.add("Beach", trips.id)
    val asset = testContext.persistAsset(folder = Some(beach))
    library.deleteFolderById(beach.persistedId)

    contend(
      first = library.deleteFolderById(trips.persistedId),
      second = library.restoreRecycledAssets(Set(asset.persistedId)): Unit)

    folders.getById(trips.persistedId).isRecycled shouldBe false
    folders.getById(beach.persistedId).isRecycled shouldBe false
    testApp.service.asset.getById(asset.persistedId).isRecycled shouldBe false
  }

  test("A folder in the Trash is neither renamed nor moved") {

    /**
     * Setup:
     *
     * A deleted folder Trips, as a dialog opened before the delete still offers it, and a folder Summer deleted beside it.
     *
     * Assertions:
     *
     * Renaming Trips to "Summer" and moving it into a live folder are both refused as illegal operations, and Summer keeps its
     * name in the Trash: adding a folder Summer restores it.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val summer = folders.add("Summer")
    val beach = folders.add("Beach")
    testApp.service.library.deleteFolderById(trips.persistedId)
    testApp.service.library.deleteFolderById(summer.persistedId)

    intercept[IllegalOperationException](folders.rename(trips.persistedId, "Summer"))
    intercept[IllegalOperationException](folders.move(trips.persistedId, beach.persistedId))

    folders.getById(trips.persistedId).parentId shouldBe testContext.repository.rootFolderId
    folders.add("Summer").persistedId shouldBe summer.persistedId
  }

  test("A folder added or moved under a folder deleted at the same time is refused") {

    /**
     * Setup:
     *
     * Folders Trips and Beach at the top level. Twice, a delete of Trips is held open until an add of Summer under it, then a
     * move of Beach into it, waits on it; Trips is restored between the two.
     *
     * Assertions:
     *
     * Both the add and the move are refused as illegal operations, and nothing is left under Trips.
     *
     * Edge cases:
     *
     * Without the add and the move taking the tree's turn, on PostgreSQL each reads Trips live before the delete commits, and
     * Summer or Beach is left live under a folder in the Trash.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips")
    val beach = folders.add("Beach")

    contend(
      first = library.deleteFolderById(trips.persistedId),
      second = intercept[IllegalOperationException](folders.add("Summer", trips.id)): Unit)
    folders.add("Trips").persistedId shouldBe trips.persistedId
    contend(
      first = library.deleteFolderById(trips.persistedId),
      second = intercept[IllegalOperationException](folders.move(beach.persistedId, trips.persistedId)): Unit
    )

    folders.getAll.filter(_.parentId == trips.persistedId) shouldBe Nil
  }

  test("A folder renamed while a move or a delete changes it is renamed as the change left it") {

    /**
     * Setup:
     *
     * Folders Clients and Archive at the top level, Draft under Clients, and under Archive a folder named Final, deleted. A move
     * of Draft into Archive is held open until a rename of Draft to Final waits on it; then a delete of Archive is held open
     * until a rename of Draft to Kept waits on it.
     *
     * Assertions:
     *
     * The first rename takes the name Final under Archive from the deleted sibling, which keeps its name in the Trash; the second
     * is refused as an illegal operation, and Draft keeps the name Final in the Trash.
     *
     * Edge cases:
     *
     * Without the rename taking the tree's turn, on PostgreSQL it reads Draft under Clients before the move commits, frees no
     * name under Archive and fails on `folder_02`; and it reads Draft live before the delete commits, and renames a folder in the
     * Trash.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val (clients, archive) = (folders.add("Clients"), folders.add("Archive"))
    val draft = folders.add("Draft", clients.id)
    val deleted = folders.add("Final", archive.id)
    library.deleteFolderById(deleted.persistedId)

    contend(
      first = folders.move(draft.persistedId, archive.persistedId): Unit,
      second = folders.rename(draft.persistedId, "Final"): Unit)
    val renamed = folders.getById(draft.persistedId)
    (renamed.parentId, renamed.name) shouldBe (archive.persistedId, "Final")
    folders.getById(deleted.persistedId).name shouldBe "Final"

    contend(
      first = library.deleteFolderById(archive.persistedId),
      second = intercept[IllegalOperationException](folders.rename(draft.persistedId, "Kept")): Unit)
    val inTrash = folders.getById(draft.persistedId)
    (inTrash.isRecycled, inTrash.name) shouldBe (true, "Final")
  }

  test("A folder that gave its name away comes back numbered even when its name's key is near its limit") {

    /**
     * Setup:
     *
     * A top-level folder named with 60 characters whose keys are 33 bytes each and 18 letters, a key of 1,998 bytes, holding an
     * asset, deleted; a live folder renamed to the same name then.
     *
     * Assertions:
     *
     * Restoring the asset brings the folder back numbered, its name shortened by as many letters as the number's key needs: "
     * (2)" would take the key past `NameKey.MAX_KEY_BYTES`, so two letters go.
     */
    val folders = testApp.service.folder
    val name = longKeyName(60) + "x" * 18
    NameKey.of(name).getBytes(java.nio.charset.StandardCharsets.UTF_8).length shouldBe 1998
    val trips = folders.add(name)
    val asset = testContext.persistAsset(folder = Some(trips))
    testApp.service.library.deleteFolderById(trips.persistedId)
    folders.rename(folders.add("Holiday").persistedId, name)

    testApp.service.library.restoreRecycledAssets(Set(asset.persistedId))

    folders.getById(trips.persistedId).name shouldBe longKeyName(60) + "x" * 16 + " (2)"
  }

  test("A deleted folder is deleted for good once its assets are purged") {

    /**
     * Setup:
     *
     * A folder Trips holding 10 assets, deleted, and the Trash then purged, the purge queue deleting every asset of it.
     *
     * Assertions:
     *
     * The purge leaves the folder recycled. The sweep of spent folders then deletes it and answers one: its ID is not found.
     *
     * Edge cases:
     *
     * A second sweep finds nothing to delete.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val assets = List.fill(10)(testContext.insertAsset(testContext.makeAsset(folder = Some(trips))))

    deleteAndPurge(trips)

    assets.foreach(asset => intercept[NotFoundException](testApp.service.asset.getById(asset.persistedId)))
    folders.getById(trips.persistedId).isRecycled shouldBe true

    folders.deleteSpent() shouldBe 1

    intercept[NotFoundException](folders.getById(trips.persistedId))
    folders.deleteSpent() shouldBe 0
  }

  test("A folder that was empty when it was deleted is deleted for good") {

    /**
     * Setup:
     *
     * A folder Trips with nothing in it, deleted.
     *
     * Assertions:
     *
     * The sweep deletes it.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    testApp.service.library.deleteFolderById(trips.persistedId)

    folders.deleteSpent() shouldBe 1

    intercept[NotFoundException](folders.getById(trips.persistedId))
  }

  test("A deleted folder tree whose assets are purged is deleted for good in one sweep") {

    /**
     * Setup:
     *
     * Trips holding 2024, which holds Lisbon and Porto, with an asset in each folder but Porto. Trips is deleted and the Trash
     * purged.
     *
     * Assertions:
     *
     * One sweep deletes all four folders, though Trips and 2024 each hold a folder when it starts: the root alone is left.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val year = folders.add("2024", trips.id)
    val lisbon = folders.add("Lisbon", year.id)
    folders.add("Porto", year.id)
    for (folder <- List(trips, year, lisbon)) testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))
    deleteAndPurge(trips)

    folders.deleteSpent() shouldBe 4

    folders.getAll.map(_.persistedId) shouldBe List(testContext.repository.rootFolderId)
  }

  test("A deleted folder is kept while an asset is in it, marked for purging included, and so are the folders above it") {

    /**
     * Setup:
     *
     * Trips holding Lisbon and Porto, with one asset each, and Faro, which is empty. Trips is deleted, and Porto's asset is then
     * marked for purging, as a purge leaves it until the purge queue takes it.
     *
     * Assertions:
     *
     * The sweep deletes Faro alone: Lisbon has an asset in the Trash, Porto one still to be purged, and Trips is above both. Once
     * Porto's asset is purged, the sweep deletes Porto alone.
     *
     * Edge cases:
     *
     * Restoring Lisbon's asset after the two sweeps brings back Lisbon and Trips, the same folders, with the asset in Lisbon.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips")
    val List(lisbon, porto, faro) = List("Lisbon", "Porto", "Faro").map(folders.add(_, trips.id)): @unchecked
    val List(inLisbon, inPorto) =
      List(lisbon, porto).map(folder => testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))): @unchecked
    library.deleteFolderById(trips.persistedId)
    testApp.service.asset.updateById(inPorto.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))

    folders.deleteSpent() shouldBe 1
    recycled shouldBe Set("Trips", "Lisbon", "Porto")
    intercept[NotFoundException](folders.getById(faro.persistedId))

    library.deletePurgedAsset(inPorto.persistedId)

    folders.deleteSpent() shouldBe 1
    recycled shouldBe Set("Trips", "Lisbon")

    library.restoreRecycledAssets(Set(inLisbon.persistedId))

    for (folder <- List(trips, lisbon)) folders.getById(folder.persistedId).isRecycled shouldBe false
    testApp.service.asset.getById(inLisbon.persistedId).folderId shouldBe lisbon.persistedId
    folders.deleteSpent() shouldBe 0
  }

  test("A deleted folder a Watch folder imports into is kept, with the folders above it, until the Watch folder is removed") {

    /**
     * Setup:
     *
     * Trips holding Scans, the destination of a Watch folder, and Lisbon. Trips is deleted.
     *
     * Assertions:
     *
     * The sweep deletes Lisbon alone. Once the Watch folder is removed, it deletes Scans and Trips.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val scans = folders.add("Scans", trips.id)
    folders.add("Lisbon", trips.id)
    switchContextUser(testContext.persistAdmin())
    val directory = Files.createTempDirectory("altitude-watched")

    try {
      val watchFolder = testApp.service.watchFolder.add(WatchFolderSpec("Scanner", directory.toString, scans.id))
      testApp.service.library.deleteFolderById(trips.persistedId)

      folders.deleteSpent() shouldBe 1
      recycled shouldBe Set("Trips", "Scans")

      testApp.service.watchFolder.remove(watchFolder.persistedId)

      folders.deleteSpent() shouldBe 2
      recycled shouldBe Set()
    } finally Files.delete(directory)
  }

  test("The sweep of spent folders keeps the top folder of an External folder, and deletes an empty one below it") {

    /**
     * Setup:
     *
     * An External folder whose top folder holds an empty folder of it. Both folders are in the Trash, as a write of their rows
     * leaves them.
     *
     * Assertions:
     *
     * The sweep deletes the folder below alone, as the External folder refers to its top folder.
     */
    val folders = testApp.service.folder
    switchContextUser(testContext.persistAdmin())
    val directory = Files.createTempDirectory("altitude-external")

    try {
      val archive = testApp.service.externalFolder.add(ExternalFolderSpec("Archive", directory.toString))
      val below = folders.add(Folder(name = "Lisbon", parentId = archive.folderId, externalFolderId = archive.id))
      testApp.txManager.withTransaction {
        for (folder <- List(below.persistedId, archive.folderId))
          testApp.DAO.folder.updateById(folder, Map(FieldConst.Folder.IS_RECYCLED -> true)) shouldBe 1
      }

      folders.deleteSpent() shouldBe 1
      recycled shouldBe Set("Archive")
    } finally Files.delete(directory)
  }

  test("The sweep of spent folders leaves every live folder, an empty one and the root included") {

    /**
     * Setup:
     *
     * Trips holding Lisbon, with an asset, and Porto, empty; Notes, an empty Triaged folder; and Gone, deleted.
     *
     * Assertions:
     *
     * The sweep deletes Gone alone. Every other folder, and the root, is as it was.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val lisbon = folders.add("Lisbon", trips.id)
    folders.add("Porto", trips.id)
    folders.add("Notes", fromTriage = true)
    testContext.insertAsset(testContext.makeAsset(folder = Some(lisbon)))
    def stored = folders.getAll.map(folder => (folder.name, folder.persistedId, folder.isRecycled, folder.isTriaged)).toSet
    val live = stored
    testApp.service.library.deleteFolderById(folders.add("Gone").persistedId)

    folders.deleteSpent() shouldBe 1

    stored shouldBe live
    live.map(_._1) shouldBe Set(FieldConst.Folder.Name.ROOT, "Trips", "Lisbon", "Porto", "Notes")
  }

  test("The name of a folder deleted for good makes a new folder when it is added again, a Triaged one in Triage") {

    /**
     * Setup:
     *
     * Trips and Work, added in Browse, both deleted and then deleted for good by the sweep. Trips is added again in Browse, and
     * Work in Triage.
     *
     * Assertions:
     *
     * Each is a new folder, with an ID of its own, and not adopted. Trips is a folder of Browse, and Work a Triaged folder, as
     * any other folder added in Triage, where a deleted folder of Browse would come back as one.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips")
    val work = folders.add("Work")
    for (folder <- List(trips, work)) testApp.service.library.deleteFolderById(folder.persistedId)
    folders.deleteSpent() shouldBe 2

    val tripsAgain = folders.addOrAdopt("Trips")
    val workAgain = folders.addOrAdopt("Work", fromTriage = true)

    folders.getAll.map(_.persistedId).toSet.intersect(Set(trips.persistedId, work.persistedId)) shouldBe Set()
    (tripsAgain.adopted, tripsAgain.row.isTriaged) shouldBe (false, false)
    (workAgain.adopted, workAgain.row.isTriaged) shouldBe (false, true)
    triaged shouldBe Set("Work")
  }

  test("The sweep of one Library's spent folders leaves another's") {

    /**
     * Setup:
     *
     * A deleted folder Trips with nothing in it in each of two Libraries, the second one's also the destination of a closed
     * Import.
     *
     * Assertions:
     *
     * The sweep of the first Library deletes its Trips and leaves every row of the second as it was. The sweep of the second then
     * deletes that one's.
     */
    val folders = testApp.service.folder
    val first = testContext.repository
    testApp.service.library.deleteFolderById(folders.add("Trips").persistedId)

    val second = testContext.persistRepository()
    switchContextRepo(second)
    val theirs = folders.add("Trips")
    testApp.service.imports.close(testApp.service.imports.open(ImportSource.Upload, destFolderId = theirs.id).persistedId)
    testApp.service.library.deleteFolderById(theirs.persistedId)
    val before = testContext.rowsOf(second)

    switchContextRepo(first)
    folders.deleteSpent() shouldBe 1

    testContext.rowsOf(second) shouldBe before
    switchContextRepo(second)
    folders.deleteSpent() shouldBe 1
    folders.getAll.map(_.persistedId) shouldBe List(second.rootFolderId)
  }

  test("The sweep of every Library's spent folders goes on past a Library whose sweep fails, and does not throw") {

    /**
     * Setup:
     *
     * Three Libraries, beside those that other tests left, each with a deleted folder Trips with nothing in it. The database
     * refuses to delete the one of the second Library in the order they are swept in.
     *
     * Assertions:
     *
     * The sweep of them all returns. Trips is gone from the first Library and from the third, and still in the Trash of the
     * second, whose failure is one ERROR line that names the Library. The context is the Library it was.
     *
     * Edge cases:
     *
     * Once the database allows the delete, the next sweep of them all deletes the second's too.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val caller = testContext.repository
    val three = List(caller, testContext.persistRepository(), testContext.persistRepository()).map(_.persistedId)
    val swept = testApp.service.repository.getAll.filter(repository => three.contains(repository.persistedId))
    val spent = swept.map {
      repository =>
        switchContextRepo(repository)
        val trips = folders.add("Trips")
        library.deleteFolderById(trips.persistedId)
        trips.persistedId
    }
    switchContextRepo(caller)
    def left: List[Set[String]] = swept.map {
      repository =>
        switchContextRepo(repository)
        try recycled
        finally switchContextRepo(caller)
    }
    left shouldBe List(Set("Trips"), Set("Trips"), Set("Trips"))

    val allowDeleting = refuse("DELETE", "folder", spent(1))
    val lines =
      try LoggedLine.during(library.deleteSpentFolders())
      finally allowDeleting()

    left shouldBe List(Set(), Set("Trips"), Set())
    lines.filter(line => line.level == Level.ERROR && line.message.contains("spent folders")).map(_.message) shouldBe
      List(s"Deleting the spent folders failed. Repo: ${swept(1).name}")
    RequestContext.getRepository.persistedId shouldBe caller.persistedId

    library.deleteSpentFolders()

    left shouldBe List(Set(), Set(), Set())
  }

  test("A sweep of spent folders runs as many statements for a wide or a deep tree as for one folder") {

    /**
     * Setup:
     *
     * A folder with a closed Import into it, deleted and swept. Then the same with a folder that holds 20 others, and with one at
     * the top of a tree 10 folders deep, a closed Import into each folder.
     *
     * Assertions:
     *
     * Each of the three sweeps runs as many statements, none of them a batch, which would run one for each of its rows: the
     * tree's turn, which imports and moves wait for, is held while they run.
     */
    val folders = testApp.service.folder
    def sweeping(tree: List[Folder]): Seq[StatementCall] = {
      for (folder <- tree)
        testApp.service.imports.close(testApp.service.imports.open(ImportSource.Upload, destFolderId = folder.id).persistedId)
      testApp.service.library.deleteFolderById(tree.head.persistedId)
      testApp.txManager.withTransaction {
        StatementCall.during(folders.deleteSpent() shouldBe tree.size).filter(_.isRun)
      }
    }
    val trips = folders.add("Trips")
    val work = folders.add("Work")
    val wide = work :: List.tabulate(20)(n => folders.add(s"Work $n", work.id))
    val deep = List.iterate(folders.add("Deep"), 10)(above => folders.add("Deeper", above.id))

    val sweeps = List(List(trips), wide, deep).map(sweeping)

    sweeps.map(_.size).distinct.size shouldBe 1
    sweeps.flatten.count(_.method == "executeBatch") shouldBe 0
  }

  test("The tables that refer to a folder are the five the sweep of spent folders asks") {

    /**
     * Setup:
     *
     * The foreign keys to `folder` in the database's own catalog, each by its table and its column beside `repository_id`.
     *
     * Assertions:
     *
     * They are an asset's folder, a folder's parent, the destinations of a Watch folder and of an Import, and the top folder of
     * an External folder: those `FolderDao.getSpent` asks before a folder is deleted. A new reference to a folder fails here, and
     * has to be asked there, rather than fail the sweep.
     */
    val keys = testApp.dataSourceType match {
      case Const.DbEngineName.POSTGRES =>
        """SELECT c.conrelid::regclass::text AS referring, a.attname::text AS key_column
          |  FROM pg_constraint c
          |  JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
          | WHERE c.contype = 'f' AND c.confrelid = 'folder'::regclass""".stripMargin
      case _ =>
        """SELECT m.name AS referring, k."from" AS key_column
          |  FROM sqlite_master m
          |  JOIN pragma_foreign_key_list(m.name) k
          | WHERE m.type = 'table' AND k."table" = 'folder'""".stripMargin
    }

    val references = testApp.txManager.asReadOnly(query(keys)).map(row => s"${row("referring")}.${row("key_column")}")

    references.filterNot(_.endsWith(s".${FieldConst.REPO_ID}")).sorted shouldBe List(
      "asset.folder_id",
      "external_folder.folder_id",
      "folder.parent_id",
      "import.dest_folder_id",
      "import_watch_folder.dest_folder_id")
  }

  test("The sweep of spent folders waits for a restore under way, and keeps the folder it brought back") {

    /**
     * Setup:
     *
     * On PostgreSQL, Trips and Work, both empty and deleted. An add of Trips, which restores it, is held open until a sweep waits
     * on it. Then an asset is put in Trips, which is deleted, and a restore of the asset is held open until a sweep waits on it.
     *
     * Assertions:
     *
     * The first sweep deletes Work alone, the second nothing: Trips is live after both, the same folder, with its asset in it.
     *
     * Edge cases:
     *
     * Without the sweep taking the tree's turn, the first would read Trips as spent before the add commits, wait on its row and
     * then delete the folder the add had brought back; the second would end without waiting.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips")
    val work = folders.add("Work")
    for (folder <- List(trips, work)) library.deleteFolderById(folder.persistedId)

    whileHolding(folders.add("Trips"): Unit)(() => folders.deleteSpent() shouldBe 1)

    folders.getById(trips.persistedId).isRecycled shouldBe false
    intercept[NotFoundException](folders.getById(work.persistedId))

    val asset = testContext.insertAsset(testContext.makeAsset(folder = Some(trips)))
    library.deleteFolderById(trips.persistedId)

    whileHolding(library.restoreRecycledAssets(Set(asset.persistedId)): Unit)(() => folders.deleteSpent() shouldBe 0)

    folders.getById(trips.persistedId).isRecycled shouldBe false
    testApp.service.asset.getById(asset.persistedId).folderId shouldBe trips.persistedId
  }

  /**
   * Deletes the folder and purges the Trash, as its own button does, then waits until the purge queue has deleted every asset
   * that was marked for purging
   */
  private def deleteAndPurge(folder: Folder): Unit = {
    testApp.service.library.deleteFolderById(folder.persistedId)
    testApp.service.library.purgeRecycleBin()
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(100, Millis))) {
      testApp.service.asset.getPurgePending.size shouldBe 0
    }
  }

  /**
   * The live children of the folder, Triaged folders among them, sorted by name, as the folder tree asked for every folder has
   * them; none for a folder not in it
   */
  private def childrenOf(folderId: String): List[Folder] = {
    def find(node: Folder): Option[Folder] =
      if (node.persistedId == folderId) Some(node) else node.children.view.flatMap(find).headOption
    find(testApp.service.folder.getTree(showTriaged = true)).map(_.children).getOrElse(Nil)
  }

  /**
   * Runs `read` in a read transaction of its own, cancelling its statement after ten seconds, so a recursion that never ends
   * fails the test instead of hanging the suite
   */
  private def ending[T](read: => T): T = testApp.txManager.asReadOnly(cancelledAfterTenSeconds(read))

  /** [[ending]] for a write, in a write transaction of its own */
  private def endingWrite[T](write: => T): T = testApp.txManager.withTransaction(cancelledAfterTenSeconds(write))

  /** Runs `statement` on the transaction's connection, cancelling it after ten seconds */
  private def cancelledAfterTenSeconds[T](statement: => T): T = {
    val conn = RequestContext.getConn
    val cancel: Signaler = (_: Thread) =>
      testApp.dataSourceType match {
        case Const.DbEngineName.POSTGRES => conn.unwrap(classOf[org.postgresql.core.BaseConnection]).cancelQuery()
        case _ => conn.unwrap(classOf[org.sqlite.SQLiteConnection]).getDatabase.interrupt()
      }
    failAfter(Span(10, Seconds))(statement)(using cancel)
  }
}
