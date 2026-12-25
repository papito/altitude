package altitude.core.integration

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.models.Asset
import altitude.core.models.RestoreResult
import altitude.core.util.SearchQuery

/**
 * What the operations of the Library do to Stacks: that each takes every asset of one and says how many, and that no asset is
 * ever left hidden with no primary beside it. External folders have `StackExternalTests`.
 */
@DoNotDiscover class StackOperationsTests(override val testApp: Altitude) extends Stacks with WholeSearches {
  private def library = testApp.service.library
  private def albums = testApp.service.album
  private def locations = testApp.service.location

  private def insert(n: Int, isTriaged: Boolean = false): List[Asset] =
    List.fill(n)(testContext.insertAsset(testContext.makeAsset(isTriaged = isTriaged)))

  /** Dates the assets a day apart, in their order, so that the order of their Stack is known */
  private def dated(assets: List[Asset]): List[Asset] = {
    for ((asset, day) <- assets.zipWithIndex)
      testContext.setAssetDates(
        asset.persistedId,
        Some(LocalDateTime.of(2024, 6, 1 + day, 12, 0)),
        OffsetDateTime.parse("2024-07-01T00:00:00Z"))
    assets
  }

  /** An operation: over picked assets and over a whole search, how many it says it took, and whether an asset shows its change */
  private case class Operation(
      name: String,
      ofPicked: Set[String] => Int,
      ofSearch: SearchQuery => Int,
      isDone: Asset => Boolean,
      isOfTriage: Boolean = false)

  private def operations: List[Operation] = {
    val folder = testApp.service.folder.add(s"Trips ${UUID.randomUUID}").persistedId
    val List(album, toLeave) = List.fill(2)(albums.add(s"Album ${UUID.randomUUID}").persistedId)
    val List(place, placeToLeave) =
      List.fill(2)(locations.addLocation(s"Place ${UUID.randomUUID}", 38.7, -9.1).persistedId)
    def in(members: String => Set[String], group: String)(asset: Asset) = members(group).contains(asset.persistedId)
    def allIn(add: (String, Set[String]) => Int, group: String): Unit =
      add(
        group,
        testApp.service.asset
          .queryAll(new altitude.core.util.Query())
          .records
          .filterNot(_.isRecycled)
          .map(_.persistedId)
          .toSet): Unit
    val taken = LocalDateTime.of(2024, 6, 20, 0, 0)

    List(
      Operation(
        "move",
        library.moveAssetsToFolder(_, folder).counts.taken,
        library.moveMatching(_, None, folder).counts.taken,
        now(_).folderId == folder),
      Operation("add to album", albums.addAssets(album, _), albums.addMatching(album, _, None), in(albums.getAssetIds, album)),
      Operation(
        "remove from album",
        ids => { allIn(albums.addAssets, toLeave); albums.removeAssets(toLeave, ids) },
        query => { allIn(albums.addAssets, toLeave); albums.removeMatching(toLeave, query, None) },
        !in(albums.getAssetIds, toLeave)(_)
      ),
      Operation(
        "add to Location",
        locations.addAssets(place, _),
        locations.addMatching(place, _, None),
        in(locations.getAssetIds, place)),
      Operation(
        "remove from Location",
        ids => { allIn(locations.addAssets, placeToLeave); locations.removeAssets(placeToLeave, ids) },
        query => { allIn(locations.addAssets, placeToLeave); locations.removeMatching(placeToLeave, query, None) },
        !in(locations.getAssetIds, placeToLeave)(_)
      ),
      Operation(
        "date shift",
        library.shiftDates(_, 30 * 24 * 60),
        library.shiftDatesMatching(_, None, 30 * 24 * 60),
        now(_).originalCreatedAt.exists(_.isAfter(taken))),
      Operation("recycle", library.recycleAssets(_).counts.taken, library.recycleMatching(_, None).taken, now(_).isRecycled),
      Operation(
        "sort",
        testApp.service.triage.sortAssets,
        testApp.service.triage.sortMatching(_, None),
        !now(_).isTriaged,
        isOfTriage = true)
    )
  }

