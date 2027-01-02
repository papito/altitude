package altitude.core.integration

import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.*
import altitude.core.models.*
import altitude.core.util.Query
import altitude.core.util.SearchQuery

/**
 * The rules that depend on the asset, which the services check in the transaction of the write: Curate own against the owner,
 * recycling and restoring against a triaged or sorted asset
 */
@DoNotDiscover class AssetPermissionTests(override val testApp: Altitude) extends IntegrationTestCore with WholeSearches {

  /** The context's account, which every fixture asset but `theirs` belongs to */
  private def me: User = testContext.users.head

  /** Another account of the instance, owning the assets `theirs` makes */
  private lazy val other: User = testContext.persistUser()

  private def mine(isTriaged: Boolean): Asset =
    testContext.insertAsset(testContext.makeAsset(user = Some(me), isTriaged = isTriaged))

  private def theirs(isTriaged: Boolean): Asset =
    testContext.insertAsset(testContext.makeAsset(user = Some(other), isTriaged = isTriaged))

  private def ids(assets: Asset*): Set[String] = assets.map(_.persistedId).toSet

  private def recycledIds: Set[String] = testApp.service.asset.queryRecycled(new Query()).records.map(_.persistedId).toSet

  private def as[T](permissions: Permission*)(f: => T): T =
    RequestContext.permissions.withValue(Permissions.of(permissions*))(f)

  /** An Undo that no outcome returned, sealed for the context's account, restoring the frames and each Pick's Sequence */
  private def undoOf(assetIds: Set[String], sequenceOf: Map[String, String] = Map.empty): String =
    testApp.service.undoSigner.seal(
      Restoration(assetIds, sequenceOf),
      RequestContext.getRepository.persistedId,
      RequestContext.account.value.map(_.persistedId).getOrElse(""),
      java.time.Instant.now.plusSeconds(60)
    )

  test("Recycling a sorted asset requires Recycle, while a triaged asset requires a Curate Permission") {

    /**
     * Setup:
     *
     * The context's account, a sorted asset and a triaged one of its own, and a triaged asset of another account.
     *
     * Assertions:
     *
     * Holding Recycle alone, the account recycles the sorted asset but not the triaged one; holding Curate own, it recycles its
     * own triaged asset but not the other account's; holding Curate all, it recycles the other account's triaged asset but not a
     * sorted one. A refusal is a `ForbiddenException`.
     *
     * Edge cases:
     *
     * A refused asset fails the whole recycle: the assets sent with it that the account could recycle stay live.
     */
    val sorted = mine(isTriaged = false)
    val triaged = mine(isTriaged = true)
    val othersTriaged = theirs(isTriaged = true)
    val sorted2 = mine(isTriaged = false)

    an[ForbiddenException] should be thrownBy as(Permission.Recycle)(testApp.service.library.recycleAssets(ids(sorted, triaged)))
    recycledIds shouldBe empty

    as(Permission.Recycle)(testApp.service.library.recycleAssets(ids(sorted)))
    recycledIds shouldBe ids(sorted)

    an[ForbiddenException] should be thrownBy as(Permission.CurateOwn)(
      testApp.service.library.recycleAssets(ids(triaged, othersTriaged)))
    recycledIds shouldBe ids(sorted)

    as(Permission.CurateOwn)(testApp.service.library.recycleAssets(ids(triaged)))
    recycledIds shouldBe ids(sorted, triaged)

    an[ForbiddenException] should be thrownBy as(Permission.CurateAll)(
      testApp.service.library.recycleAssets(ids(othersTriaged, sorted2)))
    recycledIds shouldBe ids(sorted, triaged)

    as(Permission.CurateAll)(testApp.service.library.recycleAssets(ids(othersTriaged)))
    recycledIds shouldBe ids(sorted, triaged, othersTriaged)
  }

