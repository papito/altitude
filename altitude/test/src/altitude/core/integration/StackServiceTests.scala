package altitude.core.integration

import altitude.test.IntegrationTestUtil
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Stack

/** How Stacks are made, changed and ended (`StackService`). What a search shows of them is in `StackSearchTests`. */
@DoNotDiscover class StackServiceTests(override val testApp: Altitude) extends Stacks with EditedAssets {
  private def service = testApp.service.stack

  private def insert(n: Int, folder: Option[Folder] = None, isTriaged: Boolean = false): List[Asset] =
    List.fill(n)(testContext.insertAsset(testContext.makeAsset(folder = folder, isTriaged = isTriaged)))

  test("Stacking assets makes the first one the primary and joins the Stacks they were in") {

    /**
     * Setup:
     *
     * Seven assets of one folder. Two are stacked, then two more, and then an asset of its own with the primaries of both Stacks.
     *
     * Assertions:
     *
     * The first asset named is the primary of a new Stack, and the others are hidden by it. Stacked together, the two Stacks are
     * one, with every asset of both and the new one, under the primary named first of the two and not under the new asset.
     *
     * Edge cases:
     *
     * An asset in the Trash that a joined primary hid names the new primary, and an asset picked from inside a Stack leaves it
     * for the new one, while the rest of the Stack stays.
     */
    val List(a, b, c, d, e, alone, other) = insert(7)
    service.stack(List(b, a).map(_.persistedId)) shouldBe Stack(List(b, a).map(_.persistedId))
    stacked(c, d, e)
    testApp.service.library.recycleAssets(ids(e))

    val joined = service.stack(List(alone, c, b).map(_.persistedId))
    joined.primaryId shouldBe c.persistedId
    joined.assetIds.toSet shouldBe ids(a, b, c, d, alone)
    primaryOf(c) shouldBe None
    primaryOf(e) shouldBe Some(c.persistedId)

    stacked(other, d)
    stackWith(d) shouldBe List(other, d).map(_.persistedId)
    stackWith(c).toSet shouldBe ids(a, b, c, alone)
  }

  test("A hidden asset's detail has the primary of its Stack, with the size of the picture in its Preview") {

    /**
     * Setup:
     *
     * In Triage, an imported JPEG stored 640 × 724 and tagged with EXIF orientation 6 (a quarter turn clockwise), the primary of
     * a Stack that hides two assets, and an asset in no Stack.
     *
     * Assertions:
     *
     * The detail of a hidden asset has the primary at its upright size, 724 × 640. Once an Edit that turns the primary a quarter
     * is rendered, it has the primary at the edited size, 640 × 724.
     *
     * Edge cases:
     *
     * Until the Edit is rendered, the size stays the upright one, as the Preview does. The details of the primary, of the asset
     * in no Stack and of a hidden asset in the Trash have no primary.
     */
    val primary = testContext.addAsset(
      testContext.convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset("images/exif/orientation-6.jpg")))
    val List(hidden, recycled, alone) = insert(3, isTriaged = true)
    stacked(primary, hidden, recycled)
    testApp.service.library.recycleAssets(ids(recycled))
    def shownWith(asset: Asset): Option[(String, Int, Int)] =
      testApp.service.asset
        .detailOf(asset.persistedId)
        .stackPrimary
        .map(shown => (shown.asset.persistedId, shown.width, shown.height))

    shownWith(hidden) shouldBe Some((primary.persistedId, 724, 640))
    List(primary, recycled, alone).flatMap(shownWith) shouldBe Nil

