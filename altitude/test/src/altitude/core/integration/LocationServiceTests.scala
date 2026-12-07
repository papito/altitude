package altitude.core.integration

import altitude.test.TestContext
import java.util.Locale
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ shouldBe, shouldEqual }
import org.scalatest.tagobjects.Slow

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
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.models.Repository

@DoNotDiscover class LocationServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private val paris = (48.8566, 2.3522)

  private def addLocation(name: String, categoryId: Option[String] = None): Location =
    testApp.service.location.addLocation(name, paris._1, paris._2, categoryId)

  private def locationCounts: Map[String, Int] =
    testApp.service.location.getAll.map(location => location.persistedId -> location.numOfAssets).toMap

  private def listedNames: List[String] = testApp.service.location.getAll.map(_.name)

  test("Names are trimmed and cannot be empty, for Locations and categories") {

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

  test("A Location and a category are stored with their triaged flag, off unless they carry it") {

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

  test(
    "A Location or category name with a control character, longer than 250 characters in NFC, or of too long a name key, is refused") {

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
     * as a raw `SQLException`. The repository keeps "Existing" alone.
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

  test("An asset's Locations are read in path order with their category names, and an asset in none has none") {

    /**
     * Setup:
     *
     * A category "Italy" holding "Rome", the top-level Locations "Alba" and "Zurich", and two imported assets: the first in Rome,
     * Zurich and Alba, the second in none.
     *
     * Assertions:
     *
     * The first asset's Locations come in path order, Alba, then Rome under Italy, then Zurich, Rome carrying its category's name
     * and the others none; the second asset has no Locations.
     *
     * Edge cases:
     *
     * "Alba" sorts before "Italy › Rome" because a Location under a category sorts by the category's name.
     */
    val italy: Location = testApp.service.location.addCategory("Italy")
    val rome: Location = addLocation("Rome", Some(italy.persistedId))
    val alba: Location = addLocation("Alba")
    val zurich: Location = addLocation("Zurich")

    val inThree: Asset = testContext.persistAsset()
    val inNone: Asset = testContext.persistAsset()
    List(rome, zurich, alba).foreach(
      location => testApp.service.location.addAssets(location.persistedId, Set(inThree.persistedId)))

    val locations = testApp.service.location.getLocationsOfAsset(inThree.persistedId)
    locations.map(_.persistedId) shouldEqual List(alba.persistedId, rome.persistedId, zurich.persistedId)
    locations.map(_.categoryName) shouldEqual List(None, Some("Italy"), None)
    testApp.service.location.getLocationsOfAsset(inNone.persistedId) shouldBe Nil
  }

  test("Locations and categories are listed in natural order on both engines, a renamed one by its new name") {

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

  test("Categories and Locations share one case-insensitive name pool per repository") {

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

  test("Location and category names that differ only by case fold, canonical form or compatibility form are duplicates") {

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

  test("A Location needs a pin in range") {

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

  test("A Location can be added under a category, and only under a category") {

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

  test("Move a Location to a category and back to the top level") {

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

  test("Rename a Location and a category") {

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

  test("Deleting a category moves its Locations to the top level") {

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
    testApp.service.location.addAssets(paris.persistedId, Set(asset.persistedId))

    testApp.service.location.deleteById(category.persistedId)

    intercept[NotFoundException] {
      testApp.service.location.getById(category.persistedId)
    }
    val remaining = testApp.service.location.getAll
    remaining.map(_.persistedId) shouldEqual List(lyon.persistedId, paris.persistedId)
    remaining.map(_.categoryId) shouldEqual List(None, None)
    remaining.map(_.categoryName) shouldEqual List(None, None)
    testApp.service.location.getAssetIds(paris.persistedId) shouldEqual Set(asset.persistedId)
  }

  test("A selection larger than a statement's parameter limit is added to and removed from a Location", Slow) {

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

    testApp.service.location.addAssets(location.persistedId, selection) shouldEqual 1
    testApp.service.location.removeAssets(location.persistedId, selection) shouldEqual 1
    testApp.service.location.addAssets(location.persistedId, selection) shouldEqual 1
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
    testApp.service.location.addAssets(location.persistedId, Set(asset.persistedId))
    testApp.service.location.addAssets(other.persistedId, Set(asset.persistedId))

    testApp.service.location.deleteById(location.persistedId)

    intercept[NotFoundException] {
      testApp.service.location.getById(location.persistedId)
    }
    intercept[NotFoundException] {
      testApp.service.location.deleteById(location.persistedId)
    }

    val stillThere: Asset = testApp.service.asset.getById(asset.persistedId)
    stillThere.isRecycled shouldBe false
    testApp.service.location.getAssetIds(other.persistedId) shouldEqual Set(asset.persistedId)
  }

  test("Adding assets to a Location is idempotent and an asset can be in many Locations") {

    /**
     * Setup:
     *
     * Two Locations and two imported assets in the root folder; one asset is added to the first Location twice and to the second
     * once.
     *
     * Assertions:
     *
     * Each add counts only the assets that were not already members, each Location holds exactly its own assets, and the asset
     * itself stays in its folder and is not recycled.
     *
     * Edge cases:
     *
     * Adding an asset that is already a member alongside a new one, and adding an empty set.
     */
    val location1: Location = addLocation("one")
    val location2: Location = addLocation("two")
    val asset1: Asset = testContext.persistAsset()
    val asset2: Asset = testContext.persistAsset()

    testApp.service.location.addAssets(location1.persistedId, Set(asset1.persistedId)) shouldEqual 1
    // asset1 is already a member, so only asset2 counts
    testApp.service.location.addAssets(location1.persistedId, Set(asset1.persistedId, asset2.persistedId)) shouldEqual 1
    testApp.service.location.addAssets(location2.persistedId, Set(asset1.persistedId)) shouldEqual 1
    testApp.service.location.addAssets(location2.persistedId, Set()) shouldEqual 0

    testApp.service.location.getAssetIds(location1.persistedId) shouldEqual Set(asset1.persistedId, asset2.persistedId)
    testApp.service.location.getAssetIds(location2.persistedId) shouldEqual Set(asset1.persistedId)

    val asset: Asset = testApp.service.asset.getById(asset1.persistedId)
    asset.folderId shouldEqual testContext.repository.rootFolderId
    asset.isRecycled shouldBe false
  }

  test("Recycled and unknown assets are not added, and a category holds no assets") {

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
      testApp.service.location.addAssets(location.persistedId, Set(asset.persistedId, recycled.persistedId, "bogus"))

    added shouldEqual 1
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(asset.persistedId)

    intercept[IllegalOperationException] {
      testApp.service.location.addAssets(category.persistedId, Set(asset.persistedId))
    }
    intercept[NotFoundException] {
      testApp.service.location.addAssets("bogus", Set(asset.persistedId))
    }
    testApp.service.location.getAssetIds(category.persistedId) shouldEqual Set()
  }

  test("Two adds of one asset to a Location at once both succeed, the second counting only what it added") {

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
      first = counts.add(testApp.service.location.addAssets(location.persistedId, Set(asset1.persistedId))): Unit,
      second =
        counts.add(testApp.service.location.addAssets(location.persistedId, Set(asset1.persistedId, asset2.persistedId))): Unit
    )

    counts.toArray.toList shouldEqual List(1, 1)
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(asset1.persistedId, asset2.persistedId)
    locationCounts(location.persistedId) shouldEqual 2
  }

  test("Two adds of the same assets to a Location at once, read in opposite orders, both succeed") {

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
      counts.add(testApp.service.location.addAssets(target.persistedId, both)): Unit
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

  test("An add racing a recycle of the asset leaves it out of the Location") {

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
      second = added.set(testApp.service.location.addAssets(location.persistedId, Set(asset.persistedId)))
    )

    added.get shouldEqual 0
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set()
    locationCounts(location.persistedId) shouldEqual 0
  }

  test("Removing assets from a Location leaves the assets alone") {

    /**
     * Setup:
     *
     * A Location holding two imported assets; one of them is removed twice.
     *
     * Assertions:
     *
     * The first removal counts one, the Location keeps only the other asset, and the removed asset is not recycled.
     *
     * Edge cases:
     *
     * Removing an asset that is no longer a member counts zero.
     */
    val location: Location = addLocation("location")
    val asset1: Asset = testContext.persistAsset()
    val asset2: Asset = testContext.persistAsset()
    testApp.service.location.addAssets(location.persistedId, Set(asset1.persistedId, asset2.persistedId))

    testApp.service.location.removeAssets(location.persistedId, Set(asset1.persistedId)) shouldEqual 1
    testApp.service.location.removeAssets(location.persistedId, Set(asset1.persistedId)) shouldEqual 0

    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(asset2.persistedId)
    (testApp.service.asset.getById(asset1.persistedId): Asset).isRecycled shouldBe false
  }

  test("Recycling an asset removes it from every Location and restoring does not add it back") {

    /**
     * Setup:
     *
     * Two Locations: one holds the asset to recycle and a keeper, the other holds only the asset to recycle.
     *
     * Assertions:
     *
     * Recycling the asset drops it from both Locations, and restoring it from the recycle bin leaves both Locations as they were.
     */
    val location1: Location = addLocation("one")
    val location2: Location = addLocation("two")
    val asset: Asset = testContext.persistAsset()
    val keeper: Asset = testContext.persistAsset()
    testApp.service.location.addAssets(location1.persistedId, Set(asset.persistedId, keeper.persistedId))
    testApp.service.location.addAssets(location2.persistedId, Set(asset.persistedId))

    testApp.service.library.recycleAssets(Set(asset.persistedId))

    testApp.service.location.getAssetIds(location1.persistedId) shouldEqual Set(keeper.persistedId)
    testApp.service.location.getAssetIds(location2.persistedId) shouldEqual Set()

    testApp.service.library.restoreRecycledAssets(Set(asset.persistedId))

    testApp.service.location.getAssetIds(location1.persistedId) shouldEqual Set(keeper.persistedId)
    testApp.service.location.getAssetIds(location2.persistedId) shouldEqual Set()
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
    testApp.service.location.addAssets(location.persistedId, Set(inFolder.persistedId, atRoot.persistedId))

    testApp.service.library.deleteFolderById(folder.persistedId)

    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(atRoot.persistedId)
  }

  test("Deleting an asset row removes its Location memberships through the schema") {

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
    testApp.service.location.addAssets(location.persistedId, Set(asset.persistedId, keeper.persistedId))

    testApp.service.asset.deleteById(asset.persistedId)

    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(keeper.persistedId)
    locationCounts(location.persistedId) shouldEqual 1
  }

  test("Locations are listed by path, a category before its Locations, with counts and category names") {

    /**
     * Setup:
     *
     * Categories "Italy" (holding "Rome" and "Alba") and "france" (holding "paris"), top-level Locations "Geneva" and "Zurich",
     * and two imported assets: both in "Rome", one in "Geneva".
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
    testApp.service.location.addAssets(rome.persistedId, Set(asset1.persistedId, asset2.persistedId))
    testApp.service.location.addAssets(geneva.persistedId, Set(asset1.persistedId))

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

  test("Locations are scoped to the repository and foreign IDs change nothing") {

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
    testApp.service.location.addAssets(location.persistedId, Set(asset.persistedId))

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
      testApp.service.location.deleteById(category.persistedId)
    }
    intercept[NotFoundException] {
      testApp.service.location.addAssets(location.persistedId, Set(testContext.persistAsset(Some(secondRepo)).persistedId))
    }
    intercept[NotFoundException] {
      testApp.service.location.removeAssets(location.persistedId, Set(asset.persistedId))
    }
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set()

    // A foreign asset in an otherwise local batch is dropped
    val ownLocation: Location = addLocation("Own", categoryId = Some(ownCategory.persistedId))
    val ownAsset: Asset = testContext.persistAsset(Some(secondRepo))
    testApp.service.location.addAssets(ownLocation.persistedId, Set(ownAsset.persistedId, asset.persistedId)) shouldEqual 1
    testApp.service.location.removeAssetsFromAllLocations(Set(asset.persistedId)) shouldEqual 0

    switchContextRepo(firstRepo)
    listedNames shouldEqual List("shared name", "Paris")
    (testApp.service.location.getById(location.persistedId): Location).categoryId shouldEqual Some(category.persistedId)
    testApp.service.location.getAssetIds(location.persistedId) shouldEqual Set(asset.persistedId)
    locationCounts(location.persistedId) shouldEqual 1
  }
}