  test("Restoring an asset requires the same Permission as recycling it") {

    /**
     * Setup:
     *
     * The context's account and, recycled, a sorted asset of its own, a triaged one of its own and a triaged one of another
     * account.
     *
     * Assertions:
     *
     * Holding Curate own, the account restores its own asset recycled from triage but neither the other account's nor the one
     * recycled from a folder; holding Recycle, it restores the one recycled from a folder; holding Curate all, the other
     * account's.
     *
     * Edge cases:
     *
     * A refused asset fails the whole restore: the assets sent with it stay in the trash. Moving an asset out of the trash into a
     * folder restores it, and holding Organize alone is refused it. So is the Undo of that move, which puts the asset back in the
     * trash.
     */
    val sorted = mine(isTriaged = false)
    val triaged = mine(isTriaged = true)
    val othersTriaged = theirs(isTriaged = true)
    testApp.service.library.recycleAssets(ids(sorted, triaged, othersTriaged))

    an[ForbiddenException] should be thrownBy as(Permission.CurateOwn)(
      testApp.service.library.restoreRecycledAssets(ids(triaged, othersTriaged)))
    an[ForbiddenException] should be thrownBy as(Permission.CurateOwn, Permission.CurateAll)(
      testApp.service.library.restoreRecycledAssets(ids(triaged, sorted)))
    an[ForbiddenException] should be thrownBy as(Permission.Organize)(
      testApp.service.library.moveAssetsToFolder(ids(sorted), RequestContext.getRepository.rootFolderId))
    recycledIds shouldBe ids(sorted, triaged, othersTriaged)

    as(Permission.CurateOwn)(testApp.service.library.restoreRecycledAssets(ids(triaged))).restored shouldBe ids(triaged)
    as(Permission.Recycle)(testApp.service.library.restoreRecycledAssets(ids(sorted))).restored shouldBe ids(sorted)
    as(Permission.CurateAll)(testApp.service.library.restoreRecycledAssets(ids(othersTriaged))).restored shouldBe
      ids(othersTriaged)
    recycledIds shouldBe empty

    testApp.service.library.recycleAssets(ids(sorted))
    val move = testApp.service.library.moveAssetsToFolder(ids(sorted), testApp.service.folder.add("Trip").persistedId).change
    an[ForbiddenException] should be thrownBy as(Permission.Organize)(testApp.service.library.undoMove(move))
    recycledIds shouldBe empty
    as(Permission.Organize, Permission.Recycle)(testApp.service.library.undoMove(move))._1 shouldBe ids(sorted)
    recycledIds shouldBe ids(sorted)
  }

  test("A forbidden asset blocks recycling or restoring a whole search and leaves all assets unchanged") {

    /**
     * Setup:
     *
     * The context's account holding Organize and Recycle but no Curate Permission, with a sorted asset and a triaged one of its
     * own. The whole of Browse with the triaged assets shown is recycled; then, with both assets in the Trash, the whole of the
     * Trash is restored and moved into the root folder.
     *
     * Assertions:
     *
     * Each is refused for the triaged asset (`ForbiddenException`) and changes no row: the sorted asset, which the account may
     * recycle and restore, stays where it was too.
     *
     * Edge cases:
     *
     * With the triaged asset as an Exclusion nothing is refused: the recycle, and then the restore, takes the sorted asset.
     */
    val triaged = mine(isTriaged = true)
    mine(isTriaged = false)
    val library = testApp.service.library
    val root = RequestContext.getRepository.rootFolderId
    def browse(exclusions: Set[String] = Set.empty) =
      new SearchQuery(params = SearchQuery.repositoryView(withTriaged = true), exceptIds = exclusions)
    def trash(exclusions: Set[String] = Set.empty) = new SearchQuery(params = TRASH, exceptIds = exclusions)

    def refused(operation: => Any): Unit = {
      val before = testContext.rowsOf(testContext.repository)
      an[ForbiddenException] should be thrownBy as(Permission.Organize, Permission.Recycle)(operation)
      testContext.rowsOf(testContext.repository) shouldBe before
    }

    refused(library.recycleMatching(browse(), None))
    as(Permission.Recycle)(library.recycleMatching(browse(ids(triaged)), None)).counts shouldBe BatchCounts(taken = 1)
    library.recycleAssets(ids(triaged))

    refused(library.restoreMatching(trash(), None))
    refused(library.moveMatching(trash(), None, root))
    as(Permission.Recycle)(library.restoreMatching(trash(ids(triaged)), None)) shouldBe BatchCounts(taken = 1, duplicates = 0)
    recycledIds shouldBe ids(triaged)
  }

