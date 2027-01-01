package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.NearDuplicateCopy
import altitude.core.models.NearDuplicateSet
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.RawFormat
import altitude.core.models.Settings

/** The Duplicate sets that are read from the stored pairs */
@DoNotDiscover class NearDuplicateServiceTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with NearDuplicatePhotos {

  override def afterEach(): Unit = {
    deleteOverrides()
    super.afterEach()
  }

  private def service = testApp.service.nearDuplicate

  private def idsOf(sets: List[NearDuplicateSet]): List[Set[String]] = sets.map(_.copies.map(_.assetId).toSet)

  /** The asset IDs of each set, once the count is known to agree */
  private def shown: Set[Set[String]] = {
    val sets = idsOf(service.sets().sets)
    service.count shouldBe sets.size
    sets.toSet
  }

  private def holding[A](permissions: Permission*)(f: => A): A =
    RequestContext.permissions.withValue(Permissions.of(permissions*))(f)

  test("A copy that cannot be offered is in no set") {

    /**
     * Setup:
     *
     * One pair that stays, and one pair for each reason to be left out: a copy in the Trash, External, or waiting for its check,
     * both in one Stack, dismissed, and in another Library.
     *
     * Assertions:
     *
     * Only the pair that stays is a set, and the count is one.
     */
    val library = RequestContext.getRepository
    switchContextRepo(testContext.persistRepository())
    pair(checkedPhoto(), checkedPhoto() -> 1)
    switchContextRepo(library)
    val reasons = List[(Asset, Asset) => Unit](
      (_, _) => (),
      (_, other) => set(other, "is_recycled = TRUE"),
      (_, other) => makeExternal(other),
      (_, other) => set(other, "needs_duplicate_check = TRUE"),
      (asset, other) => set(other, "stack_primary_id = ?", asset.persistedId),
      (asset, other) => write(dao.dismiss(ids(asset, other))).size shouldBe 1
    )
    val pairs = reasons.map {
      leaveOut =>
        val (asset, other) = (checkedPhoto(), checkedPhoto())
        pair(asset, other -> 1)
        leaveOut(asset, other)
        ids(asset, other)
    }

    shown shouldBe Set(pairs.head)
  }

  test("A copy that the account may not move to Trash is in no set, and joins no others") {

    /**
     * Setup:
     *
     * A chain of three: a sorted photo, a triaged photo of another account, and another sorted photo. Beside it, a pair of sorted
     * photos, and a pair of triaged photos of the context account.
     *
     * Assertions:
     *
     * With every Permission there are three sets. Trash alone gives the sorted pair, Curate own alone the pair of the account's
     * own triaged photos, and Trash with Curate all everything. With neither there is no set.
     *
     * Edge cases:
     *
     * The two ends of the chain do not become a set once the photo between them is left out.
     */
    val between = checkedPhoto(_.copy(isTriaged = true, folderId = ""))
    val ends = List.fill(2)(checkedPhoto())
    pair(between, ends.map(_ -> 1.0)*)
    val sorted = List.fill(2)(checkedPhoto())
    pair(sorted.head, sorted.last -> 1)
    val triaged = List.fill(2)(checkedPhoto(_.copy(isTriaged = true, folderId = "")))
    pair(triaged.head, triaged.last -> 1)
    set(between, "owner_user_id = ?", testContext.persistUser().persistedId)
    val all = Set(ids(between :: ends*), ids(sorted*), ids(triaged*))

    shown shouldBe all
    holding(Permission.Recycle)(shown) shouldBe Set(ids(sorted*))
    holding(Permission.CurateOwn)(shown) shouldBe Set(ids(triaged*))
    holding(Permission.Recycle, Permission.CurateAll)(shown) shouldBe all
    holding(Permission.Organize)(shown) shouldBe empty
  }

