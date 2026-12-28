package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.sql.SQLException
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ a, be, should, shouldBe }

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FeatureOffException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.models.*
import altitude.core.service.Added
import altitude.core.service.LibrarySearchService
import altitude.core.service.LibraryService
import altitude.core.service.PurgeService
import altitude.core.service.TriageService
import altitude.core.util.Described
import altitude.core.util.DescribedPart
import altitude.core.util.DescribeRanking
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.TriageSubset
import altitude.core.util.Util

@DoNotDiscover class LibraryServiceTests(override val testApp: Altitude) extends IntegrationTestCore with WholeSearches {

  test("A move into a folder keeps a triaged asset in Triage and in its Sequence") {

    /**
     * Setup:
     *
     * A folder and two triaged assets in one Sequence; the first is moved into the folder.
     *
     * Assertions:
     *
     * The moved asset is in the folder and still triaged, in its Sequence, and the stats still count both assets in Triage.
     */
    val folder: Folder = testApp.service.folder.add("folder1")
    val frames = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    val sequenceId = UUID.randomUUID().toString
    testContext.setAssetSequence(frames, sequenceId)

    testApp.service.library.moveAssetsToFolder(Set(frames.head.persistedId), folder.persistedId)

    val moved = testApp.service.asset.getById(frames.head.persistedId)
    (moved.folderId, moved.isTriaged, moved.sequenceId) shouldBe (folder.persistedId, true, Some(sequenceId))
    val stats = testApp.service.stats.getStats
    (stats.getStatValue(Stats.TRIAGE_ASSETS), stats.getStatValue(Stats.SORTED_ASSETS)) shouldBe (2, 0)
  }