  test("Recycling or restoring an asset from another Library treats it as unknown, regardless of Permissions") {

    /**
     * Setup:
     *
     * The context's account holding no Permission, and a recycled asset and a live one in another Library.
     *
     * Assertions:
     *
     * Restoring the other Library's recycled asset is not found, like an unknown one, and recycling its live asset changes
     * nothing; neither is refused for a Permission, since the assets are read in the context Library before any check.
     */
    val home = RequestContext.getRepository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreignRecycled = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), user = Some(me)))
    val foreignLive = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), user = Some(me)))
    testApp.service.library.recycleAssets(ids(foreignRecycled))
    switchContextRepo(home)

    an[NotFoundException] should be thrownBy as()(testApp.service.library.restoreRecycledAssets(ids(foreignRecycled)))
    an[NotFoundException] should be thrownBy as()(testApp.service.library.restoreRecycledAssets(Set(UUID.randomUUID.toString)))
    as()(testApp.service.library.recycleAssets(ids(foreignLive)))

    switchContextRepo(otherLibrary)
    recycledIds shouldBe ids(foreignRecycled)
  }

  test("Deleting a folder that contains assets requires Recycle") {

    /**
     * Setup:
     *
     * The context's account, a folder holding a sorted asset, and an empty folder.
     *
     * Assertions:
     *
     * Without Recycle, deleting the folder that holds the asset is refused (`ForbiddenException`) and leaves the folder and the
     * asset as they were; with Recycle it recycles both. The Undo of that delete is refused without Recycle, and leaves both in
     * the Trash; with it, both are back.
     *
     * Edge cases:
     *
     * The empty folder is deleted without Recycle, and its delete undone: there is nothing in it to recycle or restore.
     */
    val folder = testApp.service.folder.add("Full")
    val emptyFolder = testApp.service.folder.add("Empty")
    val asset = testContext.insertAsset(testContext.makeAsset(user = Some(me), folder = Some(folder)))

    an[ForbiddenException] should be thrownBy as(Permission.Organize)(
      testApp.service.library.deleteFolderById(folder.persistedId))
    def isRecycled(folder: Folder): Boolean = testApp.service.folder.getById(folder.persistedId).isRecycled
    isRecycled(folder) shouldBe false
    recycledIds shouldBe empty

    val ofEmpty = as(Permission.Organize)(testApp.service.library.deleteFolderById(emptyFolder.persistedId))
    isRecycled(emptyFolder) shouldBe true
    as(Permission.Organize)(testApp.service.library.undoFolderDelete(ofEmpty)) shouldBe (Set.empty, true)
    isRecycled(emptyFolder) shouldBe false

    val deletion = as(Permission.Organize, Permission.Recycle)(testApp.service.library.deleteFolderById(folder.persistedId))
    recycledIds shouldBe ids(asset)
    an[ForbiddenException] should be thrownBy as(Permission.Organize)(testApp.service.library.undoFolderDelete(deletion))
    (isRecycled(folder), recycledIds) shouldBe (true, ids(asset))
    as(Permission.Organize, Permission.Recycle)(testApp.service.library.undoFolderDelete(deletion)) shouldBe (ids(asset), true)
    (isRecycled(folder), recycledIds) shouldBe (false, Set.empty)
  }

  test("Curate own allows resolving and reopening a Curation set only for the account's own frames") {

    /**
     * Setup:
     *
     * The context's account holding Curate own, two triaged frames of its own and one of another account.
     *
     * Assertions:
     *
     * Resolving a set with the other account's frame among the recycled ones, or kept, is refused (`ForbiddenException`) and
     * recycles nothing; a set of its own frames resolves. An Undo naming the other account's frame as a Pick to return to a
     * Sequence is refused and restores nothing; the resolve's own Undo restores the recycled frame.
     *
     * Edge cases:
     *
     * Curate all resolves the set with the other account's frame.
     */
    val keep = mine(isTriaged = true)
    val drop = mine(isTriaged = true)
    val others = theirs(isTriaged = true)
    val curation = testApp.service.curation

    an[ForbiddenException] should be thrownBy as(Permission.CurateOwn)(curation.resolve(ids(keep), ids(drop, others), None))
    an[ForbiddenException] should be thrownBy as(Permission.CurateOwn)(curation.resolve(ids(others), ids(drop), None))
    recycledIds shouldBe empty

    val resolved = as(Permission.CurateOwn)(curation.resolve(ids(keep), ids(drop), None))
    recycledIds shouldBe ids(drop)

    an[ForbiddenException] should be thrownBy as(Permission.CurateOwn)(
      curation.reopen(undoOf(ids(drop), Map(others.persistedId -> UUID.randomUUID.toString))))
    recycledIds shouldBe ids(drop)

    as(Permission.CurateOwn)(curation.reopen(resolved.undo)).restored shouldBe ids(drop)

    as(Permission.CurateAll)(curation.resolve(ids(others), ids(drop), None))
    recycledIds shouldBe ids(drop)
  }

  test("Reopening a Curation set checks Permissions for every triaged Pick, including Picks in Trash") {

    /**
     * Setup:
     *
     * The context's account holding Curate own, and a triaged frame of another account, in a Sequence and in the trash.
     *
     * Assertions:
     *
     * An Undo with that frame as its Pick, to be put back in its Sequence, is refused (`ForbiddenException`): the rule is checked
     * over every triaged asset of the Library among the Picks, live or not, as any of them may be written.
     */
    val others = theirs(isTriaged = true)
    val sequenceId = UUID.randomUUID.toString
    testContext.setAssetSequence(List(others), sequenceId)
    testApp.service.library.recycleAssets(ids(others))

    an[ForbiddenException] should be thrownBy as(Permission.CurateOwn)(
      testApp.service.curation.reopen(undoOf(Set.empty, Map(others.persistedId -> sequenceId))))
  }

  test("Accounts with Curate own see only their own frames in Curation") {

    /**
     * Setup:
     *
     * The context's account, a Sequence of two triaged frames of its own and one of another account, and a Sequence of one frame
     * of its own and two of the other account.
     *
     * Assertions:
     *
     * Holding Curate own, every Curation read counts only the account's frames: the queue holds the first Sequence with two
     * members, the second Sequence has too few to compare, and a selection of all six frames holds its three. The Detail panel
     * identifies the first set with its size of two for the account's frame. It omits the set for another account's frame or when
     * the account has only one frame in the Sequence. The grouped grid's counts are two and one.
     *
     * Edge cases:
     *
     * Holding Curate all, the queue holds both Sequences with all their frames, the other account's frame is in a set of its
     * whole Sequence, and the grid needs no counts of its own. Holding no Curate Permission, no frame is in a set.
     */
    val first = UUID.randomUUID.toString
    val second = UUID.randomUUID.toString
    val firstFrames = List(mine(isTriaged = true), mine(isTriaged = true), theirs(isTriaged = true))
    val secondFrames = List(mine(isTriaged = true), theirs(isTriaged = true), theirs(isTriaged = true))
    testContext.setAssetSequence(firstFrames, first)
    testContext.setAssetSequence(secondFrames, second)
    val curation = testApp.service.curation
    def frameIds(set: Option[CurationSet]) = set.toList.flatMap(_.frames).map(_.asset.persistedId).toSet
    def panelSetOf(asset: Asset) = testApp.service.asset.detailOf(asset.persistedId).curationSet

    as(Permission.CurateOwn) {
      curation.queue().map(queued => queued.sequenceId -> queued.members) shouldBe List(first -> 2)
      curation.countQueue() shouldBe 1
      frameIds(curation.sequenceSet(first)) shouldBe ids(firstFrames.take(2)*)
      curation.sequenceSet(second) shouldBe None
      frameIds(curation.selectionSet(ids(firstFrames ++ secondFrames*))) shouldBe ids(firstFrames.take(2) :+ secondFrames.head*)
      panelSetOf(firstFrames.head) shouldBe Some(CurationSet.Summary(first, 2))
      panelSetOf(secondFrames.head) shouldBe None
      panelSetOf(firstFrames.last) shouldBe None
      curation.curatableFrameCounts(Set(first, second, UUID.randomUUID.toString)) shouldBe Some(Map(first -> 2, second -> 1))
    }

    as(Permission.CurateAll) {
      curation.queue().map(_.members).toSet shouldBe Set(3)
      curation.countQueue() shouldBe 2
      panelSetOf(firstFrames.last) shouldBe Some(CurationSet.Summary(first, 3))
      curation.curatableFrameCounts(Set(first, second)) shouldBe None
    }

    as(Permission.Organize) {
      panelSetOf(firstFrames.head) shouldBe None
    }
  }

  test("A Curation selection includes only frames that the account may recycle") {

    /**
     * Setup:
     *
     * Two triaged frames and two sorted ones of the context's account, and a sorted frame of another account.
     *
     * Assertions:
     *
     * Holding a Curate Permission alone, a selection of all of them holds the triaged two. With Recycle too, it holds the four of
     * the account under Curate own and all five under Curate all. The first resolves with a sorted Pick, and its Undo brings the
     * others back.
     */
    val (triaged, sorted) = (List.fill(2)(mine(isTriaged = true)), List.fill(2)(mine(isTriaged = false)))
    val all = ids(triaged ++ sorted :+ theirs(isTriaged = false)*)
    val curation = testApp.service.curation
    def selected() = curation.selectionSet(all).toList.flatMap(_.frames).map(_.asset.persistedId).toSet

    as(Permission.CurateOwn)(selected()) shouldBe ids(triaged*)
    as(Permission.CurateAll)(selected()) shouldBe ids(triaged*)
    as(Permission.CurateAll, Permission.Recycle)(selected()) shouldBe all
    as(Permission.CurateOwn, Permission.Recycle) {
      selected() shouldBe ids(triaged ++ sorted*)
      val outcome = curation.resolve(ids(sorted.head), ids(triaged :+ sorted.last*), None)
      recycledIds shouldBe ids(triaged :+ sorted.last*)
      curation.reopen(outcome.undo): Unit
      recycledIds shouldBe empty
    }
  }

  test("Under Curate own, a Sequence leaves the queue once the account has resolved its own frames") {

    /**
     * Setup:
     *
     * A Sequence of three triaged frames of the context's account and two of another account. Holding Curate own, the account
     * resolves its three frames: two Picks, and one recycled.
     *
     * Assertions:
     *
     * The Sequence leaves the account's queue, since the set held every frame it is shown. The other account's two frames stay
     * live in the Sequence, and that account, holding Curate own, still finds it in its queue with two members.
     */
    val sequenceId = UUID.randomUUID.toString
    val List(keep1, keep2, drop) = List.fill(3)(mine(isTriaged = true))
    val othersFrames = List(theirs(isTriaged = true), theirs(isTriaged = true))
    testContext.setAssetSequence(List(keep1, keep2, drop) ++ othersFrames, sequenceId)
    val curation = testApp.service.curation

    as(Permission.CurateOwn) {
      curation.queue().map(_.sequenceId) shouldBe List(sequenceId)
      curation.resolve(ids(keep1, keep2), ids(drop), None).sequenceOf shouldBe Map(
        keep1.persistedId -> sequenceId,
        keep2.persistedId -> sequenceId)
      curation.queue() shouldBe empty
    }

    for (frame <- othersFrames) {
      val stored: Asset = testApp.service.asset.getById(frame.persistedId)
      (stored.sequenceId, stored.isRecycled) shouldBe (Some(sequenceId), false)
    }
    switchContextUser(other)
    try
      as(Permission.CurateOwn)(curation.queue().map(queued => queued.sequenceId -> queued.members)) shouldBe
        List(sequenceId -> 2)
    finally switchContextUser(me)
  }

  test("Curation returns not found for a foreign or unknown ID even if the request also contains a forbidden ID") {

    /**
     * Setup:
     *
     * The context's account holding Curate own, a triaged frame of its own, a triaged frame of another account, and a triaged
     * frame in another Library.
     *
     * Assertions:
     *
     * Resolving with the other account's frame beside the other Library's frame or an unknown ID, or reopening an Undo that names
     * the same pair, is a `NotFoundException`, never a `ForbiddenException`, and recycles or restores nothing.
     */
    val own = mine(isTriaged = true)
    val others = theirs(isTriaged = true)
    val home = RequestContext.getRepository
    val otherLibrary = testContext.persistRepository()
    switchContextRepo(otherLibrary)
    val foreign =
      testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), user = Some(me), isTriaged = true))
    switchContextRepo(home)
    val unknown = UUID.randomUUID.toString
    val curation = testApp.service.curation

    as(Permission.CurateOwn) {
      an[NotFoundException] should be thrownBy curation.resolve(ids(others, foreign), Set.empty, None)
      an[NotFoundException] should be thrownBy curation.resolve(ids(own), ids(others) + unknown, None)
      an[NotFoundException] should be thrownBy curation.reopen(undoOf(ids(foreign), Map(others.persistedId -> unknown)))
      an[NotFoundException] should be thrownBy curation.reopen(undoOf(ids(others) + unknown, Map(own.persistedId -> unknown)))
    }
    recycledIds shouldBe empty
  }
}