  test("An operation takes every asset of a Stack, and as many as it says before and after") {

    /**
     * Setup:
     *
     * For each Batch op but an Export, over picked assets and over a whole search: a Stack of four and an asset in none, which
     * the operation is given by the two results that a page shows of them, and a Stack of three whose primary is not picked, or
     * is excluded from the search.
     *
     * Assertions:
     *
     * The number told before it (the Stacks' sizes on the cells, the count of the search) is five, as is the one that it answers,
     * and exactly those five assets are changed. The Stack is whole afterwards, or whole again once restored.
     *
     * Edge cases:
     *
     * An Export, which changes nothing, holds the same five.
     */
    for (isPicked <- List(true, false); operation <- operations) withClue(s"${operation.name}, picked: $isPicked: ") {
      val all = dated(insert(8, isTriaged = operation.isOfTriage))
      val (stack, single, excluded) = (all.take(4), all(4), all.drop(5))
      stacked(stack*)
      stacked(excluded*)
      val picked = ids(stack.head, single)
      val taken = ids(stack :+ single*)
      val view = if (operation.isOfTriage) SearchQuery.TRIAGE_VIEW else BROWSE
      val others = testApp.service.search.matchingIds(new SearchQuery(params = view)) -- picked
      val query = new SearchQuery(params = view, exceptIds = others)

      val sizes = testApp.service.stack.sizesOf(picked)
      picked.toList.map(sizes.getOrElse(_, 1)).sum shouldBe 5
      testApp.service.librarySearch.count(query) shouldBe 5
      if (operation.name == "recycle") {
        testApp.service.exports.contents(picked).map(_.assetId).toSet shouldBe taken
        testApp.service.exports.contentsMatching(query, None).map(_.assetId).toSet shouldBe taken
      }

      (if (isPicked) operation.ofPicked(picked) else operation.ofSearch(query)) shouldBe 5
      all.filter(operation.isDone).map(_.persistedId).toSet shouldBe taken
      requireStacksHold()

      if (operation.name == "recycle") library.restoreRecycledAssets(taken).restored shouldBe taken
      stackWith(stack.head) shouldBe stack.map(_.persistedId)
      library.recycleAssets(ids(all*)): Unit
    }
  }

  test("An operation on a hidden asset alone takes it out of its Stack when it parts from the primary") {

    /**
     * Setup:
     *
     * A triaged Stack of a primary and three hidden assets, each of which a search can show by itself.
     *
     * Assertions:
     *
     * Moved to another folder, or sorted out of Triage, a hidden asset names no primary any more, and the rest of the Stack
     * stays. Added to an album, it stays in the Stack, and is the only one added.
     *
     * Edge cases:
     *
     * In the Trash it keeps its primary. Restored while the primary is there, it is hidden again; restored once the Stack has
     * moved to another folder, it is on its own.
     */
    val List(primary, moved, sorted, trashed) = insert(4, isTriaged = true)
    stacked(primary, moved, sorted, trashed)
    val folder = testApp.service.folder.add("elsewhere", fromTriage = true).persistedId
    val album = albums.add("best").persistedId

    albums.addAssets(album, ids(moved)) shouldBe 1
    library.moveAssetsToFolder(ids(moved), folder).moved shouldBe ids(moved)
    testApp.service.triage.sortAssets(ids(sorted)) shouldBe 1
    List(moved, sorted).map(primaryOf) shouldBe List(None, None)
    now(primary).isTriaged shouldBe true

    library.recycleAssets(ids(trashed)).recycled shouldBe ids(trashed)
    primaryOf(trashed) shouldBe Some(primary.persistedId)
    library.restoreRecycledAssets(ids(trashed))
    stackWith(primary) shouldBe List(primary, trashed).map(_.persistedId)

    library.recycleAssets(ids(trashed))
    library.moveAssetsToFolder(ids(primary), folder)
    library.restoreRecycledAssets(ids(trashed))
    primaryOf(trashed) shouldBe None
  }