  test("The Settings change the sets at once, with no new check") {

    /**
     * Setup:
     *
     * A pair at the default Duplicate sensitivity, a less alike pair, and a pair of a raw photo and one that is not raw.
     *
     * Assertions:
     *
     * By default only the first is a set. A higher sensitivity adds the second, and matching raw photos adds the third.
     *
     * Edge cases:
     *
     * With Triage off there is no set, and the count is zero.
     */
    val List(alike, alikeCopy, unlike, unlikeCopy, developed) = List.fill(5)(checkedPhoto()): @unchecked
    val raw = checkedPhoto(_.copy(assetType = RawFormat.values.head.assetType))
    pair(alike, alikeCopy -> 4)
    pair(unlike, unlikeCopy -> 4.1)
    pair(raw, developed -> 1)

    shown shouldBe Set(ids(alike, alikeCopy))
    testApp.settings.saveOverrides(Map(Settings.DUPLICATE_MAX_DIFFERENCE -> Some("4.1")))
    shown shouldBe Set(ids(alike, alikeCopy), ids(unlike, unlikeCopy))
    testApp.settings.saveOverrides(Map(Settings.DUPLICATE_MATCH_RAW -> Some("true")))
    shown shouldBe Set(ids(alike, alikeCopy), ids(unlike, unlikeCopy), ids(raw, developed))
    withoutFeature(Feature.Triage)(shown) shouldBe empty
  }

  test("Copies that match through one another make one set, which suggests the largest") {

    /**
     * Setup:
     *
     * Four photos: the smallest in Triage, two of equal dimensions of which one has the larger file, and one between in size that
     * is stored on its side. The larger file matches the other three, and nothing else matches.
     *
     * Assertions:
     *
     * They are one set, from the most pixels to the fewest and then by file size, so the larger file is suggested. Each copy has
     * what the page shows, with upright dimensions, and only its direct matches.
     */
    val large = checkedPhoto(_.copy(width = 800, height = 600, sizeBytes = 2000))
    val lighter = checkedPhoto(_.copy(width = 800, height = 600, sizeBytes = 1000))
    val onItsSide =
      checkedPhoto(turned("Right side, top (Rotate 90 CW)").andThen(_.copy(width = 300, height = 400, sizeBytes = 9000)))
    val small = checkedPhoto(_.copy(width = 200, height = 150, isTriaged = true, folderId = ""))
    pair(large, List(lighter, onItsSide, small).map(_ -> 1.0)*)

    val List(found) = service.sets().sets: @unchecked

    def copyOf(asset: Asset, width: Int, height: Int, folderId: Option[String]) =
      NearDuplicateCopy(
        asset.persistedId,
        asset.fileName,
        asset.fileKey,
        asset.assetType,
        width,
        height,
        asset.sizeBytes,
        folderId,
        asset.isTriaged)
    found.copies shouldBe List(
      copyOf(large, 800, 600, Some(large.folderId)),
      copyOf(lighter, 800, 600, Some(lighter.folderId)),
      copyOf(onItsSide, 400, 300, Some(onItsSide.folderId)),
      copyOf(small, 200, 150, None)
    )
    found.suggested.assetId shouldBe large.persistedId
    found.matches shouldBe Map(
      large.persistedId -> ids(lighter, onItsSide, small),
      lighter.persistedId -> ids(large),
      onItsSide.persistedId -> ids(large),
      small.persistedId -> ids(large)
    )
  }

  test("Pages list whole sets, the latest import first, and lose none when a set is resolved between two pages") {

    /**
     * Setup:
     *
     * Four pairs, imported one after the other. The first pair to be imported then gets a third copy, which is the latest import.
     *
     * Assertions:
     *
     * Two pages of two sets hold all four, whole: first the set with the new copy, then the others from the latest import to the
     * earliest. The second page has no next. Both have the number of all sets.
     *
     * Edge cases:
     *
     * Once the last set of the first page is dismissed, the next page has the same sets as before, and one fewer in all.
     */
    val pairs = List.fill(4) {
      val (asset, copy) = (checkedPhoto(), checkedPhoto())
      pair(asset, copy -> 1)
      (asset, copy)
    }
    val added = checkedPhoto()
    pair(added, pairs.head._1 -> 1)
    val List(first, second, third, fourth) = pairs.map((asset, copy) => ids(asset, copy)): @unchecked

    val page = service.sets(limit = 2)
    idsOf(page.sets) shouldBe List(first ++ ids(added), fourth)
    val next = service.sets(after = page.next, limit = 2)
    (idsOf(next.sets), next.next) shouldBe (List(third, second), None)
    List(page, next).map(_.total) shouldBe List(4, 4)

    write(dao.dismiss(fourth)).size shouldBe 1
    service.sets(after = page.next, limit = 2) shouldBe next.copy(total = 3)
  }
}
