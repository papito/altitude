package altitude.core.controller

import java.net.HttpCookie
import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.CustomFieldType
import altitude.core.models.Feature
import altitude.core.models.LibraryChange
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.util.BatchOp

/** The Undo of a change over HTTP. What an Undo puts back, and whose it is, are `UndoServiceTests`'. */
@DoNotDiscover class UndoControllerTests extends ControllerTestCore {
  private val Name = Api.Field.Undo

  private def send(
      method: String,
      url: String,
      body: String,
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    requests.send(method)(url, headers = Map("Content-Type" -> "application/json"), data = body, cookies = cookies, check = false)

  /** The status and the JSON that a request for an Undo answers */
  private def post(
      host: String,
      repoId: String,
      body: String,
      cookies: Map[String, HttpCookie] = testContext.cookies): (Int, ujson.Value) = {
    val answer = send("POST", s"$host/api/undo/r/$repoId", body, cookies)
    (answer.statusCode, ujson.read(answer.text()))
  }

  private def naming(undo: ujson.Value): String = ujson.write(ujson.Obj(Name.UNDO -> undo))

  private def undone(kind: String, isUndone: Boolean, back: Int, left: Int): (Int, ujson.Value) =
    (200, ujson.Obj(Name.KIND -> kind, Name.IS_UNDONE -> isUndone, Name.BACK -> back, Name.LEFT -> left))

  private def entryIds: Set[String] =
    testContext.historyEntries.map(_.persistedId).toSet

  /** The ID of the Undo of a change, which the server has to remember in its own instance */
  private def remembered(change: LibraryChange): String =
    App.altitude.service.undo.remember(change, RequestContext.libraryHistoryEntryId.value).get

  private def isRecycled(asset: Asset): Boolean = testApp.service.asset.getById(asset.persistedId).isRecycled

  test("Each change names an Undo that takes it back, for picked assets and after Select all") {

    /**
     * Setup:
     *
     * A logged-in User holding every Permission, whose Library has two sorted, dated assets in the folder "Full", the empty
     * folder "Trip", and an album and a Location that hold both and one of each that hold none. Both assets are moved to Trip,
     * recycled, added to the empty album and Location and to a new album, and removed from the full ones, as picked assets and as
     * all of Browse, by the JSON API and by the submits of the dialogs. The full ones and Full are deleted too, and Trip is moved
     * into another folder. Two triaged assets are sorted, as picked assets and as all of Triage. The two dated assets have their
     * dates shifted and set to one, and get a number in a Custom field in which one of them has another, as picked assets and as
     * all of Browse.
     *
     * Assertions:
     *
     * Each changes where the assets are, their dates or values, or where Trip is, and names an Undo: the API and the move of Trip
     * in their JSON, and a submit in its success detail. Its ID is that of the one entry that the change wrote in the Library
     * history. The Undo of that ID answers the kind of change and that both assets are back, or none for the move of Trip.
     * Everything is where it was, with its old date, and the two triaged assets are in Triage again.
     *
     * Edge cases:
     *
     * The Undo of a recycle whose assets have both been restored since answers that nothing was undone and both were left.
     */
    val repoId = loginAs(AccountType.User, Permissions.all)
    val full = testApp.service.folder.add("Full")
    def dated = testContext.makeAsset(folder = Some(full), originalCreatedAt = Some(LocalDateTime.parse("2024-07-04T08:09:10")))
    val assetIds = List.fill(2)(testContext.insertAsset(dated).persistedId)
    val triagedIds = List.fill(2)(testContext.insertAsset(testContext.makeAsset(isTriaged = true)).persistedId)
    val List(trip, travels) = List("Trip", "Travels").map(testApp.service.folder.add(_).persistedId)
    val (albums, locations) = (testApp.service.album, testApp.service.location)
    val List(best, fullAlbum) = List("Best", "Holiday").map(albums.add(_).persistedId)
    val List(lisbon, fullLocation) = List("Lisbon", "Porto").map(locations.addLocation(_, 38.7, -9.1).persistedId)
    albums.addAssets(fullAlbum, assetIds.toSet)
    locations.setLocation(fullLocation, assetIds.toSet)
    val rating = testApp.service.customField.add("Rating", CustomFieldType.Number).persistedId
    testApp.service.customFieldValue.addToOne(assetIds.head, rating, "3")
    def state = (
      (assetIds ++ triagedIds)
        .map(id => testApp.service.asset.getById(id))
        .map(asset => (asset.folderId, asset.isRecycled, asset.isTriaged, asset.originalCreatedAt)),
      albums.getMemberships(assetIds.toSet),
      locations.getMemberships(assetIds.toSet),
      testApp.service.customFieldValue.getValues(assetIds.toSet),
      testApp.service.folder.getPath(trip).map(_.persistedId))
    val before = state

    def picked(more: (String, ujson.Value)*) = ujson.Obj.from((Api.Field.ASSET_IDS -> ujson.Arr.from(assetIds)) +: more)
    val pickedInTriage = ujson.Obj(Api.Field.ASSET_IDS -> triagedIds)
    val allOfTriage = ujson.Obj(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE)
    def pickedInForm(more: (String, ujson.Value)*) =
      ujson.Obj.from((Api.Field.ASSET_IDS -> ujson.Str(assetIds.mkString(","))) +: more)
    def all(more: (String, ujson.Value)*) =
      ujson.Obj.from((Api.Field.Search.VIEW -> ujson.Str(Const.Search.View.DEFAULT)) +: more)
    def ofAlbum(id: String) = Api.Field.Album.ALBUM_ID -> ujson.Str(id)
    def ofLocation(id: String) = Api.Field.Location.LOCATION_ID -> ujson.Str(id)
    def to(id: String) = Api.Field.TARGET_ID -> ujson.Str(id)
    val named = Api.Field.Album.NAME -> ujson.Str("New")
    val byAnHour = List(Api.Field.SHIFT_FROM -> "2024-07-04T08:09", Api.Field.SHIFT_TO -> "2024-07-04T09:09")
      .map((name, date) => name -> ujson.Str(date))
    val onThatDay =
      List(Api.Field.TAKEN_DATE -> "2023-01-02", Api.Field.TAKEN_TIME -> "").map((name, at) => name -> ujson.Str(at))
    val toFive = ujson.Obj("fieldId" -> rating, "action" -> "add", "values" -> ujson.Arr("5"))
    val rated = Api.Field.CustomField.CHANGES -> ujson.Str(ujson.write(ujson.Arr(toFive)))
    def inBody(answer: requests.Response): ujson.Value = ujson.read(answer.text())
    def inDetail(answer: requests.Response): ujson.Value =
      ujson.read(answer.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)

    withServer(App) {
      host =>
        for (
          (kind, method, url, body, detailOf) <- List(
            ("move", "PUT", s"/api/asset/r/$repoId/move", picked(Api.Field.FOLDER_ID -> trip), inBody),
            ("recycle", "DELETE", s"/api/asset/r/$repoId/move", picked(), inBody),
            ("addToAlbum", "PUT", s"/api/album/r/$repoId/assets", picked(ofAlbum(best)), inBody),
            ("removeFromAlbum", "DELETE", s"/api/album/r/$repoId/assets", picked(ofAlbum(fullAlbum)), inBody),
            ("setLocation", "PUT", s"/api/location/r/$repoId/assets", picked(ofLocation(lisbon)), inBody),
            ("removeFromLocation", "DELETE", s"/api/location/r/$repoId/assets", picked(ofLocation(fullLocation)), inBody),
            ("move", "POST", BatchOp.Move.submitUrl(repoId), all(to(trip)), inDetail),
            ("recycle", "POST", BatchOp.Recycle.submitUrl(repoId), all(), inDetail),
            ("addToAlbum", "PUT", BatchOp.AddToAlbum.submitUrl(repoId), pickedInForm(to(best)), inDetail),
            ("addToAlbum", "PUT", BatchOp.AddToAlbum.submitUrl(repoId), all(to(""), named), inDetail),
            ("removeFromAlbum", "POST", BatchOp.RemoveFromAlbum.submitUrl(repoId), all(ofAlbum(fullAlbum)), inDetail),
            ("setLocation", "PUT", BatchOp.SetLocation.submitUrl(repoId), pickedInForm(to(lisbon)), inDetail),
            ("setLocation", "PUT", BatchOp.SetLocation.submitUrl(repoId), all(to(lisbon)), inDetail),
            ("removeFromLocation", "POST", BatchOp.RemoveFromLocation.submitUrl(repoId), all(ofLocation(fullLocation)), inDetail),
            ("deleteAlbum", "DELETE", s"${Urls.Album.delete(repoId)}?id=$fullAlbum", ujson.Obj(), inDetail),
            ("deleteLocation", "DELETE", s"${Urls.Location.delete(repoId)}?id=$fullLocation", ujson.Obj(), inDetail),
            ("moveFolder", "PUT", s"/htmx/folder/r/$repoId/move?movedFolderId=$trip&newParentId=$travels", ujson.Obj(), inBody),
            ("deleteFolder", "DELETE", s"${Urls.Folder.delete(repoId)}?id=${full.persistedId}", ujson.Obj(), inDetail),
            ("sort", "PUT", s"/api/asset/r/$repoId/sort", pickedInTriage, inBody),
            ("sort", "POST", BatchOp.Sort.submitUrl(repoId), allOfTriage, inDetail),
            ("shiftDate", "POST", BatchOp.ShiftDate.submitUrl(repoId), pickedInForm(byAnHour*), inDetail),
            ("shiftDate", "POST", BatchOp.ShiftDate.submitUrl(repoId), all(byAnHour*), inDetail),
            ("setDate", "POST", BatchOp.SetDate.submitUrl(repoId), pickedInForm(onThatDay*), inDetail),
            ("setDate", "POST", BatchOp.SetDate.submitUrl(repoId), all(onThatDay*), inDetail),
            ("editFields", "POST", BatchOp.EditFields.submitUrl(repoId), pickedInForm(rated), inDetail),
            ("editFields", "POST", BatchOp.EditFields.submitUrl(repoId), all(rated), inDetail)
          )
        ) withClue(s"$method $url $body: ") {
          val formerEntryIds = entryIds
          val answer = send(method, host + url, ujson.write(body))
          answer.statusCode shouldBe 200
          state should not be before

          val undo = detailOf(answer)(Name.UNDO)
          entryIds -- formerEntryIds shouldBe Set(undo.str)
          post(host, repoId, naming(undo)) shouldBe
            undone(kind, isUndone = true, back = if (kind == "moveFolder") 0 else 2, left = 0)
          state shouldBe before
        }

        val undo = inBody(send("DELETE", s"$host/api/asset/r/$repoId/move", ujson.write(picked())))(Name.UNDO)
        testApp.service.library.restoreRecycledAssets(assetIds.toSet)
        post(host, repoId, naming(undo)) shouldBe undone("recycle", isUndone = false, back = 0, left = 2)
    }
  }

  test("An Undo takes the Permissions of the account that presses it, as held now") {

    /**
     * Setup:
     *
     * A User holding Recycle recycled two sorted assets, one of which has been restored since, and has then lost Recycle. It
     * recycled a third asset too, whose Undo an Admin presses meanwhile.
     *
     * Assertions:
     *
     * The Undo is a JSON 403 that says why, and the asset stays in the Trash. That of the Admin restores the third asset. With
     * Recycle back, the first Undo restores the asset and answers the kind of change, that one asset is back and that one was
     * left.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Recycle))
    val accountId = testContext.user.persistedId
    val List(asset, restored, third) = List.fill(3)(testContext.insertAsset())
    val library = testApp.service.library
    val change = library.recycleAssets(Set(asset, restored).map(_.persistedId)).change
    val undo = remembered(change)
    val ofThird = remembered(library.recycleAssets(Set(third.persistedId)).change)
    library.restoreRecycledAssets(Set(restored.persistedId))
    def hold(permission: Permission): Unit =
      testApp.service.repository.setGrant(accountId, repoId, Permissions.of(permission))

    withServer(App) {
      host =>
        hold(Permission.Organize)
        val (refused, reason) = post(host, repoId, naming(undo))
        refused shouldBe 403
        reason("error").str should include(Permission.Recycle.label)
        isRecycled(asset) shouldBe true

        val ofAdmin = cookiesOf(host, testContext.persistAdmin())
        post(host, repoId, naming(ofThird), ofAdmin) shouldBe undone("recycle", isUndone = true, back = 1, left = 0)
        isRecycled(third) shouldBe false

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
        val undo = remembered(move.change)

        turnFolders(isOn = false)
        post(host, repoId, naming(undo)) shouldBe
          (409, ujson.Obj("error" -> Const.Msg.Err.FEATURE_OFF.format(Feature.Folders.label)))
        folderOfAsset shouldBe folder

        turnFolders(isOn = true)
        post(host, repoId, naming(undo)) shouldBe undone("move", isUndone = true, back = 1, left = 0)
        folderOfAsset shouldBe asset.folderId
    }
  }

  test("A malformed request for an Undo is a JSON 400 with the reason, and one for an unknown Undo is a JSON 410") {

    /**
     * Setup:
     *
     * A logged-in User holding every Permission, who has changed nothing.
     *
     * Assertions:
     *
     * A body that is no JSON object, names no Undo, or names one by anything but a UUID is a JSON 400 that says what is wrong
     * with it. One that names an unknown Undo is a 410, which no other refusal is, and says the Undo is no longer available.
     */
    val repoId = loginAs(AccountType.User, Permissions.all)

    withServer(App) {
      host =>
        for (
          (body, status, reason) <- List(
            ("{", 400, Const.Msg.Err.MALFORMED_JSON),
            ("[]", 400, Const.Msg.Err.MALFORMED_JSON),
            ("{}", 400, s"Expected ${Name.UNDO}, a UUID"),
            (naming(1), 400, Const.Msg.Err.VALUE_NOT_A_UUID),
            (naming("not an Undo"), 400, Const.Msg.Err.VALUE_NOT_A_UUID),
            (naming(UUID.randomUUID.toString), 410, Const.Msg.Err.UNDO_GONE)
          )
        ) withClue(s"$body: ")(post(host, repoId, body) shouldBe (status, ujson.Obj("error" -> reason)))
    }
  }
}