  test("A Stack comes back from the Trash as far as its primary does") {

    /**
     * Setup:
     *
     * Stacks of three, recycled whole. Of one, only the hidden assets are restored, and the primary after them. Of another, the
     * primary stays as its content is live again. A third is moved out of the Trash into a folder.
     *
     * Assertions:
     *
     * An asset restored without its primary is on its own, as is the primary restored after it. The Stack moved out of the Trash
     * whole is a Stack in the folder.
     *
     * Edge cases:
     *
     * A purge of the primary alone, whose row goes while two assets in the Trash still name it, leaves these to be restored on
     * their own.
     */
    def recycledStack(): List[Asset] = {
      val assets = dated(insert(3))
      stacked(assets*)
      library.recycleAssets(ids(assets.head)).recycled shouldBe ids(assets*)
      assets
    }

    val apart = recycledStack()
    library.restoreRecycledAssets(ids(apart.tail*))
    requireStacksHold()
    library.restoreRecycledAssets(ids(apart.head))
    apart.map(primaryOf) shouldBe List(None, None, None)

    val duplicate = recycledStack()
    testContext.insertAsset(testContext.makeAsset().copy(checksum = duplicate.head.checksum))
    library.restoreRecycledAssets(ids(duplicate*)) shouldBe
      RestoreResult(restored = ids(duplicate.tail*), duplicates = ids(duplicate.head))
    duplicate.tail.map(primaryOf) shouldBe List(None, None)

    val moved = recycledStack()
    library.moveAssetsToFolder(ids(moved*), testApp.service.folder.add("back").persistedId)
    stackWith(moved.head) shouldBe moved.map(_.persistedId)

    val purged = recycledStack()
    testApp.txManager.withTransaction(
      testApp.DAO.asset.updateByQuery(
        new altitude.core.util.Query(Map(FieldConst.ID -> purged.head.persistedId)),
        Map(FieldConst.Asset.IS_PURGED -> true)))
    testApp.service.purge.deletePurgedAsset(purged.head.persistedId)
    purged.tail.map(primaryOf) shouldBe List(None, None)
    library.restoreRecycledAssets(ids(purged.tail*)).restored shouldBe ids(purged.tail*)
  }

  test("A primary recycled alone, as in Curation, hands its Stack to the next asset") {

    /**
     * Setup:
     *
     * A triaged Stack of four, dated in its order. Curation recycles its primary, then the new one with one hidden asset.
     *
     * Assertions:
     *
     * Only the frames named are recycled, as Curation shows each. The earliest taken of the rest is the primary each time, and it
     * alone names none.
     *
     * Edge cases:
     *
     * The last asset is in no Stack. The first primary, brought back by the Undo, is on its own. A resolve that recycles a
     * primary and keeps another frame does the same.
     */
    val stack = dated(insert(4, isTriaged = true))
    val List(first, second, third, last) = stack
    stacked(stack*)
    val curation = testApp.service.curation

    val outcome = curation.recycle(ids(first))
    outcome.recycled shouldBe ids(first)
    stackWith(second) shouldBe List(second, third, last).map(_.persistedId)
    curation.reopen(outcome.undo).restored shouldBe ids(first)
    primaryOf(first) shouldBe None
    stackWith(second) should have size 3

    curation.recycle(ids(second, third)).recycled shouldBe ids(second, third)
    stackWith(last) shouldBe Nil
    primaryOf(last) shouldBe None

    val another = dated(insert(3, isTriaged = true))
    stacked(another*)
    curation.resolve(keepIds = ids(last), recycleIds = ids(another.head), sequenceId = None).recycled shouldBe ids(another.head)
    stackWith(another(1)) shouldBe another.tail.map(_.persistedId)
  }

  test("Stacking assets waits for a recycle of one of them, and a recycle for the Stack it is joining") {

    /**
     * Setup:
     *
     * On PostgreSQL, writers in pairs: a recycle of an asset, and a stacking of others under it. In the first pair the recycle is
     * first, in the second the stacking. In a third pair a restore of a hidden asset is under way as its primary is recycled. In
     * a fourth Curation recycles a primary alone, while an asset that it hides is stacked under another.
     *
     * Assertions:
     *
     * Neither fails. Stacked after the recycle, the others have too few assets left, and nothing is hidden. Recycled after the
     * stacking, the asset takes along those that were stacked under it while its recycle waited, and the restored asset too. No
     * asset is left hidden by one that is hidden itself.
     */
    assume(testApp.dataSourceType == altitude.core.Const.DbEngineName.POSTGRES)
    val List(a, b) = insert(2)
    contend(
      first = library.recycleAssets(ids(a)).recycled shouldBe ids(a),
      second = intercept[IllegalOperationException](stacked(a, b)): Unit)
    primaryOf(b) shouldBe None

    val List(c, d, e) = insert(3)
    contend(first = stacked(c, d, e), second = library.recycleAssets(ids(c)).recycled shouldBe ids(c, d, e))

    val List(primary, hidden) = insert(2)
    stacked(primary, hidden)
    library.recycleAssets(ids(hidden))
    contend(
      first = library.restoreRecycledAssets(ids(hidden)).restored shouldBe ids(hidden),
      second = library.recycleAssets(ids(primary)).recycled shouldBe ids(primary, hidden)
    )

    val List(gone, next, _) = { val stack = insert(3, isTriaged = true); stacked(stack*); stack }: @unchecked
    val other = insert(1, isTriaged = true).head
    contend(first = testApp.service.curation.recycle(ids(gone)).recycled shouldBe ids(gone), second = stacked(other, next))
  }
}
