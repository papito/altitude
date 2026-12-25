package altitude.core.controller

import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.util.BatchOp

/** The Undo of a change over HTTP. What an Undo puts back, and whose it is, are `UndoServiceTests`'. */
@DoNotDiscover class UndoControllerTests extends ControllerTestCore {
  private val Name = Api.Field.Undo

  private def send(method: String, url: String, body: String): requests.Response =
    requests.send(method)(
      url,
      headers = Map("Content-Type" -> "application/json"),
      data = body,
      cookies = testContext.cookies,
      check = false)

  /** The status and the JSON that a request for an Undo answers */
  private def post(host: String, repoId: String, body: String): (Int, ujson.Value) = {
    val answer = send("POST", s"$host/api/undo/r/$repoId", body)
    (answer.statusCode, ujson.read(answer.text()))
  }

  private def naming(undo: ujson.Value): String = ujson.write(ujson.Obj(Name.UNDO -> undo))

  private def undone(kind: String, isUndone: Boolean, back: Int, left: Int): (Int, ujson.Value) =
    (200, ujson.Obj(Name.KIND -> kind, Name.IS_UNDONE -> isUndone, Name.BACK -> back, Name.LEFT -> left))

  private def isRecycled(asset: Asset): Boolean = testApp.service.asset.getById(asset.persistedId).isRecycled

  test("A move and a recycle answer the Undo that takes them back, for picked assets and after Select all") {

    /**
     * Setup:
     *
     * A logged-in User holding every Permission, whose Library has two sorted assets and the empty folder "Trip". Both assets are
     * moved to Trip and recycled, each time as picked assets by the asset API, and as all of Browse by the submit of the op's
     * dialog.
     *
     * Assertions:
     *
     * Each changes where the assets are, and names an Undo: the asset API in its JSON, and the submit in its success detail. The
     * Undo of that ID answers the kind of change and that both assets are back, and they are where they were.
     *
     * Edge cases:
     *
     * The Undo of a recycle whose assets have both been restored since answers that nothing was undone and both were left.
     */
    val repoId = loginAs(AccountType.User, Permissions.all)
    val assetIds = List.fill(2)(testContext.insertAsset().persistedId)
    val trip = testApp.service.folder.add("Trip").persistedId
    def places: List[(String, Boolean)] =
      assetIds.map(id => testApp.service.asset.getById(id)).map(asset => (asset.folderId, asset.isRecycled))
    val before = places

    val picked = ujson.Obj(Api.Field.ASSET_IDS -> assetIds)
    val pickedToTrip = ujson.Obj(Api.Field.ASSET_IDS -> assetIds, Api.Field.FOLDER_ID -> trip)
    val all = ujson.Obj(Api.Field.Search.VIEW -> Const.Search.View.DEFAULT)
    val allToTrip = ujson.Obj(Api.Field.Search.VIEW -> Const.Search.View.DEFAULT, Api.Field.TARGET_ID -> trip)
    def inBody(answer: requests.Response): ujson.Value = ujson.read(answer.text())
    def inDetail(answer: requests.Response): ujson.Value =
      ujson.read(answer.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)

    withServer(App) {
      host =>
        for (
          (kind, method, url, body, detailOf) <- List(
            ("move", "PUT", s"/api/asset/r/$repoId/move", pickedToTrip, inBody),
            ("recycle", "DELETE", s"/api/asset/r/$repoId/move", picked, inBody),
            ("move", "POST", BatchOp.Move.submitUrl(repoId), allToTrip, inDetail),
            ("recycle", "POST", BatchOp.Recycle.submitUrl(repoId), all, inDetail)
          )
        ) withClue(s"$method $url: ") {
          val answer = send(method, host + url, ujson.write(body))
          answer.statusCode shouldBe 200
          places should not be before

          val undo = detailOf(answer)(Name.UNDO)
          post(host, repoId, naming(undo)) shouldBe undone(kind, isUndone = true, back = 2, left = 0)
          places shouldBe before
        }

        val undo = inBody(send("DELETE", s"$host/api/asset/r/$repoId/move", ujson.write(picked)))(Name.UNDO)
        testApp.service.library.restoreRecycledAssets(assetIds.toSet)
        post(host, repoId, naming(undo)) shouldBe undone("recycle", isUndone = false, back = 0, left = 2)
    }
  }

