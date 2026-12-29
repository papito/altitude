package altitude.core.controller

import altitude.test.Markup.cellsOf
import altitude.test.Markup.plain
import altitude.test.Markup.valuesOf
import java.net.HttpCookie
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.util.BatchOp

/** Stacks over HTTP: the routes that make and change them, and what the pages say of them. The rules are `StackServiceTests`'. */
@DoNotDiscover class StackControllerTests extends ControllerTestCore {
  private val Name = Api.Field.Stack

  private def ids(assets: Asset*): ujson.Value = ujson.Arr.from(assets.map(asset => ujson.Str(asset.persistedId)))

  private def insert(n: Int, isTriaged: Boolean = false): List[Asset] =
    List.fill(n)(testContext.insertAsset(testContext.makeAsset(isTriaged = isTriaged)))

  /** The status and the JSON that a request of the Stack routes answers */
  private def send(method: String, host: String, path: String, body: (String, ujson.Value)): (Int, ujson.Value) = {
    val answer = requests.send(method)(
      s"$host/api/stack/r/${testContext.repository.persistedId}$path",
      headers = Map("Content-Type" -> "application/json"),
      data = ujson.write(ujson.Obj(body)),
      cookies = testContext.cookies,
      check = false
    )
    (answer.statusCode, ujson.read(answer.text()))
  }

  /** The Stack of an answer, the primary first */
  private def stackIn(answer: (Int, ujson.Value)): List[String] = {
    answer._1 shouldBe 200
    val stack = answer._2(Name.STACK)
    val assetIds = stack(Name.IDS).arr.map(_.str).toList
    stack(Name.PRIMARY_ID).str shouldBe assetIds.head
    assetIds
  }

  test("Assets are stacked, the primary changed, one removed and the Stack ended over the API") {

    /**
     * Setup:
     *
     * Four sorted assets of a Library, the third sent first.
     *
     * Assertions:
     *
     * Each route answers the Stack as it is then, the primary first: the first asset sent, then the one made the primary. An
     * asset removed is in no Stack, and the Undo that its removal names puts it back. Unstack answers how many assets it shows
     * again.
     *
     * Edge cases:
     *
     * One asset alone is refused with the reason, a JSON 400. Removing from a Stack of two leaves none.
     */
    testContext.persistRepository()
    login()
    val assets = insert(4)
    val List(a, b, c, d) = assets

    withServer(App) {
      host =>
        val (refused, reason) = send("POST", host, "", Api.Field.ASSET_IDS -> ids(a))
        (refused, reason("error").str) shouldBe (400, Const.Msg.Err.STACK_TOO_FEW)

        val stack = stackIn(send("POST", host, "", Api.Field.ASSET_IDS -> ids(c, a, b, d)))
        (stack.head, stack.toSet) shouldBe (c.persistedId, assets.map(_.persistedId).toSet)

        stackIn(send("PUT", host, "/primary", Api.Field.ASSET_ID -> b.persistedId)).head shouldBe b.persistedId
        val removal = send("DELETE", host, "/member", Api.Field.ASSET_ID -> c.persistedId)
        stackIn(removal).toSet shouldBe Set(a, b, d).map(_.persistedId)
        val undone = requests.post(
          s"$host/api/undo/r/${testContext.repository.persistedId}",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Undo.UNDO -> removal._2(Api.Field.Undo.UNDO))),
          cookies = testContext.cookies
        )
        ujson.read(undone.text())(Api.Field.Undo.BACK).num shouldBe 1
        stackIn(send("DELETE", host, "/member", Api.Field.ASSET_ID -> c.persistedId)).size shouldBe 3

