package altitude.core.integration

import altitude.test.StatementCall
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.convertToCollectionLoneElementWrapper
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.shouldBe
import org.scalatest.tagobjects.Slow
import org.scalatest.time.Minutes
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import altitude.core.*
import altitude.core.models.*
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.Util

@DoNotDiscover class LibraryServiceRecycleTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with SearchPlans
  with WholeSearches {
  test("Recycle multiple assets") {

    /**
     * Setup:
     *
     * Eight assets in the root folder; five of them are recycled together, then recycled again.
     *
     * Assertions:
     *
     * Only the five are recycled, and the recycled and sorted stats count exactly the right assets and bytes.
     *
     * Edge cases:
     *
     * Recycling assets that are already recycled changes nothing, the stats included.
     */
    val assetsToRecycle = (1 to 5).map(_ => testContext.persistAsset())

    val otherAssets = (1 to 3).map(_ => testContext.persistAsset())

    val idsToRecycle = assetsToRecycle.map(_.persistedId).toSet
    testApp.service.library.recycleAssets(idsToRecycle)
    testApp.service.library.recycleAssets(idsToRecycle)

    testApp.service.asset.queryRecycled(new Query()).records.length shouldBe assetsToRecycle.size
    testApp.service.asset.query(new Query()).records.length shouldBe otherAssets.size

    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe assetsToRecycle.size
    stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe assetsToRecycle.map(_.sizeBytes).sum

    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe otherAssets.size
    stats.getStatValue(Stats.SORTED_BYTES) shouldBe otherAssets.map(_.sizeBytes).sum
  }

  test("Rename asset and attempt to rename a recycled asset") {

    /**
     * Setup:
     *
     * One asset in the root folder, renamed, then recycled.
     *
     * Assertions:
     *
     * The new name shows on the returned asset and on a fresh read.
     *
     * Edge cases:
     *
     * A recycled asset cannot be renamed.
     */
    var asset: Asset = testContext.persistAsset()
    var updatedAsset: Asset = testApp.service.asset.rename(asset.persistedId, "newName")
    updatedAsset.fileName shouldBe "newName"

    updatedAsset = testApp.service.asset.getById(asset.persistedId)
    updatedAsset.fileName shouldBe "newName"

    testApp.service.library.recycleAssets(Set(asset.persistedId))

    intercept[IllegalOperationException] {
      testApp.service.asset.rename(asset.persistedId, "newName2")
    }
  }

  test("Recycle asset") {

    /**
     * Setup:
     *
     * Two users each add an asset to the same repository, and the first recycles one of them.
     *
     * Assertions:
     *
     * Assets belong to the repository, not the user: the first user sees both, recycling moves one to the recycle bin, and
     * another repository's recycle bin is empty.
     */
    testContext.persistAsset()

    val user2 = testContext.persistUser()
    testApp.service.user.switchContextToUser(user2)

    testContext.persistAsset(user = Some(user2))

    switchContextUser(testContext.users.head)
    testApp.service.asset.query(new Query()).records.length shouldBe 2

    val asset: Asset = testApp.service.asset.query(new Query()).records.head
    testApp.service.library.recycleAssets(Set(asset.persistedId))

    testApp.service.asset.query(new Query()).records.length shouldBe 1
    testApp.service.asset.queryRecycled(new Query()).records.length shouldBe 1

    val repo2 = testContext.persistRepository()
    switchContextRepo(repo2)

    testApp.service.asset.queryRecycled(new Query()).records.length shouldBe 0
  }

  test("Get recycled asset") {

    /**
     * Setup:
     *
     * One asset, recycled.
     *
     * Assertions:
     *
     * A recycled asset is still read by its ID.
     */
    val asset: Asset = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(asset.persistedId))
    testApp.service.asset.getById(asset.persistedId)
  }

  test("Recycle folder assets") {

    /**
     * Setup:
     *
     * Two top-level folders and a child of the second, with an asset in each; both top-level folders are deleted.
     *
     * Assertions:
     *
     * Deleting a folder recycles its assets and those of its descendants: all three are recycled.
     */
    val folder1: Folder = testApp.service.folder.add("folder1")

    val folder2: Folder = testApp.service.folder.add("folder2")

    val folder2_1: Folder = testApp.service.folder.add(name = "folder2_1", parentId = folder2.id)

    var asset1: Asset = testContext.persistAsset(folder = Some(folder1))
    var asset2: Asset = testContext.persistAsset(folder = Some(folder2))
    var asset3: Asset = testContext.persistAsset(folder = Some(folder2_1))

    testApp.service.library.deleteFolderById(folder1.persistedId)
    testApp.service.library.deleteFolderById(folder2.persistedId)

    asset1 = testApp.service.asset.getById(asset1.persistedId)
    asset2 = testApp.service.asset.getById(asset2.persistedId)
    asset3 = testApp.service.asset.getById(asset3.persistedId)

    asset1.isRecycled shouldBe true
    asset2.isRecycled shouldBe true
    asset3.isRecycled shouldBe true
  }

  test("Recycling a selection that includes a recycled asset counts only the newly recycled one") {

    /**
     * Setup:
     *
     * A Person with a Face on each of two assets. The first asset is recycled on its own, then both are recycled together.
     *
     * Assertions:
     *
     * The second recycle counts only the second asset: the recycled stats hold two assets, and the person's face count drops to
     * zero, not below it.
     */
    val person = testApp.service.person.addPerson(Person())
    testContext.addTestFacesAndAssets(person, assetCount = 2)
    val assets = testApp.service.asset.query(new Query()).records

    testApp.service.library.recycleAssets(Set(assets.head.persistedId))
    testApp.service.library.recycleAssets(assets.map(_.persistedId).toSet)

    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 2
    stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe assets.map(_.sizeBytes).sum
    testApp.service.person.getById(person.persistedId).numOfFaces shouldBe 0
  }

  test("A recycle of a whole search puts every asset it matches as it runs, and no other, in the Trash") {

    /**
     * Setup:
     *
     * A search of Browse narrowed by a folder, a Person and Search text (`NarrowedSearch`), two assets in it. A third comes to
     * match it after it is counted, and then the search's assets are recycled.
     *
     * Assertions:
     *
     * The recycle answers three, and those three are in the Trash.
     *
     * Edge cases:
     *
     * The recycle is refused beside a description, writing nothing. The Exclusion, and the assets that each miss one filter, stay
     * as they were (`NarrowedSearch.run`).
     */
    val search = new NarrowedSearch()

    search.run(testApp.service.library.recycleMatching) shouldBe BatchCounts(taken = 3)

    inTheTrash(search.matches ++ search.left) shouldBe search.matches
  }

  test("A recycle of a whole search waits for the tree's turn, holding no row, and reads its matches after it") {

    /**
     * Setup:
     *
     * On PostgreSQL, two assets and a recycle of the whole of Browse, which starts while a folder delete holds the tree's turn.
     * While it waits, one of the two is recycled by its ID and a third asset comes to Browse (`whileTheTreeIsHeld`).
     *
     * Assertions:
     *
     * The recycle of the one asset ends without waiting, so the whole recycle holds no row while it waits for its turn. Once it
     * has the turn it answers two, the assets in Browse then, the one that came while it waited among them, and all three are in
     * the Trash.
     */
    val List(recycled, other) = List.fill(2)(testContext.insertAsset())

    val arrived = whileTheTreeIsHeld(recycled)(
      () => (testApp.service.library.recycleMatching(new SearchQuery(params = BROWSE), None).taken shouldBe 2): Unit)

    val all = Set(recycled, other, arrived).map(_.persistedId)
    inTheTrash(all) shouldBe all
  }

  test("A recycle of a whole search takes its assets out of their albums and Locations without reading what they leave") {

    /**
     * Setup:
     *
     * Two assets of Browse, each in one album and one Location: one is recycled by its ID, and then the whole of Browse is, with
     * the statements of each recycle watched (`StatementCall`).
     *
     * Assertions:
     *
     * The recycle by ID answers the memberships it removed, which an Undo of a Curation recycling puts back, and reads them from
     * both tables for it. The whole recycle, whose answer has none, reads neither, and leaves its asset in no album and no
     * Location.
     */
    val List(byId, bySearch) = List.fill(2)(testContext.insertAsset().persistedId): @unchecked
    val album = testApp.service.album.add("Best").persistedId
    val location = testApp.service.location.addLocation("Lisbon", 38.72, -9.14).persistedId
    testApp.service.album.addAssets(album, Set(byId, bySearch))
    testApp.service.location.addAssets(location, Set(byId, bySearch))

    def membershipTablesReadBy(recycle: => Any): Set[String] =
      testApp.txManager.withTransaction {
        val reads = StatementCall.during(recycle).filter(_.isRun).map(_.sql.trim).filter(_.startsWith("SELECT"))
        Set("album_asset", "location_asset").filter(table => reads.exists(_.contains(s"FROM $table")))
      }

    membershipTablesReadBy {
      testApp.service.library.recycleAssets(Set(byId)).memberships shouldBe
        Memberships(albums = Map(album -> Set(byId)), locations = Map(location -> Set(byId)))
    } shouldBe Set("album_asset", "location_asset")

    membershipTablesReadBy {
      testApp.service.library.recycleMatching(new SearchQuery(params = BROWSE), None).taken shouldBe 1
    } shouldBe Set.empty

    inTheTrash(Set(bySearch)) shouldBe Set(bySearch)
    testApp.service.album.getMemberships(Set(bySearch)) shouldBe Map.empty
    testApp.service.location.getMemberships(Set(bySearch)) shouldBe Map.empty
  }

  test("A purge of a whole search of the Trash deletes the assets counted for its confirmation, and none recycled since") {

    /**
     * Setup:
     *
     * A search of the Trash narrowed by a folder and a Person (`NarrowedSearch`), three assets in it, which are counted as the
     * purge's confirmation counts them. A fourth is then recycled into the search, and the search's assets are purged by that
     * count.
     *
     * Assertions:
     *
     * The count is three. The purge answers three and takes those out of the recycled stats, and the purge queue deletes their
     * rows. The fourth stays in the Trash.
     *
     * Edge cases:
     *
     * One of the three carries no recycle stamp, and is taken as one that was there before any. The purge is refused beside a
     * description, writing nothing. The Exclusion, and the assets that each miss one filter, stay in the Trash as they were
     * (`NarrowedSearch.run`).
     */
    val library = testApp.service.library
    val search = new NarrowedSearch(inTrash = true)
    search.addDuplicate()
    val counted = search.matches
    testApp.txManager.withTransaction(update("UPDATE asset SET recycled_at = NULL WHERE id = ?", counted.head))

    val confirmed = library.countPurge(search.query)
    confirmed.count shouldBe 3
    search.run(library.purgeMatching(_, _, confirmed.bound)) shouldBe 3

    val inTrash = search.left ++ search.matches -- counted
    inTrash.size shouldBe search.left.size + 1
    testApp.service.stats.getStats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe inTrash.size
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(1, Seconds))) {
      testApp.service.asset.queryAll(new Query()).records.filter(_.isRecycled).map(_.persistedId).toSet shouldBe inTrash
    }
  }

  test("A purge of a whole search that would take other assets than were counted deletes nothing") {

    /**
     * Setup:
     *
     * Three assets in the Trash, counted for a purge's confirmation. A second repository recycles an asset after them all. Then
     * the purge is submitted over each of the searches and after each of the changes below, one at a time.
     *
     * Assertions:
     *
     * Each is an `IllegalOperationException` in the words the dialog shows, and no row of either repository changes: a search
     * that leaves one of the three out, one counted without an asset it now holds, and one of as many assets but another in the
     * place of one counted, as where one comes to match and one leaves; one of the three restored, and that one recycled again;
     * and an asset recycled since whose stamp is not later than the latest counted, as by a clock set back. With that one
     * excluded and the three as counted, the purge answers three.
     *
     * Edge cases:
     *
     * The stamp the count carries is the latest of the repository's own Trash, not the second repository's later one. A Trash
     * that holds nothing is counted as none, and a purge by that count answers 0.
     */
    val library = testApp.service.library
    def trash(except: String*): SearchQuery = new SearchQuery(params = TRASH, exceptIds = except.toSet)
    val first = testContext.repository
    val none = library.countPurge(trash())
    none.count shouldBe 0
    library.purgeMatching(trash(), None, none.bound) shouldBe 0

    val List(a, b, c, later) = List.fill(4)(testContext.insertAsset().persistedId): @unchecked
    library.recycleAssets(Set(a, b))
    val latest = library.recycleAssets(Set(c)).recycledAt.get

    val second = testContext.persistRepository()
    switchContextRepo(second)
    library.recycleAssets(Set(testContext.insertAsset(testContext.makeAsset(repository = Some(second))).persistedId))
    val secondBefore = testContext.rowsOf(second)
    switchContextRepo(first)

    def refused(query: SearchQuery, bound: PurgeBound): Unit = {
      val before = testContext.rowsOf(first)
      intercept[IllegalOperationException](library.purgeMatching(query, None, bound)).getMessage shouldBe
        Const.Msg.Err.PURGE_CHANGED
      testContext.rowsOf(first) shouldBe before
    }

    val all = library.countPurge(trash())
    all.count shouldBe 3
    all.bound.recycledUpTo shouldBe latest
    refused(trash(a), all.bound)
    refused(trash(), library.countPurge(trash(a)).bound)
    refused(trash(a), library.countPurge(trash(b)).bound)

    testApp.txManager.withTransaction {
      testApp.DAO.asset.setRecycled(Set(later), Some(latest.minusMinutes(1).atOffset(java.time.ZoneOffset.UTC)))
    }
    refused(trash(), all.bound)

    // Of the three counted, with the one a clock set back let in left out
    val three = library.countPurge(trash(later))
    three shouldBe all
    library.restoreRecycledAssets(Set(a)).restored shouldBe Set(a)
    refused(trash(later), three.bound)
    library.recycleAssets(Set(a)).recycled shouldBe Set(a)
    refused(trash(later), three.bound)

    library.purgeMatching(trash(later), None, library.countPurge(trash(later)).bound) shouldBe 3
    testContext.rowsOf(second) shouldBe secondBefore
  }

  test("A purge of a whole search is refused over a recycle that had stamped its asset but not committed as it was counted") {

    /**
     * Setup:
     *
     * Two assets of Browse. A recycle of the first has stamped it and is held before its commit, as one waiting for another
     * recycle's stats is. Meanwhile the second is recycled, later, and the Trash is counted for a purge. Then the first recycle
     * commits.
     *
     * Assertions:
     *
     * The count is one, the second asset, whose recycle is the latest. The first asset's stamp is not later than that, so the
     * stamps alone would have the purge take it too: the purge is refused, and both assets stay.
     *
     * Edge cases:
     *
     * PostgreSQL alone: on SQLite a recycle waits for the write connection before it stamps.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val library = testApp.service.library
    val trash = new SearchQuery(params = TRASH)
    val List(slow, other) = List.fill(2)(testContext.insertAsset().persistedId): @unchecked

    var counted: Option[PurgeCount] = None
    whileHolding(testApp.DAO.asset.setRecycled(Set(slow), Some(Util.utcNow)): Unit)(
      () => library.recycleAssets(Set(slow)): Unit,
      ends(library.recycleAssets(Set(other)): Unit),
      ends { counted = Some(library.countPurge(trash)) })

    counted.map(_.count) shouldBe Some(1)
    val stamps = testApp.txManager.asReadOnly(testApp.DAO.asset.getRecycledAt(Set(slow, other)))
    stamps(slow).isBefore(stamps(other)) shouldBe true
    counted.map(_.bound.recycledUpTo) shouldBe stamps.get(other)

    intercept[IllegalOperationException](library.purgeMatching(trash, None, counted.get.bound)).getMessage shouldBe
      Const.Msg.Err.PURGE_CHANGED
    inTheTrash(Set(slow, other)) shouldBe Set(slow, other)
  }

  test("A purge of picked assets takes those of them in the Trash, answers how many, and names them beforehand as it acts") {

    /**
     * Setup:
     *
     * Three assets in the Trash, two of them picked, with a live asset, one already marked for purging, an ID of no asset and the
     * asset a second repository holds in its Trash.
     *
     * Assertions:
     *
     * The picked assets a purge would take are named beforehand, the two in the Trash, which changes no row. The purge answers 2
     * and takes those two out of the recycled stats, the asset that was not picked alone left there, and the purge queue deletes
     * their rows. The live asset and the one not picked stay as they were, and so does every row of the second repository.
     *
     * Edge cases:
     *
     * Picked again, none of the two is named and a purge of them answers 0. So it is with each of the others by itself, and with
     * a purge of no ID, which is not one of the whole Trash.
     */
    val first = testContext.repository
    val List(picked, alsoPicked, notPicked, marked, live) = List.fill(5)(testContext.insertAsset().persistedId): @unchecked
    testApp.service.library.recycleAssets(Set(picked, alsoPicked, notPicked, marked))
    testApp.service.asset.updateById(marked, Map(FieldConst.Asset.IS_PURGED -> true))
    testApp.service.stats.reconcile(): Unit

    val second = testContext.persistRepository()
    switchContextRepo(second)
    val theirs = testContext.insertAsset(testContext.makeAsset(repository = Some(second)))
    testApp.service.library.recycleAssets(Set(theirs.persistedId))
    switchContextRepo(first)
    val secondBefore = testContext.rowsOf(second)

    def rowsOfOthers = List(notPicked, marked, live).map(testApp.service.asset.getById)
    val othersBefore = rowsOfOthers
    val inTheTrash = Set(picked, alsoPicked)
    val leftOut = Set(live, marked, UUID.randomUUID.toString, theirs.persistedId)

    val rowsBefore = testContext.rowsOf(first)
    testApp.service.library.idsInTrash(inTheTrash ++ leftOut) shouldBe inTheTrash
    testContext.rowsOf(first) shouldBe rowsBefore

    testApp.service.library.purgeSelectedAssets(inTheTrash ++ leftOut) shouldBe 2
    testApp.service.stats.getStats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 1
    for (assetIds <- inTheTrash :: Set.empty[String] :: leftOut.map(Set(_)).toList) withClue(s"$assetIds: ") {
      testApp.service.library.idsInTrash(assetIds) shouldBe Set.empty
      testApp.service.library.purgeSelectedAssets(assetIds) shouldBe 0
    }

    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(1, Seconds))) {
      testApp.service.asset.queryAll(new Query()).records.map(_.persistedId).toSet shouldBe Set(notPicked, marked, live)
    }
    rowsOfOthers shouldBe othersBefore
    testApp.service.stats.getStats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 1
    testContext.rowsOf(second) shouldBe secondBefore
  }

  test("A selection larger than a statement's parameter limit is recycled, restored and moved back", Slow) {

    /**
     * Setup:
     *
     * A Person with a Face on each of two assets, and 66,000 copies of the first asset, more than a PostgreSQL statement takes
     * parameters, with the stats reconciled to count them. Every asset is selected among 70,000 unknown IDs. The selection is
     * recycled, its assets restored by their own IDs, since a restore refuses an unknown one, and recycled again. The selection
     * is then moved into a folder, and its face counts recycled and restored directly, in one transaction that is rolled back.
     *
     * Assertions:
     *
     * Recycling puts every asset in the Trash and takes both Faces from the person; the restore and the move each take every
     * asset out of it and give the Faces back; the direct recycle and restore do the same.
     */
    val person = testApp.service.person.addPerson(Person())
    testContext.addTestFacesAndAssets(person, assetCount = 2)
    val template = testApp.service.asset.query(new Query()).records.head
    val folder: Folder = testApp.service.folder.add("folder1")
    def numOfFaces: Int = testApp.service.person.getById(person.persistedId).numOfFaces
    def numRecycled: Long = countAssets("is_recycled = TRUE")

    atScale {
      seedCopies(template.persistedId, copies = 66000, folders = 1)
      testApp.service.stats.reconcile(): Unit
    } {
      val assetIds =
        query("SELECT id FROM asset WHERE repository_id = ?", RequestContext.getRepository.persistedId)
          .map(_("id").toString)
          .toSet
      assetIds.size shouldBe 66002
      val selection = amongManyUnknownIds(assetIds)

      testApp.service.library.recycleAssets(selection)
      numRecycled shouldBe 66002
      numOfFaces shouldBe 0

      testApp.service.library.restoreRecycledAssets(assetIds).restored.size shouldBe 66002
      numRecycled shouldBe 0
      numOfFaces shouldBe 2

      testApp.service.library.recycleAssets(selection)
      testApp.service.library.moveAssetsToFolder(selection, folder.persistedId)
      numRecycled shouldBe 0
      numOfFaces shouldBe 2

      testApp.service.person.recycleFacesForAssets(selection)
      numOfFaces shouldBe 0

      testApp.service.person.restoreFacesForAssets(selection)
      numOfFaces shouldBe 2
    }
  }

  test("A folder holding more assets than a statement takes parameters is deleted", Slow) {

    /**
     * Setup:
     *
     * An asset in the root folder and 66,000 copies of it in a new folder, more than a PostgreSQL statement takes parameters,
     * with the stats reconciled to count them. The folder is deleted, in one transaction that is rolled back.
     *
     * Assertions:
     *
     * The folder is recycled and so is every copy, and the recycled stats count them.
     *
     * Edge cases:
     *
     * The asset in the root folder stays live.
     */
    val template = testContext.insertAsset()

    atScale {
      seedCopies(template.persistedId, copies = 66000, folders = 1)
      testApp.service.stats.reconcile(): Unit
    } {
      val seeded = query("SELECT id FROM folder WHERE repository_id = ? AND id LIKE 'seeded-folder-%'", repositoryId)
      val folderId = seeded.map(_("id").toString).loneElement

      testApp.service.library.deleteFolderById(folderId)

      testApp.service.folder.getById(folderId).isRecycled shouldBe true
      countAssets("is_recycled = TRUE") shouldBe 66000
      testApp.service.stats.getStats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 66000
      testApp.service.asset.getById(template.persistedId).isRecycled shouldBe false
    }
  }

  test("A Trash larger than a statement's parameter limit is emptied", Slow) {

    /**
     * Setup:
     *
     * A recycled asset and 66,000 recycled copies of it, more than a PostgreSQL statement takes parameters, with the stats
     * reconciled to count them. The Trash is emptied. The copies are committed, since the purge queue reads them on its own
     * threads, and whatever is left of them is deleted at the end.
     *
     * Assertions:
     *
     * Emptying the Trash marks every asset for purging and takes them all out of the recycled stats; the purge queue then deletes
     * every one.
     */
    val template = testContext.insertAsset()
    testApp.service.library.recycleAssets(Set(template.persistedId))

    try {
      testApp.txManager.withTransaction(seedCopies(template.persistedId, copies = 66000, folders = 1))
      testApp.service.stats.reconcile(): Unit
      testApp.service.stats.getStats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 66001

      testApp.service.library.purgeRecycleBin()

      val stats = testApp.service.stats.getStats
      stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 0
      stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe 0
      testApp.txManager.asReadOnly(countAssets("is_purged = FALSE")) shouldBe 0

      // Waited out, so no purge of this test's runs into the next ones
      Eventually.eventually(Eventually.timeout(Span(10, Minutes)), Eventually.interval(Span(1, Seconds))) {
        testApp.txManager.asReadOnly(countAssets("TRUE")) shouldBe 0
      }
    } finally removeCopies()
  }

  test("Moving recycled and live assets together into a folder restores the recycled ones' face counts") {

    /**
     * Setup:
     *
     * A Person with a Face on each of two assets. The first asset is recycled, then both are moved into a new folder.
     *
     * Assertions:
     *
     * The move answers the folder, both assets as moved and the first alone as restored. It restores the recycled asset, the
     * person counts both Faces again, and the recycled stats are back to zero.
     */
    val person = testApp.service.person.addPerson(Person())
    testContext.addTestFacesAndAssets(person, assetCount = 2)
    val assets = testApp.service.asset.query(new Query()).records
    val folder: Folder = testApp.service.folder.add("folder1")

    testApp.service.library.recycleAssets(Set(assets.head.persistedId))
    val both = assets.map(_.persistedId).toSet
    testApp.service.library.moveAssetsToFolder(both, folder.persistedId) shouldBe
      MoveResult(folder, moved = both, fromTrash = RestoreResult(Set(assets.head.persistedId), duplicates = Set.empty))

    testApp.service.person.getById(person.persistedId).numOfFaces shouldBe 2
    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 0
    stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe 0
  }

  test("A move held to the assets out of the Trash moves those alone, and leaves a recycled one as it was") {

    /**
     * Setup:
     *
     * A Person with a Face on each of two assets, the first of which is recycled, an empty folder and a folder in the Trash. The
     * two assets and an ID there is no asset of are moved into the empty folder, the move held to the assets out of the Trash.
     *
     * Assertions:
     *
     * The move answers the folder and the second asset alone as moved, with none restored and no duplicate. The recycled asset's
     * row is as it was, in the Trash and in its own folder, the person counts one Face, and the stats count one asset recycled
     * and one sorted.
     *
     * Edge cases:
     *
     * The recycled asset moved alone moves nothing and is no error. The folder is read all the same: one in the Trash and one
     * there is none of are refused, though there is nothing to move.
     */
    val person = testApp.service.person.addPerson(Person())
    testContext.addTestFacesAndAssets(person, assetCount = 2)
    val List(recycled, live) = testApp.service.asset.query(new Query()).records: @unchecked
    val library = testApp.service.library
    val folder: Folder = testApp.service.folder.add("folder1")
    val gone: Folder = testApp.service.folder.add("gone")
    library.deleteFolderById(gone.persistedId)
    library.recycleAssets(Set(recycled.persistedId))
    def moveOutOfTheTrash(destFolderId: String, assets: String*): MoveResult =
      library.moveAssetsToFolder(assets.toSet, destFolderId, isRecycled = Some(false))

    val recycledBefore = testContext.rowsOf(testContext.repository)
    moveOutOfTheTrash(folder.persistedId, recycled.persistedId) shouldBe
      MoveResult(folder, moved = Set.empty, fromTrash = RestoreResult(Set.empty, duplicates = Set.empty))
    intercept[IllegalOperationException](moveOutOfTheTrash(gone.persistedId, recycled.persistedId)).getMessage shouldBe
      Const.Msg.Err.DESTINATION_IN_TRASH
    intercept[NotFoundException](moveOutOfTheTrash(UUID.randomUUID.toString, recycled.persistedId))
    testContext.rowsOf(testContext.repository) shouldBe recycledBefore

    val rowBefore: Asset = testApp.service.asset.getById(recycled.persistedId)
    moveOutOfTheTrash(folder.persistedId, recycled.persistedId, live.persistedId, UUID.randomUUID.toString) shouldBe
      MoveResult(folder, moved = Set(live.persistedId), fromTrash = RestoreResult(Set.empty, duplicates = Set.empty))

    val row: Asset = testApp.service.asset.getById(recycled.persistedId)
    (row.isRecycled, row.folderId) shouldBe (true, rowBefore.folderId)
    (testApp.service.asset.getById(live.persistedId): Asset).folderId shouldBe folder.persistedId
    testApp.service.person.getById(person.persistedId).numOfFaces shouldBe 1
    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 1
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 1
  }

  test("Moving an asset recycled from triage into a folder takes it out of the recycled stats, back into the triage ones") {

    /**
     * Setup:
     *
     * A triaged asset that is recycled, which keeps its triage flag, then moved into a new folder.
     *
     * Assertions:
     *
     * The asset is out of the Trash, in the folder and still triaged. Recycling moved it from the triage stats to the recycled
     * ones, so the move counts it in triage again, and the sorted stats stay at zero.
     */
    val asset = testContext.persistAsset(isTriaged = true)
    val folder: Folder = testApp.service.folder.add("folder1")

    testApp.service.library.recycleAssets(Set(asset.persistedId))
    testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), folder.persistedId)

    val moved = testApp.service.asset.getById(asset.persistedId)
    (moved.folderId, moved.isTriaged, moved.isRecycled) shouldBe (folder.persistedId, true, false)
    val stats = testApp.service.stats.getStats
    stats.getStatValue(Stats.TRIAGE_ASSETS) shouldBe 1
    stats.getStatValue(Stats.TRIAGE_BYTES) shouldBe asset.sizeBytes
    stats.getStatValue(Stats.RECYCLED_ASSETS) shouldBe 0
    stats.getStatValue(Stats.RECYCLED_BYTES) shouldBe 0
    stats.getStatValue(Stats.SORTED_ASSETS) shouldBe 0
    stats.getStatValue(Stats.SORTED_BYTES) shouldBe 0
  }

  test("Moving an asset marked for purging into a folder changes no stat and no row") {

    /**
     * Setup:
     *
     * A recycled asset, purged and moved into a new folder in one transaction, so the purge queue cannot delete its row in
     * between.
     *
     * Assertions:
     *
     * The row stays as the purge marked it, recycled in the root folder, and every stat is zero.
     */
    val asset = testContext.persistAsset()
    val folder: Folder = testApp.service.folder.add("folder1")
    testApp.service.library.recycleAssets(Set(asset.persistedId))

    testApp.txManager.withTransaction {
      testApp.service.library.purgeSelectedAssets(Set(asset.persistedId))
      testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), folder.persistedId)

      val unmoved: Asset = testApp.service.asset.getById(asset.persistedId)
      unmoved.isRecycled shouldBe true
      unmoved.folderId shouldBe testContext.repository.rootFolderId
    }

    storedStats.values.toSet shouldBe Set(0L)
  }

  test("Recycling and moving assets whose import has not finished changes no stat and no row") {

    /**
     * Setup:
     *
     * Two assets persisted by the import's index stage and never completed, so never counted: one in the root folder, recycled,
     * and one in triage, moved into a new folder.
     *
     * Assertions:
     *
     * Neither row changes and every stat stays at zero.
     */
    val unfinished = testApp.service.library.persistAndIndex(testContext.makeAsset())
    val unfinishedTriaged = testApp.service.library.persistAndIndex(testContext.makeAsset(isTriaged = true))
    val folder: Folder = testApp.service.folder.add("folder1")

    testApp.service.library.recycleAssets(Set(unfinished.persistedId))
    testApp.service.library.moveAssetsToFolder(Set(unfinishedTriaged.persistedId), folder.persistedId)

    (testApp.service.asset.getById(unfinished.persistedId): Asset).isRecycled shouldBe false
    val unmoved: Asset = testApp.service.asset.getById(unfinishedTriaged.persistedId)
    unmoved.isTriaged shouldBe true
    unmoved.folderId shouldBe ""
    storedStats.values.toSet shouldBe Set(0L)
  }

  test("Recycling, moving and restoring another repository's assets changes neither repository") {

    /**
     * Setup:
     *
     * A live and a recycled asset in a second repository. In the first repository's context, the live one is recycled and the
     * recycled one moved into a folder, then restored.
     *
     * Assertions:
     *
     * Recycling and moving skip the foreign IDs and restoring fails as for an unknown ID. Neither repository's stats or assets
     * change.
     */
    val firstRepo: Repository = testContext.repository
    val folder: Folder = testApp.service.folder.add("folder1")
    val firstStats = storedStats

    val secondRepo: Repository = testContext.persistRepository()
    switchContextRepo(secondRepo)
    val live = testContext.persistAsset(repository = Some(secondRepo))
    val recycled = testContext.persistAsset(repository = Some(secondRepo))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val secondStats = storedStats

    switchContextRepo(firstRepo)
    testApp.service.library.recycleAssets(Set(live.persistedId))
    testApp.service.library.moveAssetsToFolder(Set(recycled.persistedId), folder.persistedId)
    intercept[NotFoundException] {
      testApp.service.library.restoreRecycledAssets(Set(recycled.persistedId))
    }
    storedStats shouldBe firstStats

    switchContextRepo(secondRepo)
    storedStats shouldBe secondStats
    (testApp.service.asset.getById(live.persistedId): Asset).isRecycled shouldBe false
    val stillRecycled: Asset = testApp.service.asset.getById(recycled.persistedId)
    stillRecycled.isRecycled shouldBe true
    stillRecycled.folderId shouldBe secondRepo.rootFolderId
  }

  private def repositoryId: String = RequestContext.getRepository.persistedId

  /** The context repository's assets that meet the condition, counted in the caller's transaction */
  private def countAssets(condition: String): Long =
    query(s"SELECT COUNT(*) AS n FROM asset WHERE repository_id = ? AND $condition", repositoryId)
      .head("n")
      .toString
      .toLong
}
