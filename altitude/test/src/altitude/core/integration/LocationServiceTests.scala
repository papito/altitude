package altitude.core.integration

import altitude.test.StatementCall
import altitude.test.TestContext
import java.util.Locale
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ shouldBe, shouldEqual }

import scala.util.Random

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.LibraryChange
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.models.Repository
import altitude.core.util.SearchQuery

@DoNotDiscover class LocationServiceTests(override val testApp: Altitude) extends Stacks with WholeSearches {

  private val paris = (48.8566, 2.3522)

  private def addLocation(name: String, categoryId: Option[String] = None): Location =
    testApp.service.location.addLocation(name, paris._1, paris._2, categoryId)

  private def locationCounts: Map[String, Int] =
    testApp.service.location.getAll.map(location => location.persistedId -> location.numOfAssets).toMap

  private def listedNames: List[String] = testApp.service.location.getAll.map(_.name)

  /** Whether the row is stored as a Triaged Location */
  private def isTriaged(location: Location): Boolean =
    (testApp.service.location.getById(location.persistedId): Location).isTriaged

  /** The names of the context repository's Triaged Locations, Categories among them */
  private def triaged: Set[String] = testApp.service.location.getAll.filter(_.isTriaged).map(_.name).toSet

  /** A triaged asset in no folder, with no file */
  private def triagedAsset(): Asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))

  test("Location and Category names are trimmed and cannot be empty") {

    /**
     * Setup:
     *
     * Location and category names that are empty, whitespace only, and padded with spaces; Locations are pinned at Paris.
     *
     * Assertions:
     *
     * Empty and blank names are rejected for both kinds, and a padded name is stored trimmed. A Location is stored with its pin,
     * a category without one.
     *
     * Edge cases:
     *
     * A name made only of spaces and a tab.
     */
    intercept[ValidationException] {
      addLocation("")
    }
    intercept[ValidationException] {
      addLocation(" \t ")
    }
    intercept[ValidationException] {
      testApp.service.location.addCategory("  ")
    }

    val location: Location = addLocation("  Eiffel Tower  ")
    location.name shouldEqual "Eiffel Tower"
    location.kind shouldEqual LocationKind.Location
    location.latitude shouldEqual Some(paris._1)
    location.longitude shouldEqual Some(paris._2)

    val category: Location = testApp.service.location.addCategory("  France  ")
    category.name shouldEqual "France"
    category.kind shouldEqual LocationKind.Category
    category.latitude shouldEqual None
    category.longitude shouldEqual None
  }

  test("Locations and Categories store the triaged flag and default to false") {

    /**
     * Setup:
     *
     * A category and a Location under it added by name, and a category and a top-level Location added as models that carry the
     * triaged flag.
     *
     * Assertions:
     *
     * The first two are read back not triaged and the last two triaged, each by its ID and in the list of Locations, so the two
     * reads of a `location` row agree.
     */
    val locations = testApp.service.location
    val category: Location = locations.addCategory("France")
    val location: Location = addLocation("Paris", categoryId = Some(category.persistedId))
    val triagedCategory: Location = locations.add(Location(name = "Italy", kind = LocationKind.Category, isTriaged = true))
    val triagedLocation: Location = locations.add(
      Location(
        name = "Rome",
        kind = LocationKind.Location,
        latitude = Some(paris._1),
        longitude = Some(paris._2),
        isTriaged = true))

    val listed = locations.getAll.map(row => row.persistedId -> row.isTriaged).toMap

    for (row <- List(category, location)) {
      row.isTriaged shouldBe false
      (locations.getById(row.persistedId): Location).isTriaged shouldBe false
      listed(row.persistedId) shouldBe false
    }

    for (row <- List(triagedCategory, triagedLocation)) {
      row.isTriaged shouldBe true
      (locations.getById(row.persistedId): Location).isTriaged shouldBe true
      listed(row.persistedId) shouldBe true
    }
  }

  test("A Location and a Category added in Triage are triaged, and those added in Browse are not") {

    /**
     * Setup:
     *
     * The Category Italy and the Location Rome under it, both added in Triage; the Category France and the Location Paris, both
     * added in Browse, Paris without saying where it is added from; and the Location Lyon added in Triage under France.
     *
     * Assertions:
     *
     * Italy, Rome and Lyon are returned and stored triaged; France and Paris are not, so an add that does not say counts as made
     * in Browse.
     *
     * Edge cases:
     *
     * A Triaged Location under a Category of Browse leaves the Category as it is: France is not triaged.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    val rome = locations.addLocation("Rome", paris._1, paris._2, Some(italy.persistedId), fromTriage = true)
    val france = locations.addCategory("France", fromTriage = false)
    val parisLocation = addLocation("Paris")
    val lyon = locations.addLocation("Lyon", paris._1, paris._2, Some(france.persistedId), fromTriage = true)

    for (row <- List(italy, rome, lyon)) withClue(s"${row.name}: ") {
      row.isTriaged shouldBe true
      isTriaged(row) shouldBe true
    }

    for (row <- List(france, parisLocation)) withClue(s"${row.name}: ") {
      row.isTriaged shouldBe false
      isTriaged(row) shouldBe false
    }
  }

  test("Adding a Location in Browse adopts a Triaged Location with the same name and preserves its pin and Category") {

    /**
     * Setup:
     *
     * Added in Triage: the Category Italy, and Rome and Milan under it, Rome pinned at 41.9, 12.5. Added in Browse: the Category
     * France. ROME is then added in Browse under France, pinned at Paris.
     *
     * Assertions:
     *
     * The add returns Rome itself as adopted, no longer triaged, under its own name, with the pin and the Category it had, and
     * adds no row. Italy, its Category, is no longer triaged either.
     *
     * Edge cases:
     *
     * Milan, another Location of Italy, stays triaged. Adding the name in Browse once more is a plain duplicate, with no mention
     * of Triage.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId), fromTriage = true)
    val milan = locations.addLocation("Milan", 45.46, 9.19, Some(italy.persistedId), fromTriage = true)
    val france = locations.addCategory("France")
    val before = locations.getAll.size

    val added = locations.addOrAdoptLocation("ROME", paris._1, paris._2, Some(france.persistedId))

    added.adopted shouldBe true
    added.row.persistedId shouldBe rome.persistedId
    added.row.isTriaged shouldBe false
    locations.getAll.size shouldBe before
    val stored: Location = locations.getById(rome.persistedId)
    stored.name shouldBe "Rome"
    stored.latitude shouldBe Some(41.9)
    stored.longitude shouldBe Some(12.5)
    stored.categoryId shouldBe Some(italy.persistedId)
    stored.isTriaged shouldBe false
    isTriaged(italy) shouldBe false
    isTriaged(milan) shouldBe true

    intercept[DuplicateException](addLocation("Rome")).message shouldBe None
  }

  test("Adding a Category in Browse adopts a Triaged Category with the same name and leaves its Locations triaged") {

    /**
     * Setup:
     *
     * The Category Spain and the Location Madrid under it, both added in Triage. SPAIN is then added as a Category in Browse.
     *
     * Assertions:
     *
     * The add returns Spain itself as adopted, under its own name and no longer triaged, and adds no row.
     *
     * Edge cases:
     *
     * Madrid stays triaged: a Category of Browse may hold a Triaged Location. A new Category added in Browse is returned as not
     * adopted.
     */
    val locations = testApp.service.location
    val spain = locations.addCategory("Spain", fromTriage = true)
    val madrid = locations.addLocation("Madrid", 40.4, -3.7, Some(spain.persistedId), fromTriage = true)

    val added = locations.addOrAdoptCategory("SPAIN")

    added.adopted shouldBe true
    added.row.persistedId shouldBe spain.persistedId
    added.row.name shouldBe "Spain"
    added.row.isTriaged shouldBe false
    isTriaged(spain) shouldBe false
    isTriaged(madrid) shouldBe true
    listedNames shouldEqual List("Spain", "Madrid")

    locations.addOrAdoptCategory("Portugal").adopted shouldBe false
  }

  test("Triage reports duplicate triaged names, and Browse reports them when the entity types differ") {

    /**
     * Setup:
     *
     * The Location Rome and the Category Italy, both added in Triage, and the Location Paris, added in Browse.
     *
     * Assertions:
     *
     * In Triage, which lists them, adding a Location under Rome's name or a Category under Italy's is a duplicate. In Browse,
     * adding a Category under Rome's name or a Location under Italy's is a duplicate too: a row is adopted only by an add of its
     * own kind. Each refusal says a Triaged Location, or a Triaged Category, holds the name. Renaming Paris to either name is
     * refused with the same words.
     *
     * Edge cases:
     *
     * Adding or renaming to Paris' name, a Location of Browse, is a duplicate that does not mention Triage. Rome and Italy are
     * still triaged and nothing was added or renamed. Rome can be renamed to its own name in another case and stays triaged.
     */
    val locations = testApp.service.location
    val rome = locations.addLocation("Rome", 41.9, 12.5, fromTriage = true)
    val italy = locations.addCategory("Italy", fromTriage = true)
    val parisLocation = addLocation("Paris")
    val locationHeld = Some(Const.Msg.Err.LOCATION_NAME_TRIAGED)
    val categoryHeld = Some(Const.Msg.Err.CATEGORY_NAME_TRIAGED)
    def refused(f: => Any): Option[String] = intercept[DuplicateException](f).message

    refused(locations.addLocation("ROME", paris._1, paris._2, fromTriage = true)) shouldBe locationHeld
    refused(locations.addCategory("ITALY", fromTriage = true)) shouldBe categoryHeld
    refused(locations.addCategory("rome")) shouldBe locationHeld
    refused(addLocation("italy")) shouldBe categoryHeld
    refused(locations.rename(parisLocation.persistedId, "rome")) shouldBe locationHeld
    refused(locations.rename(parisLocation.persistedId, "italy")) shouldBe categoryHeld

    refused(addLocation("PARIS")) shouldBe None
    refused(locations.addCategory("paris", fromTriage = true)) shouldBe None
    refused(locations.rename(rome.persistedId, "paris")) shouldBe None

    isTriaged(rome) shouldBe true
    isTriaged(italy) shouldBe true
    listedNames shouldEqual List("Italy", "Paris", "Rome")

    locations.rename(rome.persistedId, "ROME")
    (locations.getById(rome.persistedId): Location).name shouldBe "ROME"
    isTriaged(rome) shouldBe true
  }

  test("Entering Browse clears the triaged flag on Locations and Categories and updates only flagged rows") {

    /**
     * Setup:
     *
     * Added in Triage: the Category Italy holding Rome and Milan, the top-level Location Oslo and the empty Category Nordics.
     * Added in Browse: the Category France, holding Lyon added in Triage. A second repository holds a Triaged Location of its
     * own. Rome and Lyon enter Browse.
     *
     * Assertions:
     *
     * Three rows are written and are no longer triaged: Rome, Italy above it, and Lyon. `enterBrowse` answers their IDs, but not
     * that of France, which was never triaged. Milan, Oslo and Nordics, neither named nor the Category of a named Location, stay
     * triaged.
     *
     * Edge cases:
     *
     * Entering again writes nothing, as do no Locations at all, an unknown ID and the other repository's Location, which stays
     * triaged. A Category entering by its own ID enters alone.
     */
    val locations = testApp.service.location
    val firstRepo: Repository = testContext.repository
    val italy = locations.addCategory("Italy", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId), fromTriage = true)
    locations.addLocation("Milan", 45.46, 9.19, Some(italy.persistedId), fromTriage = true)
    locations.addLocation("Oslo", 59.9, 10.7, fromTriage = true)
    val nordics = locations.addCategory("Nordics", fromTriage = true)
    val france = locations.addCategory("France")
    val lyon = locations.addLocation("Lyon", 45.76, 4.84, Some(france.persistedId), fromTriage = true)

    val secondRepo: Repository = testContext.persistRepository()
    switchContextRepo(secondRepo)
    val foreign = locations.addLocation("Foreign", 1.0, 2.0, fromTriage = true)
    switchContextRepo(firstRepo)

    val entering = Set(rome.persistedId, lyon.persistedId)
    locations.enterBrowse(entering) shouldBe entering + italy.persistedId

    triaged shouldBe Set("Milan", "Oslo", "Nordics")
    isTriaged(france) shouldBe false

    locations.enterBrowse(entering) shouldBe Set.empty
    locations.enterBrowse(Set.empty) shouldBe Set.empty
    locations.enterBrowse(Set(java.util.UUID.randomUUID.toString, foreign.persistedId)) shouldBe Set.empty
    triaged shouldBe Set("Milan", "Oslo", "Nordics")

    locations.enterBrowse(Set(nordics.persistedId)) shouldBe Set(nordics.persistedId)
    triaged shouldBe Set("Milan", "Oslo")

    switchContextRepo(secondRepo)
    isTriaged(foreign) shouldBe true
  }

  test("Adding a Location in Browse to a Triaged Category brings the Category into Browse") {

    /**
     * Setup:
     *
     * The Categories Italy and Spain, added in Triage. Rome is added in Triage under Italy, and then Milan in Browse under Italy.
     *
     * Assertions:
     *
     * Milan is a Location of Browse and Italy is no longer triaged, so no Location of Browse is in a triaged Category.
     *
     * Edge cases:
     *
     * The add made in Triage took nothing into Browse: Italy, Spain and Rome were all still triaged after it. Rome, another
     * Location of Italy, and Spain stay triaged.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    locations.addCategory("Spain", fromTriage = true)

    locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId), fromTriage = true)
    triaged shouldBe Set("Italy", "Spain", "Rome")

    val milan = locations.addLocation("Milan", 45.46, 9.19, Some(italy.persistedId))

    milan.isTriaged shouldBe false
    triaged shouldBe Set("Spain", "Rome")
  }

  test("Moving a Browse Location into a Triaged Category brings the Category into Browse") {

    /**
     * Setup:
     *
     * Added in Triage: the Categories Italy and Spain and the top-level Location Rome. Added in Browse: the top-level Location
     * Paris. Rome is moved into Italy, then Paris into Italy, and then Rome into Spain.
     *
     * Assertions:
     *
     * Paris' move takes Italy into Browse: Italy is no longer triaged, and Paris is in it.
     *
     * Edge cases:
     *
     * A Triaged Location moved stays triaged and takes no Category into Browse: Italy was still triaged with Rome in it, and
     * Spain is with Rome moved there. Rome is still triaged throughout.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    val spain = locations.addCategory("Spain", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, fromTriage = true)
    val parisLocation = addLocation("Paris")

    locations.moveToCategory(rome.persistedId, Some(italy.persistedId))
    triaged shouldBe Set("Italy", "Spain", "Rome")

    val moved = locations.moveToCategory(parisLocation.persistedId, Some(italy.persistedId))

    (moved.categoryId, moved.isTriaged) shouldBe (Some(italy.persistedId), false)
    (locations.getById(parisLocation.persistedId): Location).categoryId shouldBe Some(italy.persistedId)
    triaged shouldBe Set("Spain", "Rome")

    locations.moveToCategory(rome.persistedId, Some(spain.persistedId)).isTriaged shouldBe true
    triaged shouldBe Set("Spain", "Rome")
  }

  test("A sorted asset added to a Triaged Location takes it and its Category into Browse") {

    /**
     * Setup:
     *
     * The Category Italy holding Rome and Milan, all added in Triage; a triaged asset, a sorted asset, and a sorted asset in the
     * Trash. Rome is given the triaged asset, then the asset in the Trash with an ID no asset has, and then the triaged and the
     * sorted asset together.
     *
     * Assertions:
     *
     * The last add counts only the sorted asset and takes Rome and Italy into Browse: neither is triaged after it.
     *
     * Edge cases:
     *
     * Adding only triaged assets leaves the flag: Rome and Italy were still triaged with the triaged asset in Rome. An asset in
     * the Trash is not added, so a sorted one there takes nothing into Browse. Milan, which holds nothing, stays triaged.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId), fromTriage = true)
    locations.addLocation("Milan", 45.46, 9.19, Some(italy.persistedId), fromTriage = true)
    val inTriage = triagedAsset()
    val sorted = testContext.insertAsset()
    val inTrash = testContext.insertAsset()
    testApp.service.library.recycleAssets(Set(inTrash.persistedId))

    locations.setLocation(rome.persistedId, Set(inTriage.persistedId)).assetIds.size shouldBe 1
    triaged shouldBe Set("Italy", "Rome", "Milan")

    locations.setLocation(rome.persistedId, Set(inTrash.persistedId, java.util.UUID.randomUUID.toString)).assetIds.size shouldBe 0
    triaged shouldBe Set("Italy", "Rome", "Milan")

    locations.setLocation(rome.persistedId, Set(inTriage.persistedId, sorted.persistedId)).assetIds.size shouldBe 1

    triaged shouldBe Set("Milan")
    locations.getAssetIds(rome.persistedId) shouldBe Set(inTriage.persistedId, sorted.persistedId)
  }

  test("Moving a Location into a Triaged Category as the Location enters Browse brings the Category into Browse too") {

    /**
     * Setup:
     *
     * Added in Triage: the Categories Italy and Spain and the top-level Locations Rome and Madrid. Rome's move into Italy holds
     * its transaction open until Rome's entry into Browse waits for it; then Madrid's entry into Browse holds its transaction
     * open until Madrid's move into Spain waits for it (`contend`).
     *
     * Assertions:
     *
     * Either way round the Category enters Browse with its Location: Rome, Italy, Madrid and Spain are no longer triaged, and
     * each Location is in its Category.
     *
     * Edge cases:
     *
     * On PostgreSQL an entry that waited for the move's row reads the Location's Category after it has the row, where the read it
     * began with still saw the Location at the top level; and a move that waited for the entry's row reads the Location's flag
     * after its own write, where the read it began with still saw it triaged.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    val spain = locations.addCategory("Spain", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, fromTriage = true)
    val madrid = locations.addLocation("Madrid", 40.4, -3.7, fromTriage = true)

    contend(
      first = locations.moveToCategory(rome.persistedId, Some(italy.persistedId)): Unit,
      second = locations.enterBrowse(Set(rome.persistedId)): Unit)
    contend(
      first = locations.enterBrowse(Set(madrid.persistedId)): Unit,
      second = locations.moveToCategory(madrid.persistedId, Some(spain.persistedId)): Unit)

    triaged shouldBe Set.empty
    (locations.getById(rome.persistedId): Location).categoryId shouldBe Some(italy.persistedId)
    (locations.getById(madrid.persistedId): Location).categoryId shouldBe Some(spain.persistedId)
  }

  test("Adding an asset to a Triaged Location as the asset is sorted brings the Location into Browse") {

    /**
     * Setup:
     *
     * The Triaged Locations Rome and Oslo and two triaged assets. A sort of the first asset holds its transaction open until an
     * add of it to Rome waits for it; then an add of the second asset to Oslo holds its transaction open until a sort of that
     * asset waits for it (`contend`).
     *
     * Assertions:
     *
     * Either way round both assets are sorted, each in its Location, and Rome and Oslo are no longer triaged.
     *
     * Edge cases:
     *
     * On PostgreSQL the add reads whether its assets are sorted only once it holds their rows, which the sort holds until it
     * commits; and the sort reads its assets' Locations only once it holds their rows, which the add holds until it commits.
     * Neither sees the other's uncommitted write.
     */
    val locations = testApp.service.location
    val rome = locations.addLocation("Rome", 41.9, 12.5, fromTriage = true)
    val oslo = locations.addLocation("Oslo", 59.9, 10.7, fromTriage = true)
    val (first, second) = (triagedAsset(), triagedAsset())

    contend(
      first = testApp.service.triage.sortAssets(Set(first.persistedId)): Unit,
      second = locations.setLocation(rome.persistedId, Set(first.persistedId)): Unit)
    contend(
      first = locations.setLocation(oslo.persistedId, Set(second.persistedId)): Unit,
      second = testApp.service.triage.sortAssets(Set(second.persistedId)): Unit)

    for (asset <- List(first, second)) testApp.service.asset.getById(asset.persistedId).isTriaged shouldBe false
    locations.getAssetIds(rome.persistedId) shouldBe Set(first.persistedId)
    locations.getAssetIds(oslo.persistedId) shouldBe Set(second.persistedId)
    triaged shouldBe Set.empty
  }

  test("The Undo of a sort that meets another write leaves nothing of Browse in a Triaged Location or a triaged Category") {

    /**
     * Setup:
     *
     * A sort of an asset takes a Triaged Location and its triaged Category into Browse. Then the Undo of the sort and another
     * write meet, in both orders: the first holds its transaction open until the second waits for it (`contend`). The write adds
     * a sorted asset to the Location, or puts another Location of Browse into the Category, by a move, an add or the Undo of its
     * delete.
     *
     * Assertions:
     *
     * Neither fails, whichever comes first. The Category is in Browse. The Location is in Browse too if it got the sorted asset,
     * and is triaged again otherwise.
     *
     * Edge cases:
     *
     * On PostgreSQL a write that waits for the Undo began before the Undo committed, so what it read of the Location and the
     * Category before its own write still has them in Browse.
     */
    val locations = testApp.service.location
    val triage = testApp.service.triage
    for (
      (what, prepare, isTriagedAgain) <- List[(String, (Location, Location) => () => Unit, Boolean)](
        (
          "a sorted asset added",
          (_, rome) => {
            val sorted = testContext.insertAsset()
            () => locations.setLocation(rome.persistedId, Set(sorted.persistedId)): Unit
          },
          false),
        (
          "a Location moved",
          (italy, _) => {
            val milan = addLocation(s"Milan, ${italy.name}")
            () => locations.moveToCategory(milan.persistedId, italy.id): Unit
          },
          true),
        ("a Location added", (italy, _) => () => addLocation(s"Milan, ${italy.name}", italy.id): Unit, true),
        (
          "a deleted Location brought back",
          (italy, _) => {
            val milan = locations.getById(addLocation(s"Milan, ${italy.name}", italy.id).persistedId): Location
            locations.delete(milan.persistedId)
            () => locations.undoDelete(milan, Set.empty): Unit
          },
          true)
      );
      isUndoFirst <- List(true, false)
    ) withClue(s"$what, the Undo first: $isUndoFirst: ") {
      val italy = locations.addCategory(s"Italy, $what $isUndoFirst", fromTriage = true)
      val rome = locations.addLocation(s"Rome, $what $isUndoFirst", 41.9, 12.5, italy.id, fromTriage = true)
      val sort = triage.sortAssets(Set(testContext.insertAssetAt(rome, isTriaged = true).persistedId))
      List(rome, italy).map(isTriaged) shouldBe List(false, false)
      val write = prepare(italy, rome)
      val undo = () => triage.undoSort(sort): Unit

      if (isUndoFirst) contend(first = undo(), second = write()) else contend(first = write(), second = undo())

      List(rome, italy).map(isTriaged) shouldBe List(isTriagedAgain, false)
    }
  }

  /** A Triaged Location stored under the ID, at the top level or in the Category */
  private def triagedLocation(id: String, name: String, categoryId: Option[String] = None): Location =
    testApp.service.location.add(
      Location(
        id = Some(id),
        name = name,
        kind = LocationKind.Location,
        categoryId = categoryId,
        latitude = Some(paris._1),
        longitude = Some(paris._2),
        isTriaged = true))

  /** The transaction's row lock on the Location, for a holder of `whileHolding` */
  private def lockRow(location: Location): Unit =
    query("SELECT id FROM location WHERE id = ? FOR UPDATE", location.persistedId): Unit

  test("Deleting a Category and bringing one of its Triaged Locations into Browse do not deadlock") {

    /**
     * Setup:
     *
     * On PostgreSQL, the triaged Category Italy holding the Triaged Location Rome, Italy's ID the lower of the two. A third
     * transaction holds Rome's row; then a delete of Italy starts, then Rome's entry into Browse, each waiting; then the row is
     * let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails: Italy is gone, and Rome is at the top level and no longer triaged.
     *
     * Edge cases:
     *
     * An entry that locked its rows in ID order alone would hold Italy while it waits for Rome, which the delete then holds while
     * it waits for Italy: a deadlock PostgreSQL ends by failing one of them. Both take a Category's Locations before the
     * Category.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val locations = testApp.service.location
    val List(lowerId, higherId) = List.fill(2)(java.util.UUID.randomUUID.toString).sorted
    val italy = locations.add(Location(id = Some(lowerId), name = "Italy", kind = LocationKind.Category, isTriaged = true))
    val rome = triagedLocation(higherId, "Rome", italy.id)

    whileHolding(lockRow(rome))(
      () => locations.delete(italy.persistedId): Unit,
      () => locations.enterBrowse(Set(rome.persistedId)): Unit)

    intercept[NotFoundException](locations.getById(italy.persistedId))
    val entered: Location = locations.getById(rome.persistedId)
    (entered.categoryId, entered.isTriaged) shouldBe (None, false)
  }

  test("Deleting a Category and bringing two of its Triaged Locations into Browse do not deadlock") {

    /**
     * Setup:
     *
     * On PostgreSQL, a triaged Category holding three Triaged Locations, stored so that a sequential scan reads Rome, then Milan,
     * then Bari, with Bari's ID the lowest and Milan's the highest. A third transaction holds Milan's row; then a delete of the
     * Category starts, reading its Locations by a sequential scan, then the entry of Rome and Bari into Browse, each waiting;
     * then the row is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails: the Category is gone, all three Locations are at the top level, and Rome and Bari are no longer triaged.
     *
     * Edge cases:
     *
     * A delete that moved its Locations in the order it read them would hold Rome while it waits for Milan and then for Bari,
     * which the entry, locking in ID order, holds while it waits for Rome: a deadlock PostgreSQL ends by failing one of them.
     * Milan, which the entry does not name, stays triaged.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val locations = testApp.service.location
    def physicalOrder(ids: List[String]): List[String] = testApp.txManager.asReadOnly {
      query(
        "SELECT id FROM location WHERE id = ANY(?) ORDER BY ctid",
        altitude.core.RequestContext.getConn.createArrayOf("varchar", ids.toArray[AnyRef])).map(_("id").toString.trim)
    }
    // Stored in the order Rome, Milan, Bari: a table that reuses the space of deleted rows may not keep it, so another Category
    // is tried until one does
    val (category, rome, milan, bari) = Iterator
      .from(1)
      .map {
        n =>
          val List(lowest, middle, highest) = List.fill(3)(java.util.UUID.randomUUID.toString).sorted
          val category = locations.addCategory(s"Italy $n", fromTriage = true)
          val rome = triagedLocation(middle, s"Rome $n", category.id)
          val milan = triagedLocation(highest, s"Milan $n", category.id)
          val bari = triagedLocation(lowest, s"Bari $n", category.id)
          (category, rome, milan, bari)
      }
      .take(20)
      .find(
        (_, rome, milan, bari) =>
          physicalOrder(List(rome, milan, bari).map(_.persistedId)) == List(rome, milan, bari).map(_.persistedId))
      .getOrElse(fail("No three Locations stored in the order they were added"))

    whileHolding(lockRow(milan))(
      () => {
        List("enable_indexscan", "enable_bitmapscan", "enable_indexonlyscan").foreach(
          setting => update(s"SET LOCAL $setting = off"))
        locations.delete(category.persistedId): Unit
      },
      () => locations.enterBrowse(Set(rome.persistedId, bari.persistedId)): Unit
    )

    intercept[NotFoundException](locations.getById(category.persistedId))
    val stored = List(rome, milan, bari).map(location => locations.getById(location.persistedId): Location)
    stored.map(_.categoryId) shouldBe List(None, None, None)
    stored.map(_.isTriaged) shouldBe List(false, true, false)
  }

  test("Location and Category names reject control characters, more than 250 characters in NFC or an oversized name key") {

    /**
     * Setup:
     *
     * A Location "Existing".
     *
     * Assertions:
     *
     * Adding a Location or a category, or renaming "Existing", to 250 of U+FB2C (250 characters as typed, 750 in NFC) fails
     * validation with the name field's too-long error, and to 100 of U+FDFA (whose name key NFKC spells out to 3300 bytes) with
     * the name key error, and to a name holding a NUL with the control character error, which PostgreSQL would otherwise refuse
     * as a raw `SQLException`. The repository keeps only "Existing".
     */
    val max = Api.Constraints.MAX_LOCATION_NAME_LENGTH
    val existing: Location = addLocation("Existing")
    val tooLong = Const.Msg.Err.VALUE_TOO_LONG.format(max)

    for (
      (name, message) <- List(
        lengthenedByNfc(max) -> tooLong,
        longKeyName(100) -> Const.Msg.Err.NAME_KEY_TOO_LONG,
        "Before\u0000after" -> Const.Msg.Err.CONTROL_CHARACTERS)
    ) {
      refusesName(Api.Field.Location.NAME, message)(addLocation(name))
      refusesName(Api.Field.Location.NAME, message)(testApp.service.location.addCategory(name))
      refusesName(Api.Field.Location.NAME, message)(testApp.service.location.rename(existing.persistedId, name))
    }

    listedNames shouldEqual List("Existing")
  }

  test("One query reads the Locations of several assets") {

    /**
     * Setup:
     *
     * A Category "Italy" holding "Rome", and the top-level Location "Zurich". One asset is in Rome, one in Zurich and one in
     * none. Another Library has an asset in a Location of its own.
     *
     * Assertions:
     *
     * One read of these assets and an unknown ID runs one statement. It returns Rome with its Category's name, and Zurich with
     * none. It has no entry for the asset in no Location, the other Library's asset or the unknown ID.
     *
     * Edge cases:
     *
     * A read of no asset runs no statement.
     */
    val locations = testApp.service.location
    val italy: Location = locations.addCategory("Italy")
    val rome: Location = addLocation("Rome", Some(italy.persistedId))
    val zurich: Location = addLocation("Zurich")

    val inRome: Asset = testContext.insertAssetAt(rome)
    val inZurich: Asset = testContext.insertAssetAt(zurich)
    val inNone: Asset = testContext.insertAsset()

    val ownLibrary: Repository = testContext.repository
    val otherLibrary: Repository = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign: Asset = testContext.insertAssetAt(addLocation("Oslo"), repository = Some(otherLibrary))
    switchContextRepo(ownLibrary)

    val asked = Set(inRome, inZurich, inNone, foreign).map(_.persistedId) + java.util.UUID.randomUUID.toString
    def statementsOf(read: => Any): Int = testApp.txManager.asReadOnly(StatementCall.during(read).count(_.isRun))

    var read = Map.empty[String, Location]
    statementsOf { read = locations.getLocationsOfAssets(asked) } shouldBe 1

    read.view.mapValues(location => (location.persistedId, location.categoryName)).toMap shouldBe
      Map(inRome.persistedId -> (rome.persistedId, Some("Italy")), inZurich.persistedId -> (zurich.persistedId, None))

    statementsOf(locations.getLocationsOfAssets(Set.empty) shouldBe Map()) shouldBe 0
  }

  test("Locations and Categories appear in natural order on both engines, using their current names") {

    /**
     * Setup:
     *
     * A top-level Location under each of `TestContext.NATURAL_NAMES` but the last two, added in a shuffled order, the first of
     * the names added as "zzz" and renamed, so a key left stale would list it last; and a category under the next to last name
     * holding a Location under the last.
     *
     * Assertions:
     *
     * The path order lists them in the order of the names on both engines, the order `SortKey.of` sorts them in memory, the
     * category directly followed by its Location.
     */
    val names = TestContext.NATURAL_NAMES
    val topLevel = names.dropRight(2)
    val renamed = testApp.service.location.addLocation("zzz", 1.0, 2.0)
    testApp.service.location.rename(renamed.persistedId, topLevel.head)
    Random.shuffle(topLevel.tail).foreach(name => testApp.service.location.addLocation(name, 1.0, 2.0))
    val category = testApp.service.location.addCategory(names(names.length - 2))
    testApp.service.location.addLocation(names.last, 1.0, 2.0, Some(category.persistedId))

    testApp.service.location.getAll.map(_.name) shouldEqual names
  }

  test("Categories and Locations share one case-insensitive name pool per Library") {

    /**
     * Setup:
     *
     * A Location named "Paris" and a category named "France".
     *
     * Assertions:
     *
     * A name that differs from another row's only by case is a duplicate across the two kinds, whether added or renamed to, while
     * a row can be renamed to a different casing of its own name.
     *
     * Edge cases:
     *
     * A category taking a Location's name and the other way around, and renaming a row to its own name in another case.
     */
    val location: Location = addLocation("Paris")
    val category: Location = testApp.service.location.addCategory("France")

    intercept[DuplicateException] {
      testApp.service.location.addCategory("paris")
    }
    intercept[DuplicateException] {
      addLocation("FRANCE")
    }
    intercept[DuplicateException] {
      testApp.service.location.rename(location.persistedId, "france")
    }
    intercept[DuplicateException] {
      testApp.service.location.rename(category.persistedId, "PARIS")
    }

    testApp.service.location.rename(location.persistedId, "PARIS")
    (testApp.service.location.getById(location.persistedId): Location).name shouldEqual "PARIS"
  }

  test("Location and Category names that differ only by case fold, canonical form or compatibility form are duplicates") {

    /**
     * Setup:
     *
     * A Location "Straße", a category "Café" with a precomposed "é", a Location "Summer", and a fourth Location, "Other", to
     * rename.
     *
     * Assertions:
     *
     * Adding a Location or a category, or renaming "Other", to "STRASSE" (the case fold of "ß"), to "Café" with an "e" and a
     * combining accent (the canonical form) or to "Ｓummer" with a full-width "S" (the compatibility form) is a duplicate, across
     * the two kinds.
     *
     * Edge cases:
     *
     * A row can be renamed to another form of its own name.
     */
    val other: Location = addLocation("Other")
    val clashes = List(
      addLocation("Stra\u00DFe") -> "STRASSE",
      testApp.service.location.addCategory("Caf\u00E9") -> "Cafe\u0301",
      addLocation("Summer") -> "\uFF33ummer")

    for ((location, clash) <- clashes) withClue(s"[$clash]: ") {
      intercept[DuplicateException](addLocation(clash))
      intercept[DuplicateException](testApp.service.location.addCategory(clash))
      intercept[DuplicateException](testApp.service.location.rename(other.persistedId, clash))

      testApp.service.location.rename(location.persistedId, clash)
    }
  }

  test("A Location name is stored in NFC, and its key does not depend on the default locale") {

    /**
     * Setup:
     *
     * A Location added as "Café", a category added as "Crème" and a Location renamed to "Brûlée", each typed with a combining
     * accent; a Location "Istanbul" added under a Turkish default locale.
     *
     * Assertions:
     *
     * The three read back as "Café", "Crème" and "Brûlée" with precomposed letters. Adding "Istanbul" again, as a Location or a
     * category, under the root locale is a duplicate: the Turkish locale's dotless "ı" never reaches the key.
     *
     * Edge cases:
     *
     * A name with a full-width letter keeps it: the stored name is not folded.
     */
    val location: Location = addLocation("Cafe\u0301")
    val category: Location = testApp.service.location.addCategory("Cre\u0300me")
    val renamed: Location = addLocation("before")
    testApp.service.location.rename(renamed.persistedId, "Bru\u0302le\u0301e")

    location.name shouldBe "Caf\u00E9"
    category.name shouldBe "Cr\u00E8me"
    (testApp.service.location.getById(location.persistedId): Location).name shouldBe "Caf\u00E9"
    (testApp.service.location.getById(category.persistedId): Location).name shouldBe "Cr\u00E8me"
    (testApp.service.location.getById(renamed.persistedId): Location).name shouldBe "Br\u00FBl\u00E9e"

    withDefaultLocale(Locale.forLanguageTag("tr"))(addLocation("Istanbul"))
    withDefaultLocale(Locale.ROOT) {
      intercept[DuplicateException](addLocation("Istanbul"))
      intercept[DuplicateException](testApp.service.location.addCategory("Istanbul"))
    }

    addLocation("\uFF33ummer").name shouldBe "\uFF33ummer"
  }

  test("A Location requires a pin with valid coordinates") {

    /**
     * Setup:
     *
     * Locations pinned past each latitude and longitude bound, at NaN, and exactly at -90 / 180, plus Location models built
     * directly with the wrong fields for their kind.
     *
     * Assertions:
     *
     * Out-of-range and NaN pins are rejected while the bounds themselves are stored as given, and the model refuses a Location
     * without a pin, a category with a pin, and a category inside another category.
     *
     * Edge cases:
     *
     * Values just past the bounds, the exact bounds, and NaN.
     */
    intercept[ValidationException] {
      testApp.service.location.addLocation("north", 90.001, 0)
    }
    intercept[ValidationException] {
      testApp.service.location.addLocation("south", -91, 0)
    }
    intercept[ValidationException] {
      testApp.service.location.addLocation("east", 0, 180.5)
    }
    intercept[ValidationException] {
      testApp.service.location.addLocation("nan", Double.NaN, 0)
    }

    val edge: Location = testApp.service.location.addLocation("edge", -90, 180)
    val stored: Location = testApp.service.location.getById(edge.persistedId)
    stored.latitude shouldEqual Some(-90.0)
    stored.longitude shouldEqual Some(180.0)

    intercept[ValidationException] {
      Location(name = "pinless", kind = LocationKind.Location)
    }
    intercept[ValidationException] {
      Location(name = "pinned category", kind = LocationKind.Category, latitude = Some(1), longitude = Some(1))
    }
    intercept[ValidationException] {
      Location(name = "nested category", kind = LocationKind.Category, categoryId = Some("x"))
    }
  }

  test("A Location can only have a Category as its parent") {

    /**
     * Setup:
     *
     * A category "France" and a top-level Location "Lyon"; "Paris" is added under the category.
     *
     * Assertions:
     *
     * A Location takes a category as its parent and lists with the category's name, a top-level Location lists without one, and a
     * Location or an unknown ID as the parent is refused.
     *
     * Edge cases:
     *
     * A Location as the parent, and a parent ID that does not exist.
     */
    val category: Location = testApp.service.location.addCategory("France")
    val sibling: Location = addLocation("Lyon")

    val location: Location = addLocation("Paris", categoryId = Some(category.persistedId))
    location.categoryId shouldEqual Some(category.persistedId)

    intercept[IllegalOperationException] {
      addLocation("Nested", categoryId = Some(sibling.persistedId))
    }
    intercept[NotFoundException] {
      addLocation("Orphan", categoryId = Some("bogus"))
    }

    val categoryNames = testApp.service.location.getAll.map(listed => listed.persistedId -> listed.categoryName).toMap
    categoryNames(location.persistedId) shouldEqual Some("France")
    categoryNames(sibling.persistedId) shouldEqual None
  }

  test("A Location can move into a Category and back to the top level") {

    /**
     * Setup:
     *
     * Two categories, "France" and "Italy", and a top-level Location "Paris".
     *
     * Assertions:
     *
     * The Location moves into one category, across to the other and back to the top level. Categories stay one level deep: moving
     * a category, moving under a Location or under itself is refused, and unknown IDs on either side are not found.
     *
     * Edge cases:
     *
     * Moving a Location under itself, and unknown IDs for the row and for the target.
     */
    val category: Location = testApp.service.location.addCategory("France")
    val otherCategory: Location = testApp.service.location.addCategory("Italy")
    val location: Location = addLocation("Paris")

    testApp.service.location.moveToCategory(location.persistedId, Some(category.persistedId))
    (testApp.service.location.getById(location.persistedId): Location).categoryId shouldEqual Some(category.persistedId)

    testApp.service.location.moveToCategory(location.persistedId, Some(otherCategory.persistedId))
    (testApp.service.location.getById(location.persistedId): Location).categoryId shouldEqual Some(otherCategory.persistedId)

    testApp.service.location.moveToCategory(location.persistedId, None)
    (testApp.service.location.getById(location.persistedId): Location).categoryId shouldEqual None

    intercept[IllegalOperationException] {
      testApp.service.location.moveToCategory(category.persistedId, Some(otherCategory.persistedId))
    }
    intercept[IllegalOperationException] {
      testApp.service.location.moveToCategory(location.persistedId, Some(addLocation("Lyon").persistedId))
    }
    intercept[IllegalOperationException] {
      testApp.service.location.moveToCategory(location.persistedId, Some(location.persistedId))
    }
    intercept[NotFoundException] {
      testApp.service.location.moveToCategory(location.persistedId, Some("bogus"))
    }
    intercept[NotFoundException] {
      testApp.service.location.moveToCategory("bogus", Some(category.persistedId))
    }
  }

  test("A Location and a Category can each be renamed") {

    /**
     * Setup:
     *
     * A Location and a category, each renamed; the Location's new name is padded with spaces.
     *
     * Assertions:
     *
     * Both read back under their new names, trimmed, and renaming an unknown ID is not found.
     */
    val location: Location = addLocation("before")
    val category: Location = testApp.service.location.addCategory("old category")

    testApp.service.location.rename(location.persistedId, " after ")
    testApp.service.location.rename(category.persistedId, "new category")

    (testApp.service.location.getById(location.persistedId): Location).name shouldEqual "after"
    (testApp.service.location.getById(category.persistedId): Location).name shouldEqual "new category"

    intercept[NotFoundException] {
      testApp.service.location.rename("bogus", "name")
    }
  }

  test("Deleting a Category moves its Locations to the top level") {

    /**
     * Setup:
     *
     * A category "France" holding the Locations "Paris" and "Lyon", with one imported asset in "Paris"; the category is deleted.
     *
     * Assertions:
     *
     * The category is gone, the same two Locations remain at the top level without a category, and they keep their asset
     * memberships.
     */
    val category: Location = testApp.service.location.addCategory("France")
    val paris: Location = addLocation("Paris", categoryId = Some(category.persistedId))
    val lyon: Location = addLocation("Lyon", categoryId = Some(category.persistedId))
    val asset: Asset = testContext.persistAsset()
    testApp.service.location.setLocation(paris.persistedId, Set(asset.persistedId))

    testApp.service.location.delete(category.persistedId)

    intercept[NotFoundException] {
      testApp.service.location.getById(category.persistedId)
    }
    val remaining = testApp.service.location.getAll
    remaining.map(_.persistedId) shouldEqual List(lyon.persistedId, paris.persistedId)
    remaining.map(_.categoryId) shouldEqual List(None, None)
    remaining.map(_.categoryName) shouldEqual List(None, None)
    testApp.service.location.getAssetIds(paris.persistedId) shouldEqual Set(asset.persistedId)
  }

  test("The Undo of a removal brings a Location back at the top level when its Category is deleted meanwhile") {

    /**
     * Setup:
     *
     * An asset is removed from the Location "Porto" in the Category "Portugal", and Porto is deleted. A delete of Portugal holds
     * its transaction open until the Undo of the removal waits for it (`contend`).
     *
     * Assertions:
     *
     * Neither fails. Porto is back with its asset, in no Category.
     */
    val locations = testApp.service.location
    val category = locations.addCategory("Portugal")
    val porto: Location = locations.getById(addLocation("Porto", categoryId = category.id).persistedId)
    val asset = testContext.insertAsset().persistedId
    locations.setLocation(porto.persistedId, Set(asset))
    val removal = locations.removeAssets(porto.persistedId, Set(asset))
    locations.delete(porto.persistedId)

    contend(
      first = locations.delete(category.persistedId),
      second = locations.undoRemoval(removal.location, removal.assetIds): Unit)

    (locations.getById(porto.persistedId): Location) shouldBe porto.copy(categoryId = None)
    locations.getAssetIds(porto.persistedId) shouldBe Set(asset)
  }

  test("The Undo of a Category's delete and a rename of its Location to the Category's name do not deadlock") {

    /**
     * Setup:
     *
     * On PostgreSQL, the Category "Portugal" with the Location "Porto" is deleted. A transaction holds Porto's row. Then a rename
     * of Porto to "Portugal" starts, and then the Undo of the delete, each waiting; then the row is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails: the Location has the name, and the Category is back as "Portugal (2)" with the Location in it.
     *
     * Edge cases:
     *
     * An Undo that added the Category before it locked the Location would hold the name that the rename wants next, and wait for
     * the Location that the rename holds: a deadlock.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val locations = testApp.service.location
    def stored(location: Location): Location = locations.getById(location.persistedId)
    val portugal = stored(locations.addCategory("Portugal"))
    val porto = stored(addLocation("Porto", categoryId = portugal.id))
    val change = locations.delete(portugal.persistedId).asInstanceOf[LibraryChange.DeleteCategory]

    whileHolding(lockRow(porto))(
      () => locations.rename(porto.persistedId, "Portugal"): Unit,
      () => locations.undoCategoryDelete(change) shouldBe true: Unit)

    List(portugal, porto).map(stored) shouldBe
      List(portugal.copy(name = "Portugal (2)"), porto.copy(name = "Portugal"))
  }

  test("A selection larger than a statement's parameter limit is added to and removed from a Location", SkipCi) {

    /**
     * Setup:
     *
     * A Location, one imported asset, and a selection of that asset among 70,000 unknown IDs, more than a PostgreSQL statement
     * takes parameters for. The selection is added to the Location, removed from it, added again and removed from every Location.
     *
     * Assertions:
     *
     * Each statement runs and counts the one asset.
     */
    val location: Location = addLocation("Paris")
    val asset: Asset = testContext.persistAsset()
    val selection = amongManyUnknownIds(Set(asset.persistedId))

    testApp.service.location.setLocation(location.persistedId, selection).assetIds.size shouldBe 1
    testApp.service.location.removeAssets(location.persistedId, selection).assetIds.size shouldBe 1
    testApp.service.location.setLocation(location.persistedId, selection).assetIds.size shouldBe 1
    testApp.service.location.removeAssetsFromAllLocations(selection) shouldEqual 1
  }

  test("Deleting a Location removes its memberships and leaves the assets alone") {

    /**
     * Setup:
     *
     * Two Locations sharing one imported asset; the first Location is deleted.
     *
     * Assertions:
     *
     * The deleted Location is gone and deleting it again is not found, while the asset is neither recycled nor dropped from the
     * other Location.
     */
    val location: Location = addLocation("doomed")
    val other: Location = addLocation("other")
    val asset: Asset = testContext.persistAsset()
    testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))
    testApp.service.location.setLocation(other.persistedId, Set(asset.persistedId))

    testApp.service.location.delete(location.persistedId)

    intercept[NotFoundException] {
      testApp.service.location.getById(location.persistedId)
    }
    intercept[NotFoundException] {
      testApp.service.location.delete(location.persistedId)
    }

    val stillThere: Asset = testApp.service.asset.getById(asset.persistedId)
    stillThere.isRecycled shouldBe false
    testApp.service.location.getAssetIds(other.persistedId) shouldEqual Set(asset.persistedId)
  }

  test("Setting a Location takes assets, with their Stacks, out of the ones they were in, and changes nothing the second time") {

    /**
     * Setup:
     *
     * Three Locations and four assets in the root folder: one in the first Location, a Stack of two in the second, and one in
     * none. All are set to the third Location, the Stack by its primary alone, and then once more.
     *
     * Assertions:
     *
     * The first set counts all four and names the Location that each came from. The third Location then holds the four, and the
     * others none. The assets stay in their folder.
     *
     * Edge cases:
     *
     * The second set, and one of no assets, count nothing and name no Location.
     */
    val locations = testApp.service.location
    val List(home, cabin, target) = List("home", "cabin", "target").map(addLocation(_)): @unchecked
    val assets @ List(atHome, primary, hidden, nowhere) = List.fill(4)(testContext.insertAsset()): @unchecked
    stacked(primary, hidden)
    locations.setLocation(home.persistedId, ids(atHome))
    locations.setLocation(cabin.persistedId, ids(primary))

    val change = locations.setLocation(target.persistedId, ids(atHome, primary, nowhere))

    change.assetIds shouldBe ids(assets*)
    change.from.map((location, assetIds) => location.persistedId -> assetIds) shouldBe
      Map(home.persistedId -> ids(atHome), cabin.persistedId -> ids(primary, hidden))
    List(home, cabin, target).map(location => locations.getAssetIds(location.persistedId)) shouldBe
      List(Set.empty, Set.empty, ids(assets*))
    assets.map(now(_).folderId).toSet shouldBe Set(testContext.repository.rootFolderId)

    for (again <- List(ids(assets*), Set.empty[String])) {
      val nothing = locations.setLocation(target.persistedId, again)
      (nothing.assetIds, nothing.from) shouldBe (Set.empty, Map.empty)
    }
  }

  test("Setting a Location on one asset of a Stack alone leaves the others where they were, and so does its Undo") {

    /**
     * Setup:
     *
     * Two Locations and a Stack of three assets, all of them in the first Location. Its primary, and then one of the assets it
     * hides, is set alone to the second Location, and each set is undone.
     *
     * Assertions:
     *
     * Each set takes the one asset named and says where it came from. The other two stay in the first Location, and the Stack
     * stays as it is. The Undo puts the asset back beside them.
     *
     * Edge cases:
     *
     * An asset in the Trash and an unknown ID are left out, as in any other set.
     */
    val locations = testApp.service.location
    val List(cabin, target) = List("cabin", "target").map(addLocation(_)): @unchecked
    val stack @ List(primary, hidden, _) = List.fill(3)(testContext.insertAsset()): @unchecked
    stacked(stack*)
    locations.setLocation(cabin.persistedId, ids(primary))

    for (asset <- List(primary, hidden)) {
      val change = locations.setLocationAlone(target.persistedId, ids(asset))

      change.assetIds shouldBe ids(asset)
      change.from.map((location, assetIds) => location.persistedId -> assetIds) shouldBe Map(cabin.persistedId -> ids(asset))
      locations.getAssetIds(target.persistedId) shouldBe ids(asset)
      locations.getAssetIds(cabin.persistedId) shouldBe ids(stack*) - asset.persistedId
      stack.tail.map(primaryOf) shouldBe List.fill(2)(Some(primary.persistedId))

      locations.undoSet(change)
      locations.getAssetIds(target.persistedId) shouldBe Set.empty
      locations.getAssetIds(cabin.persistedId) shouldBe ids(stack*)
    }

    val inTrash = testContext.insertAsset()
    testApp.service.library.recycleAssets(ids(inTrash))
    val nothing = locations.setLocationAlone(target.persistedId, ids(inTrash) + java.util.UUID.randomUUID.toString)
    (nothing.assetIds, nothing.from) shouldBe (Set.empty, Map.empty)
  }

  test("Clearing takes assets, with their Stacks, out of whatever Location each is in, and its Undo puts them back") {

    /**
     * Setup:
     *
     * Two Locations. One asset is in the first, a Stack of two in the second, and one asset in none. All are cleared, the Stack
     * by its primary alone.
     *
     * Assertions:
     *
     * The clear names the assets that left each Location, and both are empty after it. The Undo puts each asset back where it
     * was.
     *
     * Edge cases:
     *
     * Clearing again changes nothing. An asset set to another Location after a clear stays there when the clear is undone, and a
     * Location deleted meanwhile comes back with its asset.
     */
    val locations = testApp.service.location
    val List(home, cabin) = List("home", "cabin").map(addLocation(_)): @unchecked
    val List(atHome, primary, hidden, nowhere) = List.fill(4)(testContext.insertAsset()): @unchecked
    stacked(primary, hidden)
    locations.setLocation(home.persistedId, ids(atHome))
    locations.setLocation(cabin.persistedId, ids(primary))
    def held = List(home, cabin).map(location => locations.getAssetIds(location.persistedId))
    def clear() = locations.clearLocation(ids(atHome, primary, nowhere))

    val change = clear()
    change.from.map((location, assetIds) => location.persistedId -> assetIds) shouldBe
      Map(home.persistedId -> ids(atHome), cabin.persistedId -> ids(primary, hidden))
    held shouldBe List(Set.empty, Set.empty)
    clear().from shouldBe Map.empty

    locations.undoClear(change) shouldBe ids(atHome, primary, hidden)
    held shouldBe List(ids(atHome), ids(primary, hidden))

    val second = clear()
    locations.setLocation(cabin.persistedId, ids(atHome))
    locations.delete(cabin.persistedId)
    locations.setLocation(home.persistedId, ids(hidden))
    locations.undoClear(second) shouldBe ids(atHome, primary)
    held.head shouldBe ids(atHome, hidden)
    locations.getLocationOfAsset(primary.persistedId).map(_.name) shouldBe Some(cabin.name)
  }

  test("Setting a new Location creates it with its assets, triaged or in Browse as the view it comes from") {

    /**
     * Setup:
     *
     * A Triaged Category, a Location with one asset, another with a Stack of two, and an asset in none. The Stack is picked by
     * its primary alone. All are set to a new Location in the Category, from Browse. Then two whole searches each make a Location
     * in a Triaged Category of its own: Triage with one asset in it, and the search of Browse of `NarrowedSearch`.
     *
     * Assertions:
     *
     * The picked set counts all four and names the Location that each came from. The new Location has the name, pin and Category
     * given and holds the four, and the others none. It and its Category are of Browse. Each search sets the assets that match
     * it. Each change says that its Location is new, and names what it took into Browse: the Category alone, or nothing.
     *
     * Edge cases:
     *
     * The Location made from Triage is triaged, and so is its Category still. One made from Triage for a sorted asset is taken
     * into Browse, and its change names it. A set of no assets creates its Location too, which is a change.
     */
    val locations = testApp.service.location
    val List(italy, spain, greece) =
      List("Italy", "Spain", "Greece").map(locations.addCategory(_, fromTriage = true)): @unchecked
    val List(home, cabin) = List("home", "cabin").map(addLocation(_)): @unchecked
    val assets @ List(atHome, primary, hidden, nowhere) = List.fill(4)(testContext.insertAsset()): @unchecked
    stacked(primary, hidden)
    locations.setLocation(home.persistedId, ids(atHome))
    locations.setLocation(cabin.persistedId, ids(primary))

    val change = locations.setNewLocation(" Rome ", 41.9, 12.5, italy.id, ids(atHome, primary, nowhere), fromTriage = false)

    change.assetIds shouldBe ids(assets*)
    change.from.map((location, assetIds) => location.persistedId -> assetIds) shouldBe
      Map(home.persistedId -> ids(atHome), cabin.persistedId -> ids(primary, hidden))
    val rome: Location = locations.getById(change.location.persistedId)
    (rome.name, rome.latitude, rome.longitude, rome.categoryId) shouldBe ("Rome", Some(41.9), Some(12.5), italy.id)
    List(home, cabin, rome).map(location => locations.getAssetIds(location.persistedId)) shouldBe
      List(Set.empty, Set.empty, ids(assets*))
    List(rome, italy).map(isTriaged) shouldBe List(false, false)
    (change.isNew, change.intoBrowse) shouldBe (true, italy.id.toSet)

    val inTriage = triagedAsset()
    val triage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
    val fromTriage = locations.setMatchingToNewLocation("Madrid", 40.4, -3.7, spain.id, triage, None)
    val madrid = fromTriage.location
    locations.getAssetIds(madrid.persistedId) shouldBe ids(inTriage)
    List(madrid, spain).map(isTriaged) shouldBe List(true, true)
    (fromTriage.isNew, fromTriage.intoBrowse) shouldBe (true, Set.empty)

    val search = new NarrowedSearch()
    val fromBrowse = search.run(locations.setMatchingToNewLocation("Athens", 38, 23.7, greece.id, _, _))
    val athens = fromBrowse.location
    locations.getAssetIds(athens.persistedId) shouldBe search.matches
    List(athens, greece).map(isTriaged) shouldBe List(false, false)
    (fromBrowse.isNew, fromBrowse.intoBrowse) shouldBe (true, greece.id.toSet)

    val porto = locations.setNewLocation("Porto", 41.1, -8.6, None, ids(nowhere), fromTriage = true)
    porto.intoBrowse shouldBe porto.location.id.toSet

    val empty = locations.setNewLocation("Nowhere", 0, 0, None, Set.empty, fromTriage = false)
    (empty.assetIds, empty.isNothing) shouldBe (Set.empty, false)
    listedNames.contains("Nowhere") shouldBe true
  }

  test("A new Location that is refused is not created, and leaves every asset where it was") {

    /**
     * Setup:
     *
     * An asset in the Location home, the Category Italy, the Triaged Location Milan, and a Category deleted since. The asset is
     * set to a new Location that is refused for one reason at a time: a name in use, a pin that is not on the map, or a Category
     * that cannot hold it.
     *
     * Assertions:
     *
     * Each case is refused with its own exception, and no row of the Library changes.
     *
     * Edge cases:
     *
     * From Triage the name of a Triaged Location is in use too. The names differ only by case.
     */
    val locations = testApp.service.location
    val home = addLocation("home")
    locations.addCategory("Italy")
    locations.addLocation("Milan", 45.46, 9.19, fromTriage = true)
    val gone = locations.addCategory("gone")
    locations.delete(gone.persistedId)
    val asset = testContext.insertAsset()
    locations.setLocation(home.persistedId, ids(asset))
    val before = testContext.rowsOf(testContext.repository)

    def set(name: String, latitude: Double = 41.9, categoryId: Option[String] = None, fromTriage: Boolean = false) =
      () => locations.setNewLocation(name, latitude, 12.5, categoryId, ids(asset), fromTriage)

    val refused = List(
      ("the name of a Location", set("HOME"), classOf[DuplicateException]),
      ("the name of a Category", set("ITALY"), classOf[DuplicateException]),
      ("the name of a Triaged Location, from Triage", set("MILAN", fromTriage = true), classOf[DuplicateException]),
      ("no name", set(" "), classOf[ValidationException]),
      ("a pin off the map", set("Rome", latitude = 90.1), classOf[ValidationException]),
      ("a Category that is gone", set("Rome", categoryId = gone.id), classOf[NotFoundException]),
      ("a Location as its Category", set("Rome", categoryId = home.id), classOf[IllegalOperationException])
    )
    for ((reason, set, exception) <- refused) withClue(s"$reason: ") {
      intercept[Exception](set()).getClass shouldBe exception
      testContext.rowsOf(testContext.repository) shouldBe before
    }
  }

  test("A new Location with a Triaged Location's name in Browse sets the assets to that one, which keeps its pin") {

    /**
     * Setup:
     *
     * The Triaged Location Rome, pinned at 41.9, 12.5, in the Triaged Category Italy, with a triaged asset in it. The Category
     * France, of Browse. A sorted asset in the Location home and Rome's own are set from Browse to a new Location named ROME,
     * pinned at Paris in France.
     *
     * Assertions:
     *
     * The assets go to Rome, which keeps its name, pin and Category, and no Location is added. Rome and Italy are of Browse, and
     * the change names both and says that Rome is not new.
     *
     * Edge cases:
     *
     * The asset that Rome held already is not counted. An adoption that sets no asset is a change too.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, italy.id, fromTriage = true)
    val france = locations.addCategory("France")
    val home = addLocation("home")
    val (held, asset) = (triagedAsset(), testContext.insertAsset())
    locations.setLocation(rome.persistedId, ids(held))
    locations.setLocation(home.persistedId, ids(asset))
    val namesBefore = listedNames

    val change = locations.setNewLocation("ROME", paris._1, paris._2, france.id, ids(held, asset), fromTriage = false)

    change.location.persistedId shouldBe rome.persistedId
    change.assetIds shouldBe ids(asset)
    listedNames shouldBe namesBefore
    locations.getAssetIds(rome.persistedId) shouldBe ids(held, asset)
    val stored: Location = locations.getById(rome.persistedId)
    (stored.name, stored.latitude, stored.longitude, stored.categoryId) shouldBe ("Rome", Some(41.9), Some(12.5), italy.id)
    List(rome, italy).map(isTriaged) shouldBe List(false, false)
    (change.isNew, change.intoBrowse) shouldBe (false, italy.id.toSet ++ rome.id)

    locations.addLocation("Milan", 45.46, 9.19, fromTriage = true)
    val empty = locations.setNewLocation("Milan", paris._1, paris._2, None, Set.empty, fromTriage = false)
    (empty.isNew, empty.isNothing) shouldBe (false, false)
  }

  test("Two sets of one asset to different Locations take turns, and it ends in the later one") {

    /**
     * Setup:
     *
     * Three Locations and an asset in the first. A set of the asset to the second holds its transaction open until a set to the
     * third waits for it (`contend`).
     *
     * Assertions:
     *
     * Both count the asset. The first took it out of the first Location, the second out of the second, and only the third holds
     * it.
     *
     * Edge cases:
     *
     * On PostgreSQL the later set, if it did not wait at the asset, would skip its insert at the unique index once the earlier
     * one commits, and say that nothing changed.
     */
    val locations = testApp.service.location
    val List(home, earlier, later) = List("home", "earlier", "later").map(addLocation(_)): @unchecked
    val asset = testContext.insertAsset()
    locations.setLocation(home.persistedId, ids(asset))
    val changes = new java.util.concurrent.ConcurrentLinkedQueue[LibraryChange.SetLocation]()

    contend(
      first = changes.add(locations.setLocation(earlier.persistedId, ids(asset))): Unit,
      second = changes.add(locations.setLocation(later.persistedId, ids(asset))): Unit
    )

    changes
      .toArray(Array.empty[LibraryChange.SetLocation])
      .toList
      .map(change => (change.assetIds, change.from.map((location, assetIds) => location.persistedId -> assetIds))) shouldBe List(
      (ids(asset), Map(home.persistedId -> ids(asset))),
      (ids(asset), Map(earlier.persistedId -> ids(asset))))
    locations.getMemberships(ids(asset)) shouldBe Map(later.persistedId -> ids(asset))
  }

  test("A set waits at its assets for a removal from another Location to commit") {

    /**
     * Setup:
     *
     * Two Locations and two assets, one of them in the first. A removal of both from the first holds its transaction open until a
     * set of the one that it does not hold waits for it (`contend`).
     *
     * Assertions:
     *
     * The set waits, though the removal deletes no membership of its asset. Both then succeed.
     *
     * Edge cases:
     *
     * On PostgreSQL the two delete memberships each in an order of its own, so where one did not wait for the other at the
     * assets, each could hold a membership that the other deletes next: a deadlock.
     */
    val locations = testApp.service.location
    val List(left, target) = List("left", "target").map(addLocation(_)): @unchecked
    val List(member, other) = List.fill(2)(testContext.insertAsset()): @unchecked
    locations.setLocation(left.persistedId, ids(member))

    contend(
      first = locations.removeAssets(left.persistedId, ids(member, other)): Unit,
      second = locations.setLocation(target.persistedId, ids(other)): Unit
    )

    locations.getMemberships(ids(member, other)) shouldBe Map(target.persistedId -> ids(other))
  }

  test("A set to a new Location and a set that takes the same asset and Category into Browse do not deadlock") {

    /**
     * Setup:
     *
     * On PostgreSQL, the triaged Category Italy with the Triaged Location Rome, and a sorted asset. A third transaction holds
     * Rome's row; then a set of the asset to Rome starts, then a set of it to the new Location Milan in Italy, each waiting; then
     * the row is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails: the asset ends in Milan, and Rome, Milan and Italy are of Browse.
     *
     * Edge cases:
     *
     * A set that created Milan before it locked the asset would hold Italy, which the first set takes last, while it waits for
     * the asset, which the first set holds: a deadlock PostgreSQL ends by failing one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, italy.id, fromTriage = true)
    val asset = testContext.insertAsset()

    whileHolding(lockRow(rome))(
      () => locations.setLocation(rome.persistedId, ids(asset)): Unit,
      () => locations.setNewLocation("Milan", 45.46, 9.19, italy.id, ids(asset), fromTriage = false): Unit
    )

    val milan = locations.getLocationOfAsset(asset.persistedId).get
    milan.name shouldBe "Milan"
    List(rome, milan, italy).map(isTriaged) shouldBe List(false, false, false)
  }

  test("Adding and removing a whole search changes only matching memberships and brings the Location into Browse") {

    /**
     * Setup:
     *
     * A search of Browse narrowed by a folder, a Person and Search text (`NarrowedSearch`), two assets in it, and a Triaged
     * Location. The search's assets are added to the Location twice. Then the Location is also given the assets around the search
     * (the Exclusion, and for each filter an asset that misses only that filter), and the search's assets are removed from it.
     * Before each operation, once the search is counted, one more asset comes to match it.
     *
     * Assertions:
     *
     * The first add counts three and takes the Location into Browse, as the assets are sorted. The second counts one, the asset
     * that came since: the other three are members already. The removal counts the four matches that were members and leaves the
     * assets around the search in the Location.
     *
     * Edge cases:
     *
     * Each is refused if given a description, and writes nothing. The Exclusion and the assets that miss a filter keep the
     * memberships they had (`NarrowedSearch.run`).
     */
    val locations = testApp.service.location
    val search = new NarrowedSearch()
    val rome = locations.addLocation("Rome", 41.9, 12.5, fromTriage = true)

    search.run(locations.setMatching(rome.persistedId, _, _)).assetIds.size shouldBe 3
    isTriaged(rome) shouldBe false
    search.run(locations.setMatching(rome.persistedId, _, _)).assetIds.size shouldBe 1
    locations.getAssetIds(rome.persistedId) shouldBe search.matches

    locations.setLocation(rome.persistedId, search.left)
    search.run(locations.removeMatching(rome.persistedId, _, _)).assetIds.size shouldBe 4
    locations.getAssetIds(rome.persistedId) shouldBe search.left
  }

  test("Location membership changes for a whole search wait for the folder tree lock before reading matches or locking rows") {

    /**
     * Setup:
     *
     * On PostgreSQL, two assets, a Location holding neither and one holding both. While a folder delete holds the tree's turn,
     * the whole of Browse is removed from the second Location and then set to the first, each in a transaction of its own. While
     * the two wait, one of the two assets is recycled by its ID, and a third asset comes to Browse and to the second Location
     * (`whileTheTreeIsHeld`).
     *
     * Assertions:
     *
     * The recycle ends without waiting, so neither holds the asset's row while it waits for its turn. Once each has the turn, it
     * counts the two assets then in Browse, including the one that came while it waited: the first Location holds only those two,
     * and the second none.
     */
    val locations = testApp.service.location
    val List(recycled, other) = List.fill(2)(testContext.insertAsset())
    val List(filled, emptied) = List("filled", "emptied").map(addLocation(_))
    locations.setLocation(emptied.persistedId, Set(recycled.persistedId, other.persistedId))
    val browse = new SearchQuery(params = BROWSE)

    val arrived =
      whileTheTreeIsHeld(recycled, arriving = asset => locations.setLocation(emptied.persistedId, Set(asset.persistedId)): Unit)(
        () => (locations.removeMatching(emptied.persistedId, browse, None).assetIds.size shouldBe 2): Unit,
        () => (locations.setMatching(filled.persistedId, browse, None).assetIds.size shouldBe 2): Unit
      )

    locations.getAssetIds(filled.persistedId) shouldBe Set(other.persistedId, arrived.persistedId)
    locations.getAssetIds(emptied.persistedId) shouldBe Set.empty
  }

  test("Location membership skips recycled and unknown assets, and Categories cannot hold assets") {

    /**
     * Setup:
     *
     * A Location and a category, one live asset, one recycled asset and an asset ID that does not exist.
     *
     * Assertions:
     *
     * Only the live asset is added and counted, adding assets to a category is refused and leaves it empty, and adding to an
     * unknown Location is not found.
     */
    val location: Location = addLocation("location")
    val category: Location = testApp.service.location.addCategory("category")
    val asset: Asset = testContext.persistAsset()
    val recycled: Asset = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    val added =
      testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId, recycled.persistedId, "bogus"))

    added.assetIds shouldEqual Set(asset.persistedId)
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(asset.persistedId)

    intercept[IllegalOperationException] {
      testApp.service.location.setLocation(category.persistedId, Set(asset.persistedId))
    }
    intercept[NotFoundException] {
      testApp.service.location.setLocation("bogus", Set(asset.persistedId))
    }
    testApp.service.location.getAssetIds(category.persistedId) shouldEqual Set()
  }

  test("Concurrent additions to a Location each count only the memberships they create") {

    /**
     * Setup:
     *
     * One Location and two imported assets. The first add, of one asset, holds its transaction open until the second, of both,
     * waits for it (`contend`): a double submit.
     *
     * Assertions:
     *
     * Neither add fails. The first counts its asset, the second only the other one, and the Location holds both, once each.
     *
     * Edge cases:
     *
     * On PostgreSQL the second cannot see the first's uncommitted member, so it inserts the same pair and waits on the unique
     * index, which must skip the row rather than fail the add.
     */
    val location: Location = addLocation("location")
    val (asset1, asset2) = (testContext.persistAsset(), testContext.persistAsset())
    val counts = new java.util.concurrent.ConcurrentLinkedQueue[Int]()

    contend(
      first = counts.add(testApp.service.location.setLocation(location.persistedId, Set(asset1.persistedId)).assetIds.size): Unit,
      second = counts.add(
        testApp.service.location
          .setLocation(location.persistedId, Set(asset1.persistedId, asset2.persistedId))
          .assetIds
          .size): Unit
    )

    counts.toArray.toList shouldEqual List(1, 1)
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(asset1.persistedId, asset2.persistedId)
    locationCounts(location.persistedId) shouldEqual 2
  }

  test("Concurrent additions to a Location succeed even when the same assets are read in opposite orders") {

    /**
     * Setup:
     *
     * A Location and two imported assets, the one of the higher ID first in the table's physical order. Two adds of both: one
     * reads the assets by index, in ID order, the other by a sequential scan, in the table's order. A third transaction holds a
     * lock that stops each add before its second row (`pausingInserts`); then both adds start, each waiting on it; then it is let
     * go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails: the adds count two between them, and the Location holds both assets once each.
     *
     * Edge cases:
     *
     * Adds that wrote their rows in the order they read them would each hold the row the other inserts next, waiting on the
     * unique index for each other: a deadlock PostgreSQL ends by failing one of them.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val target: Location = addLocation("location")
    val (higher, lower) = assetsOutOfIdOrder()
    val both = Set(higher.persistedId, lower.persistedId)
    val counts = new java.util.concurrent.ConcurrentLinkedQueue[Int]()
    def add(scans: String, pauseOn: Asset): () => Unit = () => {
      // The one read this add may use: by the ID index, or a sequential scan in the table's physical order
      List("enable_bitmapscan", "enable_indexonlyscan", scans).foreach(setting => update(s"SET LOCAL $setting = off"))
      update(s"SET LOCAL test.pause_on = '${pauseOn.persistedId}'")
      counts.add(testApp.service.location.setLocation(target.persistedId, both).assetIds.size): Unit
    }

    val cleanup = pausingInserts("location_asset")
    try
      whileHolding(query(s"SELECT pg_advisory_xact_lock($INSERT_PAUSE_KEY)"): Unit)(
        add("enable_seqscan", pauseOn = higher),
        add("enable_indexscan", pauseOn = lower))
    finally cleanup()

    counts.toArray.toList.map(_.asInstanceOf[Int]).sum shouldEqual 2
    testApp.service.location.getAssetIds(target.persistedId) shouldEqual both
    locationCounts(target.persistedId) shouldEqual 2
  }

  test("An asset stays out of a Location when adding it races with recycling it") {

    /**
     * Setup:
     *
     * One Location and an imported asset. A recycle of the asset holds its transaction open until an add of it to the Location
     * waits for it (`contend`).
     *
     * Assertions:
     *
     * The add counts nothing once the recycle commits, and the Location holds no asset: its count matches what its grid shows.
     *
     * Edge cases:
     *
     * On PostgreSQL the add's read sees the asset live until the recycle commits, and the recycle's removal from every Location
     * cannot see the add's uncommitted member.
     */
    val location: Location = addLocation("location")
    val asset: Asset = testContext.persistAsset()
    val added = new java.util.concurrent.atomic.AtomicInteger(-1)

    contend(
      first = testApp.service.library.recycleAssets(Set(asset.persistedId)),
      second = added.set(testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId)).assetIds.size)
    )

    added.get shouldEqual 0
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set()
    locationCounts(location.persistedId) shouldEqual 0
  }

  test("Recycling an asset waits for its removal from a Location to commit") {

    /**
     * Setup:
     *
     * A Location holding one of two imported assets. A removal of both from the Location holds its transaction open until a
     * recycle of the one the Location does not hold waits for it (`contend`).
     *
     * Assertions:
     *
     * The recycle waits, though the removal deletes no membership of its asset: the removal holds the assets themselves. Both
     * then succeed, the Location empty and the asset in the Trash.
     *
     * Edge cases:
     *
     * On PostgreSQL the two delete the memberships of a Location's asset each in an order of its own, so where one did not wait
     * for the other at the assets, each could hold a membership the other deletes next: a deadlock.
     */
    val location: Location = addLocation("location")
    val (member, other) = (testContext.persistAsset(), testContext.persistAsset())
    testApp.service.location.setLocation(location.persistedId, Set(member.persistedId))

    contend(
      first = testApp.service.location.removeAssets(location.persistedId, Set(member.persistedId, other.persistedId)): Unit,
      second = testApp.service.library.recycleAssets(Set(other.persistedId)): Unit
    )

    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set()
    inTheTrash(Set(member.persistedId, other.persistedId)) shouldEqual Set(other.persistedId)
  }

  test("Deleting a folder removes its assets from Locations") {

    /**
     * Setup:
     *
     * A Location holding an asset in a folder and an asset at the root; the folder is then deleted.
     *
     * Assertions:
     *
     * Only the root asset stays in the Location.
     */
    val location: Location = addLocation("location")
    val folder: Folder = testApp.service.folder.add("folder")
    val inFolder: Asset = testContext.persistAsset(folder = Some(folder))
    val atRoot: Asset = testContext.persistAsset()
    testApp.service.location.setLocation(location.persistedId, Set(inFolder.persistedId, atRoot.persistedId))

    testApp.service.library.deleteFolderById(folder.persistedId)

    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(atRoot.persistedId)
  }

  test("Deleting an asset row cascades to its Location memberships") {

    /**
     * Setup:
     *
     * A Location holding two assets; the row of one of them is deleted directly, the way the purge pipeline and dangling-asset
     * pruning do.
     *
     * Assertions:
     *
     * The Location drops the deleted asset by schema cascade alone, in both its asset IDs and its count.
     */
    val location: Location = addLocation("location")
    val asset: Asset = testContext.persistAsset()
    val keeper: Asset = testContext.persistAsset()
    testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId, keeper.persistedId))

    testApp.service.asset.deleteById(asset.persistedId)

    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(keeper.persistedId)
    locationCounts(location.persistedId) shouldEqual 1
  }

  test("Locations and Categories are listed by path with counts and Category names, parents first") {

    /**
     * Setup:
     *
     * Categories "Italy" (holding "Rome" and "Alba") and "france" (holding "paris"), top-level Locations "Geneva" and "Zurich",
     * and three imported assets: two in "Rome", one in "Geneva".
     *
     * Assertions:
     *
     * Rows list in case-insensitive name order at the top level with each category directly followed by its own Locations, every
     * Location carries its category's name, and each row has its asset count.
     *
     * Edge cases:
     *
     * A Location whose name sorts before its category's ("Alba" under "Italy") still lists after it, lowercase names sort among
     * capitalized ones, and a category and an empty Location count zero.
     */
    val italy: Location = testApp.service.location.addCategory("Italy")
    val france: Location = testApp.service.location.addCategory("france")
    val rome: Location = addLocation("Rome", categoryId = Some(italy.persistedId))
    // Sorts before its category by name alone
    val alba: Location = addLocation("Alba", categoryId = Some(italy.persistedId))
    val paris: Location = addLocation("paris", categoryId = Some(france.persistedId))
    val geneva: Location = addLocation("Geneva")
    val zurich: Location = addLocation("Zurich")

    val asset1: Asset = testContext.persistAsset()
    val asset2: Asset = testContext.persistAsset()
    testApp.service.location.setLocation(rome.persistedId, Set(asset1.persistedId, asset2.persistedId))
    testApp.service.location.setLocation(geneva.persistedId, Set(testContext.persistAsset().persistedId))

    listedNames shouldEqual List("france", "paris", "Geneva", "Italy", "Alba", "Rome", "Zurich")

    val byId = testApp.service.location.getAll.map(location => location.persistedId -> location).toMap
    byId(rome.persistedId).categoryName shouldEqual Some("Italy")
    byId(alba.persistedId).categoryName shouldEqual Some("Italy")
    byId(paris.persistedId).categoryName shouldEqual Some("france")
    byId(geneva.persistedId).categoryName shouldEqual None
    byId(italy.persistedId).categoryName shouldEqual None

    val counts = locationCounts
    counts(rome.persistedId) shouldEqual 2
    counts(geneva.persistedId) shouldEqual 1
    counts(zurich.persistedId) shouldEqual 0
    counts(italy.persistedId) shouldEqual 0
  }

  test("The Location list includes triaged Locations and Categories only when requested") {

    /**
     * Setup:
     *
     * Italy, a Category of Browse, holding Rome, added in Browse, and Alba, added in Triage. Japan, a Category added in Triage,
     * holding Kyoto, added in Triage. Spain, a Category of Browse whose one Location, Vigo, was added in Triage. At the top level
     * Park, added in Browse, and Pier, added in Triage, which holds a triaged asset.
     *
     * Assertions:
     *
     * By default the list is Italy with only Rome, Park and Spain, in path order: Alba, Pier, Vigo and Japan with its Kyoto are
     * left out. Asked for the triaged ones, the list is every Category and Location, each row carrying its triaged flag, and Pier
     * counts its asset.
     *
     * Edge cases:
     *
     * Spain, whose Locations are all triaged, is still listed, with none of them. The read of every row lists them all whatever a
     * list is asked for.
     */
    val locations = testApp.service.location
    val italy = locations.addCategory("Italy")
    addLocation("Rome", Some(italy.persistedId))
    locations.addLocation("Alba", paris._1, paris._2, Some(italy.persistedId), fromTriage = true)
    val japan = locations.addCategory("Japan", fromTriage = true)
    locations.addLocation("Kyoto", paris._1, paris._2, Some(japan.persistedId), fromTriage = true)
    val spain = locations.addCategory("Spain")
    locations.addLocation("Vigo", paris._1, paris._2, Some(spain.persistedId), fromTriage = true)
    addLocation("Park")
    val pier = locations.addLocation("Pier", paris._1, paris._2, fromTriage = true)
    locations.setLocation(pier.persistedId, Set(triagedAsset().persistedId))
    val everyRow = List("Italy", "Alba", "Rome", "Japan", "Kyoto", "Park", "Pier", "Spain", "Vigo")

    locations.getListed().map(_.name) shouldBe List("Italy", "Rome", "Park", "Spain")
    locations.getListed(showTriaged = false) shouldBe locations.getListed()
    locations.getListed().exists(_.isTriaged) shouldBe false

    val all = locations.getListed(showTriaged = true)
    all.map(_.name) shouldBe everyRow
    all.filter(_.isTriaged).map(_.name) shouldBe List("Alba", "Japan", "Kyoto", "Pier", "Vigo")
    all.find(_.name == "Pier").value.numOfAssets shouldBe 1
    all.find(_.name == "Kyoto").value.categoryName shouldBe Some("Japan")

    listedNames shouldBe everyRow
  }

  test("Location operations see only the current Library and reject IDs from other Libraries") {

    /**
     * Setup:
     *
     * In the first repository, a category "shared name" holding a Location "Paris" with one asset. A second repository then gets
     * a category and a Location of the same names, a Location of its own under its category, and assets of its own.
     *
     * Assertions:
     *
     * Each repository sees only its own rows and counts. From the second repository, every read and mutation by the first
     * repository's IDs is not found and changes nothing, and a foreign asset mixed into a local batch is dropped. Back in the
     * first repository, its Location, category and membership are untouched.
     *
     * Edge cases:
     *
     * A foreign category as the parent of a new Location, a foreign Location with a local asset, and a foreign asset in a batch
     * of local ones.
     */
    val firstRepo: Repository = testContext.repository
    val category: Location = testApp.service.location.addCategory("shared name")
    val location: Location = addLocation("Paris", categoryId = Some(category.persistedId))
    val asset: Asset = testContext.persistAsset()
    testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))

    val secondRepo: Repository = testContext.persistRepository()
    switchContextRepo(secondRepo)

    // Same names are fine in another repository, and the first repository's rows are not visible
    val ownCategory: Location = testApp.service.location.addCategory("shared name")
    addLocation("Paris")
    listedNames shouldEqual List("Paris", "shared name")
    locationCounts.values.sum shouldEqual 0

    intercept[NotFoundException] {
      testApp.service.location.getById(location.persistedId)
    }
    intercept[NotFoundException] {
      testApp.service.location.rename(location.persistedId, "renamed")
    }
    intercept[NotFoundException] {
      testApp.service.location.moveToCategory(location.persistedId, None)
    }
    intercept[NotFoundException] {
      // A foreign category as the target
      addLocation("Under foreign", categoryId = Some(category.persistedId))
    }
    intercept[NotFoundException] {
      testApp.service.location.delete(category.persistedId)
    }
    intercept[NotFoundException] {
      testApp.service.location.setLocation(location.persistedId, Set(testContext.persistAsset(Some(secondRepo)).persistedId))
    }
    intercept[NotFoundException] {
      testApp.service.location.removeAssets(location.persistedId, Set(asset.persistedId))
    }
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set()

    // A foreign asset in an otherwise local batch is dropped
    val ownLocation: Location = addLocation("Own", categoryId = Some(ownCategory.persistedId))
    val ownAsset: Asset = testContext.persistAsset(Some(secondRepo))
    testApp.service.location
      .setLocation(ownLocation.persistedId, Set(ownAsset.persistedId, asset.persistedId))
      .assetIds
      .size shouldBe 1
    testApp.service.location.removeAssetsFromAllLocations(Set(asset.persistedId)) shouldEqual 0

    switchContextRepo(firstRepo)
    listedNames shouldEqual List("shared name", "Paris")
    (testApp.service.location.getById(location.persistedId): Location).categoryId shouldEqual Some(category.persistedId)
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(asset.persistedId)
    locationCounts(location.persistedId) shouldEqual 1
  }
}