        send("DELETE", host, "", Api.Field.ASSET_IDS -> ids(a)) shouldBe (200, ujson.Obj(Name.SHOWN -> 2))
        stackIn(send("POST", host, "", Api.Field.ASSET_IDS -> ids(a, b)))
        val (status, answer) = send("DELETE", host, "/member", Api.Field.ASSET_ID -> a.persistedId)
        (status, answer(Name.STACK)) shouldBe (200, ujson.Null)
    }
  }

  test("Without Organize only triaged assets that the account may curate can be stacked") {

    /**
     * Setup:
     *
     * A User with Curate all alone, two sorted and two triaged assets.
     *
     * Assertions:
     *
     * The sorted ones are refused with a JSON 403 and stay apart. The triaged ones are stacked.
     */
    loginAs(AccountType.User, Permissions.of(Permission.CurateAll))
    val sorted = insert(2)
    val triaged = insert(2, isTriaged = true)

    withServer(App) {
      host =>
        send("POST", host, "", Api.Field.ASSET_IDS -> ids(sorted*))._1 shouldBe 403
        testApp.service.stack.stackOf(testApp.service.asset.getById(sorted.head.persistedId)) shouldBe None
        stackIn(send("POST", host, "", Api.Field.ASSET_IDS -> ids(triaged*))) should have size 2
    }
  }

  test("A Curation set is stacked over the API, and the Undo it answers ends the Stack") {

    /**
     * Setup:
     *
     * Two triaged assets of no Sequence, compared as a selection, and a sorted asset.
     *
     * Assertions:
     *
     * The answer names no Sequence and nothing recycled, and the assets are stacked under the primary named. A reopen with the
     * Undo leaves them apart.
     *
     * Edge cases:
     *
     * A primary that is no frame of the set is a JSON 400, and nothing is stacked.
     */
    testContext.persistRepository()
    login()
    val List(a, b) = insert(2, isTriaged = true)
    val outside = insert(1).head

    withServer(App) {
      host =>
        val curation = Api.Field.Curation
        def curate(path: String, body: (String, ujson.Value)*): (Int, ujson.Value) = {
          val answer = requests.post(
            s"$host/api/curation/r/${testContext.repository.persistedId}/$path",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj.from(body)),
            cookies = testContext.cookies,
            check = false
          )
          (answer.statusCode, ujson.read(answer.text()))
        }
        def stackOf(asset: Asset): Option[List[String]] =
          testApp.service.stack.stackOf(testApp.service.asset.getById(asset.persistedId)).map(_.assetIds)
        def stackUnder(primary: Asset) =
          curate(
            "stack",
            Name.PRIMARY_ID -> primary.persistedId,
            Api.Field.ASSET_IDS -> ids(a, b),
            curation.SEQUENCE_ID -> ujson.Null)

        stackUnder(outside)._1 shouldBe 400
        stackOf(a) shouldBe None

        val (status, outcome) = stackUnder(b)
        (status, outcome(curation.RECYCLED).arr.size, outcome(curation.SEQUENCE_OF).obj.size) shouldBe (200, 0, 0)
        stackOf(a) shouldBe Some(List(b, a).map(_.persistedId))

        curate("reopen", Api.Field.Undo.UNDO -> outcome(Api.Field.Undo.UNDO))._1 shouldBe 200
        stackOf(a) shouldBe None
    }
  }

  test("Asset detail names the Stack of each of its assets, and offers its changes to whoever may make them") {

    /**
     * Setup:
     *
     * A Stack of three and an asset in none, asked for by a User holding Organize and by a Guest: Asset detail as a page fragment
     * and as JSON, and the Detail panel.
     *
     * Assertions:
     *
     * Both answers of Asset detail name the same Stack, the primary first, for the primary and for a hidden asset, and none for
     * the other asset. The panel tells the place of the asset and shows the Preview of every asset of the Stack, the primary
     * first, with the asset on show marked. A hidden asset can be made the primary, taken out, or have its Stack ended, and the
     * primary the last two.
     *
     * Edge cases:
     *
     * The Guest sees the place and the Previews, and is offered no change. The panel of the asset in no Stack shows neither.
     */
    testContext.persistRepository()
    login()
    val assets = insert(3)
    val single = insert(1).head
    val stack = testApp.service.stack.stack(assets.map(_.persistedId))
    val repoId = testContext.repository.persistedId

    withServer(App) {
      host =>
        val guest = sessionOf(host, testContext.repository, AccountType.Guest, Permissions.none)
        def get(
            path: String,
            asset: Asset,
            cookies: Map[String, HttpCookie] = testContext.cookies,
            accept: String = "text/html") = {
          val answer = requests
            .get(s"$host/htmx/asset/r/$repoId/$path/${asset.persistedId}", headers = Map("Accept" -> accept), cookies = cookies)
          answer.text()
        }
        def named(asset: Asset): List[Option[ujson.Value]] = List(
          valuesOf(get("modals/asset-detail", asset), "data-app-image-detail-stack").headOption.map(ujson.read(_)),
          ujson.read(get("modals/asset-detail", asset, accept = "application/json")).obj.get(Name.STACK)
        )
        val primary = assets.find(_.persistedId == stack.primaryId).get
        val hidden = assets.find(_.persistedId == stack.assetIds(1)).get
        for (asset <- List(primary, hidden)) named(asset) shouldBe List.fill(2)(Some(stack.toJson))
        named(single) shouldBe List(None, None)

        def actions(asset: Asset, cookies: Map[String, HttpCookie] = testContext.cookies): List[String] = {
          val panel = get("detail-panel", asset, cookies)
          if (asset != single) plain(panel) should include(s"${stack.assetIds.indexOf(asset.persistedId) + 1} of 3")
          valuesOf(panel, "data-app-stack-action")
        }
        actions(hidden) shouldBe List("primary", "remove", "unstack")
        actions(primary) shouldBe List("remove", "unstack")
        actions(single) shouldBe Nil
        actions(hidden, guest) shouldBe Nil

        val previews = stack.assetIds.map(id => Urls.Content.preview(assets.find(_.persistedId == id).get))
        for (cookies <- List(testContext.cookies, guest); asset <- List(primary, hidden)) {
          val panel = get("detail-panel", asset, cookies)
          valuesOf(panel, "src") shouldBe previews
          valuesOf(panel, "data-app-detail-member") shouldBe stack.assetIds
          "data-app-detail-member=\"([^\"]+)\" aria-current".r.findAllMatchIn(panel).map(_.group(1)).toList shouldBe
            List(asset.persistedId)
        }
        valuesOf(get("detail-panel", single), "src") shouldBe Nil
    }
  }

  test("The results show a Stack as one cell with its size, and a dialog over the search counts what it hides") {

    /**
     * Setup:
     *
     * A Stack of three and an asset in none, in Browse: its flat grid, and the one grouped by day. The confirmation of a recycle
     * of the whole search, and of one without the asset in no Stack.
     *
     * Assertions:
     *
     * Each grid holds the primary with a size of three and the other asset with none, and none of the hidden ones. The dialog
     * states four assets, two of them hidden.
     *
     * Edge cases:
     *
     * With the primary excluded, the dialog states the one asset left, and none hidden. The removal of a whole album states the
     * hidden asset that is in the album, and not the one that is not.
     */
    testContext.persistRepository()
    login()
    val stack = insert(3)
    val single = insert(1).head
    testApp.service.stack.stack(stack.map(_.persistedId))
    val repoId = testContext.repository.persistedId

    withServer(App) {
      host =>
        for (grouping <- List(Map.empty, Map(Api.Field.Search.GROUP_BY -> "dateTaken"))) withClue(s"$grouping: ") {
          val page = requests.get(
            s"$host/htmx/search/r/$repoId",
            params = Map(Api.Field.Search.VIEW -> Const.Search.View.DEFAULT) ++ grouping,
            cookies = testContext.cookies,
            check = false)
          page.statusCode shouldBe 200
          val List(ofStack, ofSingle) = List(stack.head, single).map(cellsOf(List(page.text()), _))
          ofStack.map(valuesOf(_, "data-stack-size")) shouldBe List(List("3"))
          ofSingle.map(valuesOf(_, "data-stack-size")) shouldBe List(Nil)
          stack.tail.flatMap(cellsOf(List(page.text()), _)) shouldBe Nil
        }

        def dialog(op: BatchOp, params: (String, ujson.Value)*): String = {
          val fields =
            List[(String, ujson.Value)](Api.Field.OP -> op.apiValue, Api.Field.Search.VIEW -> Const.Search.View.DEFAULT) ++ params
          val answer = requests.post(
            s"$host/htmx/batch/r/$repoId/dialogs/confirm",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj.from(fields)),
            cookies = testContext.cookies,
            check = false
          )
          answer.statusCode shouldBe 200
          plain(answer.text())
        }
        dialog(BatchOp.Recycle) should (include("4 assets").and(include("2 assets hidden in stacks")))
        dialog(BatchOp.Recycle, Api.Field.EXCEPT_IDS -> stack.head.persistedId) should
          include("1 asset").and(not.include("hidden in stacks"))

        // The primary and one of the two that it hides
        val album = testApp.service.album.add("best").persistedId
        testApp.service.stack.unstack(stack.map(_.persistedId).toSet)
        testApp.service.album.addAssets(album, stack.take(2).map(_.persistedId).toSet)
        testApp.service.stack.stack(stack.map(_.persistedId))
        dialog(BatchOp.RemoveFromAlbum, Api.Field.Search.ALBUM_ID -> album) should
          include("2 assets").and(include("1 asset hidden in stacks"))
    }
  }
}
