package altitude.core.controller

import altitude.test.LoggedLine
import altitude.test.Markup.checkedIn
import altitude.test.Markup.chosenIn
import altitude.test.Markup.divIn
import altitude.test.Markup.errorsIn
import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.offeredIn
import altitude.test.Markup.plain
import altitude.test.Markup.radiosIn
import altitude.test.Markup.searchesAgain
import altitude.test.Markup.selectIn
import altitude.test.Markup.shown
import altitude.test.Markup.strongIn
import altitude.test.Markup.successDetailOf
import altitude.test.Markup.textFieldIn
import altitude.test.Markup.valuesOf
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.net.HttpCookie
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.models.AccountType
import altitude.core.models.Album
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomFieldType
import altitude.core.models.Folder
import altitude.core.models.Location
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.decorators.SMALL_BODY_BYTES
import altitude.core.util.BatchOp
import altitude.core.util.PeopleMatch
import altitude.core.util.SearchQuery
import altitude.core.util.Sha256
import altitude.core.util.TriageSubset

/**
 * Covers the Batch ops on a whole search and on picked assets over HTTP: their dialogs and submits. The adds' submits are the
 * album's and the Location's.
 */
@DoNotDiscover class BatchControllerTests extends ControllerTestCore {
  private val fields = Api.Field.Search
  private val ofBrowse = Map(fields.VIEW -> Const.Search.View.DEFAULT)
  private val ofTriage = Map(fields.VIEW -> Const.Search.View.TRIAGE)
  private val ofTrash = Map(fields.VIEW -> Const.Search.View.TRASHBIN)

  private val confirmed: List[BatchOp.Confirmed] = BatchOp.values.toList.collect { case op: BatchOp.Confirmed => op }

  /** The ops the shared dialog route serves: an export has routes of its own */
  private val served: List[BatchOp] = BatchOp.values.toList.filterNot(_ == BatchOp.Export)

  /** The ops confirmed in the dialog where their target is picked */
  private val adds: List[BatchOp] = List(BatchOp.AddToAlbum, BatchOp.SetLocation)

  /** The fields of a shift's submit: the date its dialog opened with and the one it was left at */
  private def shifting(from: String, to: String): Map[String, String] =
    Map(Api.Field.SHIFT_FROM -> from, Api.Field.SHIFT_TO -> to)

  /** The fields of a set date's submit, as its dialog's form sends them */
  private def takenOn(date: String, time: String = ""): Map[String, String] =
    Map(Api.Field.TAKEN_DATE -> date, Api.Field.TAKEN_TIME -> time)

  /** One entry of `changes`, as the dialog's script writes it */
  private def changeOf(fieldId: String, action: String, values: String*): ujson.Obj =
    ujson.Obj("fieldId" -> fieldId, "action" -> action, "values" -> values)

  /** The form field that submits these changes */
  private def changing(changes: ujson.Obj*): Map[String, String] =
    Map(Api.Field.CustomField.CHANGES -> ujson.write(ujson.Arr.from(changes)))

  private def repoId: String = testContext.repositories.head.persistedId

  private def sendJson(method: String, url: String, body: String, cookies: Map[String, HttpCookie]): requests.Response =
    requests.send(method)(url, headers = Map("Content-Type" -> "application/json"), data = body, cookies = cookies, check = false)

  private def postJson(url: String, body: String, cookies: Map[String, HttpCookie]): requests.Response =
    sendJson("POST", url, body, cookies)