  test("Sorting removes selected assets from Triage and their Sequences and counts them as sorted") {

    /**
     * Setup:
     *
     * Three triaged assets in one Sequence; the first two are sorted.
     *
     * Assertions:
     *
     * The sort answers two. Both assets are out of Triage and in no Sequence, and the stats count them and their bytes sorted,
     * with one asset's left in Triage.
     *
     * Edge cases:
     *
     * The third asset, which the selection leaves out, stays triaged and in the Sequence.
     */
    val frames = List.fill(3)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)))
    val sequenceId = UUID.randomUUID().toString
    testContext.setAssetSequence(frames, sequenceId)

    testApp.service.triage.sortAssets(frames.take(2).map(_.persistedId).toSet).numOfAssets shouldBe 2

    for (asset <- frames.take(2)) {
      val sorted = testApp.service.asset.getById(asset.persistedId)
      (sorted.isTriaged, sorted.sequenceId) shouldBe (false, None)
    }
    val left = testApp.service.asset.getById(frames.last.persistedId)
    (left.isTriaged, left.sequenceId) shouldBe (true, Some(sequenceId))
    val stats = testApp.service.stats.getStats
    (stats.getStatValue(Stats.SORTED_ASSETS), stats.getStatValue(Stats.TRIAGE_ASSETS)) shouldBe (2, 1)
    (stats.getStatValue(Stats.SORTED_BYTES), stats.getStatValue(Stats.TRIAGE_BYTES)) shouldBe
      (2 * TestContext.ASSET_SIZE, TestContext.ASSET_SIZE)
  }

  /** The names of the context repository's Triaged folders */
  private def triagedFolders: Set[String] = testApp.service.folder.getAll.filter(_.isTriaged).map(_.name).toSet

  /** The names of the context repository's Triaged Locations, Categories among them */
  private def triagedLocations: Set[String] = testApp.service.location.getAll.filter(_.isTriaged).map(_.name).toSet

  test("Sorting brings the assets' folders, parent folders, Locations and Categories into Browse") {

    /**
     * Setup:
     *
     * Added in Triage: the folder Trips holding 2024 and Notes, the Category Italy holding the Locations Rome and Milan, and the
     * top-level Location Oslo. Four triaged assets: the first moved into 2024 and set to Rome, the second and the third moved
     * into Notes, one set to Milan and one to Oslo, and the fourth in no folder and no Location. The first and the fourth are
     * sorted as a selection, and then the search of Triage narrowed to Notes is sorted.
     *
     * Assertions:
     *
     * The selection's sort takes 2024 and Trips above it, and Rome and its Category Italy, into Browse: none is triaged after it.
     * The search's sort takes Notes, Milan and Oslo into Browse, so nothing is triaged in the end.
     *
     * Edge cases:
     *
     * Moving triaged assets into the folders and setting their Locations took nothing into Browse: every folder and Location was
     * still triaged before the first sort. Notes, Milan and Oslo, which held only the assets left in Triage, were still triaged
     * after it. The asset in no folder lands in the root folder, which is not triaged.
     */
    val folders = testApp.service.folder
    val locations = testApp.service.location
    val library = testApp.service.library
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val notes = folders.add("Notes", trips.id, fromTriage = true)
    val italy = locations.addCategory("Italy", fromTriage = true)
    val rome = locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId), fromTriage = true)
    val milan = locations.addLocation("Milan", 45.46, 9.19, Some(italy.persistedId), fromTriage = true)
    val oslo = locations.addLocation("Oslo", 59.9, 10.7, fromTriage = true)
    val List(first, second, third, fourth) = List.fill(4)(triagedAsset())
    library.moveAssetsToFolder(Set(first.persistedId), year.persistedId)
    library.moveAssetsToFolder(Set(second.persistedId, third.persistedId), notes.persistedId)
    locations.setLocation(rome.persistedId, Set(first.persistedId))
    locations.setLocation(milan.persistedId, Set(second.persistedId))
    locations.setLocation(oslo.persistedId, Set(third.persistedId))
    triagedFolders shouldBe Set("Trips", "2024", "Notes")
    triagedLocations shouldBe Set("Italy", "Rome", "Milan", "Oslo")

    testApp.service.triage.sortAssets(Set(first.persistedId, fourth.persistedId)).numOfAssets shouldBe 2

    triagedFolders shouldBe Set("Notes")
    triagedLocations shouldBe Set("Milan", "Oslo")
    testApp.service.asset.getById(fourth.persistedId).folderId shouldBe testContext.repository.rootFolderId
    folders.getById(testContext.repository.rootFolderId).isTriaged shouldBe false

    sortTriage(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, folderIds = Set(notes.persistedId))) shouldBe 2

    triagedFolders shouldBe Set.empty
    triagedLocations shouldBe Set.empty
  }

  private def inTriageNow(folder: Option[Folder] = None): Asset =
    testContext.insertAsset(testContext.makeAsset(folder = folder, isTriaged = true))

  private def turnTriageOff(): Unit = testApp.settings.saveOverrides(Map(Feature.Triage.setting -> Some("false")))

  /** Turns Triage off as another connection would, without calling this one's listeners, which would sort what is in Triage */
  private def turnTriageOffUnheard(): Unit = {
    testApp.DAO.settingOverride.setValues(Map(Feature.Triage.setting -> "false"))
    testApp.settings.load()
  }

  private def nowAsset(asset: Asset): Asset = testApp.service.asset.getById(asset.persistedId)

  private def storedRow(asset: Asset): (Any, Any) = {
    val row = testApp.txManager
      .asReadOnly(query("SELECT is_triaged, sequence_id, folder_id FROM asset WHERE id = ?", asset.persistedId))
      .head
    (Set("0", "false").contains(row("is_triaged").toString) && row("sequence_id") == null, row("folder_id").toString.trim)
  }

  test("Turning Triage off sorts everything in it, and leaves the Trash and the other Libraries as they are") {

    /**
     * Setup:
     *
     * In Triage, an asset in no folder and two frames of a Sequence in a Triaged folder under another one, one of them at a
     * Triaged Location of a triaged Category. In the Trash, an asset recycled from Triage in no folder and one from the lower
     * Triaged folder. A sorted asset, an empty Triaged folder and an empty Triaged Location. Another Library has an asset in
     * Triage. Triage is turned off in the first.
     *
     * Assertions:
     *
     * As many assets are sorted as were counted before the switch was saved. The one in no folder is in the root folder and the
     * others in the folder they were in, in no Sequence. No folder, Location or Category is triaged any more. The stats count the
     * three as sorted and nothing in Triage. The other Library's asset is still in its Triage.
     *
     * Edge cases:
     *
     * The assets in the Trash were not counted, and are still there, counted as recycled. They are out of Triage too, the one in
     * no folder in the root folder, so each is among the sorted assets once it is restored.
     */
    val trip = testApp.service.folder.add("Trip", fromTriage = true)
    val day = testApp.service.folder.add("Day 1", Some(trip.persistedId), fromTriage = true)
    testApp.service.folder.add("Empty", fromTriage = true): Unit
    val portugal = testApp.service.location.addCategory("Portugal", fromTriage = true)
    val harbor = testApp.service.location.addLocation("Harbor", 1, 2, Some(portugal.persistedId), fromTriage = true)
    testApp.service.location.addLocation("Nowhere", 1, 2, fromTriage = true): Unit
    val loose = inTriageNow()
    val frames = List.fill(2)(inTriageNow(Some(day)))
    testContext.setAssetSequence(frames, UUID.randomUUID().toString)
    testApp.service.location.setLocation(harbor.persistedId, Set(frames.head.persistedId))
    val sorted = testContext.insertAsset()
    val (looseInTrash, dayInTrash) = (inTriageNow(), inTriageNow(Some(day)))
    testApp.service.library.recycleAssets(Set(looseInTrash, dayInTrash).map(_.persistedId)): Unit
    val library = testContext.repository
    val other = testContext.persistRepository()
    switchContextRepo(other)
    val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(other), isTriaged = true))
    switchContextRepo(library)

    val counted = testApp.service.triage.triagedCount()
    turnTriageOff()

    counted shouldBe 3
    val inTriage = loose :: frames
    inTriage.map(nowAsset(_).isTriaged) shouldBe List(false, false, false)
    inTriage.map(nowAsset(_).sequenceId) shouldBe List(None, None, None)
    inTriage.map(nowAsset(_).folderId) shouldBe List(library.rootFolderId, day.persistedId, day.persistedId)
    testApp.service.triage.triagedCount() shouldBe 0
    testApp.txManager.asReadOnly {
      for (table <- List("folder", "location"))
        query(s"SELECT id FROM $table WHERE repository_id = ? AND is_triaged = TRUE", library.persistedId) shouldBe Nil
    }
    val stats = testApp.service.stats.getStats
    (stats.getTriageAssetCount, stats.getSortedAssetCount, stats.getRecycledAssetCount) shouldBe (0, 4, 2)

    List(looseInTrash, dayInTrash).map(nowAsset(_).isRecycled) shouldBe List(true, true)
    storedRow(looseInTrash) shouldBe (true, library.rootFolderId)
    storedRow(dayInTrash) shouldBe (true, day.persistedId)
    testApp.service.library.restoreRecycledAssets(Set(looseInTrash, dayInTrash).map(_.persistedId)): Unit
    testApp.service.stats.getStats.getSortedAssetCount shouldBe 6
    nowAsset(sorted).folderId shouldBe library.rootFolderId

    switchContextRepo(other)
    nowAsset(foreign).isTriaged shouldBe true
    testApp.service.triage.triagedCount() shouldBe 1
  }

  test("An import that is under way while Triage is turned off leaves nothing in Triage") {

    /**
     * Setup:
     *
     * Twelve images are imported, four at a time, and Triage is turned off as the third is done. Two more assets were read by the
     * pipeline before that and complete afterwards: one as usual, and one in a transaction that read the switch as on and commits
     * only once it is off and everything was sorted.
     *
     * Assertions:
     *
     * Every one of them is sorted, in the root folder, and the stats count them all as sorted and none in Triage.
     *
     * Edge cases:
     *
     * A folder and a Category added in Triage by the transaction that commits last are of Browse too.
     */
    val (late, open) = (persisted(), persisted())
    val done = java.util.concurrent.atomic.AtomicInteger()
    val writers = List.fill(4)(onAnotherThread {
      (1 to 3).foreach {
        _ =>
          testContext.insertAsset(testContext.makeAsset(isTriaged = true)): Unit
          if (done.incrementAndGet() == 3) turnTriageOff()
      }
    })
    writers.foreach((thread, _) => joined(thread))
    writers.flatMap((_, failure) => failure.get) shouldBe Nil
    testApp.service.triage.triagedCount() shouldBe 0

    testApp.service.intake.completeImport(late).folderId shouldBe testContext.repository.rootFolderId

    testApp.settings.saveOverrides(Map(Feature.Triage.setting -> None))
    testApp.txManager.withTransaction {
      testApp.service.intake.completeImport(open).isTriaged shouldBe true
      testApp.service.folder.add("Late", fromTriage = true).isTriaged shouldBe true
      testApp.service.location.addCategory("Late", fromTriage = true).isTriaged shouldBe true
      turnTriageOffUnheard()
    }

    List(late, open).map(nowAsset(_).isTriaged) shouldBe List(false, false)
    nowAsset(open).folderId shouldBe testContext.repository.rootFolderId
    testApp.service.folder.getAll.filter(_.isTriaged) shouldBe Nil
    testApp.service.location.getAll.filter(_.isTriaged) shouldBe Nil
    val stats = testApp.service.stats.getStats
    (stats.getTriageAssetCount, stats.getSortedAssetCount) shouldBe (0, 14)
  }

  private def persisted(): Asset = testApp.service.intake.persistAndIndex(testContext.makeAsset(isTriaged = true))

  test("The Undo of a sort is refused with Triage off, and one under way as Triage is turned off leaves nothing in Triage") {

    /**
     * Setup:
     *
     * An asset in no folder, then one in a Triaged folder, is sorted. The sort is undone with Triage off, and again with Triage
     * on, which is then turned off inside the Undo's transaction, after the asset is back.
     *
     * Assertions:
     *
     * The first Undo is refused, and no row changes. The one under way puts the asset back into Triage, where it was, and the
     * asset is sorted again once the Undo commits. The stats then count nothing in Triage.
     *
     * Edge cases:
     *
     * The Triaged folder is triaged again within the transaction, and is in Browse once it commits.
     */
    val triage = testApp.service.triage

    for (isInFolder <- List(false, true)) withClue(s"in a folder: $isInFolder: ") {
      val folder = Option.when(isInFolder)(testApp.service.folder.add("Drafts", fromTriage = true))
      val asset = inTriageNow(folder)
      val sort = triage.sortAssets(Set(asset.persistedId))
      val folderOnceSorted = nowAsset(asset).folderId

      turnTriageOff()
      val before = testContext.rowsOf(testContext.repository)
      intercept[FeatureOffException](triage.undoSort(sort)): Unit
      testContext.rowsOf(testContext.repository) shouldBe before

      testApp.settings.saveOverrides(Map(Feature.Triage.setting -> None))
      testApp.txManager.withTransaction {
        triage.undoSort(sort) shouldBe (Set(asset.persistedId), isInFolder)
        (nowAsset(asset).isTriaged, nowAsset(asset).folderId) shouldBe (true, asset.folderId)
        triagedFolders shouldBe folder.map(_.name).toSet
        turnTriageOffUnheard()
      }

      (nowAsset(asset).isTriaged, nowAsset(asset).folderId) shouldBe (false, folderOnceSorted)
      triagedFolders shouldBe Set.empty
      testApp.service.stats.getStats.getTriageAssetCount shouldBe 0
      testApp.settings.saveOverrides(Map(Feature.Triage.setting -> None))
    }
  }

  test("Only a saved change of the Triage switch sorts, in the Libraries it is a change for") {

    /**
     * Setup:
     *
     * An asset in Triage in a Library that follows the Defaults, and one in a Library that has Triage turned on by an override of
     * its own.
     *
     * Assertions:
     *
     * Nothing is sorted by a save of another Setting, by one that turns another Feature off, by one that turns Triage off with an
     * invalid value beside it, nor by one that sets Triage to what it is. Turned off on Defaults, it is sorted in the Library
     * that follows them alone.
     *
     * Edge cases:
     *
     * A server that stopped once the switch was saved and before anything was sorted sorts it with its next daily tasks, as at
     * its next start.
     */
    val library = testContext.repository
    val asset = inTriageNow()
    val overriding = testContext.persistRepository()
    switchContextRepo(overriding)
    // The row that a save made under another Default leaves, as a save of the Default's value writes none
    testApp.txManager.withTransaction(testApp.DAO.settingOverride.setValues(Map(Feature.Triage.setting -> "true")))
    testApp.settings.load()
    val kept = testContext.insertAsset(testContext.makeAsset(repository = Some(overriding), isTriaged = true))
    switchContextRepo(library)

    val valid = Settings.FACE_DETECTION_MIN_FACE_SIZE
    testApp.settings.saveOverrides(Map(valid -> Some("60")))
    testApp.settings.saveOverrides(Map(Feature.Albums.setting -> Some("false")))
    a[ValidationException] should be thrownBy
      testApp.settings.saveOverrides(Map(Feature.Triage.setting -> Some("false"), valid -> Some("none")))
    a[ValidationException] should be thrownBy
      testApp.settings.save(Map(Feature.Triage.setting -> "false", valid -> "none"))
    testApp.settings.saveOverrides(Map(Feature.Triage.setting -> Some("true")))
    testApp.settings.library.has(Feature.Triage) shouldBe true
    nowAsset(asset).isTriaged shouldBe true

    withSetting(Feature.Triage.setting, "false") {
      nowAsset(asset).isTriaged shouldBe false
      switchContextRepo(overriding)
      nowAsset(kept).isTriaged shouldBe true
    }

    testApp.txManager.withTransaction(testApp.DAO.settingOverride.setValues(Map(Feature.Triage.setting -> "false")))
    testApp.settings.load()
    nowAsset(kept).isTriaged shouldBe true
    testApp.runDailyTasks()
    nowAsset(kept).isTriaged shouldBe false
  }

  test("Moving a sorted asset into a Triaged folder brings that folder and its parent folders into Browse") {

    /**
     * Setup:
     *
     * Added in Triage: the folder Trips holding 2024, and the folder Hills. Two triaged assets, one of them in the Trash, and two
     * sorted assets, one of them in the Trash. The triaged asset in the Trash and the live one are moved into 2024, then the
     * sorted asset in the Trash into Hills, and then the live sorted asset into 2024.
     *
     * Assertions:
     *
     * The sorted asset out of the Trash takes Hills into Browse, and the live sorted asset takes 2024 and Trips above it: no
     * folder is triaged in the end, and each asset is in the folder it was moved into.
     *
     * Edge cases:
     *
     * A move of triaged assets alone leaves the flag: Trips, 2024 and Hills were still triaged with both triaged assets in 2024,
     * the one from the Trash restored and still triaged. Trips and 2024 were still triaged after the move into Hills.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val hills = folders.add("Hills", fromTriage = true)
    val (triaged, triagedInTrash) = (triagedAsset(), triagedAsset())
    val (sorted, sortedInTrash) = (testContext.insertAsset(), testContext.insertAsset())
    library.recycleAssets(Set(triagedInTrash.persistedId, sortedInTrash.persistedId))

    library.moveAssetsToFolder(Set(triaged.persistedId, triagedInTrash.persistedId), year.persistedId)

    triagedFolders shouldBe Set("Trips", "2024", "Hills")
    val restored = testApp.service.asset.getById(triagedInTrash.persistedId)
    (restored.isRecycled, restored.isTriaged, restored.folderId) shouldBe (false, true, year.persistedId)

    library.moveAssetsToFolder(Set(sortedInTrash.persistedId), hills.persistedId)

    triagedFolders shouldBe Set("Trips", "2024")
    testApp.service.asset.getById(sortedInTrash.persistedId).folderId shouldBe hills.persistedId

    library.moveAssetsToFolder(Set(sorted.persistedId), year.persistedId)

    triagedFolders shouldBe Set.empty
    testApp.service.asset.getById(sorted.persistedId).folderId shouldBe year.persistedId
  }

  test("Sorting skips assets in the Trash, already sorted assets and unknown IDs") {

    /**
     * Setup:
     *
     * A triaged asset, a triaged asset recycled from Triage and a sorted asset in a folder, with a triaged asset in a second
     * Library. All four are sorted in one selection, with an ID no asset has.
     *
     * Assertions:
     *
     * The sort answers one and refuses nothing: only the live triaged asset is sorted. The recycled asset stays in the Trash,
     * triaged and in no folder, the sorted asset stays in its folder, the stats count two sorted and one recycled, and no row of
     * the second Library changes.
     *
     * Edge cases:
     *
     * The same selection sorted again, which now holds nothing to sort, and an empty selection each answer zero and leave the
     * stats as they were.
     */
    val library = testContext.repository
    val folder: Folder = testApp.service.folder.add("folder1")
    val triaged = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    val recycled = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val sorted = testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))

    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), isTriaged = true))
    val otherRows = testContext.rowsOf(otherLibrary)
    switchContextRepo(library)

    val selection = Set(triaged, recycled, sorted, foreign).map(_.persistedId) + UUID.randomUUID().toString
    testApp.service.triage.sortAssets(selection).numOfAssets shouldBe 1

    def sortedAndRecycled = {
      val stats = testApp.service.stats.getStats
      (
        stats.getStatValue(Stats.SORTED_ASSETS),
        stats.getStatValue(Stats.TRIAGE_ASSETS),
        stats.getStatValue(Stats.RECYCLED_ASSETS))
    }
    testApp.service.asset.getById(triaged.persistedId).isTriaged shouldBe false
    val inTrash = testApp.service.asset.getById(recycled.persistedId)
    (inTrash.isRecycled, inTrash.isTriaged, inTrash.folderId) shouldBe (true, true, "")
    testApp.service.asset.getById(sorted.persistedId).folderId shouldBe folder.persistedId
    sortedAndRecycled shouldBe (2, 0, 1)
    testContext.rowsOf(otherLibrary) shouldBe otherRows

    testApp.service.triage.sortAssets(selection).numOfAssets shouldBe 0
    testApp.service.triage.sortAssets(Set.empty).numOfAssets shouldBe 0
    sortedAndRecycled shouldBe (2, 0, 1)
  }

  test("Moving a whole search moves only the assets matching at execution time") {

    /**
     * Setup:
     *
     * A search of Browse narrowed by a folder, a Person and Search text (`NarrowedSearch`), two assets in it, and a second
     * folder. A third asset comes to match the search after it is counted, and then the search's assets are moved into the second
     * folder.
     *
     * Assertions:
     *
     * The move answers the second folder, three assets moved and none left in the Trash, and the folder holds those three alone.
     *
     * Edge cases:
     *
     * With a description, the move is refused and writes nothing. The Exclusion, and the assets that each miss one filter, stay
     * as they were (`NarrowedSearch.run`).
     */
    val search = new NarrowedSearch()
    val destination: Folder = testApp.service.folder.add("destination")

    toldOf(search.run(testApp.service.library.moveMatching(_, _, destination.persistedId))) shouldBe
      (destination, search.matches, RestoreResult(Set.empty, duplicates = Set.empty), Set.empty)

    testApp.service.asset.getIdsInFolders(Set(destination.persistedId)) shouldBe search.matches
  }

  test("Moving all of Browse or Triage leaves concurrently recycled assets in the Trash") {

    /**
     * Setup:
     *
     * On PostgreSQL, two assets in Browse and then two in Triage. One of the two is recycled by its ID in a transaction held
     * open, which takes no turn on the folder tree. Meanwhile the whole view is moved into a folder: the move still matches both
     * assets, and waits for the row of the one being recycled (`whileHolding`).
     *
     * Assertions:
     *
     * Once the recycle has committed, the move answers the other asset alone, with no duplicate, and the folder holds that one.
     * The recycled asset is in the Trash: a search of live assets takes none out of it.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val library = testApp.service.library

    for ((name, view, isTriaged) <- List(("Browse", BROWSE, false), ("Triage", SearchQuery.TRIAGE_VIEW, true)))
      withClue(s"$name: ") {
        val List(recycled, other) = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = isTriaged)))
        val destination: Folder = testApp.service.folder.add(s"from $name")

        whileHolding(library.recycleAssets(Set(recycled.persistedId)): Unit) {
          () =>
            library.moveMatching(new SearchQuery(params = view), None, destination.persistedId).counts shouldBe
              BatchCounts(taken = 1, duplicates = 0): Unit
        }

        testApp.service.asset.getIdsInFolders(Set(destination.persistedId)) shouldBe Set(other.persistedId)
        inTheTrash(Set(recycled.persistedId, other.persistedId)) shouldBe Set(recycled.persistedId)
      }
  }

  /** What a move of these assets into the folder answers when each of them moves and none was in the Trash */
  private def movedInto(destination: Folder, assets: Asset*): (Folder, Set[String], RestoreResult, Set[String]) =
    (destination, assets.map(_.persistedId).toSet, RestoreResult(Set.empty, duplicates = Set.empty), Set.empty)

  private def assetsIn(folder: Folder): Set[String] = testApp.service.asset.getIdsInFolders(Set(folder.persistedId))

  /**
   * The two ways to move the asset from Browse to a new folder, each given the folder's name and its parent: as a picked asset,
   * and as a match of the whole of Browse with its triaged items shown
   */
  private def movesToNewFolder(asset: Asset): List[(String, (String, String) => (Added[Folder], MoveResult))] = {
    val library = testApp.service.library
    val browse = new SearchQuery(params = SearchQuery.repositoryView(withTriaged = true))
    List(
      "picked" ->
        (library.moveAssetsToNewFolder(Set(asset.persistedId), _, _, fromTriage = false, isRecycled = Some(false))),
      "a whole search" -> (library.moveMatchingToNewFolder(browse, None, _, _))
    )
  }

  test("Moving assets to a new folder creates it under the chosen parent") {

    /**
     * Setup:
     *
     * The folders Trips and Work, with three sorted assets in Work. Two of them are moved from Browse to a new folder under
     * Trips, its name Beach padded with spaces, with an ID that no asset has among theirs.
     *
     * Assertions:
     *
     * The move answers a folder that was not adopted, named Beach, under Trips and not triaged, and the two assets as moved into
     * it. The folder holds those two alone. The folder tree counts two assets in Beach and in Trips above it and one in Work, and
     * the stats are as they were, the assets being sorted before the move and after it.
     *
     * Edge cases:
     *
     * The ID of no asset is left out, not refused.
     */
    val folders = testApp.service.folder
    val List(trips, work) = List("Trips", "Work").map(folders.add(_))
    val List(first, second, left) = List.fill(3)(testContext.insertAsset(testContext.makeAsset(folder = Some(work))))
    val statsBefore = storedStats

    val (added, moved) = testApp.service.library.moveAssetsToNewFolder(
      Set(first.persistedId, second.persistedId, UUID.randomUUID.toString),
      "  Beach ",
      trips.persistedId,
      fromTriage = false,
      isRecycled = Some(false))

    added.adopted shouldBe false
    val beach = folders.getById(added.row.persistedId)
    (beach.name, beach.parentId, beach.isTriaged) shouldBe ("Beach", trips.persistedId, false)
    toldOf(moved) shouldBe movedInto(beach, first, second)
    assetsIn(beach) shouldBe Set(first.persistedId, second.persistedId)
    assetsIn(work) shouldBe Set(left.persistedId)

    val tree = folders.getTree().children
    tree.map(folder => folder.name -> folder.numOfAssets) shouldBe List("Trips" -> 2, "Work" -> 1)
    tree.head.children.map(folder => folder.name -> folder.numOfAssets) shouldBe List("Beach" -> 2)
    storedStats shouldBe statsBefore
  }

  test("An invalid new folder name or parent prevents both folder creation and the move") {

    /**
     * Setup:
     *
     * The folder Work, a deleted folder and one sorted asset, with a folder in a second Library. The asset is moved to a new
     * folder, picked and then over a whole search, each time refused: under Work's name in another case, under a blank name, one
     * holding a NUL and one of 251 characters, and, with a good name, under the deleted folder, under an ID that no folder has
     * and under the second Library's folder.
     *
     * Assertions:
     *
     * The taken name is a `DuplicateException`. The blank one is a `ValidationException`, and so are the other two, which name
     * the field. The parent in the Trash is an `IllegalOperationException` (`PARENT_FOLDER_IN_TRASH`), and the unknown parent and
     * the second Library's are a `NotFoundException` alike. After all of them every row of both Libraries is as it was: no folder
     * was made and the asset is where it was.
     */
    val folders = testApp.service.folder
    val library = testContext.repository
    val root = library.rootFolderId
    val asset = testContext.insertAsset()
    folders.add("Work")
    val deleted = folders.add("Deleted")
    testApp.service.library.deleteFolderById(deleted.persistedId)

    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign = folders.add("Foreign")
    switchContextRepo(library)

    def rows = List(library, otherLibrary).map(testContext.rowsOf)
    val before = rows
    val max = Api.Constraints.MAX_FOLDER_NAME_LENGTH

    for ((form, move) <- movesToNewFolder(asset)) withClue(s"$form: ") {
      intercept[DuplicateException](move("WORK", root)).message shouldBe None
      intercept[ValidationException](move(" \t ", root))
      refusesName(Api.Field.Folder.NAME, Const.Msg.Err.CONTROL_CHARACTERS)(move("Before\u0000after", root))
      refusesName(Api.Field.Folder.NAME, Const.Msg.Err.VALUE_TOO_LONG.format(max))(move("a" * (max + 1), root))
      intercept[IllegalOperationException](move("New", deleted.persistedId)).getMessage shouldBe
        Const.Msg.Err.PARENT_FOLDER_IN_TRASH
      intercept[NotFoundException](move("New", UUID.randomUUID.toString))
      intercept[NotFoundException](move("New", foreign.persistedId))
      rows shouldBe before
    }
  }

  test("A failed move rolls back folder creation, adoption or restoration") {

    /**
     * Setup:
     *
     * The Triaged folder Trips holding the Triaged folder Beach and a deleted folder, Hills, and one sorted asset, whose folder
     * the database refuses to change. The asset is moved from Browse, picked and then over a whole search, to a new folder under
     * Trips: a folder of a free name, then Beach, which the move adopts, and then Hills, which it restores.
     *
     * Assertions:
     *
     * Each move fails once its folder is there, and every row of the Library is as it was: there is no folder of the free name,
     * Beach and Trips above it are still triaged, and Hills is still in the Trash.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    folders.add("Beach", trips.id, fromTriage = true)
    val hills = folders.add("Hills", trips.id, fromTriage = true)
    testApp.service.library.deleteFolderById(hills.persistedId)
    val asset = testContext.insertAsset()
    val before = testContext.rowsOf(testContext.repository)
    val allowMoving = refuse("UPDATE OF folder_id", "asset", asset.persistedId)

    try
      for ((form, move) <- movesToNewFolder(asset); name <- List("New", "Beach", "Hills")) withClue(s"$form, $name: ") {
        intercept[SQLException](move(name, trips.persistedId))
        testContext.rowsOf(testContext.repository) shouldBe before
      }
    finally allowMoving()
  }

  test("A new destination in Triage stays triaged unless the move includes a sorted asset") {

    /**
     * Setup:
     *
     * The Triaged folder Trips, two triaged assets and a sorted one. In Triage, the first asset is moved, picked, to a new folder
     * Beach under Trips, and what a search of the rest of Triage matches, the second asset, to a new folder Hills there. Then the
     * first asset is moved to a new folder Dunes there with the sorted asset, as picked assets are when one of them was sorted
     * since.
     *
     * Assertions:
     *
     * Beach and Hills are Triaged folders, each holding its asset, which is still triaged, and Trips is still one. The sorted
     * asset takes Dunes and Trips into Browse, and leaves Beach and Hills triaged.
     *
     * Edge cases:
     *
     * The answer has Dunes as it was before the move, triaged. The name of a Triaged folder is refused in Triage, in words that
     * say what holds it, where an add in Browse adopts the folder: nothing is moved.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val trips = folders.add("Trips", fromTriage = true)
    val (first, second) = (triagedAsset(), triagedAsset())
    val sorted = testContext.insertAsset()
    def moveInTriage(name: String, assets: Asset*): (Added[Folder], MoveResult) =
      library.moveAssetsToNewFolder(
        assets.map(_.persistedId).toSet,
        name,
        trips.persistedId,
        fromTriage = true,
        isRecycled = Some(false))

    val (beach, _) = moveInTriage("Beach", first)
    val restOfTriage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW, exceptIds = Set(first.persistedId))
    val (hills, _) = library.moveMatchingToNewFolder(restOfTriage, None, "Hills", trips.persistedId)

    triagedFolders shouldBe Set("Trips", "Beach", "Hills")
    assetsIn(beach.row) shouldBe Set(first.persistedId)
    assetsIn(hills.row) shouldBe Set(second.persistedId)

    intercept[DuplicateException](moveInTriage("beach", second)).message shouldBe Some(Const.Msg.Err.FOLDER_NAME_TRIAGED)
    assetsIn(hills.row) shouldBe Set(second.persistedId)

    val (dunes, moved) = moveInTriage("Dunes", first, sorted)

    (dunes.row.isTriaged, moved.destination.isTriaged) shouldBe (true, true)
    triagedFolders shouldBe Set("Beach", "Hills")
    assetsIn(dunes.row) shouldBe Set(first.persistedId, sorted.persistedId)
    stillTriaged(first, second) shouldBe Set(first.persistedId, second.persistedId)
  }

  test("A move to a new folder in Browse adopts an existing Triaged folder with the same name") {

    /**
     * Setup:
     *
     * Added in Triage: Trips holding 2024, which holds Beach and Notes, with a triaged asset in Beach; and Italy holding Rome.
     * Another triaged asset is moved from Browse, its triaged items shown: picked, to a new folder BEACH under 2024, then over a
     * whole search to a new folder ROME under Italy, and then picked to a new folder Dunes under Notes.
     *
     * Assertions:
     *
     * The first two moves answer Beach and Rome themselves as adopted, each under its own name and no longer triaged, and Dunes
     * as not adopted. The moved assets are in the folder the move answers, and with the one Beach held. Every folder is in Browse
     * in the end, the folders above those three included, though only triaged assets were moved.
     *
     * Edge cases:
     *
     * Notes, beside Beach, is still triaged after Beach is adopted, until a folder of Browse is made in it. The assets stay
     * triaged: a move sorts nothing.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val beach = folders.add("Beach", year.id, fromTriage = true)
    val notes = folders.add("Notes", year.id, fromTriage = true)
    val italy = folders.add("Italy", fromTriage = true)
    val rome = folders.add("Rome", italy.id, fromTriage = true)
    val (held, asset) = (triagedAsset(), triagedAsset())
    testApp.service.library.moveAssetsToFolder(Set(held.persistedId), beach.persistedId)
    val List((_, movePicked), (_, moveMatching)) = movesToNewFolder(asset): @unchecked

    val (intoBeach, movedToBeach) = movePicked("BEACH", year.persistedId)

    (intoBeach.adopted, intoBeach.row.persistedId, intoBeach.row.name) shouldBe (true, beach.persistedId, "Beach")
    (intoBeach.row.isTriaged, movedToBeach.destination.isTriaged) shouldBe (false, false)
    toldOf(movedToBeach) shouldBe movedInto(beach, asset)
    assetsIn(beach) shouldBe Set(held.persistedId, asset.persistedId)
    triagedFolders shouldBe Set("Notes", "Italy", "Rome")

    val (intoRome, movedToRome) = moveMatching("ROME", italy.persistedId)

    (intoRome.adopted, intoRome.row.persistedId, intoRome.row.name) shouldBe (true, rome.persistedId, "Rome")
    toldOf(movedToRome) shouldBe movedInto(rome, held, asset)
    assetsIn(rome) shouldBe Set(held.persistedId, asset.persistedId)
    triagedFolders shouldBe Set("Notes")

    val (intoDunes, _) = movePicked("Dunes", notes.persistedId)

    (intoDunes.adopted, intoDunes.row.isTriaged) shouldBe (false, false)
    assetsIn(intoDunes.row) shouldBe Set(asset.persistedId)
    triagedFolders shouldBe Set.empty
    stillTriaged(held, asset) shouldBe Set(held.persistedId, asset.persistedId)
  }

  test("A move to a new folder with a recycled folder's name restores the folder and leaves its former assets in the Trash") {

    /**
     * Setup:
     *
     * The folders Trips and Work, each deleted with the one asset it holds, and a third asset. The third is moved from Browse,
     * picked, to a new folder TRIPS, and then over a whole search to a new folder WORK.
     *
     * Assertions:
     *
     * Each move answers the deleted folder, which is out of the Trash under the name as given, and the third asset alone as moved
     * into it. Neither counts as adopted.
     *
     * Edge cases:
     *
     * The assets deleted with the folders are still in the Trash, each in its folder.
     */
    val folders = testApp.service.folder
    val root = testContext.repository.rootFolderId
    val asset = testContext.insertAsset()
    val deleted = List("Trips", "Work").map {
      name =>
        val folder = folders.add(name)
        val inFolder = testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))
        testApp.service.library.deleteFolderById(folder.persistedId)
        (folder, inFolder)
    }

    for (((folder, inFolder), (form, move)) <- deleted.zip(movesToNewFolder(asset))) withClue(s"$form: ") {
      val (added, moved) = move(folder.name.toUpperCase, root)

      (added.adopted, added.row.persistedId) shouldBe (false, folder.persistedId)
      val restored = folders.getById(folder.persistedId)
      (restored.name, restored.isRecycled) shouldBe (folder.name.toUpperCase, false)
      toldOf(moved) shouldBe movedInto(restored, asset)
      assetsIn(restored) shouldBe Set(inFolder.persistedId, asset.persistedId)
      inTheTrash(assetsIn(restored)) shouldBe Set(inFolder.persistedId)
    }
  }

  test("Moving selected assets to a new folder creates the folder even when a recycled asset is skipped") {

    /**
     * Setup:
     *
     * Two sorted assets, the first recycled. Both are moved to a new folder, the move limited to assets outside the Trash, and
     * then the recycled one alone to a second new folder.
     *
     * Assertions:
     *
     * The first move answers the live asset alone as moved, with nothing restored and no duplicate, and its folder holds that
     * one. The second moves nothing and its folder is there, empty. The recycled asset is in the Trash in the end, in the folder
     * it was in, and the stats are as they were.
     */
    val folders = testApp.service.folder
    val root = testContext.repository.rootFolderId
    val List(recycled, live) = List.fill(2)(testContext.insertAsset())
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val statsBefore = storedStats
    def move(name: String, assets: Asset*): (Added[Folder], MoveResult) =
      testApp.service.library
        .moveAssetsToNewFolder(assets.map(_.persistedId).toSet, name, root, fromTriage = false, isRecycled = Some(false))

    val (both, movedOfBoth) = move("both", recycled, live)
    val (none, movedOfNone) = move("none", recycled)

    toldOf(movedOfBoth) shouldBe movedInto(both.row, live)
    assetsIn(both.row) shouldBe Set(live.persistedId)
    toldOf(movedOfNone) shouldBe movedInto(none.row)
    folders.getTree().children.map(folder => folder.name -> folder.numOfAssets) shouldBe List("both" -> 1, "none" -> 0)
    val inTrash = testApp.service.asset.getById(recycled.persistedId)
    (inTrash.isRecycled, inTrash.folderId) shouldBe (true, recycled.folderId)
    storedStats shouldBe statsBefore
  }

  test("Moving a whole search to a new folder moves only the assets matching at execution time") {

    /**
     * Setup:
     *
     * A search of Browse narrowed by a folder, a Person and Search text (`NarrowedSearch`), two assets in it. A third comes to
     * match it after it is counted, and then the search's assets are moved to a new folder.
     *
     * Assertions:
     *
     * The move answers the new folder and three assets moved, and the folder holds those three alone. The folder tree counts them
     * there, and the stats count every asset sorted, as before the move.
     *
     * Edge cases:
     *
     * With a description, the move is refused, makes no folder and writes nothing. The Exclusion, and the assets that each miss
     * one filter, stay as they were (`NarrowedSearch.run`). The search matches nothing once its assets are moved: moved again to
     * a second new folder, it moves nothing and makes the folder, empty.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library
    val root = testContext.repository.rootFolderId
    val search = new NarrowedSearch()

    val (added, moved) = search.run(library.moveMatchingToNewFolder(_, _, "new", root))

    added.adopted shouldBe false
    toldOf(moved) shouldBe (added.row, search.matches, RestoreResult(Set.empty, duplicates = Set.empty), Set.empty)
    assetsIn(added.row) shouldBe search.matches
    testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS) shouldBe search.matches.size + search.left.size

    testApp.service.librarySearch.count(search.query) shouldBe 0
    val (empty, movedOfNone) = library.moveMatchingToNewFolder(search.query, None, "empty", root)

    toldOf(movedOfNone) shouldBe movedInto(empty.row)
    val counts = folders.getTree().children.map(folder => folder.name -> folder.numOfAssets).toMap
    (counts("new"), counts("empty")) shouldBe (search.matches.size, 0)
  }

  test("Moving all of Browse to a new folder leaves concurrently recycled assets in the Trash") {

    /**
     * Setup:
     *
     * On PostgreSQL, two assets. One is recycled by its ID in a transaction held open, which takes no turn on the folder tree.
     * Meanwhile the whole of Browse is moved to a new folder: the move still matches both assets, and waits for the row of the
     * one being recycled (`whileHolding`).
     *
     * Assertions:
     *
     * Once the recycle has committed, the move takes the other asset alone, with no duplicate, and the new folder holds that one.
     * The recycled asset is in the Trash.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val library = testApp.service.library
    val root = testContext.repository.rootFolderId
    val List(recycled, other) = List.fill(2)(testContext.insertAsset())

    whileHolding(library.recycleAssets(Set(recycled.persistedId)): Unit) {
      () =>
        library.moveMatchingToNewFolder(new SearchQuery(params = BROWSE), None, "new", root)._2.counts shouldBe
          BatchCounts(taken = 1, duplicates = 0): Unit
    }

    val List(made) = testApp.service.folder.getTree().children: @unchecked
    assetsIn(made) shouldBe Set(other.persistedId)
    inTheTrash(Set(recycled.persistedId, other.persistedId)) shouldBe Set(recycled.persistedId)
  }

  test("Moving assets to a new folder waits for the folder tree lock before reading assets or locking rows") {

    /**
     * Setup:
     *
     * On PostgreSQL, two assets. While a folder delete holds the tree's turn, both are moved to a new folder as picked assets,
     * and the whole of Browse to another, each in a transaction of its own. While the two wait, one of the assets is recycled by
     * its ID and a third comes to Browse (`whileTheTreeIsHeld`).
     *
     * Assertions:
     *
     * The recycle ends without waiting, so neither move holds the asset's row while it waits for its turn. Once each has the
     * turn, the move of the picked assets takes the one still out of the Trash, and the move of the whole search takes that one
     * and the one that came while it waited. Both folders are there.
     */
    val library = testApp.service.library
    val root = testContext.repository.rootFolderId
    val List(recycled, other) = List.fill(2)(testContext.insertAsset())
    val picked = Set(recycled.persistedId, other.persistedId)

    whileTheTreeIsHeld(recycled)(
      () =>
        library.moveAssetsToNewFolder(picked, "picked", root, fromTriage = false, isRecycled = Some(false))._2.counts shouldBe
          BatchCounts(taken = 1, duplicates = 0): Unit,
      () =>
        library.moveMatchingToNewFolder(new SearchQuery(params = BROWSE), None, "matching", root)._2.counts shouldBe
          BatchCounts(taken = 2, duplicates = 0): Unit
    )

    testApp.service.folder.getTree().children.map(_.name) shouldBe List("matching", "picked")
  }

  test("Of two concurrent moves to a new folder with the same name, only the first succeeds") {

    /**
     * Setup:
     *
     * Two assets, each moved in a transaction of its own to a new folder Trips. The first move is held open until the second
     * waits on it.
     *
     * Assertions:
     *
     * The second finds the folder the first made and is refused as a duplicate. There is one Trips, holding the first asset, and
     * the second asset is in the folder it was in.
     */
    val root = testContext.repository.rootFolderId
    val List(first, second) = List.fill(2)(testContext.insertAsset())
    def move(asset: Asset): Unit =
      testApp.service.library.moveAssetsToNewFolder(
        Set(asset.persistedId),
        "Trips",
        root,
        fromTriage = false,
        isRecycled = Some(false)): Unit

    contend(first = move(first), second = intercept[DuplicateException](move(second)): Unit)

    val List(trips) = testApp.service.folder.getTree().children: @unchecked
    assetsIn(trips) shouldBe Set(first.persistedId)
    testApp.service.asset.getById(second.persistedId).folderId shouldBe second.folderId
  }

  test("An operation on a whole search is logged with its name, its matches and its Exclusions") {

    /**
     * Setup:
     *
     * Four triaged assets. Triage is sorted as a whole with two excluded, then Browse is moved into a folder, moved to a new
     * folder and recycled, and then the Trash is purged with one excluded. The lines that the services of these operations log at
     * INFO are captured.
     *
     * Assertions:
     *
     * Each operation logs one line: its name, how many assets the search matched and how many Exclusions it had. A move to a new
     * folder logs the folder besides, and a purge, which can take fewer than match, how many it marked.
     *
     * Edge cases:
     *
     * A sort and a purge of picked assets, which have an INFO line of their own, log that one.
     */
    val library = testApp.service.library
    val List(sorted, purged, excluded, picked) = List.fill(4)(triagedAsset())
    val folder: Folder = testApp.service.folder.add("folder")
    def excluding(view: Map[String, Any], assets: Asset*): SearchQuery =
      new SearchQuery(params = view, exceptIds = assets.map(_.persistedId).toSet)

    val services = List(classOf[LibrarySearchService], classOf[LibraryService], classOf[TriageService], classOf[PurgeService])
    val lines = LoggedLine.during {
      testApp.service.triage.sortMatching(excluding(SearchQuery.TRIAGE_VIEW, excluded, picked), None).numOfAssets shouldBe 2
      library.moveMatching(excluding(BROWSE), None, folder.persistedId).counts shouldBe BatchCounts(taken = 2, duplicates = 0)
      library.moveMatchingToNewFolder(excluding(BROWSE), None, "Beach", folder.persistedId)._2.moved.size shouldBe 2
      library.recycleMatching(excluding(BROWSE), None).recycled.size shouldBe 2
      val trash = excluding(TRASH, sorted)
      testApp.service.purge.purgeMatching(trash, None, testApp.service.purge.countPurge(trash).bound) shouldBe 1

      testApp.service.triage.sortAssets(Set(picked.persistedId)).numOfAssets shouldBe 1
      testApp.service.purge.purgeSelectedAssets(Set(sorted.persistedId))
    }

    val logged = lines.filter(line => line.level.isGreaterOrEqual(Level.INFO) && services.exists(_.getName == line.logger))
    logged.map(_.message) shouldBe List(
      "Sort over a whole search: 2 assets match, 2 excluded",
      "Move over a whole search: 2 assets match, 0 excluded",
      "Move to new folder over a whole search: 2 assets match, 0 excluded",
      "Moved 2 asset(s) to folder [Beach], added with the move",
      "Recycle over a whole search: 2 assets match, 0 excluded",
      "Purge over a whole search: 1 assets match, 1 excluded",
      "Marked 1 assets for purging",
      "Sorted 1 assets out of Triage",
      "Marked 1 assets for purging"
    )
  }

  test("A sort during a folder delete waits for the tree's turn") {

    /**
     * Setup:
     *
     * On PostgreSQL, an empty folder and a triaged asset in no folder. A delete of the folder is held open in a transaction of
     * its own, and then a sort of the asset starts (`whileHolding`).
     *
     * Assertions:
     *
     * The sort waits, though the delete holds no row the sort reads or writes: it takes the tree's turn before its rows, as the
     * delete did. Once the delete commits, the asset is sorted into the root folder.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val folder: Folder = testApp.service.folder.add("folder1")
    val asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))

    whileHolding(testApp.service.library.deleteFolderById(folder.persistedId))(
      () => (testApp.service.triage.sortAssets(Set(asset.persistedId)).numOfAssets shouldBe 1): Unit)

    val sorted = testApp.service.asset.getById(asset.persistedId)
    (sorted.isTriaged, sorted.folderId) shouldBe (false, testContext.repository.rootFolderId)
  }

  /** A triaged asset in no folder, with no file */
  private def triagedAsset(filename: String = Util.randomStr(50)): Asset =
    testContext.insertAsset(testContext.makeAsset(filename = filename, isTriaged = true))

  /** The IDs of the assets among these that are still triaged */
  private def stillTriaged(assets: Asset*): Set[String] =
    assets.map(asset => testApp.service.asset.getById(asset.persistedId)).filter(_.isTriaged).map(_.persistedId).toSet

  /** Sorts what a search with no description matches: the whole of Triage unless the search narrows it */
  private def sortTriage(narrowedTo: SearchQuery = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)): Int =
    testApp.service.triage.sortMatching(narrowedTo, description = None).numOfAssets

  test("Sorting a whole Triage search includes assets beyond the search total cap") {

    /**
     * Setup:
     *
     * Three triaged assets, two of them in one Sequence and the third moved into a folder. Beside them a sorted asset, a triaged
     * asset recycled from Triage, and a triaged asset in a second Library. The whole of Triage is sorted, by a search whose total
     * is capped at one.
     *
     * Assertions:
     *
     * The sort answers three, though the search's total stops at its cap: all three assets are out of Triage and in no Sequence,
     * the two in no folder in the root folder and the third still in its own. The stats count four sorted, none in Triage and one
     * recycled.
     *
     * Edge cases:
     *
     * The recycled asset stays triaged in the Trash, no row of the second Library changes, and the same sort again, with nothing
     * left in Triage, answers zero.
     */
    val library = testContext.repository
    val folder: Folder = testApp.service.folder.add("folder1")
    val frames = List.fill(2)(triagedAsset())
    testContext.setAssetSequence(frames, UUID.randomUUID().toString)
    val inFolder = triagedAsset()
    testApp.service.library.moveAssetsToFolder(Set(inFolder.persistedId), folder.persistedId)
    testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))
    val recycled = triagedAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), isTriaged = true))
    val otherRows = testContext.rowsOf(otherLibrary)
    switchContextRepo(library)

    val wholeOfTriage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW, totalCap = 1)
    testApp.service.librarySearch.cappedCount(wholeOfTriage) shouldBe 2
    sortTriage(wholeOfTriage) shouldBe 3

    for (asset <- frames) {
      val sorted = testApp.service.asset.getById(asset.persistedId)
      (sorted.isTriaged, sorted.sequenceId, sorted.folderId) shouldBe (false, None, library.rootFolderId)
    }
    val sortedInFolder = testApp.service.asset.getById(inFolder.persistedId)
    (sortedInFolder.isTriaged, sortedInFolder.folderId) shouldBe (false, folder.persistedId)
    val stats = testApp.service.stats.getStats
    (
      stats.getStatValue(Stats.SORTED_ASSETS),
      stats.getStatValue(Stats.TRIAGE_ASSETS),
      stats.getStatValue(Stats.RECYCLED_ASSETS)) shouldBe (4, 0, 1)

    val inTrash = testApp.service.asset.getById(recycled.persistedId)
    (inTrash.isRecycled, inTrash.isTriaged) shouldBe (true, true)
    testContext.rowsOf(otherLibrary) shouldBe otherRows
    sortTriage(wholeOfTriage) shouldBe 0
  }

  test("Sorting a search narrowed by a folder sorts the triaged assets in the folder and below it") {

    /**
     * Setup:
     *
     * A folder with a subfolder, and a second folder. Four triaged assets: one moved into the folder, one into its subfolder, one
     * into the second folder, and one in no folder. Triage narrowed by the first folder is sorted.
     *
     * Assertions:
     *
     * The sort answers two: the assets in the folder and in its subfolder are out of Triage, each still in its own folder, while
     * the asset in the second folder and the one in no folder stay triaged.
     *
     * Edge cases:
     *
     * Triage narrowed by the root folder is the whole of Triage: its sort takes out the two that were left, the one in no folder
     * included.
     */
    val folder: Folder = testApp.service.folder.add("folder1")
    val subfolder: Folder = testApp.service.folder.add(name = "folder1_1", parentId = folder.id)
    val otherFolder: Folder = testApp.service.folder.add("folder2")
    val List(inFolder, inSubfolder, elsewhere, folderless) = List.fill(4)(triagedAsset())
    List(inFolder -> folder, inSubfolder -> subfolder, elsewhere -> otherFolder).foreach {
      (asset, destination) => testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), destination.persistedId)
    }

    sortTriage(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, folderIds = Set(folder.persistedId))) shouldBe 2

    stillTriaged(inFolder, inSubfolder, elsewhere, folderless) shouldBe Set(elsewhere.persistedId, folderless.persistedId)
    testApp.service.asset.getById(inFolder.persistedId).folderId shouldBe folder.persistedId
    testApp.service.asset.getById(inSubfolder.persistedId).folderId shouldBe subfolder.persistedId

    val root = testContext.repository.rootFolderId
    sortTriage(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, folderIds = Set(root))) shouldBe 2
    stillTriaged(elsewhere, folderless) shouldBe Set.empty
  }

  test("Sorting a search narrowed by a Person sorts the triaged assets with a Face of that Person") {

    /**
     * Setup:
     *
     * Two people. Four triaged assets, with Faces of: the first Person, both people, the second Person, and nobody. Triage
     * narrowed by the first Person is sorted.
     *
     * Assertions:
     *
     * The sort answers two: the two assets with a Face of the first Person are out of Triage.
     *
     * Edge cases:
     *
     * The asset with the second Person's Face alone and the one with no Face stay triaged.
     */
    val List(alice, bob) = List("Alice", "Bob").map(name => testApp.service.person.addPerson(Person(name = Some(name))))
    val List(withAlice, withBoth, withBob, withNobody) = List.fill(4)(triagedAsset())
    List(alice -> withAlice, alice -> withBoth, bob -> withBoth, bob -> withBob).zipWithIndex.foreach {
      case ((person, asset), seed) => testContext.addTestFace(person, asset, TestContext.unitVector(seed)): Unit
    }

    sortTriage(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, personIds = Set(alice.persistedId))) shouldBe 2

    stillTriaged(withAlice, withBoth, withBob, withNobody) shouldBe Set(withBob.persistedId, withNobody.persistedId)
  }

  test("Sorting a search narrowed by a Location sorts the triaged assets in that Location") {

    /**
     * Setup:
     *
     * Two Locations. Four triaged assets: two in the first Location, one in the second, and one in neither. Triage narrowed by
     * the first Location is sorted.
     *
     * Assertions:
     *
     * The sort answers two: the two assets in the first Location are out of Triage.
     *
     * Edge cases:
     *
     * The asset in the second Location and the one in no Location stay triaged.
     */
    val beach = testApp.service.location.addLocation("Beach", 1, 2)
    val lake = testApp.service.location.addLocation("Lake", 3, 4)
    val List(onBeach, alsoOnBeach, onLake, nowhere) = List.fill(4)(triagedAsset())
    testApp.service.location.setLocation(beach.persistedId, Set(onBeach.persistedId, alsoOnBeach.persistedId))
    testApp.service.location.setLocation(lake.persistedId, Set(onLake.persistedId))

    sortTriage(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, locationIds = Set(beach.persistedId))) shouldBe 2

    stillTriaged(onBeach, alsoOnBeach, onLake, nowhere) shouldBe Set(onLake.persistedId, nowhere.persistedId)
  }

  test("Sorting a search narrowed by Search text sorts the triaged assets the text finds") {

    /**
     * Setup:
     *
     * Four triaged assets: two with "beach" in their file names, one named for a lake and one for a hill. Triage is sorted three
     * times, narrowed by Search text each time: text that finds nothing, "lake", and the excluded term "-beach" alone.
     *
     * Assertions:
     *
     * Narrowed by "lake" the sort answers one: the asset the text finds is out of Triage and the other three stay triaged.
     *
     * Edge cases:
     *
     * Search text that finds nothing sorts nothing and answers zero. An excluded term alone, which is matched over the Library
     * rather than from the text's own hits, sorts what it leaves in: "-beach" takes out the hill's asset and leaves the two it
     * excludes triaged.
     */
    val all @ List(beach, alsoBeach, lake, hill) =
      List("beach one.jpg", "beach two.jpg", "lake.jpg", "hill.jpg").map(triagedAsset)

    def narrowedBy(text: String) = new SearchQuery(params = SearchQuery.TRIAGE_VIEW, text = Some(text))

    sortTriage(narrowedBy("mountain")) shouldBe 0
    stillTriaged(all*) shouldBe all.map(_.persistedId).toSet

    sortTriage(narrowedBy("lake")) shouldBe 1
    stillTriaged(all*) shouldBe Set(beach, alsoBeach, hill).map(_.persistedId)

    sortTriage(narrowedBy("-beach")) shouldBe 1
    stillTriaged(all*) shouldBe Set(beach, alsoBeach).map(_.persistedId)
  }

  test("Sorting a search narrowed by a Triage subset sorts the assets in that subset") {

    /**
     * Setup:
     *
     * A Location holding one triaged asset, and two triaged assets in no Location. Triage narrowed by the No location subset is
     * sorted.
     *
     * Assertions:
     *
     * The sort answers two: the two assets in no Location are out of Triage.
     *
     * Edge cases:
     *
     * The asset in the Location stays triaged.
     */
    val beach = testApp.service.location.addLocation("Beach", 1, 2)
    val List(onBeach, nowhere, alsoNowhere) = List.fill(3)(triagedAsset())
    testApp.service.location.setLocation(beach.persistedId, Set(onBeach.persistedId))

    sortTriage(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, subset = Some(TriageSubset.NoLocation))) shouldBe 2

    stillTriaged(onBeach, nowhere, alsoNowhere) shouldBe Set(onBeach.persistedId)
  }

  test("Sorting a whole search leaves the assets excluded from it as they were") {

    /**
     * Setup:
     *
     * Three triaged assets in no folder, two of them frames of one Sequence, and a triaged asset in a Triaged folder. Triage is
     * sorted as a whole with one frame and the asset in the folder excluded.
     *
     * Assertions:
     *
     * The sort answers two, as the search's count did: the two assets that are not excluded are out of Triage. Each excluded
     * asset is as it was: triaged, the frame in its Sequence and in no folder, the other in its folder, which stays triaged. The
     * stats count two sorted and two in Triage.
     *
     * Edge cases:
     *
     * An excluded asset that the search no longer matches, one of the two just sorted, changes nothing: the next sort takes out
     * the frame left in Triage and leaves the asset in the folder, which is excluded from it too.
     */
    val List(frame, excludedFrame, alone, excludedInFolder) = List.fill(4)(triagedAsset())
    testContext.setAssetSequence(List(frame, excludedFrame), UUID.randomUUID().toString)
    val folder: Folder = testApp.service.folder.add("folder1", fromTriage = true)
    testApp.service.library.moveAssetsToFolder(Set(excludedInFolder.persistedId), folder.persistedId)

    def current(asset: Asset): Asset = testApp.service.asset.getById(asset.persistedId)
    def excluding(assets: Asset*): SearchQuery =
      new SearchQuery(params = SearchQuery.TRIAGE_VIEW, exceptIds = assets.map(_.persistedId).toSet)
    val before = List(excludedFrame, excludedInFolder).map(current)
    before.head.sequenceId.isDefined shouldBe true

    testApp.service.librarySearch.count(excluding(excludedFrame, excludedInFolder)) shouldBe 2
    sortTriage(excluding(excludedFrame, excludedInFolder)) shouldBe 2

    stillTriaged(frame, alone) shouldBe Set.empty
    List(excludedFrame, excludedInFolder).map(current) shouldBe before
    testApp.service.folder.getById(folder.persistedId).isTriaged shouldBe true
    val stats = testApp.service.stats.getStats
    (stats.getStatValue(Stats.SORTED_ASSETS), stats.getStatValue(Stats.TRIAGE_ASSETS)) shouldBe (2, 2)

    sortTriage(excluding(alone, excludedInFolder)) shouldBe 1
    stillTriaged(excludedFrame, excludedInFolder) shouldBe Set(excludedInFolder.persistedId)
  }

  test("Sorting a whole search is refused outside Triage") {

    /**
     * Setup:
     *
     * A triaged asset. A sort is asked of a search of Browse, of Browse with the triaged assets shown, of the Trash, and of a
     * search that names no view.
     *
     * Assertions:
     *
     * Each is refused as an illegal operation that says only a search of Triage is sorted whole, and sorts nothing: the asset
     * stays triaged and the stats count it in Triage.
     */
    val asset = triagedAsset()
    val browse = Map[String, Any](FieldConst.Asset.IS_RECYCLED -> false, FieldConst.Asset.IS_TRIAGED -> false)
    val browseWithTriaged = Map[String, Any](FieldConst.Asset.IS_RECYCLED -> false)
    val trash = Map[String, Any](FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> false)

    List(browse, browseWithTriaged, trash, Map.empty[String, Any]).foreach {
      view =>
        withClue(s"$view: ") {
          intercept[IllegalOperationException](sortTriage(new SearchQuery(params = view))).getMessage shouldBe
            Const.Msg.Err.SORT_OUTSIDE_TRIAGE
        }
    }

    stillTriaged(asset) shouldBe Set(asset.persistedId)
    testApp.service.stats.getStats.getStatValue(Stats.TRIAGE_ASSETS) shouldBe 1
  }

  test("Sorting a whole Describe search is refused") {

    /**
     * Setup:
     *
     * A triaged asset. A sort is asked of the whole of Triage with a description beside the search, as a request carries one.
     *
     * Assertions:
     *
     * It is refused as an illegal operation that says a Describe search's results are not acted on as a whole, and sorts nothing:
     * the asset stays triaged.
     *
     * Edge cases:
     *
     * A search that carries the description itself, as one part of a sorted Describe search's ranking does, is refused the same
     * way.
     */
    val asset = triagedAsset()
    val wholeOfTriage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)

    intercept[IllegalOperationException](
      testApp.service.triage.sortMatching(wholeOfTriage, description = Some("a dog on a beach"))).getMessage shouldBe
      Const.Msg.Err.WHOLE_SEARCH_DESCRIBED

    val ranking = DescribeRanking(SceneEmbedding(IArray(1f)), minCosine = 0, limit = 1, weakerRatio = 0)
    val nearerPart = wholeOfTriage.describedBy(Described(ranking, DescribedPart.Nearer))
    intercept[IllegalOperationException](sortTriage(nearerPart)).getMessage shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED

    stillTriaged(asset) shouldBe Set(asset.persistedId)
  }

  test("Sorting includes assets imported after the search was counted") {

    /**
     * Setup:
     *
     * Two triaged assets, counted by the search of the whole of Triage as a confirmation would show them. A third triaged asset
     * is imported after the count, and then the same search is sorted.
     *
     * Assertions:
     *
     * The sort answers three, not the two counted: it sorts what the search matches when it runs, so the asset imported meanwhile
     * is out of Triage with the others and Triage is empty.
     */
    val wholeOfTriage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
    val counted = List.fill(2)(triagedAsset())
    testApp.service.librarySearch.count(wholeOfTriage) shouldBe 2
    val importedMeanwhile = triagedAsset()

    sortTriage(wholeOfTriage) shouldBe 3

    stillTriaged(importedMeanwhile :: counted*) shouldBe Set.empty
    testApp.service.librarySearch.count(wholeOfTriage) shouldBe 0
  }

  test("Sorting a whole search waits for a concurrent restore and includes the restored assets") {

    /**
     * Setup:
     *
     * On PostgreSQL, a triaged asset recycled from Triage. Its restore is held open in a transaction of its own, and then a sort
     * of the whole of Triage starts (`whileHolding`).
     *
     * Assertions:
     *
     * The sort waits: it takes the tree's turn before it reads what its search matches, as the restore took it. Once the restore
     * commits, the sort answers one and the restored asset is out of Triage, where a search read before the turn would have
     * matched nothing.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val asset = triagedAsset()
    testApp.service.library.recycleAssets(Set(asset.persistedId))

    whileHolding(testApp.service.library.restoreRecycledAssets(Set(asset.persistedId)): Unit)(
      () => (sortTriage() shouldBe 1): Unit)

    val sorted = testApp.service.asset.getById(asset.persistedId)
    (sorted.isRecycled, sorted.isTriaged) shouldBe (false, false)
  }

}