    edit(primary, brighter.copy(rotate = 90))
    shownWith(hidden) shouldBe Some((primary.persistedId, 724, 640))
    testApp.service.editRender.render(primary.persistedId): Unit
    shownWith(hidden) shouldBe Some((primary.persistedId, 640, 724))
  }

  test("Assets that cannot be stacked are refused, and nothing changes") {

    /**
     * Setup:
     *
     * A folder with two assets, an asset in another folder and a triaged one, and an asset of another Library. One asset is in
     * the Trash.
     *
     * Assertions:
     *
     * Refused in the words a user reads are a lone asset, assets of two folders, assets in Triage beside sorted ones, and more
     * assets than a Stack holds. An ID that is no asset of the Library is not found. No row of the Library changes.
     *
     * Edge cases:
     *
     * An asset in the Trash is left out, so with one live asset it is too few. An asset named twice counts once.
     */
    val folder = testApp.service.folder.add("stacks")
    val List(a, b, gone) = insert(3, Some(folder))
    val elsewhere = insert(1).head
    val triaged = insert(1, isTriaged = true).head
    val many = insert(Const.Stack.MAX_ASSETS - 1, Some(folder))
    testApp.service.library.recycleAssets(ids(gone))
    val mine = testContext.repository
    val other = testContext.persistRepository()
    switchContextRepo(other)
    val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(other)))
    switchContextRepo(mine)

    val before = testContext.rowsOf(mine)
    def refused(assets: Asset*): String =
      intercept[IllegalOperationException](service.stack(assets.map(_.persistedId).toList)).getMessage
    refused(a) shouldBe Const.Msg.Err.STACK_TOO_FEW
    refused(a, a) shouldBe Const.Msg.Err.STACK_TOO_FEW
    refused(a, gone) shouldBe Const.Msg.Err.STACK_TOO_FEW
    refused(a, elsewhere) shouldBe Const.Msg.Err.STACK_OF_FOLDERS
    refused(a, triaged) shouldBe Const.Msg.Err.STACK_WITH_TRIAGE
    refused(a :: b :: many*) shouldBe Const.Msg.Err.STACK_TOO_MANY.format(Const.Stack.MAX_ASSETS)
    intercept[NotFoundException](service.stack(List(a, b, foreign).map(_.persistedId)))
    testContext.rowsOf(mine) shouldBe before
  }

  test("A Stack's primary can be changed, an asset taken out and the Stack ended") {

    /**
     * Setup:
     *
     * A Stack of a primary and three hidden assets, dated so that their order is known, one of which is in the Trash.
     *
     * Assertions:
     *
     * A hidden asset made the primary hides the others, the old primary too. Taken out, a hidden asset is on its own; when the
     * primary is taken out, the earliest taken of the rest is the primary. A Stack left with one asset is none. Ended, a Stack
     * leaves every asset on its own.
     *
     * Edge cases:
     *
     * The asset in the Trash follows a change of the primary, and names none once the Stack is ended, so that its restore does
     * not hide it again. Any of the three on an asset in no Stack is refused, or changes nothing.
     */
    val List(p, first, second, gone) = insert(4)
    for ((asset, day) <- List(p -> 3, first -> 1, second -> 2, gone -> 4))
      testContext.setAssetDates(
        asset.persistedId,
        Some(java.time.LocalDateTime.of(2024, 6, day, 12, 0)),
        java.time.OffsetDateTime.parse("2024-07-01T00:00:00Z"))
    stacked(p, second, first, gone)
    stackWith(p) shouldBe List(p, first, second, gone).map(_.persistedId)
    testApp.service.library.recycleAssets(ids(gone))

    service.makePrimary(second.persistedId) shouldBe Stack(List(second, first, p).map(_.persistedId))
    primaryOf(gone) shouldBe Some(second.persistedId)
    service.makePrimary(second.persistedId).primaryId shouldBe second.persistedId

    service.remove(second.persistedId) shouldBe Some(Stack(List(first, p).map(_.persistedId)))
    service.remove(p.persistedId) shouldBe None
    stackWith(first) shouldBe Nil

    stacked(second, first, p)
    testApp.txManager.withTransaction(testApp.DAO.asset.setStackPrimaries(Map(gone.persistedId -> Some(second.persistedId))))
    service.unstack(ids(first)) shouldBe ids(first, p)
    List(p, first, second, gone).map(primaryOf) shouldBe List.fill(4)(None)

    for (change <- List[String => Any](service.makePrimary, service.remove))
      intercept[IllegalOperationException](change(p.persistedId)).getMessage shouldBe Const.Msg.Err.NOT_IN_STACK
    service.unstack(ids(p)) shouldBe Set.empty
  }

  test("Stacking takes Organize, or a Curate Permission for the triaged assets it covers") {

    /**
     * Setup:
     *
     * Two sorted assets, two triaged ones of the account and two triaged ones of another account.
     *
     * Assertions:
     *
     * Organize stacks any of them. Curate own stacks the account's own triaged assets alone, and Curate all any triaged ones.
     * Neither stacks sorted assets, and a refusal is a `ForbiddenException`.
     *
     * Edge cases:
     *
     * Ending a Stack takes the same as making it.
     */
    val sorted = insert(2)
    val mine = insert(2, isTriaged = true)
    val other = testContext.persistUser()
    val theirs = List.fill(2)(testContext.insertAsset(testContext.makeAsset(user = Some(other), isTriaged = true)))
    def as[T](permission: Permission)(f: => T): T = RequestContext.permissions.withValue(Permissions.of(permission))(f)
    def refused(permission: Permission, assets: List[Asset]): Unit = {
      as(permission)(intercept[ForbiddenException](stacked(assets*))): Unit
      stacked(assets*)
      as(permission)(intercept[ForbiddenException](service.unstack(ids(assets*)))): Unit
      service.unstack(ids(assets*)): Unit
    }

    for (
      (permission, allowed) <- List(
        Permission.Organize -> List(sorted, mine, theirs),
        Permission.CurateOwn -> List(mine),
        Permission.CurateAll -> List(mine, theirs),
        Permission.EditMetadata -> Nil)
    ) withClue(s"$permission: ") {
      for (assets <- allowed) as(permission) {
        stacked(assets*)
        service.unstack(ids(assets*)).size shouldBe 1
      }
      List(sorted, mine, theirs).diff(allowed).foreach(refused(permission, _))
    }
  }
}