  /** The dialog of the op a request names by `op`, over the search `search` */
  private def dialogOf(
      host: String,
      op: String,
      search: Map[String, String],
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    postJson(
      s"$host/htmx/batch/r/$repoId/dialogs/confirm",
      ujson.write(ujson.Obj.from((search + (Api.Field.OP -> op)).view.mapValues(ujson.Str(_)))),
      cookies)

  /** The op's submit, with `fields` as its dialog's form sends them: one JSON object of strings */
  private def submit(
      host: String,
      op: BatchOp,
      fields: Map[String, String],
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    sendJson(
      submitMethodOf(op),
      host + op.submitUrl(repoId),
      ujson.write(ujson.Obj.from(fields.view.mapValues(ujson.Str(_)))),
      cookies)

  /** The fields of a request on picked assets, as a form names them */
  private def picking(assetIds: String*): Map[String, String] = Map(Api.Field.ASSET_IDS -> assetIds.mkString(","))

  /**
   * The IDs of the assets in the Trash, without those marked for purging: a purge answers once it marks them, and its queue
   * deletes the rows later
   */
  private def trash: Set[String] =
    testApp.service.librarySearch
      .search(new SearchQuery(params = Map(FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> false), rpp = 50))
      .records
      .map(_.persistedId)
      .toSet

  /** The plain text of a refusal with this status, which renders no dialog */
  private def refused(response: requests.Response, status: Int): String = {
    response.statusCode shouldBe status
    response.headers("content-type").head should startWith("text/plain")
    response.text() shouldNot include("data-app-fragment")
    response.text()
  }

  /**
   * How many assets a submit's success detail says it took, and how many it left in the Trash as duplicates, and nothing else but
   * the fields in `more`, which a move, a recycle, a removal and a date shift have. The op has no External assets, so the detail
   * says that it left none ([[takenAndLeft]])
   */
  private def countsOf(response: requests.Response, more: String*): (Int, Int) = {
    val detail = detailOf(response)
    detail.keySet shouldBe Set("taken", "duplicates", "external") ++ more
    detail("external").num shouldBe 0
    (detail("taken").num.toInt, detail("duplicates").num.toInt)
  }

  /**
   * The numbers of [[countsOf]] and the folder's name in a move's success detail, if any. The detail names an Undo if the move
   * took anything, and none otherwise.
   */
  private def movedOf(response: requests.Response): (Int, Int, Option[String]) = {
    val detail = detailOf(response)
    val name = detail.get("name").map(_.str)
    val undo = Option.when(detail("taken").num > 0)("undo")
    val (taken, duplicates) = countsOf(response, (name.map(_ => "name") ++ undo).toSeq*)
    (taken, duplicates, name)
  }

  /** How many assets a submit's success detail says it took, and how many External ones it left where they are */
  private def takenAndLeft(response: requests.Response): (Int, Int) = {
    val detail = detailOf(response)
    detail("duplicates").num shouldBe 0
    (detail("taken").num.toInt, detail("external").num.toInt)
  }

  /** The success detail of an accepted submit, whose body is empty */
  private def detailOf(response: requests.Response): collection.Map[String, ujson.Value] = {
    response.statusCode shouldBe 200
    response.text() shouldBe ""
    ujson.read(response.headers("app-success-detail").head).obj
  }

  /** The Move to folder dialog of picked assets, as it opens with the parameters, its hidden fields holding the IDs picked */
  private def pickedForm(
      host: String,
      params: Map[String, String],
      assets: List[Asset],
      cookies: Map[String, HttpCookie] = testContext.cookies): Map[String, String] = {
    val url = s"$host/htmx/folder/r/$repoId/dialogs/move-to-folder"
    val dialog = requests.get(url, params = params, cookies = cookies, check = false)
    dialog.statusCode shouldBe 200
    hiddenFieldsOf(dialog.text()).toMap ++ picking(assets.map(_.persistedId)*)
  }

  /** What a form sends beside its hidden fields for a new folder `name` in the folder `parentId` */
  private def toNew(name: String, parentId: String): Map[String, String] =
    Map(Api.Field.TARGET_ID -> parentId, Api.Field.Folder.NAME -> name)

  /** What the success detail of a move to a new folder says, which names an Undo even if the folder is all there is to undo */
  private def movedToNew(response: requests.Response): (Int, String, String, List[String]) = {
    val detail = detailOf(response)
    detail.keySet shouldBe Set("taken", "duplicates", "external", "name", "newFolder", "undo")
    (detail("duplicates").num, detail("external").num) shouldBe (0, 0)
    val newFolder = detail("newFolder").obj
    newFolder.keySet shouldBe Set("id", "adoptedNames")
    (detail("taken").num.toInt, detail("name").str, newFolder("id").str, newFolder("adoptedNames").arr.map(_.str).toList)
  }

  /** What the dialog shows when it replaces the submitted form of a refused new folder */
  private def answeredAgain(response: requests.Response): String = {
    response.statusCode shouldBe 200
    response.headers("hx-retarget") shouldBe Seq("this")
    response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
    response.headers.get("app-success-detail") shouldBe None
    val page = shown(response.text())
    page should include("""id="moveToFolder"""")
    page
  }

  private def asset(folder: Option[Folder] = None, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(testContext.makeAsset(folder = folder, isTriaged = isTriaged))

  private def recycled(folder: Folder): Asset = {
    val recycled = asset(Some(folder))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    recycled
  }

  private def stored(asset: Asset): Asset = testApp.service.asset.getById(asset.persistedId)

  /** The session of a new account of `accountType` holding `permissions` in the test's Library */
  private def session(
      host: String,
      permissions: Permissions,
      accountType: AccountType = AccountType.User): Map[String, HttpCookie] =
    sessionOf(host, testContext.repositories.head, accountType, permissions)

  /**
   * A Library holding, in the folder "Trips", three assets in Browse, each in the album "Portfolio" and the Location "Lisbon",
   * three in Triage and three in the Trash, and one of each in no folder of the test's; and the empty folder "Summer"
   */
  private class Trips {
    val trips: Folder = testApp.service.folder.add("Trips")
    val summer: Folder = testApp.service.folder.add("Summer")
    val portfolio: Album = testApp.service.album.add("Portfolio")
    val lisbon: Location = testApp.service.location.addLocation("Lisbon", 38.7, -9.1)
    val browsed: List[Asset] = List.fill(3)(asset(Some(trips)))
    val triaged: List[Asset] = List.fill(3)(asset(Some(trips), isTriaged = true))
    val inTrash: List[Asset] = List.fill(3)(recycled(trips))
    testApp.service.album.addAssets(portfolio.persistedId, browsed.map(_.persistedId).toSet)
    testApp.service.location.setLocation(lisbon.persistedId, browsed.map(_.persistedId).toSet)
    // Control asset outside every search used by this fixture.
    asset()
    asset(isTriaged = true)
    testApp.service.library.recycleAssets(Set(asset().persistedId))

    val inTrips: (String, String) = fields.FOLDER_ID -> trips.persistedId
    private val rating = testApp.service.customField.add("Rating", CustomFieldType.Number)

    /** The form field of a submit that gives the assets a number */
    val rated: Map[String, String] = changing(changeOf(rating.persistedId, "add", "5"))
    private val toSummer = Api.Field.TARGET_ID -> summer.persistedId

    /** Per op, the request of its dialog over the three assets of Trips it can take, and those assets */
    val searches: Map[BatchOp.Confirmed, (Map[String, String], List[Asset])] = Map(
      BatchOp.Move -> (ofBrowse + inTrips + toSummer, browsed),
      BatchOp.Recycle -> (ofBrowse + inTrips, browsed),
      BatchOp.Restore -> (ofTrash + inTrips, inTrash),
      BatchOp.Purge -> (ofTrash + inTrips, inTrash),
      BatchOp.RemoveFromAlbum -> (ofBrowse + (fields.ALBUM_ID -> portfolio.persistedId), browsed),
      BatchOp.RemoveFromLocation -> (ofBrowse + (fields.LOCATION_ID -> lisbon.persistedId), browsed),
      BatchOp.Sort -> (ofTriage + inTrips, triaged)
    )
  }

  test("The dialog counts search matches after applying Exclusions and passes the search to the submission") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, in the album "Portfolio" and the
     * Location "Lisbon", three in Triage and three in the Trash, and an asset of each elsewhere. Each op's dialog is asked for
     * over the three it can take, with no Exclusion and with one of them excluded.
     *
     * Assertions:
     *
     * Each dialog is a modal fragment that asks whether to do its op to 3 assets, naming the folder "Summer" a move goes to and
     * the album or Location a removal takes them from, and posts to the op's submit route. Its hidden fields are the request's:
     * the search's filters, and a move's folder. With one excluded it says 2 and carries the Exclusion too; a move and a recycle
     * say that they ignore it, and no other op mentions it. A purge's also carries a digest of the assets it counted and the time
     * of the latest recycle in the Trash.
     *
     * Edge cases:
     *
     * A search whose every match is excluded says there is nothing to do, has no action, and asks the page to search again once
     * it closes, as any dialog with nothing to do does. The dialog's success detail names the op, so a listener can tell the ops
     * apart, and the folder, album or Location of an op that has one, for the message. Only a move's also gives its folder's ID.
     */
    testContext.persistRepository()
    login()
    val fixture = new Trips

    val says: Map[BatchOp.Confirmed, Int => String] = Map(
      BatchOp.Move -> (n => s"""Move $n assets to "Summer"?"""),
      BatchOp.Recycle -> (n => s"Move $n assets to Trash?"),
      BatchOp.Restore -> (n => s"Restore $n assets?"),
      BatchOp.Purge -> (n => s"Delete $n assets permanently?"),
      BatchOp.RemoveFromAlbum -> (n => s"""Remove $n assets from the album "Portfolio"?"""),
      BatchOp.RemoveFromLocation -> (n => s"""Remove $n assets from Location "Lisbon"?"""),
      BatchOp.Sort -> (n => s"Move $n assets out of Triage?")
    )
    val named: Map[BatchOp.Confirmed, String] =
      Map(BatchOp.Move -> "Summer", BatchOp.RemoveFromAlbum -> "Portfolio", BatchOp.RemoveFromLocation -> "Lisbon")
    fixture.searches.keySet shouldBe confirmed.toSet
    val latestRecycle = testApp.service.purge.countPurge(new SearchQuery()).bound.recycledUpTo.toString
    def counted(op: BatchOp, assets: List[Asset]): Map[String, String] =
      if (op != BatchOp.Purge) Map.empty
      else {
        val digest = Sha256.hex(assets.map(_.persistedId).sorted.mkString(",").getBytes)
        Map(Api.Field.CONFIRMED_DIGEST -> digest, Api.Field.RECYCLED_UP_TO -> latestRecycle)
      }

    withServer(App) {
      host =>
        for (op <- confirmed) withClue(s"$op: ") {
          val (search, matched) = fixture.searches(op)

          val whole = dialogOf(host, op.apiValue, search)
          whole.statusCode shouldBe 200
          whole.text() should include("""data-app-fragment="modal"""")
          whole.text() should include(s"""hx-post="${op.submitUrl(repoId)}"""")
          val detail = Map("op" -> op.apiValue) ++ named.get(op).map("name" -> _) ++
            search.get(Api.Field.TARGET_ID).map("targetId" -> _)
          successDetailOf(whole.text()) shouldBe Some(ujson.Obj.from(detail.view.mapValues(ujson.Str(_))))
          plain(whole.text()) should startWith(says(op)(3))
          hiddenFieldsOf(whole.text()).toMap shouldBe search ++ counted(op, matched)

          val excluding = search + (Api.Field.EXCEPT_IDS -> matched.head.persistedId)
          val without = dialogOf(host, op.apiValue, excluding).text()
          plain(without) should startWith(says(op)(2))
          plain(without).contains("1 excluded asset") shouldBe op.leavesExternal
          hiddenFieldsOf(without).toMap shouldBe excluding ++ counted(op, matched.tail)

          val nothing = dialogOf(host, op.apiValue, search + (Api.Field.EXCEPT_IDS -> matched.map(_.persistedId).mkString(",")))
          nothing.statusCode shouldBe 200
          plain(nothing.text()) should startWith("There is nothing to ")
          nothing.text() shouldNot include("<button")
          searchesAgain(nothing.text()) shouldBe true
          searchesAgain(whole.text()) shouldBe false
        }
    }
  }

  test("A move without a destination opens the folder picker and shows the number of search matches") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, three in Triage and three in the
     * Trash, the folder "Lisbon" in it, the empty folder "Summer" and, in the Trash, the folder "Gone". A move's dialog is asked
     * for over Trips in Browse with no folder, with a sort and a layout in the request.
     *
     * Assertions:
     *
     * It is the Move to folder dialog, with its title and its success event, submitting to the move's route. It asks whether to
     * move all 3 assets, its hidden fields are the request's filters, and it has no field of picked assets. It offers as
     * `targetId` the root folder, Summer, Trips and Lisbon, none of them chosen, and its action is disabled. With one excluded it
     * asks about all 2, says nothing of the Exclusion and carries it too. Submitting its fields with Summer as the folder moves
     * the 2 there.
     *
     * Edge cases:
     *
     * Over one asset it says so in the singular. With every match excluded it says there is nothing to move, with no field, no
     * folder and no action, and asks the page to search again once it closes. The same request with a folder gets the
     * confirmation that names it and offers no other.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val inside = testApp.service.folder.add("Lisbon", trips.id)
    testApp.service.library.deleteFolderById(testApp.service.folder.add("Gone").persistedId)

    withServer(App) {
      host =>
        val search = ofBrowse + inTrips
        def dialog(exceptIds: List[Asset], folder: Option[Folder] = None): String = {
          val excluding = Option.when(exceptIds.nonEmpty)(Api.Field.EXCEPT_IDS -> exceptIds.map(_.persistedId).mkString(","))
          val laidOut = Map(fields.SORT -> "filename0", fields.LAYOUT -> Const.Search.Layout.GRID)
          val target = folder.map(Api.Field.TARGET_ID -> _.persistedId)
          val response = dialogOf(host, BatchOp.Move.apiValue, search ++ laidOut ++ excluding ++ target)
          response.statusCode shouldBe 200
          shown(response.text())
        }

        val whole = dialog(Nil)
        whole should include("""data-app-fragment="modal"""")
        whole should include("""id="moveToFolder"""")
        whole should include(s"""data-app-modal-title="${Const.UI.MOVE_ASSETS_DIALOG_TITLE}"""")
        whole should include("""data-app-success-event="ASSETS_MOVED_TO_FOLDER_EVENT"""")
        whole should include(s"""hx-post="${BatchOp.Move.submitUrl(repoId)}"""")
        plain(whole) should startWith("Move all 3 assets?")
        hiddenFieldsOf(whole) shouldBe search.toList
        whole shouldNot include(Api.Field.ASSET_IDS)
        radiosIn(whole) shouldBe library.rootFolderId :: List(summer, trips, inside).map(_.persistedId)
        whole should include(s"""<input type="radio" name="${Api.Field.TARGET_ID}"""")
        whole shouldNot include(" checked")
        whole should include("""<button type="submit" class="action-button primary" disabled>""")
        searchesAgain(whole) shouldBe false

        val without = dialog(browsed.take(1))
        plain(without) should startWith("Move all 2 assets?")
        hiddenFieldsOf(without).toMap shouldBe search + (Api.Field.EXCEPT_IDS -> browsed.head.persistedId)

        plain(dialog(browsed.take(2))) should startWith("Move 1 asset?")

        val nothing = dialog(browsed)
        nothing should include(s"""data-app-modal-title="${Const.UI.MOVE_ASSETS_DIALOG_TITLE}"""")
        plain(nothing) shouldBe Const.UI.NOTHING_TO_MOVE
        List("<button", "<input").foreach(control => nothing shouldNot include(control))
        searchesAgain(nothing) shouldBe true

        val named = dialog(Nil, Some(summer))
        named should include("""id="batchConfirm"""")
        plain(named) should startWith("""Move 3 assets to "Summer"?""")
        radiosIn(named) shouldBe Nil

        val chosen = hiddenFieldsOf(without).toMap + (Api.Field.TARGET_ID -> summer.persistedId)
        movedOf(submit(host, BatchOp.Move, chosen)) shouldBe (2, 0, Some("Summer"))
        browsed.map(stored(_).folderId) shouldBe List(trips, summer, summer).map(_.persistedId)
    }
  }

  test("The move dialog offers Triaged folders when the search includes triaged assets") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and three in Triage, the empty folder
     * "Summer", the External folder "Archive", and the Triaged folder "Drafts" with the Triaged folder "Scans" in it. A move's
     * dialog is asked for over Trips with no folder, in Browse and in Triage.
     *
     * Assertions:
     *
     * Over a search of Browse it lists the root folder, Summer and Trips alone. Over one of Browse with the triaged items shown,
     * and over one of Triage, it lists Drafts and Scans too, each in its place.
     *
     * Edge cases:
     *
     * Archive is listed over none of them. `triaged=false` in Browse lists the same as no `triaged`. The hidden fields are the
     * search's alone, so `triaged` appears once, as requested, or not at all if the request had none.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    addExternalFolder("Archive")
    val drafts = testApp.service.folder.add("Drafts", fromTriage = true)
    val scans = testApp.service.folder.add("Scans", drafts.id, fromTriage = true)

    val sorted = List(library.rootFolderId, summer.persistedId, trips.persistedId)
    val everywhere = List(library.rootFolderId, drafts.persistedId, scans.persistedId, summer.persistedId, trips.persistedId)

    withServer(App) {
      host =>
        for (
          (search, count, listed) <- List(
            (ofBrowse + inTrips, 3, sorted),
            (ofBrowse + inTrips + (fields.TRIAGED -> "false"), 3, sorted),
            (ofBrowse + inTrips + (fields.TRIAGED -> "true"), 6, everywhere),
            (ofTriage + inTrips, 3, everywhere)
          )
        ) withClue(s"$search: ") {
          val dialog = dialogOf(host, BatchOp.Move.apiValue, search)
          dialog.statusCode shouldBe 200
          plain(dialog.text()) should startWith(s"Move all $count assets?")
          radiosIn(shown(dialog.text())) shouldBe listed
          hiddenFieldsOf(dialog.text()) shouldBe search.toList
        }
    }
  }

  test("Move and recycle dialogs and responses state how many assets they affect and how many External assets they skip") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, a fourth elsewhere, the empty folder
     * "Summer", and the External folder "Archive" with three assets. A move's dialog, with Summer as its folder and with none,
     * and a recycle's are asked for over the whole of Browse, with an External asset and one of Trips as Exclusions.
     *
     * Assertions:
     *
     * The confirmations ask about three assets, where the results hold five, and name what they ignore: the 2 excluded and the 2
     * in External folders. The folder picker asks about the three and does not mention the others. Each submit says that it took
     * three, and that it left two External assets. Those are as they were, and the three are in Summer, and then in the Trash.
     *
     * Edge cases:
     *
     * One External asset left is worded in the singular, and none is not mentioned. Over Archive alone each says only that the
     * three cannot be moved or recycled, has no action, and does not refresh the results as it closes, since they are current;
     * its submit takes none, says that three stay and changes no row. Any other op counts the External assets with the rest and
     * does not mention them: an add to an album takes all five.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val archive = addExternalFolder("Archive")
    val external = addExternalAssets(archive, 3)
    val excluded = List(external.head, browsed.head)
    val search = ofBrowse + (Api.Field.EXCEPT_IDS -> excluded.map(_.persistedId).mkString(","))
    val toSummer = Api.Field.TARGET_ID -> summer.persistedId
    val before = (external ++ excluded).map(stored)
    def taken = testApp.service.librarySearch.count(
      new SearchQuery(folderIds = Set(summer.persistedId), params = SearchQuery.repositoryView(withTriaged = false)))

    withServer(App) {
      host =>
        def dialog(op: BatchOp, fields: Map[String, String]): String = {
          val response = dialogOf(host, op.apiValue, fields)
          response.statusCode shouldBe 200
          response.text()
        }
        val ignored = "Altitude will skip 2 excluded assets and 2 assets in External folders."

        plain(dialog(BatchOp.Move, search + toSummer)) should startWith(s"""Move 3 assets to "Summer"? $ignored""")
        val ownDialog = plain(dialog(BatchOp.Move, search))
        ownDialog should startWith("Move 3 assets?")
        ownDialog shouldNot include("excluded")
        ownDialog shouldNot include("External")
        plain(dialog(BatchOp.Recycle, search)) should startWith(s"Move 3 assets to Trash? $ignored")
        val adding = plain(dialog(BatchOp.AddToAlbum, search))
        adding should startWith("Add all 5 assets to the album?")
        adding shouldNot include("External")

        def but(assets: Asset*) = ofBrowse + (Api.Field.EXCEPT_IDS -> assets.map(_.persistedId).mkString(","))
        plain(dialog(BatchOp.Recycle, but(external.take(2)*))) should startWith(
          "Move 4 assets to Trash? Altitude will skip 2 excluded assets and 1 asset in an External folder.")
        for (op <- List(BatchOp.Move, BatchOp.Recycle))
          plain(dialog(op, but(external*))) shouldNot include("External")

        takenAndLeft(submit(host, BatchOp.Move, hiddenFieldsOf(dialog(BatchOp.Move, search + toSummer)).toMap)) shouldBe (3, 2)
        taken shouldBe 3
        takenAndLeft(submit(host, BatchOp.Recycle, hiddenFieldsOf(dialog(BatchOp.Recycle, search)).toMap)) shouldBe (3, 2)
        taken shouldBe 0
        (external ++ excluded).map(stored) shouldBe before

        val rows = testContext.rowsOf(library)
        val inArchive = ofBrowse + (fields.FOLDER_ID -> archive.folderId)
        for (
          (op, fields, nothing) <- List(
            (BatchOp.Move, inArchive + toSummer, "These 3 assets cannot be moved because they belong to External folders."),
            (BatchOp.Move, inArchive, "These 3 assets cannot be moved because they belong to External folders."),
            (BatchOp.Recycle, inArchive, "These 3 assets cannot be moved to Trash because they belong to External folders.")
          )
        ) withClue(s"$op, $fields: ") {
          val empty = dialog(op, fields)
          plain(empty) shouldBe nothing
          empty shouldNot include("<button")
          searchesAgain(empty) shouldBe false
          if (op == BatchOp.Recycle || fields.contains(Api.Field.TARGET_ID))
            takenAndLeft(submit(host, op, fields)) shouldBe (0, 3)
        }
        testContext.rowsOf(library) shouldBe rows
    }
  }

  test("Moving or recycling picked assets reports skipped External assets, and a move creates no folder for them alone") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, the empty folder "Summer", and the
     * External folder "Archive" with two assets. The submit of the Move to folder dialog names the two External ones alone, and
     * then with one of Trips: with Summer for the folder, and with a new folder in it. The recycle request names the same assets.
     *
     * Assertions:
     *
     * Into Summer the first moves nothing and the second the one of Trips, and both say that two External assets stay. A new
     * folder for the two alone is refused as a conflict, in plain text that says there is nothing to move, and no folder is made.
     * With the one of Trips included it is made, and the answer counts the two. The recycle takes only the asset from Trips and
     * reports that the other two stay.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val external = addExternalAssets(addExternalFolder("Archive"), 2)
    val before = external.map(stored)

    withServer(App) {
      host =>
        val toSummer = Map(Api.Field.TARGET_ID -> summer.persistedId)
        val inSummer = toNew("Lisbon", summer.persistedId)
        def move(target: Map[String, String], assets: Asset*): requests.Response =
          submit(host, BatchOp.Move, pickedForm(host, ofBrowse, assets.toList) ++ target)
        def recycle(assets: Asset*): requests.Response =
          submit(host, BatchOp.Recycle, picking(assets.map(_.persistedId)*))

        val rows = testContext.rowsOf(library)
        takenAndLeft(move(toSummer, external*)) shouldBe (0, 2)
        refused(move(inSummer, external*), 409) shouldBe Const.Msg.Err.NOTHING_TO_MOVE_BUT_EXTERNAL
        takenAndLeft(recycle(external*)) shouldBe (0, 2)
        testContext.rowsOf(library) shouldBe rows

        takenAndLeft(move(toSummer, browsed.head :: external*)) shouldBe (1, 2)
        stored(browsed.head).folderId shouldBe summer.persistedId
        takenAndLeft(move(inSummer, browsed.last :: external*)) shouldBe (1, 2)
        testApp.service.folder.getById(stored(browsed.last).folderId).name shouldBe "Lisbon"

        takenAndLeft(recycle(browsed.head :: external*)) shouldBe (1, 2)
        stored(browsed.head).isRecycled shouldBe true
        external.map(stored) shouldBe before
    }
  }

  test("The dialog preserves Search text as typed and omits layout settings") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding the assets "harbor-dawn.jpg" and "harbor-dawn-dusk.jpg", and
     * the asset "harbor-dawn.png" in the root folder. A recycle's dialog is asked for over Trips and Search text that holds a
     * quoted phrase, angle brackets, an ampersand and an excluded word, in a request that also names a sort, a grouping, a layout
     * and a page size.
     *
     * Assertions:
     *
     * The dialog counts the one asset the search matches. Its hidden fields are the view, the folder and the Search text as
     * typed. Submitting those fields says that 1 was recycled: that asset is in the Trash, and the other two are not.
     *
     * Edge cases:
     *
     * The sort, the grouping, the layout and the page size narrow nothing, so none of them becomes a field.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        def named(filename: String, folder: Option[Folder]): Asset =
          testContext.insertAsset(testContext.makeAsset(folder = folder, filename = filename))
        val matched = named("harbor-dawn.jpg", Some(trips))
        val others = List(named("harbor-dawn-dusk.jpg", Some(trips)), named("harbor-dawn.png", None))

        val search =
          ofBrowse ++ Map(fields.FOLDER_ID -> trips.persistedId, fields.QUERY_TEXT -> """"harbor <dawn>" & -dusk""")
        val laidOut = Map(
          fields.SORT -> "filename0",
          fields.GROUP_BY -> "dateTaken",
          fields.GROUP_DIRECTION -> "asc",
          fields.LAYOUT -> Const.Search.Layout.GRID,
          fields.RESULTS_PER_PAGE -> "50"
        )
        val dialog = dialogOf(host, BatchOp.Recycle.apiValue, search ++ laidOut)
        dialog.statusCode shouldBe 200
        plain(dialog.text()) should startWith("Move 1 asset to Trash?")
        val handedOn = hiddenFieldsOf(dialog.text()).toMap
        handedOn shouldBe search

        countsOf(submit(host, BatchOp.Recycle, handedOn), "undo") shouldBe (1, 0)
        stored(matched).isRecycled shouldBe true
        others.map(stored(_).isRecycled) shouldBe List(false, false)
    }
  }

  test("The dialog passes each search filter through a hidden field with its original request parameter name") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an asset of Browse for each filter of a search, each matched by that filter alone: one
     * named "lighthouse.jpg", one in the folder "Trips", one with a Face of Alice, one in an album, one in the Location "Beach",
     * one with a Face of Bob, one that is calm and printed, two with a capture date (in 2021 and in 1999), two imported in 2091
     * and in 1999 (the rest are imported today), one with coordinates inside a map area that the Location's pin is outside of,
     * one with a Face of an unnamed person, and a triaged one in the folder "Scans", which only a search with the triaged items
     * shown finds. Also an asset that is calm and not printed, which no filter matches. A recycle's dialog is asked for over one
     * filter at a time: the Search text, the folder, Alice, the album, the Location, Bob and Carol (who is in no asset) with the
     * people matched by any, the printed assets that are calm or wild, each of the four dates, the map area, the subset of
     * Unknown people, and Scans with the triaged items shown.
     *
     * Assertions:
     *
     * Each dialog counts one asset, and its hidden fields are exactly the filters it was asked with, the view among them, under
     * the names the request spelled them with. Their submit recycles that one asset, and every asset not yet recycled stays in
     * Browse.
     *
     * Edge cases:
     *
     * The people match narrows only beside several people: without it Bob and Carol together match no asset, so a submit that
     * dropped it would recycle none, and so would one that dropped the triaged items of Scans. The asset no filter matches is
     * still there at the end, so a submit that dropped any other filter would have recycled more than one.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val scans = testApp.service.folder.add("Scans")
        val album = testApp.service.album.add("Holiday")
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val carol = testApp.service.person.addPerson(Person(name = Some("Carol")))
        val unknown = testApp.service.person.addPerson(Person())
        val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm", "wild")
        val List(calm, wild) = testContext.getPresets(mood).map(_.persistedId)
        val printed = testApp.service.customField.add("Printed", CustomFieldType.Boolean).persistedId

        def having(change: Asset => Unit): Asset = {
          val made = asset()
          change(made)
          made
        }
        def withFaceOf(person: Person): Asset = having(testContext.addTestFace(person, _, TestContext.unitVector(1)): Unit)
        def takenOn(day: String): Asset = having {
          made => testContext.setAssetDates(made.persistedId, Some(LocalDate.parse(day).atTime(12, 0)), OffsetDateTime.now())
        }
        def importedOn(day: String): Asset = having {
          made => testContext.setAssetDates(made.persistedId, None, LocalDate.parse(day).atTime(12, 0).atOffset(ZoneOffset.UTC))
        }
        def calmAnd(printedOrNot: String): Asset = having {
          made =>
            for ((fieldId, text) <- List(mood -> "calm", printed -> printedOrNot))
              testApp.service.customFieldValue.add(Set(made.persistedId), fieldId, Seq(text))
        }

        val byFilter = List(
          Map(fields.QUERY_TEXT -> "lighthouse") ->
            testContext.insertAsset(testContext.makeAsset(filename = "lighthouse.jpg")),
          Map(fields.FOLDER_ID -> trips.persistedId) -> asset(Some(trips)),
          Map(fields.PERSON_ID -> alice.persistedId) -> withFaceOf(alice),
          Map(fields.ALBUM_ID -> album.persistedId) ->
            having(made => testApp.service.album.addAssets(album.persistedId, Set(made.persistedId)): Unit),
          Map(fields.LOCATION_ID -> beach.persistedId) ->
            having(made => testApp.service.location.setLocation(beach.persistedId, Set(made.persistedId)): Unit),
          Map(
            fields.PERSON_ID -> s"${bob.persistedId},${carol.persistedId}",
            fields.PEOPLE_MATCH -> PeopleMatch.Any.apiValue) -> withFaceOf(bob),
          Map(fields.FIELD_VALUES -> s"$mood:$calm,$mood:$wild,$printed:true") -> calmAnd("true"),
          Map(fields.TAKEN_FROM -> "2021-01-01") -> takenOn("2021-06-15"),
          Map(fields.TAKEN_TO -> "2000-01-01") -> takenOn("1999-06-15"),
          Map(fields.IMPORTED_FROM -> "2090-01-01") -> importedOn("2091-06-15"),
          Map(fields.IMPORTED_TO -> "2000-01-01") -> importedOn("1999-06-15"),
          Map(fields.BBOX -> "40,40,50,50") -> having(made => testContext.setAssetCoordinates(made.persistedId, 45, 45)),
          Map(fields.SUBSET -> TriageSubset.UnknownPeople.apiValue) -> withFaceOf(unknown),
          Map(fields.FOLDER_ID -> scans.persistedId, fields.TRIAGED -> "true") -> asset(Some(scans), isTriaged = true)
        )
        val unmatched = calmAnd("false")
        val assets = byFilter.map(_._2) :+ unmatched

        byFilter.flatMap(_._1.keySet).toSet shouldBe Set(
          "q",
          "folderId",
          "personId",
          "albumId",
          "locationId",
          "peopleMatch",
          "fieldValues",
          "takenFrom",
          "takenTo",
          "importedFrom",
          "importedTo",
          "bbox",
          "subset",
          "triaged"
        )

        for (((filters, _), index) <- byFilter.zipWithIndex) withClue(s"$filters: ") {
          val dialog = dialogOf(host, BatchOp.Recycle.apiValue, ofBrowse ++ filters)
          dialog.statusCode shouldBe 200
          plain(dialog.text()) should startWith("Move 1 asset to Trash?")
          val handedOn = hiddenFieldsOf(dialog.text()).toMap
          handedOn shouldBe ofBrowse ++ filters

          countsOf(submit(host, BatchOp.Recycle, handedOn), "undo") shouldBe (1, 0)
          assets.filterNot(stored(_).isRecycled) shouldBe assets.drop(index + 1)
        }
    }
  }

  test("The sort dialog counts only live assets in Triage") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, three in Triage, three in the Trash
     * and a fourth recycled from Triage, and one triaged asset in no folder.
     *
     * Assertions:
     *
     * The dialog of the whole of Triage asks whether to move 4 assets out of Triage into the main Library, with the view for its
     * one hidden field, which the submit reads as any op's does. Over Trips it asks about 3 and carries the folder too.
     */
    testContext.persistRepository()
    login()
    val fixture = new Trips
    val fromTriage = asset(Some(fixture.trips), isTriaged = true)
    testApp.service.library.recycleAssets(Set(fromTriage.persistedId))

    withServer(App) {
      host =>
        val whole = dialogOf(host, BatchOp.Sort.apiValue, ofTriage)
        whole.text() should include(s"""data-app-modal-title="${Const.UI.SORT_ASSETS_DIALOG_TITLE}"""")
        plain(whole.text()) should startWith("Move 4 assets out of Triage?")
        hiddenFieldsOf(whole.text()) shouldBe ofTriage.toList

        val inTrips = dialogOf(host, BatchOp.Sort.apiValue, ofTriage + fixture.inTrips).text()
        plain(inTrips) should startWith("Move 3 assets out of Triage?")
        hiddenFieldsOf(inTrips) shouldBe ofTriage.toList :+ fixture.inTrips
    }
  }

  test("The dialog and submission routes reject operations unavailable in the current view") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, in an album and a Location, three in
     * Triage and three in the Trash.
     *
     * Assertions:
     *
     * A restore and a purge of a search of Browse or of Triage, a move, a recycle, the adds, the removals, a date shift, a set
     * date and a change of fields of a search of the Trash, and a sort of a search of Browse or of the Trash are each a
     * plain-text 400 that names the op and the view, from the dialog and from the submit.
     *
     * Edge cases:
     *
     * No refusal changes a row. A move of the Trash is refused whether to a folder, the root folder, none or a new one, while one
     * of Browse or of Triage is answered.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import BatchOp.*

    def ofOp(op: BatchOp.Confirmed, view: Map[String, String]): (BatchOp, Map[String, String]) =
      op -> (fixture.searches(op)._1 ++ view)
    val outside: List[(BatchOp, Map[String, String])] = List(
      ofOp(Restore, ofBrowse),
      ofOp(Restore, ofTriage),
      ofOp(Purge, ofBrowse),
      ofOp(Purge, ofTriage),
      ofOp(Move, ofTrash),
      Move -> (ofTrash + fixture.inTrips),
      Move -> (ofTrash + fixture.inTrips + (Api.Field.TARGET_ID -> library.rootFolderId)),
      Move -> (ofTrash + fixture.inTrips ++ toNew("New", fixture.summer.persistedId)),
      ofOp(Recycle, ofTrash),
      AddToAlbum -> (ofTrash + fixture.inTrips + (Api.Field.TARGET_ID -> fixture.portfolio.persistedId)),
      SetLocation -> (ofTrash + fixture.inTrips + (Api.Field.TARGET_ID -> fixture.lisbon.persistedId)),
      ofOp(RemoveFromAlbum, ofTrash),
      ofOp(RemoveFromLocation, ofTrash),
      ShiftDate -> (ofTrash + fixture.inTrips ++ shifting("2024-07-04T08:09", "2024-07-04T09:09")),
      SetDate -> (ofTrash + fixture.inTrips ++ takenOn("2023-01-02")),
      EditFields -> (ofTrash + fixture.inTrips ++ fixture.rated),
      ofOp(Sort, ofBrowse),
      ofOp(Sort, ofTrash)
    )

    withServer(App) {
      host =>
        val before = testContext.rowsOf(library)
        for ((op, search) <- outside) withClue(s"$op, $search: ") {
          for (response <- List(dialogOf(host, op.apiValue, search), submit(host, op, search))) {
            val why = refused(response, 400)
            why should include(op.apiValue)
            why should include(search(fields.VIEW))
          }
        }
        testContext.rowsOf(library) shouldBe before

        for (view <- List(ofBrowse, ofTriage)) withClue(s"$view: ") {
          dialogOf(host, Move.apiValue, fixture.searches(Move)._1 ++ view).statusCode shouldBe 200
        }
    }
  }

  test("The dialog and submission routes reject requests that combine picked assets with a search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, in an album and a Location, three in
     * Triage and three in the Trash. Each op's dialog and submit are sent a search of three assets the op can take, with the
     * target where the op names one, and beside it `assetIds`: one of the three, or none.
     *
     * Assertions:
     *
     * Each is a plain-text 400 that says both were sent, and no row changes: if `assetIds` were ignored, an op on one picked
     * asset would take the whole search, and a purge would empty the Trash of every match.
     *
     * Edge cases:
     *
     * A purge whose body is only the view and one picked asset is refused too, leaving the rest of the Trash unchanged. Without
     * `assetIds` each of the same requests is answered by the dialog.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    val added = ofBrowse + fixture.inTrips
    val searches: List[(BatchOp, (Map[String, String], List[Asset]))] = fixture.searches.toList ++ List(
      BatchOp.AddToAlbum -> (added + (Api.Field.TARGET_ID -> fixture.portfolio.persistedId), fixture.browsed),
      BatchOp.SetLocation -> (added + (Api.Field.TARGET_ID -> fixture.lisbon.persistedId), fixture.browsed),
      BatchOp.ShiftDate -> (added ++ shifting("2024-07-04T08:09", "2024-07-04T09:09"), fixture.browsed),
      BatchOp.SetDate -> (added ++ takenOn("2023-01-02"), fixture.browsed),
      BatchOp.EditFields -> (added ++ fixture.rated, fixture.browsed)
    )
    searches.map(_._1).toSet shouldBe served.toSet

    withServer(App) {
      host =>
        val before = testContext.rowsOf(library)
        def refusedByBoth(op: BatchOp, body: Map[String, String]): Unit =
          for (response <- List(dialogOf(host, op.apiValue, body), submit(host, op, body)))
            refused(response, 400) should startWith(s"${Api.Field.ASSET_IDS} and a search")

        for ((op, (search, matched)) <- searches; picked <- List(matched.head.persistedId, "")) withClue(s"$op, [$picked]: ") {
          dialogOf(host, op.apiValue, search).statusCode shouldBe 200
          refusedByBoth(op, search + (Api.Field.ASSET_IDS -> picked))
        }
        refusedByBoth(BatchOp.Purge, ofTrash + (Api.Field.ASSET_IDS -> fixture.inTrash.head.persistedId))
        testContext.rowsOf(library) shouldBe before
    }
  }

  test("The dialog returns a plain-text error for an invalid request and counts no assets") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, in an album and a Location, the
     * External folder "Archive" and, in the Trash, the folder "Gone". Also the Category "Portugal", and a second repository of
     * the user's with a folder, an album and a Location.
     *
     * Assertions:
     *
     * Each of these is refused in plain text and renders no dialog. A 400: a missing or unknown op, one in another letter case,
     * or an export, whose dialog has a route of its own; a search the results refuse, one with no view, and an Exclusion that is
     * not an ID; a move to an empty or malformed folder ID, and an add to a malformed ID; a removal whose search names no album
     * or Location, several Locations, or a malformed ID. A 404: an unknown folder, album or Location, or one of the second
     * repository, in a move, an add or a removal. A 409: a description, also for a move that names no folder, and an External
     * folder, each with its submit's reason; a folder in the Trash; a Category in place of a Location.
     *
     * Edge cases:
     *
     * A move of a search of the Trash is a 400, with a folder or with none. No refused request counts its search, while one that
     * is answered counts it once. A non-text field, such as a move's null folder, a body that is not a JSON object and a form are
     * each a 400 too.
     */
    val mine = testContext.persistRepository()
    login()
    val fixture = new Trips
    val gone = testApp.service.folder.add("Gone")
    testApp.service.library.deleteFolderById(gone.persistedId)
    val archive = addExternalFolder("Archive").folderId
    val portugal = testApp.service.location.addCategory("Portugal")

    val theirs = testContext.persistRepository()
    testContext.grant(testContext.user, theirs)
    testApp.service.repository.switchContextToRepository(theirs)
    val theirFolder = testApp.service.folder.add("Theirs").persistedId
    val theirAlbum = testApp.service.album.add("Theirs").persistedId
    val theirLocation = testApp.service.location.addLocation("Theirs", 1, 2).persistedId
    testApp.service.repository.switchContextToRepository(mine)

    import BatchOp.*
    val inTrips = ofBrowse + fixture.inTrips
    def toTarget(op: BatchOp, targetId: String) = op.apiValue -> (inTrips + (Api.Field.TARGET_ID -> targetId))
    def moveTo(folderId: String) = toTarget(Move, folderId)
    def removeFromAlbum(albumId: String) = RemoveFromAlbum.apiValue -> (ofBrowse + (fields.ALBUM_ID -> albumId))
    def removeFromLocation(locationId: String) =
      RemoveFromLocation.apiValue -> (ofBrowse + (fields.LOCATION_ID -> locationId))
    def unknown = UUID.randomUUID.toString

    val refusals = List(
      "an op with no name" -> ("" -> inTrips) -> 400,
      "an op there is none of" -> ("curate" -> inTrips) -> 400,
      "an op in another case" -> ("Recycle" -> inTrips) -> 400,
      "an export" -> (Export.apiValue -> inTrips) -> 400,
      "no view" -> (Recycle.apiValue -> Map(fixture.inTrips)) -> 400,
      "an unknown subset" -> (Recycle.apiValue -> (inTrips + (fields.SUBSET -> "everything"))) -> 400,
      "an Exclusion that is no ID" -> (Recycle.apiValue -> (inTrips + (Api.Field.EXCEPT_IDS -> "not-an-id"))) -> 400,
      "a move out of the Trash" -> (Move.apiValue -> (fixture.searches(Move)._1 ++ ofTrash)) -> 400,
      "a move out of the Trash with no folder" -> (Move.apiValue -> (ofTrash + fixture.inTrips)) -> 400,
      "a move to an empty ID" -> moveTo("") -> 400,
      "a move to no ID" -> moveTo("not-an-id") -> 400,
      "an add to an album that is no ID" -> toTarget(AddToAlbum, "") -> 400,
      "an add to a Location that is no ID" -> toTarget(SetLocation, "not-an-id") -> 400,
      "a removal from no album" -> (RemoveFromAlbum.apiValue -> inTrips) -> 400,
      "a removal from an album that is no ID" -> removeFromAlbum("not-an-id") -> 400,
      "a removal from no Location" -> (RemoveFromLocation.apiValue -> inTrips) -> 400,
      "a removal from several Locations" -> removeFromLocation(s"${fixture.lisbon.persistedId},$unknown") -> 400,
      "a removal from a Location that is no ID" -> removeFromLocation("not-an-id") -> 400,
      "a move to their folder" -> moveTo(theirFolder) -> 404,
      "a move to an unknown folder" -> moveTo(unknown) -> 404,
      "an add to their album" -> toTarget(AddToAlbum, theirAlbum) -> 404,
      "an add to an unknown album" -> toTarget(AddToAlbum, unknown) -> 404,
      "an add to their Location" -> toTarget(SetLocation, theirLocation) -> 404,
      "an add to an unknown Location" -> toTarget(SetLocation, unknown) -> 404,
      "a removal from their album" -> removeFromAlbum(theirAlbum) -> 404,
      "a removal from an unknown album" -> removeFromAlbum(unknown) -> 404,
      "a removal from their Location" -> removeFromLocation(theirLocation) -> 404,
      "a removal from an unknown Location" -> removeFromLocation(unknown) -> 404,
      "a move to a folder in the Trash" -> moveTo(gone.persistedId) -> 409,
      "a move to an External folder" -> moveTo(archive) -> 409,
      "an add to a Category" -> toTarget(SetLocation, portugal.persistedId) -> 409,
      "a removal from a Category" -> removeFromLocation(portugal.persistedId) -> 409,
      "a description" -> (Recycle.apiValue -> (ofBrowse + (fields.DESCRIBE -> "a dog on a beach"))) -> 409,
      "a move of a description with no folder" -> (Move.apiValue -> (ofBrowse + (fields.DESCRIBE -> "a dog on a beach"))) -> 409,
      "an add of a description" -> (AddToAlbum.apiValue -> (ofBrowse + (fields.DESCRIBE -> "a dog on a beach"))) -> 409,
      "a sort of a description" -> (Sort.apiValue -> (ofTriage + (fields.DESCRIBE -> "a dog on a beach"))) -> 409
    )

    withServer(App) {
      host =>
        // `SearchService.count` writes one such line per count
        def countsDuring(f: => Any): Int =
          LoggedLine.tracedDuring(f).count(_.message.matches("Counted \\d+ matching assets in .*"))

        for (((what, (op, search)), status) <- refusals) withClue(s"$what: ") {
          countsDuring {
            val why = refused(dialogOf(host, op, search), status)
            if (search.contains(fields.DESCRIBE)) why shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED
            if (search.get(Api.Field.TARGET_ID).contains(archive)) why shouldBe Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY
            why shouldNot include("Theirs")
          } shouldBe 0
        }
        for (op <- List(Recycle, Move)) withClue(s"$op: ") {
          countsDuring(dialogOf(host, op.apiValue, inTrips).statusCode shouldBe 200) shouldBe 1
        }

        val url = s"$host/htmx/batch/r/${mine.persistedId}/dialogs/confirm"
        val ofNoText = List("""{"op": 5}""", """{"op": "recycle", "view": "repository", "folderId": 5}""") :+
          """{"op": "move", "view": "repository", "targetId": null}"""
        for (body <- ofNoText ++ List("[]", "no JSON", ""))
          withClue(s"[$body]: ")(refused(postJson(url, body, testContext.cookies), 400))
        refused(requests.post(url, data = Map("op" -> "recycle"), cookies = testContext.cookies, check = false), 400)
    }
  }

  test("The add dialog offers a target picker and shows the search count after Exclusions") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, three in Triage and three in the
     * Trash, the albums "Archive" and "Portfolio" and the Locations "Faro" and "Lisbon". The dialog of each add is asked for over
     * Trips in Browse, with a sort and a layout in the request.
     *
     * Assertions:
     *
     * Each is the add's own dialog, with its title and its success event, submitting to its own route. It asks whether to add all
     * 3 assets to the album or to set their Location, its hidden fields are the request's filters, and it has no field of picked
     * assets. Its select `targetId` offers the albums or the Locations, then a new one, and has the focus. With one excluded it
     * asks about 2, says nothing of the Exclusion and carries it too.
     *
     * Edge cases:
     *
     * Over one asset it says so in the singular. With every match excluded it says there is nothing to add or set, with no field
     * and no action, and asks the page to search again once it closes. While a submit is pending, its button is disabled and a
     * second submit is dropped. The dialog of picked assets, which the add's own route serves, mentions no count. That of Set
     * location carries the view it was opened from, to which a new Location belongs.
     */
    testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val archive = testApp.service.album.add("Archive")
    val faro = testApp.service.location.addLocation("Faro", 37.0, -7.9)

    val offered = Map(
      BatchOp.AddToAlbum -> List(archive.persistedId, portfolio.persistedId, ""),
      BatchOp.SetLocation -> List(faro.persistedId, lisbon.persistedId, Api.Field.Location.NONE, "")
    )
    val event =
      Map(BatchOp.AddToAlbum -> "ASSETS_ADDED_TO_ALBUM_EVENT", BatchOp.SetLocation -> "ASSETS_SET_TO_LOCATION_EVENT")
    val title =
      Map(BatchOp.AddToAlbum -> Const.UI.ADD_TO_ALBUM_DIALOG_TITLE, BatchOp.SetLocation -> Const.UI.SET_LOCATION_DIALOG_TITLE)
    val asks = Map[BatchOp, String => String](
      BatchOp.AddToAlbum -> (assets => s"Add $assets to the album?"),
      BatchOp.SetLocation -> (assets => s"Set the Location of $assets?"))
    val none = Map(BatchOp.AddToAlbum -> "There is nothing to add.", BatchOp.SetLocation -> "There is nothing to set.")
    val ownDialog =
      Map(BatchOp.AddToAlbum -> "album/r/%s/dialogs/add-to-album", BatchOp.SetLocation -> "location/r/%s/dialogs/set-location")

    withServer(App) {
      host =>
        for (op <- adds) withClue(s"$op: ") {
          val search = ofBrowse + inTrips
          def dialog(exceptIds: List[Asset]): String = {
            val excluding = Option.when(exceptIds.nonEmpty)(Api.Field.EXCEPT_IDS -> exceptIds.map(_.persistedId).mkString(","))
            val laidOut = Map(fields.SORT -> "filename0", fields.LAYOUT -> Const.Search.Layout.GRID)
            val response = dialogOf(host, op.apiValue, search ++ laidOut ++ excluding)
            response.statusCode shouldBe 200
            response.text()
          }

          val whole = dialog(Nil)
          whole should include("""data-app-fragment="modal"""")
          whole should include(s"""data-app-modal-title="${title(op)}"""")
          whole should include(s"""data-app-success-event="${event(op)}"""")
          whole should include(s"""hx-put="${op.submitUrl(repoId)}"""")
          whole should include("""hx-sync="drop"""")
          whole should include("""hx-disable="findAll button"""")
          plain(whole) should startWith(asks(op)("all 3 assets"))
          hiddenFieldsOf(whole) shouldBe search.toList
          whole should include("""<select id="field-targetId" name="targetId"""")
          whole should include("""data-app-dialog-autofocus-selector="#field-targetId"""")
          whole shouldNot include(Api.Field.ASSET_IDS)
          offeredIn(selectIn(whole, Api.Field.TARGET_ID)) shouldBe offered(op)

          val without = dialog(browsed.take(1))
          plain(without) should startWith(asks(op)("all 2 assets"))
          plain(without) shouldNot include("excluded")
          hiddenFieldsOf(without).toMap shouldBe search + (Api.Field.EXCEPT_IDS -> browsed.head.persistedId)

          plain(dialog(browsed.take(2))) should startWith(asks(op)("1 asset"))

          val nothing = dialog(browsed)
          nothing should include(s"""data-app-modal-title="${title(op)}"""")
          plain(nothing) shouldBe none(op)
          List("<button", "<select", "<input").foreach(control => nothing shouldNot include(control))
          searchesAgain(nothing) shouldBe true
          searchesAgain(whole) shouldBe false

          def ofPicked(view: Map[String, String]): String =
            requests
              .get(s"$host/htmx/${ownDialog(op).format(repoId)}", params = view, cookies = testContext.cookies, check = false)
              .text()
          val picked = ofPicked(Map.empty)
          picked should include(s"""hx-put="${op.submitUrl(repoId)}"""")
          val unpicked = Map(Api.Field.ASSET_IDS -> "")
          if (op == BatchOp.SetLocation) {
            hiddenFieldsOf(picked).toMap shouldBe unpicked ++ ofBrowse
            hiddenFieldsOf(ofPicked(ofTriage)).toMap shouldBe unpicked ++ ofTriage + (fields.TRIAGED -> "true")
          } else hiddenFieldsOf(picked).toMap shouldBe unpicked
          plain(picked) shouldNot include("?")
          picked should include("""<select id="field-targetId" name="targetId"""")
          offeredIn(selectIn(picked, Api.Field.TARGET_ID)) shouldBe offered(op)
        }
    }
  }

  test("The add dialog preselects the target named in the request") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, the albums "Archive" and "Portfolio",
     * the Category "Portugal", the Locations "Faro" and "Lisbon", and in the Category the Triaged Location "Sintra". The dialog
     * of each add is asked for with a target, as a drop on its row asks, and with none.
     *
     * Assertions:
     *
     * The select shows the album or the Location the request names, and the target goes with no hidden field.
     *
     * Edge cases:
     *
     * With no target a select shows the first album or Location, not a new one. The Triaged Location is offered where triaged
     * assets are in scope, in Triage and in Browse with the triaged items shown, and not otherwise, but a request that names it
     * always has it offered, in list order, and chosen: otherwise the select would show another Location.
     */
    testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val archive = testApp.service.album.add("Archive").persistedId
    val locations = testApp.service.location
    val portugal = locations.addCategory("Portugal")
    val faro = locations.addLocation("Faro", 37.0, -7.9).persistedId
    val sintra = locations.addLocation("Sintra", 38.8, -9.4, Some(portugal.persistedId), fromTriage = true).persistedId

    withServer(App) {
      host =>
        def dialog(op: BatchOp, search: Map[String, String], targetId: Option[String]): String = {
          val response = dialogOf(host, op.apiValue, search ++ targetId.map(Api.Field.TARGET_ID -> _))
          response.statusCode shouldBe 200
          hiddenFieldsOf(response.text()).toMap shouldBe search
          response.text()
        }
        def toAlbum(targetId: Option[String]) = chosenIn(dialog(BatchOp.AddToAlbum, ofBrowse + inTrips, targetId))
        toAlbum(None) shouldBe Some(archive)
        toAlbum(Some(portfolio.persistedId)) shouldBe Some(portfolio.persistedId)

        val inBrowse = List(faro, lisbon.persistedId, Api.Field.Location.NONE, "")
        val everywhere = List(faro, lisbon.persistedId, sintra, Api.Field.Location.NONE, "")
        val showing = ofBrowse + (fields.TRIAGED -> "true")
        for ((search, offered) <- List(ofBrowse -> inBrowse, showing -> everywhere, ofTriage -> everywhere))
          withClue(s"$search: ") {
            def toLocation(targetId: Option[String]) =
              selectIn(dialog(BatchOp.SetLocation, search + inTrips, targetId), Api.Field.TARGET_ID)
            offeredIn(toLocation(None)) shouldBe offered
            chosenIn(toLocation(None)) shouldBe Some(faro)
            chosenIn(toLocation(Some(lisbon.persistedId))) shouldBe Some(lisbon.persistedId)
            offeredIn(toLocation(Some(lisbon.persistedId))) shouldBe offered

            val toSintra = toLocation(Some(sintra))
            offeredIn(toSintra) shouldBe everywhere
            chosenIn(toSintra) shouldBe Some(sintra)
            toSintra should include("Portugal › Sintra")
          }
    }
  }

  test("The add dialogs open on the fields of a new album or Location when there are none") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one asset in Browse, and no album and no Location.
     *
     * Assertions:
     *
     * The album's dialog offers a new album alone, shows its name field and gives it the focus. The fields it would send, with a
     * name, create the album with the asset.
     *
     * Edge cases:
     *
     * The Location's dialog does the same with the fields of a new Location.
     */
    testContext.persistRepository()
    login()
    val alone = asset()

    withServer(App) {
      host =>
        val dialog = dialogOf(host, BatchOp.AddToAlbum.apiValue, ofBrowse).text()
        offeredIn(dialog) shouldBe List("")
        dialog should include("""data-app-dialog-autofocus-selector="#field-newAlbumName"""")
        dialog shouldNot include("""id="newAlbum" hidden""")

        val sent = hiddenFieldsOf(dialog).toMap + (Api.Field.TARGET_ID -> "") + (Api.Field.Album.NAME -> "Holiday")
        submit(host, BatchOp.AddToAlbum, sent).statusCode shouldBe 200
        val List(holiday) = testApp.service.album.getAll: @unchecked
        holiday.name shouldBe "Holiday"
        testApp.service.album.getAssetIds(holiday.persistedId) shouldBe Set(alone.persistedId)

        val toLocation = dialogOf(host, BatchOp.SetLocation.apiValue, ofBrowse).text()
        offeredIn(selectIn(toLocation, Api.Field.TARGET_ID)) shouldBe List("")
        toLocation should include("""data-app-dialog-autofocus-selector="#field-name"""")
        toLocation should include("""<button type="submit" class="action-button primary">""")
    }
  }

  test("The dialog and submission route return the same error when the account lacks the required Permissions") {

    /**
     * Setup:
     *
     * A Library with the folder "Trips" holding three assets in Browse, three in Triage and three in the Trash. For each Batch op
     * on a whole search, a User logged in to it who holds every Permission but the op's, and, for each of the op's Permissions,
     * one who holds it alone.
     *
     * Assertions:
     *
     * The User without the op's Permissions gets a plain-text 403 from the dialog, in the same words as from the op's submit
     * route, which name each Permission that would do. The refusal is one WARN line that names the dialog's path, as a
     * decorator's does, and the op, which the path does not show. A User holding any one of the Permissions alone is shown the
     * dialog.
     *
     * Edge cases:
     *
     * A move that names no folder, whose dialog is the folder picker, is refused like one that does. A Guest gets a non-member's
     * 403, whatever the op.
     */
    testContext.persistRepository()
    val fixture = new Trips
    val requested = served.map {
      case op: BatchOp.Confirmed => op -> fixture.searches(op)._1
      case other => other -> ofBrowse
    } :+ (BatchOp.Move -> (ofBrowse + fixture.inTrips))

    withServer(App) {
      host =>
        for ((op, search) <- requested) withClue(s"$op, $search: ") {
          val without = session(host, Permissions(Permissions.all.mask & ~Permissions.of(op.anyOf*).mask))
          var why = ""
          val warnings =
            LoggedLine.during { why = refused(dialogOf(host, op.apiValue, search, without), 403) }.filter(_.level == Level.WARN)
          for (permission <- op.anyOf) why should include(permission.label)
          why shouldBe refused(submit(host, op, search, without), 403)
          warnings should have size 1
          warnings.head.message should include(s"refused /htmx/batch/r/$repoId/dialogs/confirm (${op.apiValue}): ")

          for (permission <- op.anyOf) withClue(s"holding $permission: ") {
            dialogOf(host, op.apiValue, search, session(host, Permissions.of(permission))).statusCode shouldBe 200
          }
        }

        val guest = session(host, Permissions.none, AccountType.Guest)
        refused(dialogOf(host, BatchOp.Recycle.apiValue, ofBrowse, guest), 403) should include(Const.Msg.Err.FORBIDDEN_GUEST)
    }
  }

  test("Submitting a move uses the latest search results, skips Exclusions and reports the count and destination") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, three in Triage and three in the
     * Trash, and the empty folder "Summer". After the dialog was rendered a fourth asset arrives in Trips, and Summer is renamed
     * to letters outside Latin-1.
     *
     * Assertions:
     *
     * The submit of the dialog's fields, one asset excluded, answers 200 with an empty body and a success detail that says it
     * took 3, left none in the Trash, and gives the folder's name at the time of the move: the two others and the one that
     * arrived are in it, and the excluded one is still in Trips.
     *
     * Edge cases:
     *
     * The triaged and the recycled assets of Trips, which the search does not match, stay where they are. A second submit finds
     * nothing left, says 0 and still names the folder. A move to the root folder names none, since no page shows its stored name.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*

    withServer(App) {
      host =>
        val search = searches(BatchOp.Move)._1 + (Api.Field.EXCEPT_IDS -> browsed.head.persistedId)
        val dialog = dialogOf(host, BatchOp.Move.apiValue, search).text()
        plain(dialog) should startWith("Move 2 assets")
        val arrived = asset(Some(trips))
        val newName = "Été 東京"
        testApp.service.folder.rename(summer.persistedId, newName)

        movedOf(submit(host, BatchOp.Move, hiddenFieldsOf(dialog).toMap)) shouldBe (3, 0, Some(newName))
        (arrived :: browsed.tail).map(stored(_).folderId).toSet shouldBe Set(summer.persistedId)
        stored(browsed.head).folderId shouldBe trips.persistedId
        movedOf(submit(host, BatchOp.Move, search)) shouldBe (0, 0, Some(newName))

        (triaged ++ inTrash).map(stored(_).folderId).toSet shouldBe Set(trips.persistedId)
        inTrash.map(stored(_).isRecycled).toSet shouldBe Set(true)

        val toRoot = ofBrowse + (fields.FOLDER_ID -> summer.persistedId) + (Api.Field.TARGET_ID -> library.rootFolderId)
        movedOf(submit(host, BatchOp.Move, toRoot)) shouldBe (3, 0, None)
        stored(arrived).folderId shouldBe library.rootFolderId
    }
  }

  test("Submitting a move of picked assets moves only those outside Trash and reports the count and destination") {

    /**
     * Setup:
     *
     * A repository with the folder "Trips" holding three assets in Browse, three in Triage and three in the Trash, and the empty
     * folder "Summer", and a second repository with an asset. An account that holds Organize alone in the first opens the Move to
     * folder dialog with the triaged items shown, and submits its fields with the IDs it picked and a folder.
     *
     * Assertions:
     *
     * Two assets of Browse and one of Triage submitted with Summer answer 200 with an empty body and a success detail that says
     * the move took 3, left no duplicates and went to Summer. The three are in Summer, the triaged one still in Triage, and every
     * other asset of Trips is where it was.
     *
     * Edge cases:
     *
     * An asset recycled since it was picked stays in the Trash, in its folder, and is not counted: the account, which may not
     * restore it, is not refused. The second repository's asset and 5,000 unknown IDs, a list over a form's 64 KB limit, are
     * skipped, and the second repository is unchanged. A move to the root folder names none, and one that finds nothing to move
     * says 0 and still names its folder.
     */
    val mine = testContext.persistRepository()
    val fixture = new Trips
    import fixture.*
    val theirs = testContext.persistRepository()
    testApp.service.repository.switchContextToRepository(theirs)
    val theirAsset = testContext.insertAsset(testContext.makeAsset(repository = Some(theirs))).persistedId
    testApp.service.repository.switchContextToRepository(mine)

    withServer(App) {
      host =>
        val cookies = session(host, Permissions.of(Permission.Organize))
        val theirsBefore = testContext.rowsOf(theirs)
        val page = requests
          .get(
            s"$host/htmx/folder/r/$repoId/dialogs/move-to-folder",
            params = Map(fields.TRIAGED -> "true"),
            cookies = cookies,
            check = false)
          .text()
        radiosIn(page) should contain(summer.persistedId)
        def move(folderId: String, assetIds: String*): (Int, Int, Option[String]) = {
          val form = hiddenFieldsOf(page).toMap ++ picking(assetIds*) + (Api.Field.TARGET_ID -> folderId)
          form.keySet shouldBe Set(Api.Field.ASSET_IDS, Api.Field.TARGET_ID, fields.VIEW, fields.TRIAGED)
          movedOf(submit(host, BatchOp.Move, form, cookies))
        }
        def whereIs(assets: List[Asset]): List[(String, Boolean, Boolean)] =
          assets.map(stored).map(asset => (asset.folderId, asset.isTriaged, asset.isRecycled))

        val List(first, second, recycledSince) = browsed.map(_.persistedId): @unchecked
        val notPicked = triaged.tail ++ inTrash
        val notPickedBefore = whereIs(notPicked)
        move(summer.persistedId, first, second, triaged.head.persistedId) shouldBe (3, 0, Some("Summer"))
        whereIs(browsed :+ triaged.head) shouldBe List(
          (summer.persistedId, false, false),
          (summer.persistedId, false, false),
          (trips.persistedId, false, false),
          (summer.persistedId, true, false))

        testApp.service.library.recycleAssets(Set(recycledSince))
        val many = List(first, recycledSince, theirAsset) ++ List.fill(5000)(UUID.randomUUID.toString)
        many.mkString(",").length.toLong should be > SMALL_BODY_BYTES
        move(mine.rootFolderId, many*) shouldBe (1, 0, None)
        whereIs(browsed) shouldBe List(
          (mine.rootFolderId, false, false),
          (summer.persistedId, false, false),
          (trips.persistedId, false, true))

        move(summer.persistedId, recycledSince) shouldBe (0, 0, Some("Summer"))
        whereIs(browsed.takeRight(1)) shouldBe List((trips.persistedId, false, true))
        whereIs(notPicked) shouldBe notPickedBefore
        testContext.rowsOf(theirs) shouldBe theirsBefore
    }
  }

  test("Either move form can create a folder under the requested parent and move assets into it") {

    /**
     * Setup:
     *
     * A repository with the folder "Trips" holding three assets in Browse, three in Triage and three in the Trash, and the empty
     * folder "Summer". An account that holds Organize alone opens the Move to folder dialog of picked assets and the one over
     * Trips, each in Browse and in Triage, and submits its fields with a name and the folder it is to be made in.
     *
     * Assertions:
     *
     * Each answers 200 with an empty body and a success detail that says how many assets it took, what the new folder is called,
     * its ID, and that it was not adopted. The folder is in the requested parent (Trips, Summer or the root folder) and holds
     * only those assets. Made in Browse it is not a Triaged folder; made in Triage it is, and its assets stay in Triage.
     *
     * Edge cases:
     *
     * Spaces around a typed name are trimmed. A picked asset recycled since stays in the Trash and is not counted, and the
     * excluded search match stays where it is. Letters outside Latin-1 reach the page intact.
     */
    val library = testContext.persistRepository()
    val fixture = new Trips
    import fixture.*

    withServer(App) {
      host =>
        val cookies = session(host, Permissions.of(Permission.Organize))
        val (root, inTriage) = (library.rootFolderId, Map(fields.VIEW -> Const.Search.View.TRIAGE))
        def overSearch(search: Map[String, String]): Map[String, String] =
          hiddenFieldsOf(dialogOf(host, BatchOp.Move.apiValue, search + inTrips, cookies).text()).toMap
        def made(form: Map[String, String], name: String, parentId: String): (Int, String, Folder) = {
          val (taken, called, id, adopted) = movedToNew(submit(host, BatchOp.Move, form ++ toNew(name, parentId), cookies))
          adopted shouldBe Nil
          (taken, called, testApp.service.folder.getById(id))
        }
        def holds(folder: Folder): Set[String] =
          (browsed ++ triaged ++ inTrash).map(stored).filter(_.folderId == folder.persistedId).map(_.persistedId).toSet

        val browseForm = pickedForm(host, Map.empty, browsed.take(1) ++ inTrash.take(1), cookies)
        val (inBrowse, calledInBrowse, lisbon) = made(browseForm, "  Lisbon ", trips.persistedId)
        (inBrowse, calledInBrowse, lisbon.name) shouldBe (1, "Lisbon", "Lisbon")
        (lisbon.parentId, lisbon.isTriaged) shouldBe (trips.persistedId, false)
        holds(lisbon) shouldBe Set(browsed.head.persistedId)
        stored(inTrash.head).isRecycled shouldBe true

        val triageForm = pickedForm(host, inTriage, triaged.take(1), cookies)
        val (inDrafts, calledDrafts, drafts) = made(triageForm, "Été 東京", root)
        (inDrafts, calledDrafts, drafts.name) shouldBe (1, "Été 東京", "Été 東京")
        (drafts.parentId, drafts.isTriaged) shouldBe (root, true)
        holds(drafts) shouldBe Set(triaged.head.persistedId)

        val excluding = overSearch(ofBrowse + (Api.Field.EXCEPT_IDS -> browsed(1).persistedId))
        val (inPorto, calledPorto, porto) = made(excluding, "Porto", summer.persistedId)
        (inPorto, calledPorto) shouldBe (2, "Porto")
        (porto.parentId, porto.isTriaged) shouldBe (summer.persistedId, false)
        holds(porto) shouldBe Set(browsed.head, browsed(2)).map(_.persistedId)
        stored(browsed(1)).folderId shouldBe trips.persistedId

        val (inScans, calledScans, scans) = made(overSearch(ofTriage), "Scans", trips.persistedId)
        (inScans, calledScans) shouldBe (2, "Scans")
        (scans.parentId, scans.isTriaged) shouldBe (trips.persistedId, true)
        holds(scans) shouldBe triaged.tail.map(_.persistedId).toSet
        triaged.map(stored(_).isTriaged).toSet shouldBe Set(true)
    }
  }

  test("Moving assets in Browse to a new folder named after a Triaged folder adopts that folder and reports the adoption") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, and the Triaged folders "Drafts" and
     * "Scans". One asset is picked in Browse and moved to a new folder "DRAFTS", and then the matches of a search of Trips in
     * Browse to a new folder "scans", both in the root folder.
     *
     * Assertions:
     *
     * Each answers as any move to a new folder does, with the ID and the stored name of the Triaged folder and that it was
     * adopted. The assets are in it, it is no longer a Triaged folder, and no folder was added.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val folders = testApp.service.folder
    val List(drafts, scans) = List("Drafts", "Scans").map(folders.add(_, fromTriage = true))
    val before = folders.getAll.size

    withServer(App) {
      host =>
        val picked = pickedForm(host, Map.empty, browsed.take(1))
        for (
          (form, name, folder, count) <- List(
            (picked, "DRAFTS", drafts, 1),
            (ofBrowse + inTrips, "scans", scans, 2)
          )
        ) withClue(s"$name: ") {
          val answer = submit(host, BatchOp.Move, form ++ toNew(name, library.rootFolderId))
          movedToNew(answer) shouldBe (count, folder.name, folder.persistedId, List(folder.name))
          folders.getById(folder.persistedId).isTriaged shouldBe false
        }
        browsed.map(stored(_).folderId) shouldBe List(drafts, scans, scans).map(_.persistedId)
        folders.getAll.size shouldBe before
    }
  }

  test("An invalid new folder name re-renders the move dialog with the submitted values and changes nothing") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and three in Triage, the folder
     * "Lisbon" in it, the empty folder "Summer" and the Triaged folder "Drafts". A move to a new folder is submitted from the
     * dialog of picked assets and from the one over a search of Trips with an Exclusion, each in Browse, with the triaged items
     * hidden and shown, and in Triage.
     *
     * Assertions:
     *
     * A name that a folder there already has, in any letter case, and one that is empty, blank, too long or holds a control
     * character each replace the submitted form with the dialog's form, with the reason at the name, the submitted name, trimmed,
     * and the requested parent chosen. Its hidden fields are those submitted: the IDs picked, the view and `triaged`, or the
     * search's filters and its Exclusions. It lists the same folders as the dialog, including the Triaged one except in Browse
     * with the triaged items hidden. No row changes.
     *
     * Edge cases:
     *
     * In Triage a Triaged folder's name is refused with its own message, where Browse would adopt that folder. A name that passes
     * the form's length check but is too long once stored is refused too. A non-text name is refused as a missing one: the assets
     * are never moved to the parent folder.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val folders = testApp.service.folder
    val lisbon = folders.add("Lisbon", trips.id)
    val drafts = folders.add("Drafts", fromTriage = true)

    val root = library.rootFolderId
    val max = Api.Constraints.MAX_FOLDER_NAME_LENGTH
    val taken = Const.Msg.Err.FOLDER_NAME_EXISTS
    val tooLong = Const.Msg.Err.VALUE_TOO_LONG.format(max)
    val tooShort = Const.Msg.Err.VALUE_TOO_SHORT.format(Api.Constraints.MIN_FOLDER_NAME_LENGTH)
    val refusals = List(
      (" SUMMER ", root, taken),
      ("lisbon", trips.persistedId, taken),
      ("", root, tooShort),
      ("   ", trips.persistedId, tooShort),
      ("x" * (max + 1), root, tooLong),
      // U+FB2C is a composition exclusion: three code points in NFC
      ("שּׁ" * max, lisbon.persistedId, tooLong),
      ("a\u0007b", root, Const.Msg.Err.CONTROL_CHARACTERS)
    )
    val inTriage = ("drafts", root, Const.Msg.Err.FOLDER_NAME_TRIAGED)

    withServer(App) {
      host =>
        val withTriaged = fields.TRIAGED -> "true"
        val excluding = Map(inTrips, Api.Field.EXCEPT_IDS -> browsed.head.persistedId)
        val listed = Set(root, summer.persistedId, trips.persistedId, lisbon.persistedId)
        val forms = List(
          (pickedForm(host, Map.empty, browsed), refusals, listed),
          (pickedForm(host, Map(withTriaged), browsed), refusals, listed + drafts.persistedId),
          (pickedForm(host, ofTriage, triaged), inTriage :: refusals, listed + drafts.persistedId),
          (ofBrowse ++ excluding, refusals, listed),
          (ofBrowse ++ excluding + withTriaged, refusals, listed + drafts.persistedId),
          (ofTriage ++ excluding, inTriage :: refusals, listed + drafts.persistedId)
        )
        val before = testContext.rowsOf(library)

        for ((form, refused, offered) <- forms; (name, parentId, why) <- refused) withClue(s"[$name] of $form: ") {
          val page = answeredAgain(submit(host, BatchOp.Move, form ++ toNew(name, parentId)))
          errorsIn(page) shouldBe List(why)
          valuesOf(textFieldIn(page), "value") shouldBe List(name.trim)
          checkedIn(page) shouldBe List(parentId)
          hiddenFieldsOf(page).toMap shouldBe form
          radiosIn(page).toSet shouldBe offered
          testContext.rowsOf(library) shouldBe before
        }

        for ((form, _, _) <- forms; name <- List(ujson.Null, ujson.Num(5), ujson.Arr("New"))) withClue(s"$name of $form: ") {
          val body = ujson.Obj.from((form + (Api.Field.TARGET_ID -> summer.persistedId)).view.mapValues(ujson.Str(_)))
          body(Api.Field.Folder.NAME) = name
          val page = answeredAgain(postJson(host + BatchOp.Move.submitUrl(repoId), ujson.write(body), testContext.cookies))
          errorsIn(page) shouldBe List(Const.Msg.Err.VALUE_REQUIRED)
          testContext.rowsOf(library) shouldBe before
        }
    }
  }

  test("An invalid parent folder re-renders the move dialog with an error and changes nothing") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, the External folder "Archive" and, in
     * the Trash, the folder "Gone", and a second repository of the user's with a folder. A move to a new folder is submitted for
     * picked assets and over a search of Trips, to be made in Gone, in Archive, in an unknown folder and in the second
     * repository's.
     *
     * Assertions:
     *
     * Each replaces the submitted form with the dialog's form, with the same error as the explorer's add. The tree does not list
     * that folder, so none is chosen and Move is disabled. No row of either repository changes.
     *
     * Edge cases:
     *
     * Another repository's folder is reported as unknown, without its name. A new top-level folder with Archive's name answers
     * the form saying that an External folder has the name, since the tree does not show it.
     */
    val mine = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val gone = testApp.service.folder.add("Gone")
    testApp.service.library.deleteFolderById(gone.persistedId)
    val archive = addExternalFolder("Archive")
    val theirs = testContext.persistRepository()
    testApp.service.repository.switchContextToRepository(theirs)
    val theirFolder = testApp.service.folder.add("Theirs")
    testApp.service.repository.switchContextToRepository(mine)

    withServer(App) {
      host =>
        val forms = List(pickedForm(host, Map.empty, browsed), ofBrowse + inTrips)
        val before = (testContext.rowsOf(mine), testContext.rowsOf(theirs))
        for (
          form <- forms;
          (parentId, why) <- List(
            gone.persistedId -> Const.Msg.Err.PARENT_FOLDER_IN_TRASH,
            archive.folderId -> Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY,
            UUID.randomUUID.toString -> Const.Msg.Err.PARENT_FOLDER_NOT_FOUND,
            theirFolder.persistedId -> Const.Msg.Err.PARENT_FOLDER_NOT_FOUND
          )
        ) withClue(s"in $parentId, of $form: ") {
          val page = answeredAgain(submit(host, BatchOp.Move, form ++ toNew("New", parentId)))
          errorsIn(page) shouldBe List(why)
          checkedIn(page) shouldBe Nil
          page should include("""<button type="submit" class="action-button primary" disabled>""")
          hiddenFieldsOf(page).toMap shouldBe form
          page shouldNot include("Theirs")
          (testContext.rowsOf(mine), testContext.rowsOf(theirs)) shouldBe before
        }
        for (form <- forms) withClue(s"as Archive, of $form: ") {
          val page = answeredAgain(submit(host, BatchOp.Move, form ++ toNew("archive", mine.rootFolderId)))
          errorsIn(page) shouldBe List(Const.Msg.Err.FOLDER_NAME_EXTERNAL)
          (testContext.rowsOf(mine), testContext.rowsOf(theirs)) shouldBe before
        }
    }
  }

  test("A re-rendered move dialog updates the search count, and the next submission uses the updated results") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, and the empty folder "Summer". The
     * dialog is opened over Trips with one asset excluded, and a fourth asset arrives in Trips before a new folder "Summer" is
     * asked for, which is refused.
     *
     * Assertions:
     *
     * The dialog asked about all 2 assets; re-rendered, it asks about all 3 and keeps the Exclusion. Submitting its fields with
     * another name puts the 3 in the new folder.
     *
     * Edge cases:
     *
     * Once everything the search matches is excluded, the re-rendered dialog has nothing to move: no field and no action, and the
     * page searches again as it closes.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*

    withServer(App) {
      host =>
        val excluding = ofBrowse + inTrips + (Api.Field.EXCEPT_IDS -> browsed.head.persistedId)
        val dialog = dialogOf(host, BatchOp.Move.apiValue, excluding).text()
        plain(dialog) should startWith("Move all 2 assets?")
        asset(Some(trips))

        val taken = toNew("Summer", library.rootFolderId)
        val again = answeredAgain(submit(host, BatchOp.Move, hiddenFieldsOf(dialog).toMap ++ taken))
        plain(again) should startWith("Move all 3 assets?")
        val answer = submit(host, BatchOp.Move, hiddenFieldsOf(again).toMap ++ toNew("Winter", library.rootFolderId))
        val (count, name, _, _) = movedToNew(answer)
        (count, name) shouldBe (3, "Winter")

        val nothing = answeredAgain(submit(host, BatchOp.Move, excluding ++ taken))
        plain(nothing) shouldBe Const.UI.NOTHING_TO_MOVE
        List("<button", "<input", "<template").foreach(control => nothing shouldNot include(control))
        searchesAgain(nothing) shouldBe true
    }
  }

  test("A move still creates its new folder when there are no assets to move") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and three in the Trash. A new folder
     * is asked for over a search of Trips whose every match is excluded, and for a picked asset that is in the Trash.
     *
     * Assertions:
     *
     * Each answers as any move to a new folder does, with no asset taken. Both folders are there, empty, and the asset picked is
     * still in the Trash.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*

    withServer(App) {
      host =>
        val none = ofBrowse + inTrips + (Api.Field.EXCEPT_IDS -> browsed.map(_.persistedId).mkString(","))
        val recycledSince = pickedForm(host, Map.empty, inTrash.take(1))
        for ((form, name) <- List(none -> "Empty", recycledSince -> "Also empty")) withClue(s"$name: ") {
          val (count, called, id, adopted) =
            movedToNew(submit(host, BatchOp.Move, form ++ toNew(name, library.rootFolderId)))
          (count, called, adopted) shouldBe (0, name, Nil)
          testApp.service.folder.getById(id).name shouldBe name
        }
        testApp.service.folder.getTree(showTriaged = true).children.map(folder => folder.name -> folder.numOfAssets) shouldBe
          List("Also empty" -> 0, "Empty" -> 0, "Summer" -> 0, "Trips" -> 6)
        stored(inTrash.head).isRecycled shouldBe true
    }
  }

  test("A move to a new folder accepts only a name and a parent folder and rejects other inputs with a plain-text error") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and three in the Trash, and the empty
     * folder "Summer". Moves that name a new folder are submitted of picked assets and over a search.
     *
     * Assertions:
     *
     * Each is refused in plain text, with no dialog, and changes no row. A 400: a parent folder that is missing, empty or not an
     * ID, no asset picked, and a search of the Trash. A 409: a description. A 403: an account that holds every Permission but
     * Organize.
     *
     * Edge cases:
     *
     * The search of the Trash is refused in the same words as its dialog request, and before the rest of the form is read, so
     * also with no name or an unknown parent folder. A description is refused before an empty name is.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*

    withServer(App) {
      host =>
        val picked = pickedForm(host, Map.empty, browsed)
        val search = ofBrowse + inTrips
        val described = ofBrowse + (fields.DESCRIBE -> "a dog on a beach")
        val name = Api.Field.Folder.NAME -> "New"
        val before = testContext.rowsOf(library)
        def why(form: Map[String, String], status: Int, cookies: Map[String, HttpCookie] = testContext.cookies): String = {
          val text = refused(submit(host, BatchOp.Move, form, cookies), status)
          testContext.rowsOf(library) shouldBe before
          text
        }

        for (form <- List(picked, search)) withClue(s"$form: ") {
          why(form + name, 400) should include(Api.Field.TARGET_ID)
          for (malformed <- List("", "not-an-id")) why(form ++ toNew("New", malformed), 400) should not be empty
          val without = session(host, Permissions(Permissions.all.mask & ~Permissions.of(Permission.Organize).mask))
          why(form ++ toNew("New", summer.persistedId), 403, without) should include(Permission.Organize.label)
        }
        why(picked ++ picking() ++ toNew("New", summer.persistedId), 400) shouldBe Const.Msg.Err.VALUE_REQUIRED
        for (typed <- List("New", ""))
          why(described ++ toNew(typed, summer.persistedId), 409) shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED

        val notOffered = refused(dialogOf(host, BatchOp.Move.apiValue, ofTrash + inTrips), 400)
        for (
          form <- List(
            toNew("New", summer.persistedId),
            toNew("", summer.persistedId),
            toNew("New", UUID.randomUUID.toString),
            Map(name))
        ) withClue(s"$form: ")(why(ofTrash + inTrips ++ form, 400) shouldBe notOffered)
    }
  }

  test("Recycle, restore and purge apply to search matches after Exclusions and report how many assets they affect") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and three in the Trash, one of which
     * was imported again since. Each op's submit is of Trips in its view, with an Exclusion.
     *
     * Assertions:
     *
     * Each answers 200 with an empty body and a success detail with the number it took and the number it left in the Trash as
     * duplicates, under the same two names for every op. The recycle moves the two others of Browse to the Trash; the excluded
     * one stays. The restore takes back one of those in the Trash, leaving the excluded one and the one imported again, which it
     * counts as 1 duplicate. The purge, submitted with its dialog's fields, then takes the duplicate and leaves the excluded one.
     *
     * Edge cases:
     *
     * Only the move and the restore leave duplicates: the other ops say none.
     */
    testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*

    withServer(App) {
      host =>
        def excluding(op: BatchOp.Confirmed, assets: Asset*): Map[String, String] =
          searches(op)._1 + (Api.Field.EXCEPT_IDS -> assets.map(_.persistedId).mkString(","))
        testContext.insertAsset(testContext.makeAsset().copy(checksum = inTrash.head.checksum))

        countsOf(submit(host, BatchOp.Restore, excluding(BatchOp.Restore, inTrash(1)))) shouldBe (1, 1)
        inTrash.map(stored(_).isRecycled) shouldBe List(true, true, false)

        val purge = dialogOf(host, BatchOp.Purge.apiValue, excluding(BatchOp.Purge, inTrash(1))).text()
        countsOf(submit(host, BatchOp.Purge, hiddenFieldsOf(purge).toMap)) shouldBe (1, 0)
        plain(dialogOf(host, BatchOp.Purge.apiValue, searches(BatchOp.Purge)._1).text()) should startWith(
          "Delete 1 asset permanently?")
        stored(inTrash(1)).isRecycled shouldBe true

        countsOf(submit(host, BatchOp.Recycle, excluding(BatchOp.Recycle, browsed.head, inTrash(2))), "undo") shouldBe (2, 0)
        browsed.map(stored(_).isRecycled) shouldBe List(false, true, true)
        triaged.map(stored(_).isRecycled) shouldBe List(false, false, false)
    }
  }

  test("The purge dialog asks about picked assets currently in Trash and passes only their IDs for submission") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and three in the Trash, and a second
     * repository of the user's with one in its Trash. A purge's dialog is asked for with `assetIds` and no search.
     *
     * Assertions:
     *
     * Over two of the three in the Trash it is the dialog of a purge: it asks whether to delete 2 assets permanently, posts to
     * the purge's submit route, has the two IDs for its one hidden field, and names the op alone in its success detail. With a
     * live asset, an unknown ID and the second repository's asset picked too, it still asks about 2 and passes on the same two
     * IDs, without mentioning the 3 picked that are not in the Trash.
     *
     * Edge cases:
     *
     * One asset is worded in the singular. An upper-case ID names the same asset and is passed on in lower case. If none of the
     * picked assets is in the Trash it says so, for one or for several, with no field and no action, and has the page search
     * again once it closes. The answer is identical for the second repository's asset, an unknown ID and a live asset of this
     * one. Rendering it changes no row.
     */
    val mine = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val theirs = testContext.persistRepository()
    testContext.grant(testContext.user, theirs)
    testApp.service.repository.switchContextToRepository(theirs)
    val theirAsset = testContext.insertAsset(testContext.makeAsset(repository = Some(theirs))).persistedId
    testApp.service.library.recycleAssets(Set(theirAsset))
    testApp.service.repository.switchContextToRepository(mine)

    withServer(App) {
      host =>
        val before = (testContext.rowsOf(mine), testContext.rowsOf(theirs))
        def dialog(assetIds: String*): String = {
          val response = dialogOf(host, BatchOp.Purge.apiValue, picking(assetIds*))
          response.statusCode shouldBe 200
          response.text()
        }
        def handedOn(page: String): Set[String] = {
          val List((name, value)) = hiddenFieldsOf(page): @unchecked
          name shouldBe Api.Field.ASSET_IDS
          value.split(",").toSet
        }

        val two = inTrash.take(2).map(_.persistedId)
        val page = dialog(two*)
        page should include("""data-app-fragment="modal"""")
        page should include(s"""hx-post="${BatchOp.Purge.submitUrl(repoId)}"""")
        page should include("""hx-sync="drop"""")
        page should include("""hx-disable="findAll button"""")
        plain(page) should startWith("Delete 2 assets permanently?")
        handedOn(page) shouldBe two.toSet
        successDetailOf(page) shouldBe Some(ujson.Obj("op" -> "purge"))

        val one = plain(dialog(two.head))
        one should startWith("Delete 1 asset permanently?")
        val upper = dialog(two.map(_.toUpperCase)*)
        plain(upper) shouldBe plain(page)
        handedOn(upper) shouldBe two.toSet

        val unknown = UUID.randomUUID.toString
        val notInTheTrash = List(browsed.head.persistedId, unknown, theirAsset)
        val amongOthers = dialog(two ++ notInTheTrash*)
        plain(amongOthers) shouldBe plain(page)
        handedOn(amongOthers) shouldBe two.toSet
        for (leftOut <- notInTheTrash) withClue(s"$leftOut: ") {
          plain(dialog(two.head, leftOut)) shouldBe one
        }

        List(page, amongOthers).filter(searchesAgain) shouldBe Nil
        val nothing = dialog(unknown)
        plain(nothing) shouldBe "This asset is no longer in the Trash."
        val nothingOfThree = dialog(notInTheTrash*)
        plain(nothingOfThree) shouldBe "None of the selected assets are still in the Trash."
        for (none <- List(nothing, nothingOfThree)) {
          List("<button", "<input", unknown).foreach(none shouldNot include(_))
          searchesAgain(none) shouldBe true
        }
        for (assetId <- notInTheTrash) withClue(s"$assetId: ") {
          dialog(assetId) shouldBe nothing
        }
        (testContext.rowsOf(mine), testContext.rowsOf(theirs)) shouldBe before
    }
  }

  test("Submitting a purge of picked assets removes only those in Trash and reports the count") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, three in Triage and three in the
     * Trash, with one more in the Trash elsewhere, and a second repository of the user's with one in its Trash.
     *
     * Assertions:
     *
     * The submit of the dialog's fields over one picked asset answers 200 with an empty body and a success detail that says it
     * took 1 and left no duplicate: that asset is gone from the Trash, which still holds every other one.
     *
     * Edge cases:
     *
     * A second submit of the same fields says 0. When a second asset of the Trash, its ID in upper case, is sent with a live
     * asset, a triaged one, the second repository's and 5,000 unknown IDs, a list over a form's 64 KB limit, only it is taken.
     * Every asset that was not picked or not in the Trash, and the second repository, stay unchanged.
     */
    val mine = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val theirs = testContext.persistRepository()
    testContext.grant(testContext.user, theirs)
    testApp.service.repository.switchContextToRepository(theirs)
    val theirAsset = testContext.insertAsset(testContext.makeAsset(repository = Some(theirs))).persistedId
    testApp.service.library.recycleAssets(Set(theirAsset))
    testApp.service.repository.switchContextToRepository(mine)

    withServer(App) {
      host =>
        val theirsBefore = testContext.rowsOf(theirs)
        val trashBefore = trash
        trashBefore should have size 4
        val List(first, second, third) = inTrash.map(_.persistedId): @unchecked

        val ofFirst = hiddenFieldsOf(dialogOf(host, BatchOp.Purge.apiValue, picking(first)).text()).toMap
        countsOf(submit(host, BatchOp.Purge, ofFirst)) shouldBe (1, 0)
        trash shouldBe trashBefore - first
        countsOf(submit(host, BatchOp.Purge, ofFirst)) shouldBe (0, 0)

        val notInTheTrash = List(browsed.head.persistedId, triaged.head.persistedId, theirAsset)
        val many = picking(second.toUpperCase :: notInTheTrash ++ List.fill(5000)(UUID.randomUUID.toString)*)
        many(Api.Field.ASSET_IDS).length.toLong should be > SMALL_BODY_BYTES
        plain(dialogOf(host, BatchOp.Purge.apiValue, many).text()) should startWith("Delete 1 asset permanently?")
        countsOf(submit(host, BatchOp.Purge, many)) shouldBe (1, 0)
        trash shouldBe trashBefore - first - second
        trash should contain(third)

        (browsed ++ triaged).map(stored(_).isRecycled).toSet shouldBe Set(false)
        testContext.rowsOf(theirs) shouldBe theirsBefore
    }
  }

  test("Purge skips assets omitted by its dialog even if they return to Trash before submission") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in the Trash, with one more there elsewhere. Two
     * of the three are picked, and one of those is restored before the dialog is asked for and recycled again after it.
     *
     * Assertions:
     *
     * The dialog asks whether to delete 1 asset permanently, and the submit of its fields takes that one alone and says so: the
     * asset that came back to the Trash after the dialog was shown is still there, with the two that were not picked.
     */
    testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val List(cameBack, stayed, _) = inTrash.map(_.persistedId): @unchecked

    withServer(App) {
      host =>
        val trashBefore = trash
        testApp.service.library.restoreRecycledAssets(Set(cameBack)).restored shouldBe Set(cameBack)
        val page = dialogOf(host, BatchOp.Purge.apiValue, picking(cameBack, stayed)).text()
        plain(page) should startWith("Delete 1 asset permanently?")
        testApp.service.library.recycleAssets(Set(cameBack))
        trash shouldBe trashBefore

        countsOf(submit(host, BatchOp.Purge, hiddenFieldsOf(page).toMap)) shouldBe (1, 0)
        trash shouldBe trashBefore - stayed
    }
  }

  test("The restore dialog confirms and restores only the picked assets currently in Trash") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and three in the Trash, one of which
     * was imported again since, with one more in the Trash elsewhere, and a second repository of the user's with one in its
     * Trash. A restore's dialog is asked for with `assetIds` and no search.
     *
     * Assertions:
     *
     * Over two of the three it asks whether to restore 2 assets, posts to the restore's submit route and has the two IDs for its
     * one hidden field; asking changes no row. Its submit answers 200 with an empty body and a success detail that says it took 1
     * and left 1 duplicate: the one imported again is still in the Trash, with those not picked, and the other is in Browse.
     *
     * Edge cases:
     *
     * One asset is worded in the singular. A live asset, an unknown ID and the second repository's asset, if also picked, are
     * left out of the number and the field without mention, and if none of the picked assets is in the Trash the dialog says so
     * with no action, in the same words for each. If submitted anyway, an unknown ID or another repository's is a 404 and
     * restores nothing; a live asset is skipped.
     */
    val mine = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    testContext.insertAsset(testContext.makeAsset().copy(checksum = inTrash.head.checksum))
    val theirs = testContext.persistRepository()
    testContext.grant(testContext.user, theirs)
    testApp.service.repository.switchContextToRepository(theirs)
    val theirAsset = testContext.insertAsset(testContext.makeAsset(repository = Some(theirs))).persistedId
    testApp.service.library.recycleAssets(Set(theirAsset))
    testApp.service.repository.switchContextToRepository(mine)

    withServer(App) {
      host =>
        val before = (testContext.rowsOf(mine), testContext.rowsOf(theirs))
        val trashBefore = trash
        def dialog(assetIds: String*): String = {
          val response = dialogOf(host, BatchOp.Restore.apiValue, picking(assetIds*))
          response.statusCode shouldBe 200
          response.text()
        }

        val List(importedAgain, restorable, notPicked) = inTrash.map(_.persistedId): @unchecked
        val page = dialog(importedAgain, restorable)
        page should include(s"""hx-post="${BatchOp.Restore.submitUrl(repoId)}"""")
        plain(page) should startWith("Restore 2 assets?")
        val List((name, value)) = hiddenFieldsOf(page): @unchecked
        name shouldBe Api.Field.ASSET_IDS
        value.split(",").toSet shouldBe Set(importedAgain, restorable)

        val unknown = UUID.randomUUID.toString
        val live = browsed.head.persistedId
        val amongOthers = dialog(restorable, live, unknown, theirAsset)
        plain(amongOthers) should startWith("Restore 1 asset?")
        plain(amongOthers) shouldBe plain(dialog(restorable))
        hiddenFieldsOf(amongOthers) shouldBe List(Api.Field.ASSET_IDS -> restorable)
        val nothing = dialog(unknown)
        plain(nothing) shouldBe "This asset is no longer in the Trash."
        nothing shouldNot include("<button")
        searchesAgain(nothing) shouldBe true
        for (assetId <- List(live, theirAsset)) withClue(s"$assetId: ") {
          dialog(assetId) shouldBe nothing
        }

        for (assetId <- List(unknown, theirAsset)) withClue(s"$assetId: ") {
          refused(submit(host, BatchOp.Restore, picking(restorable, assetId)), 404) should not be empty
        }
        (testContext.rowsOf(mine), testContext.rowsOf(theirs)) shouldBe before

        countsOf(submit(host, BatchOp.Restore, hiddenFieldsOf(page).toMap)) shouldBe (1, 1)
        trash shouldBe trashBefore - restorable
        trash should contain(notPicked)
        countsOf(submit(host, BatchOp.Restore, picking(live))) shouldBe (0, 0)
        testContext.rowsOf(theirs) shouldBe before._2
    }
  }

  test("Each confirmation dialog for picked assets states the count and target, and submitting it changes only those assets") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, in the album "Portfolio" and the
     * Location "Lisbon", three in Triage and three in the Trash, the empty folder "Summer" and the Triaged folder "Drafts" and
     * Location "Sintra". The dialog of a move, a recycle, a sort, a removal from the Location and the two adds is asked for over
     * two assets of Browse, one of Triage and one in the Trash: for a move and the adds with a target, and with none. The forms
     * of the removal, the sort and the recycle are then submitted, in this order, each twice.
     *
     * Assertions:
     *
     * Each asks about the assets that its op can take, three, or two for the removal and one for a sort, names the target chosen
     * or offers a choice, and posts to the op's submit route. Its hidden fields are the IDs and what the submit takes beside
     * them: a chosen folder, or the Location of the removal; in a form that can be refused, that it states a number; and in one
     * that can make a folder or a Location, the view. No row changes. Each submit then changes the assets that its dialog counted
     * and no other, and answers with their number and an Undo.
     *
     * Edge cases:
     *
     * The Triaged folder and Location are offered only with the triaged items shown, which the form carries on. Over an asset
     * that no op can take each dialog says so, with no field and no action. An unknown target is a 404, a target that cannot be
     * chosen a 409, and a removal that names none a 400, as is a removal from an album, which takes a search alone. A second
     * submit of the same form finds its assets already changed: it takes none, has no Undo and changes no row.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    import BatchOp.*
    val drafts = testApp.service.folder.add("Drafts", fromTriage = true).persistedId
    val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.4, fromTriage = true).persistedId
    val portugal = testApp.service.location.addCategory("Portugal").persistedId
    val archive = addExternalFolder("Archive").folderId
    def to(id: String) = Map(Api.Field.TARGET_ID -> id)
    val (album, location) = (portfolio.persistedId, lisbon.persistedId)
    val showing = Map(fields.TRIAGED -> "true")
    val counted = Map(Api.Field.IS_COUNTED -> "true")
    val nothing = Map.empty[String, String]

    // The op, what its request has beside the IDs, what the dialog asks and the fields it submits beside the IDs
    val dialogs = List[(BatchOp, Map[String, String], String, Map[String, String])](
      (Move, to(summer.persistedId), """Move 3 assets to "Summer"?""", to(summer.persistedId)),
      (Move, ofBrowse, "Move all 3 assets?", counted ++ ofBrowse),
      (Move, ofTriage ++ showing, "Move all 3 assets?", counted ++ ofTriage ++ showing),
      (Recycle, nothing, "Move 3 assets to Trash?", nothing),
      (Sort, nothing, "Move 1 asset out of Triage?", nothing),
      (RemoveFromLocation, to(location), """Remove 2 assets from Location "Lisbon"?""", to(location)),
      (AddToAlbum, to(album), "Add all 3 assets to the album?", counted),
      (AddToAlbum, nothing, "Add all 3 assets to the album?", counted),
      (SetLocation, to(location), "Set the Location of all 3 assets?", counted ++ ofBrowse),
      (SetLocation, ofTriage ++ showing, "Set the Location of all 3 assets?", counted ++ ofTriage ++ showing)
    )
    // The op, what its request has beside the IDs, the assets it takes and whether an asset is as the op leaves it
    val submits = List[(BatchOp, Map[String, String], List[Asset], Asset => Boolean)](
      (
        RemoveFromLocation,
        to(location),
        browsed.take(2),
        it => !testApp.service.location.getAssetIds(location).contains(it.persistedId)),
      (Sort, nothing, triaged.take(1), !stored(_).isTriaged),
      (Recycle, nothing, browsed.take(2) ++ triaged.take(1), stored(_).isRecycled)
    )
    val refusals = List[(BatchOp, Map[String, String], Int)](
      (Move, to(UUID.randomUUID.toString), 404),
      (Move, to(archive), 409),
      (RemoveFromAlbum, to(album), 400),
      (RemoveFromLocation, nothing, 400),
      (RemoveFromLocation, to(portugal), 409),
      (AddToAlbum, to(UUID.randomUUID.toString), 404),
      (SetLocation, to(portugal), 409)
    )

    withServer(App) {
      host =>
        val before = testContext.rowsOf(library)
        val assetIds = (browsed.take(2) ++ triaged.take(1) ++ inTrash.take(1)).map(_.persistedId)

        for ((op, beside, asks, submits) <- dialogs) withClue(s"$op, $beside: ") {
          val response = dialogOf(host, op.apiValue, picking(assetIds*) ++ beside)
          response.statusCode shouldBe 200
          val page = shown(response.text())
          plain(page) should startWith(asks)
          page should include(s"""hx-${submitMethodOf(op).toLowerCase}="${op.submitUrl(repoId)}"""")

          val hidden = hiddenFieldsOf(page)
          hidden.map(_._1).distinct should have size hidden.size
          hidden.toMap.apply(Api.Field.ASSET_IDS).split(",").toSet shouldBe assetIds.toSet
          hidden.toMap - Api.Field.ASSET_IDS shouldBe submits

          if (adds.contains(op)) {
            page should include(s"""name="${Api.Field.TARGET_ID}"""")
            beside.get(Api.Field.TARGET_ID).foreach(id => chosenIn(page) shouldBe Some(id))
            offeredIn(page).contains(sintra) shouldBe (op == SetLocation && beside.contains(fields.TRIAGED))
          }
          if (op == Move && !beside.contains(Api.Field.TARGET_ID))
            radiosIn(page).contains(drafts) shouldBe beside.contains(fields.TRIAGED)

          val none = dialogOf(host, op.apiValue, picking(UUID.randomUUID.toString) ++ beside).text()
          plain(none) should startWith("There is nothing to ")
          List("<button", "<input", "<select").foreach(control => none shouldNot include(control))
        }
        for ((op, beside, status) <- refusals) withClue(s"$op, $beside: ") {
          refused(dialogOf(host, op.apiValue, picking(assetIds*) ++ beside), status) should not be empty
        }
        testContext.rowsOf(library) shouldBe before

        for ((op, beside, takes, isChanged) <- submits) withClue(s"$op: ") {
          def changed: Set[String] = (browsed ++ triaged ++ inTrash).filter(isChanged).map(_.persistedId).toSet
          val changedBefore = changed
          val form = hiddenFieldsOf(dialogOf(host, op.apiValue, picking(assetIds*) ++ beside).text()).toMap

          countsOf(submit(host, op, form), "undo") shouldBe (takes.size, 0)
          changed -- changedBefore shouldBe takes.map(_.persistedId).toSet

          val rows = testContext.rowsOf(library)
          countsOf(submit(host, op, form)) shouldBe (0, 0)
          testContext.rowsOf(library) shouldBe rows
        }
    }
  }

  test("A rejected move or add of picked assets shows its form again, with the asset count if the form had one") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, the album "Portfolio" and the Triaged
     * Location "Sintra". The dialogs of a move and of the adds are asked for over two of the assets, with no target. Each form is
     * submitted as it is and without the field that says that it states a number, as a form opened by the page's own dialog
     * routes, with a target that is refused: a name already taken, or a Location that is gone.
     *
     * Assertions:
     *
     * Each is answered by the form with the error. The one that stated the number states it again and submits the same hidden
     * fields. The other states none.
     *
     * Edge cases:
     *
     * The Location dialog, opened in Triage, still offers the Triaged Location that it was opened with, and is still of Triage.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*
    val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.4, fromTriage = true).persistedId
    val refusals = List[(BatchOp, Map[String, String], Map[String, String], String)](
      (BatchOp.Move, ofBrowse, toNew("Summer", library.rootFolderId), "Move all 2 assets?"),
      (
        BatchOp.AddToAlbum,
        Map.empty,
        Map(Api.Field.TARGET_ID -> "", Api.Field.Album.NAME -> "Portfolio"),
        "Add all 2 assets to the album?"),
      (
        BatchOp.SetLocation,
        ofTriage + (fields.TRIAGED -> "true"),
        Map(Api.Field.TARGET_ID -> UUID.randomUUID.toString),
        "Set the Location of all 2 assets?")
    )

    withServer(App) {
      host =>
        for ((op, beside, chosen, asks) <- refusals) withClue(s"$op: ") {
          val picked = picking(browsed.take(2).map(_.persistedId)*)
          val hidden = hiddenFieldsOf(dialogOf(host, op.apiValue, picked ++ beside).text()).toMap
          def again(fields: Map[String, String]): String = {
            val response = submit(host, op, fields ++ chosen)
            response.statusCode shouldBe 200
            val page = shown(response.text())
            errorsIn(page) should have size 1
            page
          }

          val stated = again(hidden)
          plain(stated) should startWith(asks)
          hiddenFieldsOf(stated).toMap shouldBe hidden
          if (op == BatchOp.SetLocation) offeredIn(stated) should contain(sintra)

          val unstated = again(hidden - Api.Field.IS_COUNTED)
          plain(unstated) shouldNot include("2 assets")
          hiddenFieldsOf(unstated).toMap shouldBe hidden - Api.Field.IS_COUNTED
        }
    }
  }

  test("Every operation distinguishes picked assets from a search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, in an album and a Location, three in
     * Triage and three in the Trash, and the empty folder "Summer". The dialog and submit of every op, a move's with Summer for
     * its folder, are sent `assetIds` in every form below. The adds' submits are left to the tests of their own routes, which
     * answer a malformed `assetIds` with the form again.
     *
     * Assertions:
     *
     * Each with a picked asset and any search field (a filter, the view or the Exclusions), with a value or empty, is a
     * plain-text 400 that says both were sent. One whose `assetIds` names no ID (empty, blank or only commas), includes a
     * non-UUID, or is not text (a list, a number, a null) is a plain-text 400 too. No row changes.
     *
     * Edge cases:
     *
     * The `view` and `triaged` that the forms of a move and of Set location carry are not filters there, so they are not sent as
     * such. A body with neither picked assets nor a search is a 400 for its missing view, as are those two without their form's
     * `view`. A User who holds every Permission but the op's gets a 403 in the same words from the dialog and the submit, though
     * they may see every ID.
     */
    val library = testContext.persistRepository()
    login()
    val fixture = new Trips
    val picked = fixture.inTrash.head.persistedId
    // Every search parameter, as the request spells it, with a valid value where one is easy
    val filters = SearchRequestParser.parameterNames.toList
    (filters should contain).allOf(fields.VIEW, fields.FOLDER_ID, fields.TRIAGED, fields.DESCRIBE)
    val besideASearch = (Api.Field.EXCEPT_IDS :: filters).flatMap(name => List(name -> "", name -> picked)) ++
      List(fields.VIEW -> Const.Search.View.TRASHBIN, fields.TRIAGED -> "true", fixture.inTrips)

    withServer(App) {
      host =>
        val before = testContext.rowsOf(library)
        val malformed = List[ujson.Value]("", " ", ",,", "not-an-id", s"$picked,not-an-id", ujson.Arr(picked), 5, ujson.Null)
        for (op <- served) withClue(s"$op: ") {
          val own: List[(String, ujson.Value)] =
            if (op == BatchOp.Move)
              List(
                Api.Field.TARGET_ID -> fixture.summer.persistedId,
                fields.VIEW -> Const.Search.View.DEFAULT,
                fields.TRIAGED -> "true")
            else if (op == BatchOp.ShiftDate)
              shifting("2024-07-04T08:09", "2024-07-04T09:09").view.mapValues(ujson.Str(_)).toList
            else if (op == BatchOp.SetDate) takenOn("2023-01-02").view.mapValues(ujson.Str(_)).toList
            else if (op == BatchOp.EditFields) fixture.rated.view.mapValues(ujson.Str(_)).toList
            else if (op == BatchOp.SetLocation)
              List(
                Api.Field.TARGET_ID -> fixture.lisbon.persistedId,
                fields.VIEW -> Const.Search.View.DEFAULT,
                fields.TRIAGED -> "true")
            else if (op == BatchOp.RemoveFromLocation) List(Api.Field.TARGET_ID -> fixture.lisbon.persistedId)
            else if (op == BatchOp.AddToAlbum || op == BatchOp.RemoveFromAlbum)
              List(Api.Field.TARGET_ID -> fixture.portfolio.persistedId)
            else Nil
          val urls = s"$host/htmx/batch/r/$repoId/dialogs/confirm" ::
            Option.unless(adds.contains(op))(host + op.submitUrl(repoId)).toList
          def answersTo(fields: (String, ujson.Value)*)(cookies: Map[String, HttpCookie]): List[requests.Response] = {
            val body = ujson.write(ujson.Obj.from((Api.Field.OP -> ujson.Str(op.apiValue)) :: own ++ fields))
            urls.map(postJson(_, body, cookies))
          }
          def answers(fields: (String, ujson.Value)*): List[requests.Response] = answersTo(fields*)(testContext.cookies)
          val neither = ujson.Obj.from((Api.Field.OP -> ujson.Str(op.apiValue)) :: own.filterNot(_._1 == fields.VIEW))

          for ((name, value) <- besideASearch if !own.exists(_._1 == name)) withClue(s"$name [$value]: ") {
            for (response <- answers(Api.Field.ASSET_IDS -> picked, name -> value))
              refused(response, 400) should startWith(s"${Api.Field.ASSET_IDS} and a search")
          }
          for (assetIds <- malformed) withClue(s"[$assetIds]: ") {
            answers(Api.Field.ASSET_IDS -> assetIds).foreach(refused(_, 400) should not be empty)
          }
          urls.map(postJson(_, ujson.write(neither), testContext.cookies)).foreach(refused(_, 400) should include(fields.VIEW))

          val without = session(host, Permissions(Permissions.all.mask & ~Permissions.of(op.anyOf*).mask))
          val whys = answersTo(Api.Field.ASSET_IDS -> picked)(without).map(refused(_, 403))
          whys.distinct should have size 1
          op.anyOf.foreach(permission => whys.head should include(permission.label))
        }
        testContext.rowsOf(library) shouldBe before
    }
  }

  test("Submitting a removal takes search matches out of the named album or Location while skipping Exclusions") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, each in the album "Portfolio" and the
     * Location "Lisbon", with a fourth asset in both that is in no folder of the test's. Each removal is of the album or the
     * Location, one asset excluded, and the album's narrowed to Trips.
     *
     * Assertions:
     *
     * Each answers 200 with an empty body and a success detail that says how many it took. The album keeps the one excluded and
     * the one outside Trips, the Location only the excluded one.
     *
     * Edge cases:
     *
     * No asset goes to the Trash, and a removal from the album leaves the Location's members.
     */
    testContext.persistRepository()
    login()
    val fixture = new Trips
    import fixture.*

    withServer(App) {
      host =>
        val outside = asset()
        testApp.service.album.addAssets(portfolio.persistedId, Set(outside.persistedId))
        testApp.service.location.setLocation(lisbon.persistedId, Set(outside.persistedId))
        val excluded = Api.Field.EXCEPT_IDS -> browsed.head.persistedId
        def inLisbon: Set[String] = (outside :: browsed)
          .map(_.persistedId)
          .filter(id => testApp.service.location.getLocationOfAsset(id).nonEmpty)
          .toSet

        val fromPortfolio = searches(BatchOp.RemoveFromAlbum)._1 + inTrips + excluded
        countsOf(submit(host, BatchOp.RemoveFromAlbum, fromPortfolio), "undo") shouldBe (2, 0)
        testApp.service.album.getAssetIds(portfolio.persistedId) shouldBe Set(browsed.head.persistedId, outside.persistedId)
        inLisbon should have size 4

        val fromLisbon = searches(BatchOp.RemoveFromLocation)._1 + excluded
        countsOf(submit(host, BatchOp.RemoveFromLocation, fromLisbon), "undo") shouldBe (3, 0)
        inLisbon shouldBe Set(browsed.head.persistedId)
        (outside :: browsed).map(stored(_).isRecycled).toSet shouldBe Set(false)
    }
  }

  /** A dated asset in the folder, whose date a dialog shows to the minute */
  private def takenAt(at: String, folder: Folder, source: Option[CaptureDateSource] = None): Asset =
    testContext.insertAsset(
      testContext
        .makeAsset(folder = Some(folder), originalCreatedAt = Some(LocalDateTime.parse(at)), originalCreatedAtSource = source))

  test("The date shift dialog opens on the earliest capture date and hands on the picked assets or the search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets with a date and time, two older ones with a date
     * alone, one with no date and an older one in the Trash. The dialog is asked for on all of them by their IDs, and on a search
     * of the folder.
     *
     * Assertions:
     *
     * Either way the dialog is a modal fragment that posts to the shift's submit route. Its date field holds the earliest date of
     * the three, to the minute, and so does the hidden field for the date it opened with. Its other hidden fields are the IDs, or
     * the search. It says that it shifts 3 assets and skips 2 with no time and 1 with no date, and names the op in its success
     * detail.
     *
     * Edge cases:
     *
     * An Exclusion is handed on and not counted. For one asset it states no number. Over assets with no known time there is no
     * field and no action, whether they have a date or not; only where nothing is left at all does the page search again. A
     * description is refused.
     */
    testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val dated = List("2024-07-05T10:00", "2024-07-04T08:09:10.250", "2024-07-06T00:00").map(takenAt(_, trips))
    val dateOnly = List(CaptureDateSource.XmpDateOnly, CaptureDateSource.ManualDateOnly)
      .map(source => takenAt("2021-01-01T00:00", trips, Some(source)))
    val undated = asset(Some(trips))
    val older = takenAt("2020-01-01T00:00", trips)
    testApp.service.library.recycleAssets(Set(older.persistedId))
    val inTrips = ofBrowse + (fields.FOLDER_ID -> trips.persistedId)
    val op = BatchOp.ShiftDate

    withServer(App) {
      host =>
        def dialog(named: Map[String, String]): String = {
          val response = dialogOf(host, op.apiValue, named)
          response.statusCode shouldBe 200
          response.text() should include("""data-app-fragment="modal"""")
          response.text()
        }
        def opensOn(page: String): String = {
          val dateField = """<input type="datetime-local"[^>]*>""".r.findFirstIn(page).get
          valuesOf(dateField, "name") shouldBe List(Api.Field.SHIFT_TO)
          valuesOf(dateField, "value").head
        }

        // The IDs come back in any order
        def handedOn(page: String): Map[String, Set[String]] =
          hiddenFieldsOf(page).toMap.view.mapValues(_.split(",").toSet).toMap

        for (named <- List(picking((undated :: older :: dateOnly ::: dated).map(_.persistedId)*), inTrips))
          withClue(s"$named: ") {
            val page = dialog(named)
            opensOn(page) shouldBe "2024-07-04T08:09"
            handedOn(page) shouldBe
              (named + (Api.Field.SHIFT_FROM -> "2024-07-04T08:09")).view.mapValues(_.split(",").toSet).toMap
            page should include(s"""hx-post="${op.submitUrl(repoId)}"""")
            successDetailOf(page) shouldBe Some(ujson.Obj(Api.Field.OP -> op.apiValue))
            strongIn(page) shouldBe List("3 assets")
            """\d+""".r.findAllIn(plain(page).split("skip").last).toList shouldBe List("2", "1")
          }

        val excluding = inTrips + (Api.Field.EXCEPT_IDS -> (undated :: dated(1) :: dateOnly).map(_.persistedId).mkString(","))
        val without = dialog(excluding)
        opensOn(without) shouldBe "2024-07-05T10:00"
        hiddenFieldsOf(without).toMap shouldBe excluding + (Api.Field.SHIFT_FROM -> "2024-07-05T10:00")
        strongIn(without) shouldBe List("2 assets")
        plain(without) shouldNot include("skip")
        strongIn(dialog(picking(dated.head.persistedId))) shouldBe Nil

        val untimed = List(List(undated), List(dateOnly.head), undated :: dateOnly).map(_ -> false)
        for ((assets, isGone) <- (List(older) -> true) :: untimed) withClue(s"${assets.size}, $isGone: ") {
          val nothing = dialog(picking(assets.map(_.persistedId)*))
          nothing shouldNot include("<input")
          nothing shouldNot include("<button")
          plain(nothing).trim should not be empty
          searchesAgain(nothing) shouldBe isGone
        }

        refused(dialogOf(host, op.apiValue, ofBrowse + (fields.DESCRIBE -> "a dog")), 409) shouldBe
          Const.Msg.Err.WHOLE_SEARCH_DESCRIBED
    }
  }

  test("Submitting a date shift moves the picked assets or the search by the change made in the dialog") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding two dated assets and one with no date. The shift is submitted
     * for picked assets and then for a search of the folder, each with the date the dialog opened with and the one it was left
     * at.
     *
     * Assertions:
     *
     * Each answers how many assets it moved, and names an Undo. Each date is later or earlier by the difference of the two dates
     * sent, whatever the earliest date is by then.
     *
     * Edge cases:
     *
     * A shift of the asset with no date moves none and names no Undo. Each of the following is refused in plain text and changes
     * no row. A 400: a date that is missing, malformed or of a year past 9999, and two that are the same. A 409: a shift that
     * takes an asset's date past the year 9999, which says so.
     */
    val library = testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val dated = List("2024-07-04T08:09:10", "2024-07-05T10:00").map(takenAt(_, trips))
    val undated = asset(Some(trips))
    val picked = picking((undated :: dated).map(_.persistedId)*)
    val inTrips = ofBrowse + (fields.FOLDER_ID -> trips.persistedId)
    def dates = dated.map(stored(_).originalCreatedAt.get.toString)

    withServer(App) {
      host =>
        def shift(assets: Map[String, String], to: String): requests.Response =
          submit(host, BatchOp.ShiftDate, assets ++ shifting("2024-07-04T08:09", to))

        countsOf(shift(picked, "2024-07-05T12:10"), "undo") shouldBe (2, 0)
        dates shouldBe List("2024-07-05T12:10:10", "2024-07-06T14:01")

        countsOf(shift(inTrips, "2024-07-03T08:09"), "undo") shouldBe (2, 0)
        dates shouldBe List("2024-07-04T12:10:10", "2024-07-05T14:01")

        countsOf(shift(picking(undated.persistedId), "2024-07-04T09:09")) shouldBe (0, 0)

        val before = testContext.rowsOf(library)
        val at = "2024-07-04T08:09"
        val malformed = List(
          Map(Api.Field.SHIFT_FROM -> at),
          Map(Api.Field.SHIFT_TO -> at),
          shifting(at, ""),
          shifting(at, "2024-07-04"),
          shifting(at, "+10000-01-01T00:00"),
          shifting(at, at)
        )
        for (named <- List(picked, inTrips)) withClue(s"$named: ") {
          for (shift <- malformed)
            withClue(s"$shift: ")(refused(submit(host, BatchOp.ShiftDate, named ++ shift), 400) should not be empty)
          refused(submit(host, BatchOp.ShiftDate, named ++ shifting(at, "9999-12-31T23:59")), 409) shouldBe
            Const.Msg.Err.SHIFTED_OUT_OF_YEARS
        }
        testContext.rowsOf(library) shouldBe before
    }
  }

  private def dateOf(asset: Asset): (Option[String], Option[CaptureDateSource]) =
    (stored(asset).originalCreatedAt.map(_.toString), stored(asset).originalCreatedAtSource)

  test("Setting the date gives picked assets and their Stacks, or a search but its Exclusions, one Date Taken") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two folders, each holding a dated photo whose Stack hides an undated one, an undated
     * video and two dated ones. The dialog is asked for over the Stack's primary, the undated video and a dated one of the first
     * folder, and over a search of the second without one dated video. Each is submitted with its hidden fields, the first with a
     * time and the second without.
     *
     * Assertions:
     *
     * Either way the dialog posts to the op's submit route, its date and time are blank, and it states four assets, one of them
     * hidden. The submit answers that it changed four and names an Undo. The four have the date sent, with its time or as a date
     * alone, and the other dated video keeps its own.
     *
     * Edge cases:
     *
     * The same submit again changes none and names no Undo. With every match excluded the dialog has no field and no action, and
     * the page searches again.
     */
    testContext.persistRepository()
    login()
    class Trip(name: String) {
      val folder: Folder = testApp.service.folder.add(name)
      private def video(asset: Asset): Asset = {
        testContext.setAssetType(asset.persistedId, AssetType("video", "mp4", "video/mp4"))
        asset
      }
      private val (primary, hidden) = (takenAt("2024-07-04T08:09:10", folder), asset(Some(folder)))
      testApp.service.stack.stack(List(primary, hidden).map(_.persistedId)): Unit
      val shown: List[Asset] = List(primary, video(asset(Some(folder))), video(takenAt("2024-07-06T10:00", folder)))
      val taken: List[Asset] = hidden :: shown
      val other: Asset = video(takenAt("2024-07-05T10:00", folder))
    }
    val (picked, searched) = (new Trip("Picked"), new Trip("Searched"))
    val inTrip = ofBrowse + (fields.FOLDER_ID -> searched.folder.persistedId)
    val op = BatchOp.SetDate

    withServer(App) {
      host =>
        def dialog(named: Map[String, String]): String = {
          val response = dialogOf(host, op.apiValue, named)
          response.statusCode shouldBe 200
          response.text()
        }

        for (
          (trip, named, sent, date) <- List(
            (
              picked,
              picking(picked.shown.map(_.persistedId)*),
              takenOn("2023-01-02", "08:09"),
              (Some("2023-01-02T08:09"), Some(CaptureDateSource.Manual))),
            (
              searched,
              inTrip + (Api.Field.EXCEPT_IDS -> searched.other.persistedId),
              takenOn("2022-03-04"),
              (Some("2022-03-04T00:00"), Some(CaptureDateSource.ManualDateOnly)))
          )
        ) withClue(s"$named: ") {
          val page = dialog(named)
          page should include(s"""hx-post="${op.submitUrl(repoId)}"""")
          successDetailOf(page) shouldBe Some(ujson.Obj(Api.Field.OP -> op.apiValue))
          for (field <- List("date", "time"))
            valuesOf(s"""<input type="$field"[^>]*>""".r.findFirstIn(page).get, "value") shouldBe Nil
          """\d+""".r.findAllIn(plain(page)).toList shouldBe List("4", "1")
          val form = hiddenFieldsOf(page).toMap
          form.keySet shouldBe named.keySet

          countsOf(submit(host, op, form ++ sent), "undo") shouldBe (4, 0)
          trip.taken.map(dateOf).distinct shouldBe List(date)
          dateOf(trip.other)._1 shouldBe Some("2024-07-05T10:00")
          countsOf(submit(host, op, form ++ sent)) shouldBe (0, 0)
        }

        val all = (searched.other :: searched.taken).map(_.persistedId).mkString(",")
        val nothing = dialog(inTrip + (Api.Field.EXCEPT_IDS -> all))
        List("<input", "<button").foreach(control => nothing shouldNot include(control))
        searchesAgain(nothing) shouldBe true
    }
  }

  test("A refused date answers the form again and changes nothing, and neither does an asset of another Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two dated assets, and a second one of theirs with another. A date is submitted for one
     * of the two by its ID and for a search of Browse. One more account holds every Permission but Edit metadata.
     *
     * Assertions:
     *
     * With no date, one that no calendar has or a time that no clock shows, the form comes again with one error, the values sent
     * and the same hidden fields. No row of either repository changes.
     *
     * Edge cases:
     *
     * With both values malformed each has its error. The other account gets a 403. The second repository's asset, sent through
     * the first, is left out: the submit answers that it changed none, and names no Undo.
     */
    val library = testContext.persistRepository()
    login()
    val picked = takenAt("2024-07-04T08:09:10", testApp.service.folder.add("Trips"))
    asset()
    val otherLibrary = testContext.persistRepository()
    testContext.grant(testContext.user, otherLibrary)
    testApp.service.repository.switchContextToRepository(otherLibrary)
    val theirs = testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary)))
    testApp.service.repository.switchContextToRepository(library)
    val op = BatchOp.SetDate
    val valid = takenOn("2023-01-02", "08:09")

    withServer(App) {
      host =>
        val organizer = session(host, Permissions(Permissions.all.mask & ~Permissions.of(Permission.EditMetadata).mask))
        val before = List(library, otherLibrary).map(testContext.rowsOf)

        for (
          named <- List(picking(picked.persistedId), ofBrowse);
          (sent, errors) <- List(
            Map.empty[String, String] -> 1,
            takenOn("", "08:09") -> 1,
            takenOn("2023-02-30") -> 1,
            takenOn("2023-01-02", "25:00") -> 1,
            takenOn("2023-02-30", "25:00") -> 2)
        ) withClue(s"$named, $sent: ") {
          val response = submit(host, op, named ++ sent)
          response.statusCode shouldBe 200
          response.headers("hx-retarget") shouldBe Seq("this")
          val page = response.text()
          errorsIn(page) should have size errors
          hiddenFieldsOf(page).toMap shouldBe named
          for ((name, value) <- sent)
            valuesOf(s"""<input [^>]*name="$name"[^>]*>""".r.findFirstIn(page).get, "value") shouldBe List(value)
        }
        for (named <- List(picking(picked.persistedId), ofBrowse)) refused(submit(host, op, named ++ valid, organizer), 403)
        countsOf(submit(host, op, picking(theirs.persistedId) ++ valid)) shouldBe (0, 0)

        List(library, otherLibrary).map(testContext.rowsOf) shouldBe before
    }
  }

  test("Setting the date of a Describe search's strong matches leaves the weaker matches their dates") {

    /**
     * Setup:
     *
     * A logged-in user's repository with three undated assets at cosines of 0.9, 0.8 and 0.3 to "a cactus". The weaker matches
     * ratio is 0.75, so the third is weaker. The strong matches are listed as Select strong lists them, and their IDs are sent to
     * the dialog and then submitted with a date.
     *
     * Assertions:
     *
     * The dialog states two assets, and the submit changes the two. The weaker match still has no date.
     *
     * Edge cases:
     *
     * The search itself is a 409 from the dialog and the submit, also with no date sent, and changes no row.
     */
    val library = testContext.persistRepository()
    login()
    val op = BatchOp.SetDate

    withServer(App) {
      host =>
        val description = "a cactus"
        val List(first, second, weaker) =
          List(0.9, 0.8, 0.3).zipWithIndex.map((cosine, seed) => lookingLike(description, cosine, seed)): @unchecked
        App.altitude.settings.save(Map(Settings.SEARCH_DESCRIBE_WEAKER_MATCH_RATIO -> "0.75"))
        val described = ofBrowse + (fields.DESCRIBE -> description)

        val before = testContext.rowsOf(library)
        for (
          response <- dialogOf(host, op.apiValue, described) ::
            List(takenOn("2023-01-02"), takenOn("")).map(sent => submit(host, op, described ++ sent))
        ) refused(response, 409) shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED
        testContext.rowsOf(library) shouldBe before

        val listed = requests.get(
          s"$host/api/search/r/$repoId/strong-matches",
          params = Map(fields.DESCRIBE -> description),
          cookies = testContext.cookies)
        val strong = ujson.read(listed.text())("matches").arr.map(_("id").str).toSeq
        val form = hiddenFieldsOf(dialogOf(host, op.apiValue, picking(strong*)).text()).toMap

        countsOf(submit(host, op, form ++ takenOn("2023-01-02")), "undo") shouldBe (2, 0)
        List(first, second, weaker).map(dateOf(_)._1) shouldBe
          List(Some("2023-01-02T00:00"), Some("2023-01-02T00:00"), None)
    }
  }

  /** A Library of three assets, two of them picked, and the third hidden in the Stack of the first; and three Custom fields */
  private class Rated {
    val library: Repository = testContext.persistRepository()
    val List(primary, plainOne, hidden) = List.fill(3)(asset()): @unchecked
    testApp.service.stack.stack(List(primary, hidden).map(_.persistedId)): Unit
    val picked: Map[String, String] = picking(primary.persistedId, plainOne.persistedId)
    val mood: String =
      testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "Calm", "Wild", "Dark", "Sad")
    val List(rating, notes) = List("Rating" -> CustomFieldType.Number, "Notes" -> CustomFieldType.Text)
      .map((name, fieldType) => testApp.service.customField.add(name, fieldType).persistedId): @unchecked
    def give(asset: Asset, fieldId: String, texts: String*): Unit =
      texts.foreach(testApp.service.customFieldValue.addToOne(asset.persistedId, fieldId, _))
    give(primary, mood, "Calm", "Wild", "Dark", "Sad")
    give(hidden, mood, "Wild")
    give(plainOne, rating, "4.5")
    give(hidden, notes, "Print <it>")
  }

