package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FeatureOffException
import altitude.core.ForbiddenException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.RawFormat
import altitude.core.models.Settings

/** Marking the photos of Duplicate sets as not duplicates */
@DoNotDiscover class NearDuplicateDismissTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with NearDuplicatePhotos {

  override def afterEach(): Unit = {
    deleteOverrides()
    super.afterEach()
  }

  private def service = testApp.service.nearDuplicate

  private def dismissed: Set[Set[String]] = stored.collect { case (assetIds, _, true) => assetIds }

  test("Dismissed sets stay away when the Settings change, and the answer has only the pairs that were not dismissed before") {

    /**
     * Setup:
     *
     * A set of four photos, one of them raw. One pair is alike, one is too little alike to show, one is of the raw photo, and one
     * was dismissed before. A second set is a pair, and one of its photos is also paired with one of the first set.
     *
     * Assertions:
     *
     * Dismissing both sets at once marks and answers their pairs, also those that the Settings hide, but not the pair dismissed
     * before. With Settings that show every pair, only the pair across the two sets is left.
     *
     * Edge cases:
     *
     * Dismissing the same sets again changes nothing and answers no pair.
     */
    val List(first, alike, unlike, second, secondCopy) = List.fill(5)(checkedPhoto()): @unchecked
    val raw = checkedPhoto(_.copy(assetType = RawFormat.values.head.assetType))
    pair(first, alike -> 1, unlike -> 15, raw -> 1)
    pair(unlike, first -> 15, alike -> 2)
    pair(second, secondCopy -> 1, alike -> 1)
    write(dao.dismiss(ids(unlike, alike))).size shouldBe 1
    val sets = List(ids(first, alike, unlike, raw), ids(second, secondCopy))

    val marked = service.dismiss(sets)

    marked.sets.flatten.toSet.map((assetId, otherId) => Set(assetId, otherId)) shouldBe
      Set(ids(first, alike), ids(first, unlike), ids(first, raw), ids(second, secondCopy))
    testApp.settings.saveOverrides(
      Map(Settings.DUPLICATE_MAX_DIFFERENCE -> Some("20"), Settings.DUPLICATE_MATCH_RAW -> Some("true")))
    service.sets().sets.map(_.copies.map(_.assetId).toSet) shouldBe List(ids(second, alike))

    service.dismiss(sets).sets shouldBe empty
  }

  test("One set that cannot be dismissed leaves every set as it was") {

    /**
     * Setup:
     *
     * Two pairs: one of sorted photos, and one that is refused. For each reason, the second has a photo of another Library, one
     * marked for purging, or a triaged one that the account may not move to Trash. With Triage off, nothing may be dismissed.
     *
     * Assertions:
     *
     * Each call fails for its reason, and no pair is dismissed.
     *
     * Edge cases:
     *
     * The pair that is allowed comes first, so checking and marking set by set could leave it dismissed.
     */
    val library = RequestContext.getRepository
    switchContextRepo(testContext.persistRepository())
    val elsewhere = checkedPhoto()
    switchContextRepo(library)
    def paired(change: Asset => Asset = identity): (Asset, Asset) = {
      val (asset, copy) = (checkedPhoto(), checkedPhoto(change))
      pair(asset, copy -> 1)
      (asset, copy)
    }
    val (sorted, sortedCopy) = paired()
    val (kept, purged) = paired()
    set(purged, "is_recycled = TRUE, is_purged = TRUE")
    val (other, triaged) = paired(_.copy(isTriaged = true, folderId = ""))
    val allowed = ids(sorted, sortedCopy)
    def dismiss(refused: Set[String]): Unit = service.dismiss(List(allowed, refused)): Unit

    a[NotFoundException] should be thrownBy dismiss(ids(kept, elsewhere))
    a[NotFoundException] should be thrownBy dismiss(ids(kept, purged))
    a[ForbiddenException] should be thrownBy
      RequestContext.permissions.withValue(Permissions.of(Permission.Recycle))(dismiss(ids(other, triaged)))
    a[FeatureOffException] should be thrownBy withoutFeature(Feature.Triage)(service.dismiss(List(allowed)))

    dismissed shouldBe empty
  }

  test("The assets of all sets are locked in one pass, in ID order") {

    /**
     * Setup:
     *
     * Two pairs, dismissed in one call with the pair of the higher IDs first, while another writer holds the lowest ID.
     *
     * Assertions:
     *
     * While the dismissal waits for the lowest ID, a third writer gets the lock of the highest without waiting. Then both pairs
     * are dismissed.
     *
     * Edge cases:
     *
     * Locks taken set by set would hold the highest ID while they wait for the lowest, which can deadlock.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val List(a, b, c, d) = List.fill(4)(checkedPhoto()).sortBy(_.persistedId): @unchecked
    pair(a, b -> 1)
    pair(c, d -> 1)
    def lock(asset: Asset): Unit = testApp.DAO.asset.lockCompleted(ids(asset)): Unit

    whileHolding(lock(a))(() => service.dismiss(List(ids(c, d), ids(a, b))): Unit, ends(lock(d)))

    dismissed shouldBe Set(ids(a, b), ids(c, d))
  }
}