  test("An Undo refused for a Permission lost since the change works once the account holds it again") {

    /**
     * Setup:
     *
     * A User holding Recycle recycled two sorted assets, one of which has been restored since, and has then lost Recycle.
     *
     * Assertions:
     *
     * The Undo is a JSON 403 that says why, and the asset stays in the Trash. With Recycle back, the same Undo restores the asset
     * and answers the kind of change, that one asset is back and that one was left.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Recycle))
    val List(asset, restored) = List.fill(2)(testContext.insertAsset())
    val library = testApp.service.library
    val change = library.recycleAssets(Set(asset, restored).map(_.persistedId)).change
    // The server keeps the changes in its own instance
    val undo = App.altitude.service.undo.remember(change).get
    library.restoreRecycledAssets(Set(restored.persistedId))
    def hold(permission: Permission): Unit =
      testApp.service.repository.setGrant(testContext.user.persistedId, repoId, Permissions.of(permission))

    withServer(App) {
      host =>
        hold(Permission.Organize)
        val (refused, reason) = post(host, repoId, naming(undo))
        refused shouldBe 403
        reason("error").str should include(Permission.Recycle.label)
        isRecycled(asset) shouldBe true

        hold(Permission.Recycle)
        post(host, repoId, naming(undo)) shouldBe undone("recycle", isUndone = true, back = 1, left = 1)
        isRecycled(asset) shouldBe false
    }
  }

  test("The Undo of a move is refused while the Library has Folders off, and works once they are on again") {

    /**
     * Setup:
     *
     * A User holding Organize moved a sorted asset to a folder. Folders is then turned off in the Library.
     *
     * Assertions:
     *
     * The Undo is a JSON 409 that names the Feature, and the asset stays where it was moved. With Folders on again, the same Undo
     * puts it back in its folder, and answers the kind of change and that one asset is back.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Organize))
    val asset = testContext.insertAsset()
    val folder = testApp.service.folder.add("Trip").persistedId
    def folderOfAsset: String = testApp.service.asset.getById(asset.persistedId).folderId

    withServer(App) {
      host =>
        def turnFolders(isOn: Boolean): Unit =
          App.altitude.settings.saveOverrides(Map(Feature.Folders.setting -> Some(isOn.toString)))
        val move = testApp.service.library.moveAssetsToFolder(Set(asset.persistedId), folder)
        val undo = App.altitude.service.undo.remember(move.change).get

        turnFolders(isOn = false)
        post(host, repoId, naming(undo)) shouldBe
          (409, ujson.Obj("error" -> Const.Msg.Err.FEATURE_OFF.format(Feature.Folders.label)))
        folderOfAsset shouldBe folder

        turnFolders(isOn = true)
        post(host, repoId, naming(undo)) shouldBe undone("move", isUndone = true, back = 1, left = 0)
        folderOfAsset shouldBe asset.folderId
    }
  }

  test("A malformed request for an Undo, or one for an Undo that nobody has, is a JSON 400 with the reason") {

    /**
     * Setup:
     *
     * A logged-in User holding every Permission, who has changed nothing.
     *
     * Assertions:
     *
     * A body that is no JSON object, names no Undo, or names one by anything but a UUID is a JSON 400 that says what is wrong
     * with it. One that names an unknown Undo is a 400 that says the Undo is no longer available.
     */
    val repoId = loginAs(AccountType.User, Permissions.all)

    withServer(App) {
      host =>
        for (
          (body, reason) <- List(
            "{" -> Const.Msg.Err.MALFORMED_JSON,
            "[]" -> Const.Msg.Err.MALFORMED_JSON,
            "{}" -> s"Expected ${Name.UNDO}, a UUID",
            naming(1) -> Const.Msg.Err.VALUE_NOT_A_UUID,
            naming("not an Undo") -> Const.Msg.Err.VALUE_NOT_A_UUID,
            naming(UUID.randomUUID.toString) -> Const.Msg.Err.UNDO_GONE
          )
        ) withClue(s"$body: ")(post(host, repoId, body) shouldBe (400, ujson.Obj("error" -> reason)))
    }
  }
}