  test("The dialog of a change of fields states what the picked assets or the search have in each field") {

    /**
     * Setup:
     *
     * A logged-in User, whose Library has three assets, one of them hidden in the Stack of another, a keyword field with four
     * Presets, a number field and a text field. In each field one, two or all of the assets have a value. The dialog is asked for
     * on the two assets that no Stack hides by their IDs, and on a search of Browse.
     *
     * Assertions:
     *
     * Either way the dialog is a modal fragment that posts to the op's submit route, and states three assets, one of them hidden.
     * Its row of the keyword field has the three commonest values with their numbers, the commonest first, and how many more
     * there are. That of the number has its value and number, and that of the text only how many assets have one. Its hidden
     * fields are the IDs, or the search.
     *
     * Edge cases:
     *
     * With a field and a value named, as a drop does, only that field is shown, with the value chosen. An Exclusion is not
     * counted. Over no asset there is no field and no action, and the page searches again. A description is refused.
     */
    val fixture = new Rated
    login()
    import fixture.*
    val op = BatchOp.EditFields

    withServer(App) {
      host =>
        def dialog(named: Map[String, String]): String = {
          val response = dialogOf(host, op.apiValue, named)
          response.statusCode shouldBe 200
          response.text()
        }
        def nowIn(page: String): List[String] =
          page.split("data-app-edit-field=").toList.tail.map(row => plain(divIn(row, """<div class="now">""")))

        for (named <- List(picked, ofBrowse)) withClue(s"$named: ") {
          val page = dialog(named)
          page should include("""data-app-fragment="modal"""")
          page should include(s"""hx-post="${op.submitUrl(repoId)}"""")
          strongIn(page) shouldBe List("3 assets")
          plain(page) should include("1 asset hidden in stacks")
          nowIn(page).map(_.replaceAll("[^A-Za-z0-9.+]+", " ").trim) shouldBe
            List("Wild 2 of 3 Calm 1 of 3 Dark 1 of 3 +1 more", "Text on 1 asset", "4.5 1 of 3")
          hiddenFieldsOf(page).toMap.view.mapValues(_.split(",").toSet).toMap shouldBe
            named.view.mapValues(_.split(",").toSet).toMap
        }

        val ofDrop = dialog(ofBrowse ++ Map(Api.Field.CustomField.FIELD_ID -> mood, Api.Field.CustomField.VALUE -> "Wild"))
        nowIn(ofDrop) should have size 1
        chosenIn(ofDrop) shouldBe Some("add")
        """data-option-id="([^"]*)" aria-pressed="true"""".r.findAllMatchIn(ofDrop).map(_.group(1)).toList shouldBe List("Wild")

        strongIn(dialog(ofBrowse + (Api.Field.EXCEPT_IDS -> primary.persistedId))) shouldBe List("1 asset")
        val nothing = dialog(ofBrowse + (Api.Field.EXCEPT_IDS -> List(primary, plainOne).map(_.persistedId).mkString(",")))
        nothing shouldNot include("<input")
        nothing shouldNot include("<button")
        searchesAgain(nothing) shouldBe true
        refused(dialogOf(host, op.apiValue, ofBrowse + (fields.DESCRIBE -> "a dog")), 409) shouldBe
          Const.Msg.Err.WHOLE_SEARCH_DESCRIBED
    }
  }

  test("Submitting a change of fields applies all of it or none, and a refused value answers the form again") {

    /**
     * Setup:
     *
     * A User holding Edit metadata alone and one holding Manage metadata too, in a Library with three assets, one of them hidden
     * in the Stack of another, and three Custom fields in which some of them have values. Each submits a Preset, a number and a
     * text at once, for the two assets that no Stack hides and for a search of Browse.
     *
     * Assertions:
     *
     * The submit answers that it changed three assets, and names an Undo. Each asset has the values. The same submit again
     * changes none and names no Undo. A text that is not a number answers the form again, with the reason at that field alone,
     * what was typed, and what was chosen in the other fields. No row changes.
     *
     * Edge cases:
     *
     * A new Preset is a 403 without Manage metadata, and changes nothing. With it, the Preset is made and given to the assets. A
     * value that was picked and is no Preset is refused at its row, and makes none. Changes that are missing, malformed, empty or
     * of one field twice are a plain-text 400.
     */
    val fixture = new Rated
    import fixture.*

    withServer(App) {
      host =>
        val editor = session(host, Permissions.of(Permission.EditMetadata))
        val manager = session(host, Permissions.of(Permission.EditMetadata, Permission.ManageMetadata))
        val op = BatchOp.EditFields
        def valuesOfAll: Set[List[(String, List[String])]] =
          testApp.service.customFieldValue
            .getValues(Set(primary, plainOne, hidden).map(_.persistedId))
            .values
            .map(_.map(held => held.field.name -> held.values.map(_.value.plain)))
            .toSet
        def typed(fieldId: String, text: String): ujson.Obj = {
          val change = changeOf(fieldId, "add")
          change("typed") = text
          change
        }

        for ((named, stars) <- List(picked -> "3", ofBrowse -> "5")) withClue(s"$named: ") {
          val changes =
            changing(changeOf(mood, "clear"), typed(rating, stars), typed(notes, s"Rated $stars"))
          countsOf(submit(host, op, named ++ changes, editor), "undo") shouldBe (3, 0)
          valuesOfAll shouldBe Set(List("Notes" -> List(s"Rated $stars"), "Rating" -> List(stars)))
          countsOf(submit(host, op, named ++ changes, editor)) shouldBe (0, 0)
        }

        val before = testContext.rowsOf(library)
        for (named <- List(picked, ofBrowse)) withClue(s"$named: ") {
          val refusedForm =
            submit(host, op, named ++ changing(changeOf(mood, "add", "Calm"), typed(rating, "five"), typed(notes, "New")), editor)
          refusedForm.statusCode shouldBe 200
          refusedForm.headers("hx-retarget") shouldBe Seq("this")
          val page = refusedForm.text()
          errorsIn(page) shouldBe List(Const.Msg.Err.NUMBER_INVALID)
          val rowOfRating = page.split("data-app-edit-field=").find(_.startsWith(s""""$rating"""")).get
          errorsIn(rowOfRating) should have size 1
          rowOfRating should include("""value="five"""")
          page should include("New</textarea>")
          page should include("""data-option-id="Calm" aria-pressed="true"""")

          refused(submit(host, op, named ++ changing(typed(rating, "1"), typed(mood, "Clam")), editor), 403) should include(
            Permission.ManageMetadata.label)
          val unknown = submit(host, op, named ++ changing(changeOf(mood, "add", "Clam")), manager)
          errorsIn(unknown.text()) shouldBe List(Const.Msg.Err.CHOICE_UNKNOWN)

          val malformed = List(
            Map.empty[String, String],
            changing(),
            Map(Api.Field.CustomField.CHANGES -> "[1]"),
            Map(Api.Field.CustomField.CHANGES -> "not JSON"),
            changing(changeOf("not-an-id", "clear")),
            changing(changeOf(mood, "replace", "Calm")),
            changing(changeOf(mood, "clear"), changeOf(mood, "add", "Calm"))
          )
          for (changes <- malformed) withClue(s"$changes: ")(refused(submit(host, op, named ++ changes, editor), 400))
        }
        testContext.rowsOf(library) shouldBe before

        countsOf(submit(host, op, ofBrowse ++ changing(typed(mood, "Bright")), manager), "undo") shouldBe (3, 0)
        testContext.getPresets(mood).map(_.value.plain) shouldBe List("Calm", "Wild", "Dark", "Sad", "Bright")
    }
  }

  test("A rejected submission returns plain text and changes nothing") {

    /**
     * Setup:
     *
     * A Library with the folder "Trips" holding three assets in Browse, in an album and a Location, three in Triage and three in
     * the Trash, the folder "Gone" in the Trash, the External folder "Archive" and the Category "Portugal". A User holds Organize
     * and Recycle in it, and no Curate Permission.
     *
     * Assertions:
     *
     * Each of these is refused in plain text and changes no row. A 403, one asset of the search being one the account may not
     * recycle: a recycle of Triage, and a restore of a search of the Trash that holds an asset recycled from Triage. A 404: an
     * unknown folder, album or Location. A 409: a description, a folder in the Trash and an External folder, whose refusals say
     * so, a Category in place of a Location. A 400: a search with no view, a sort's among them, an Exclusion that is not an ID, a
     * move to no folder or to one that is not an ID, and a removal from no album, from no Location and from several. A move of a
     * picked asset is refused for its folder as a search's is, and a move of an empty list is a 400. So is a removal of a picked
     * asset for its Location, and one from an album for naming picked assets at all, and a recycle of picked assets of Triage for
     * its account.
     *
     * Edge cases:
     *
     * An unknown album or Location is a 404 though its search matches nothing to remove. A move to an unknown folder is a 404,
     * and one to a folder in the Trash or to an External folder a 409, even when every match is excluded or the one picked asset
     * is in the Trash. A body that is not a JSON object is a 400.
     */
    val library = testContext.persistRepository()
    val fixture = new Trips
    import fixture.*
    val fromTriage = asset(Some(trips), isTriaged = true)
    testApp.service.library.recycleAssets(Set(fromTriage.persistedId))
    val gone = testApp.service.folder.add("Gone")
    testApp.service.library.deleteFolderById(gone.persistedId)
    val archive = addExternalFolder("Archive").folderId
    val portugal = testApp.service.location.addCategory("Portugal")

    import BatchOp.*
    def unknown = UUID.randomUUID.toString
    val move = ofBrowse + inTrips
    def moveTo(folderId: String) = move + (Api.Field.TARGET_ID -> folderId)
    def ofLocation(locationId: String) = ofBrowse + (fields.LOCATION_ID -> locationId)
    val ofNothing = Api.Field.EXCEPT_IDS -> browsed.map(_.persistedId).mkString(",")
    def picked(targetId: String, assetId: String = browsed.head.persistedId) =
      picking(assetId) + (Api.Field.TARGET_ID -> targetId)

    val refusals = List(
      (Recycle, ofTriage + inTrips, 403),
      (Recycle, picking(triaged.map(_.persistedId)*), 403),
      (Restore, ofTrash + inTrips, 403),
      (Move, moveTo(unknown), 404),
      (Move, moveTo(unknown) + ofNothing, 404),
      (RemoveFromAlbum, ofBrowse + (fields.ALBUM_ID -> unknown), 404),
      (RemoveFromLocation, ofLocation(unknown), 404),
      (Recycle, ofBrowse + (fields.DESCRIBE -> "a dog on a beach"), 409),
      (Move, moveTo(gone.persistedId), 409),
      (Move, moveTo(gone.persistedId) + ofNothing, 409),
      (Move, moveTo(archive), 409),
      (Move, moveTo(archive) + ofNothing, 409),
      (RemoveFromLocation, ofLocation(portugal.persistedId), 409),
      (Recycle, Map(inTrips), 400),
      (Sort, Map(inTrips), 400),
      (Recycle, move + (Api.Field.EXCEPT_IDS -> "not-an-id"), 400),
      (Move, move, 400),
      (Move, moveTo("not-an-id"), 400),
      (Move, picked(unknown), 404),
      (Move, picked(unknown, inTrash.head.persistedId), 404),
      (Move, picked(gone.persistedId), 409),
      (Move, picked(gone.persistedId, inTrash.head.persistedId), 409),
      (Move, picked(archive), 409),
      (Move, picked(archive, inTrash.head.persistedId), 409),
      (Move, picking(browsed.head.persistedId), 400),
      (Move, picked("not-an-id"), 400),
      (Move, picked(summer.persistedId, assetId = ""), 400),
      (RemoveFromAlbum, move, 400),
      (RemoveFromLocation, move, 400),
      (RemoveFromLocation, ofLocation(s"${lisbon.persistedId},$unknown"), 400),
      (RemoveFromAlbum, picked(portfolio.persistedId), 400),
      (RemoveFromLocation, picking(browsed.head.persistedId), 400),
      (RemoveFromLocation, picked(unknown), 404),
      (RemoveFromLocation, picked(portugal.persistedId), 409)
    )

    withServer(App) {
      host =>
        val cookies = session(host, Permissions.of(Permission.Organize, Permission.Recycle))
        val before = testContext.rowsOf(library)

        for ((op, search, status) <- refusals) withClue(s"$op, $search: ") {
          val why = refused(submit(host, op, search, cookies), status)
          if (status == 403) {
            why shouldBe (if (op == Recycle) "Forbidden: You can’t move 3 selected assets to Trash."
                          else "Forbidden: You can’t restore 1 selected asset.")
          }
          if (status == 404) {
            val expected = op match {
              case Move => "Folder no longer available."
              case RemoveFromAlbum => "Album no longer available."
              case RemoveFromLocation => "Location no longer available."
              case other => fail(s"No expected 404 message for $other")
            }
            why shouldBe expected
          }
          if (search.contains(fields.DESCRIBE)) why shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED
          if (op == Move && status == 409) {
            val isExternal = search(Api.Field.TARGET_ID) == archive
            why shouldBe (if (isExternal) Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY else Const.Msg.Err.DESTINATION_IN_TRASH)
          }
          testContext.rowsOf(library) shouldBe before
        }
        for (body <- List("[]", "no JSON")) withClue(s"[$body]: ") {
          refused(postJson(host + Recycle.submitUrl(repoId), body, cookies), 400)
        }
        testContext.rowsOf(library) shouldBe before
    }
  }
}
