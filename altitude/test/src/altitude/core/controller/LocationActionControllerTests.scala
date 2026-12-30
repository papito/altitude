package altitude.core.controller

import altitude.test.Markup.cellsOf
import altitude.test.Markup.chosenIn
import altitude.test.Markup.divIn
import altitude.test.Markup.errorsIn
import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.offeredIn
import altitude.test.Markup.plain
import altitude.test.Markup.selectIn
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Permissions

@DoNotDiscover class LocationActionControllerTests extends ControllerTestCore {
  private val jsonHeaders = Map("Content-Type" -> "application/json")

  private def validation(response: requests.Response, form: String): Unit = {
    response.statusCode shouldBe 200
    response.headers("hx-retarget") shouldBe Seq("this")
    response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
    response.text() should include(s"""id="$form"""")
    response.text() should include("""class="error"""")
  }

  test("Location dialogs render their action types, field values and map settings") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the category "Italy", the Location "Beach" in it, and the top-level Location "Park".
     *
     * Assertions:
     *
     * The Locations tab and every Location dialog render as HTML documents with their titles. Rename, delete and move name their
     * item, worded for a category when given one. Each picker offers only what it can pick: categories in add and move, the
     * current one selected, and in set-location the Locations by path, then a new one, for which it offers the categories too.
     * The add dialog carries the pin map's configuration.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val category = testApp.service.location.addCategory("Italy")
        val location = testApp.service.location.addLocation("Beach", 1, 2, Some(category.persistedId))
        val root = testApp.service.location.addLocation("Park", 3, 4)
        def get(path: String, params: Map[String, String] = Map.empty): String = {
          val response =
            requests.get(s"$host/htmx/location/r/$repoId/$path", params = params, cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          response.headers("content-type").head should include("text/html")
          response.text() should startWith("<!doctype html>")
          response.text()
        }
        get("tab") should include("""id="locationList"""")
        val add = get("dialogs/add-location")
        add should include("""id="addLocation"""")
        add should include("""data-app-fragment="modal"""")
        add should include(s"""data-app-modal-title="${Const.UI.ADD_LOCATION_DIALOG_TITLE}"""")
        add should include("data-map-tile-url=")
        add should include("""data-geocoder-enabled="true"""")
        // The pin is placed on the map, so the coordinates travel in hidden inputs
        add should include("""type="hidden" id="field-latitude" name="latitude"""")
        add should include("""type="hidden" id="field-longitude" name="longitude"""")
        add should include("""id="locationPinReadout"""")
        add should include("""id="locationEditorMap"""")
        add should include(s"""value="${category.persistedId}"""")
        (add should not).include(s"""value="${location.persistedId}"""")
        get("dialogs/add-category") should include("""id="addCategory"""")
        val rename = get("dialogs/rename-location", Map("id" -> location.persistedId))
        rename should include("Beach")
        rename should include(Const.UI.RENAME_LOCATION_DIALOG_TITLE)
        get("dialogs/rename-location", Map("id" -> category.persistedId)) should include(Const.UI.RENAME_CATEGORY_DIALOG_TITLE)
        val deleteCategory = get("dialogs/delete-location", Map("id" -> category.persistedId))
        deleteCategory should include(Const.UI.DELETE_CATEGORY_DIALOG_TITLE)
        val deleteLocation = get("dialogs/delete-location", Map("id" -> location.persistedId))
        deleteLocation should include("Beach")
        deleteLocation should include(Const.UI.DELETE_LOCATION_DIALOG_TITLE)
        val move = get("dialogs/move-location", Map("id" -> location.persistedId))
        move should include("""id="moveLocation"""")
        move should include(Const.UI.MOVE_LOCATION_DIALOG_TITLE)
        move should include("Beach")
        move should include(s"""value="${category.persistedId}" selected""")
        (move should not).include(s"""value="${root.persistedId}"""")
        val membership = get("dialogs/set-location")
        membership should include("""id="setLocation"""")
        membership should include(s"""data-app-modal-title="${Const.UI.SET_LOCATION_DIALOG_TITLE}"""")
        membership should include("Italy › Beach")
        membership should include("Park")
        offeredIn(selectIn(membership, Api.Field.TARGET_ID)).toSet shouldBe
          Set(location.persistedId, root.persistedId, Api.Field.Location.NONE, "")
        offeredIn(selectIn(membership, Api.Field.Location.CATEGORY_ID)) shouldBe List("", category.persistedId)
    }
  }

  test("Add Location saves valid inputs and re-renders the form for invalid fields or duplicate names") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the category "Italy", and Add Location payloads with coordinates as decimal strings.
     *
     * Assertions:
     *
     * A valid Location is saved with its trimmed name, coordinates and category, and the success detail names the category. An
     * invalid field, a duplicate name or a missing pin saves nothing and swaps in the add form with the error, keeping what was
     * entered.
     *
     * Edge cases:
     *
     * Coordinates that are empty, not numbers, NaN, Infinity or just out of range; a malformed category ID or a Location's ID as
     * the category; a missing coordinate, reported as the pin being required. JSON numbers at the extremes (-90, 180) with an
     * empty category save a top-level Location whose success detail has no category.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val category = testApp.service.location.addCategory("Italy")
        def post(json: ujson.Obj) = requests.post(
          s"$host/htmx/location/r/$repoId/add",
          headers = jsonHeaders,
          data = json.toString,
          cookies = testContext.cookies,
          check = false)
        def body() =
          ujson.Obj("name" -> "  Beach ", "latitude" -> "1.25", "longitude" -> "-2.5", "categoryId" -> category.persistedId)
        def successDetail(response: requests.Response): ujson.Value =
          ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)
        val created = post(body())
        created.statusCode shouldBe 200
        created.text() shouldBe ""
        // The list expands the new Location's category
        successDetail(created)(Api.Field.Location.CATEGORY_ID).str shouldBe category.persistedId
        val saved = testApp.service.location.getAll.find(_.name == "Beach").get
        saved.latitude shouldBe Some(1.25)
        saved.longitude shouldBe Some(-2.5)
        saved.categoryId shouldBe Some(category.persistedId)
        validation(post(body()), "addLocation")
        for (
          (field, invalid) <- List(
            "name" -> " ",
            "latitude" -> "",
            "latitude" -> "north",
            "latitude" -> "91",
            "latitude" -> "NaN",
            "longitude" -> "-181",
            "longitude" -> "Infinity",
            "categoryId" -> "not-a-uuid",
            "categoryId" -> saved.persistedId
          )
        ) {
          withClue(s"$field=$invalid: ") {
            val json = body()
            json("name") = "Other"
            json(field) = invalid
            val response = post(json)
            validation(response, "addLocation")
            if field != "name" then response.text() should include("Other")
          }
        }
        val missing = body()
        missing.obj.remove("latitude")
        val pinless = post(missing)
        validation(pinless, "addLocation")
        pinless.text() should include(Const.Msg.Err.PIN_REQUIRED)
        pinless.text() should include("Beach")
        val numeric =
          post(ujson.Obj("name" -> "Root", "latitude" -> -90, "longitude" -> 180, "categoryId" -> ""))
        numeric.statusCode shouldBe 200
        numeric.text() shouldBe ""
        // A top-level Location has no category to expand
        successDetail(numeric)(Api.Field.Location.CATEGORY_ID) shouldBe ujson.Null
        val root = testApp.service.location.getAll.find(_.name == "Root").get
        root.categoryId shouldBe None
        testApp.service.location.getAll.size shouldBe 3
    }
  }

  test("Category and Location changes persist, and invalid submissions re-render their dialogs") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the category "Italy", the Location "Beach" and two imported assets.
     *
     * Assertions:
     *
     * Adding a category, renaming and moving the Location, adding assets to it, and deleting the category and then the Location
     * each persist, and each refused input answers with its dialog's form carrying the error. Membership reports the number of
     * assets the server added, not the size of the selection.
     *
     * Edge cases:
     *
     * Names are trimmed and unique regardless of case across categories and Locations. A Location cannot move into a Location,
     * and assets cannot be added to a category. An empty category moves a Location to the top level, and a repeated membership
     * adds nothing. Deleting a category moves its Location to the top level; deleting a Location keeps its assets. Each delete
     * names an Undo in its success detail.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        def postCategory(name: String) = requests.post(
          s"$host/htmx/location/r/$repoId/add-category",
          headers = jsonHeaders,
          data = ujson.Obj("name" -> name).toString,
          cookies = testContext.cookies,
          check = false)
        postCategory(" Italy ").text() shouldBe ""
        val category = testApp.service.location.getAll.head
        validation(postCategory("italy"), "addCategory")
        validation(postCategory(" "), "addCategory")
        val location = testApp.service.location.addLocation("Beach", 1, 2)
        def put(action: String, payload: ujson.Obj) = requests.put(
          s"$host/htmx/location/r/$repoId/$action",
          headers = jsonHeaders,
          data = payload.toString,
          cookies = testContext.cookies,
          check = false)
        validation(put("rename", ujson.Obj("id" -> location.persistedId, "name" -> "italy")), "renameLocation")
        validation(put("rename", ujson.Obj("id" -> location.persistedId, "name" -> "")), "renameLocation")
        put("rename", ujson.Obj("id" -> location.persistedId, "name" -> " Coast ")).statusCode shouldBe 200
        testApp.service.location.getById(location.persistedId).name shouldBe "Coast"
        put("move", ujson.Obj("id" -> location.persistedId, "categoryId" -> category.persistedId)).statusCode shouldBe 200
        testApp.service.location.getById(location.persistedId).categoryId shouldBe Some(category.persistedId)
        validation(put("move", ujson.Obj("id" -> location.persistedId, "categoryId" -> location.persistedId)), "moveLocation")
        put("move", ujson.Obj("id" -> location.persistedId, "categoryId" -> "")).statusCode shouldBe 200
        testApp.service.location.getById(location.persistedId).categoryId shouldBe None
        put("move", ujson.Obj("id" -> location.persistedId, "categoryId" -> category.persistedId)).statusCode shouldBe 200
        val first = testContext.persistAsset()
        val second = testContext.persistAsset()
        val membership = put(
          "assets",
          ujson.Obj("targetId" -> location.persistedId, "assetIds" -> s"${first.persistedId},${second.persistedId}"))
        membership.statusCode shouldBe 200
        membership.text() shouldBe ""
        testApp.service.location.getAssetIds(location.persistedId) shouldBe Set(first.persistedId, second.persistedId)
        def added(response: requests.Response): Int =
          ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)("set").num.toInt
        added(membership) shouldBe 2
        val repeat = put("assets", ujson.Obj("targetId" -> location.persistedId, "assetIds" -> first.persistedId))
        repeat.statusCode shouldBe 200
        added(repeat) shouldBe 0
        validation(put("assets", ujson.Obj("targetId" -> category.persistedId, "assetIds" -> first.persistedId)), "setLocation")
        def delete(id: String) = requests.delete(
          s"$host/htmx/location/r/$repoId/",
          params = Map("id" -> id),
          cookies = testContext.cookies,
          check = false)
        def deletes(id: String): Unit = {
          val response = delete(id)
          response.statusCode shouldBe 200
          successDetail(response).obj.keySet shouldBe Set("undo")
        }
        deletes(category.persistedId)
        testApp.service.location.getById(location.persistedId).categoryId shouldBe None
        deletes(location.persistedId)
        testApp.service.location.getAll shouldBe Nil
        testApp.service.asset.getById(first.persistedId).persistedId shouldBe first.persistedId
    }
  }

  test("The Add Location and Add Category dialogs carry Triage as their view when opened there and Browse elsewhere") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and each of the two add dialogs requested with each view.
     *
     * Assertions:
     *
     * Requested with Triage's view, the form's hidden view field is Triage's. A blank name submitted with that field answers
     * either form with the field still Triage's.
     *
     * Edge cases:
     *
     * Requested with Browse's view, the Trash's, an unknown view or none, the field is Browse's.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val view = Api.Field.Search.VIEW
        def dialog(path: String, opened: Option[String]): String = {
          val response = requests.get(
            s"$host/htmx/location/r/$repoId/dialogs/$path",
            params = opened.map(view -> _).toMap,
            cookies = testContext.cookies,
            check = false)
          response.statusCode shouldBe 200
          response.text()
        }
        def post(path: String, json: ujson.Obj) = requests.post(
          s"$host/htmx/location/r/$repoId/$path",
          headers = jsonHeaders,
          data = json.toString,
          cookies = testContext.cookies,
          check = false)

        for (path <- List("add-location", "add-category")) withClue(s"[$path]: ") {
          dialog(path, Some(Const.Search.View.TRIAGE)) should include(viewField(Const.Search.View.TRIAGE))
          for (opened <- List(Some(Const.Search.View.DEFAULT), Some(Const.Search.View.TRASHBIN), Some("bogus"), None))
            withClue(s"[$opened]: ") {
              dialog(path, opened) should include(viewField(Const.Search.View.DEFAULT))
            }
        }

        val blank = ujson.Obj("name" -> " ", "latitude" -> "1", "longitude" -> "2", view -> Const.Search.View.TRIAGE)
        for ((path, form) <- List("add" -> "addLocation", "add-category" -> "addCategory")) withClue(s"[$path]: ") {
          val refused = post(path, blank)
          validation(refused, form)
          refused.text() should include(viewField(Const.Search.View.TRIAGE))
        }
    }
  }

  test("Locations and Categories created from the Triage dialogs are triaged") {

    /**
     * Setup:
     *
     * A logged-in user's repository. A Location and a Category are added with the form's view field set to Triage's, to Browse's,
     * to the Trash's, to an unknown view, and left out.
     *
     * Assertions:
     *
     * Each add succeeds with a success detail that says nothing was adopted and names the row as stored, trimmed. Only the
     * Location and the Category added with Triage's view are triaged.
     *
     * Edge cases:
     *
     * Those added with Browse's view are not triaged although the body also says that triaged items are shown: the switch plays
     * no part.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        def post(path: String, json: ujson.Obj) = requests.post(
          s"$host/htmx/location/r/$repoId/$path",
          headers = jsonHeaders,
          data = json.toString,
          cookies = testContext.cookies,
          check = false)
        val views: List[(String, List[(String, ujson.Value)])] = List(
          "Triage" -> List(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE),
          "Browse" -> List(Api.Field.Search.VIEW -> Const.Search.View.DEFAULT, Api.Field.Search.TRIAGED -> "true"),
          "Trash" -> List(Api.Field.Search.VIEW -> Const.Search.View.TRASHBIN),
          "Unknown" -> List(Api.Field.Search.VIEW -> "bogus"),
          "Missing" -> Nil
        )

        for ((label, fields) <- views) withClue(s"[$label]: ") {
          val location = ujson.Obj("name" -> s" $label place ", "latitude" -> "1.5", "longitude" -> "2.5")
          val category = ujson.Obj("name" -> s" $label category ")
          fields.foreach {
            (field, value) =>
              location(field) = value
              category(field) = value
          }
          for ((path, json, name) <- List(("add", location, s"$label place"), ("add-category", category, s"$label category"))) {
            val response = post(path, json)
            response.statusCode shouldBe 200
            response.text() shouldBe ""
            successDetail(response)(Api.Field.ADOPTED).bool shouldBe false
            successDetail(response)(Api.Field.ADDED_NAME).str shouldBe name
          }
        }

        val triaged = testApp.service.location.getAll.filter(_.isTriaged).map(_.name).toSet
        triaged shouldBe Set("Triage place", "Triage category")
        testApp.service.location.getAll.size shouldBe 10
    }
  }

  test("Adding a Triaged Location or Category's name in Browse adopts it and reports the adoption") {

    /**
     * Setup:
     *
     * A logged-in user's repository with, added in Triage, the Category Italy, the Location Rome under it pinned at 41.9, 12.5,
     * the Categories Spain and Nordics and the Location Oslo, and, added in Browse, the Location Paris. ROME is added with
     * Browse's view at another pin and at the top level, and SPAIN as a Category with Browse's view.
     *
     * Assertions:
     *
     * Both adds succeed like any other, and each success detail says the row was adopted and names it as stored. Rome's also
     * names Italy, the Category it is in, for the list to expand. Rome keeps its pin and its Category, and neither it, Italy nor
     * Spain is triaged any more. No row was added.
     *
     * Edge cases:
     *
     * A name a triaged row holds is still refused where nothing adopts it, each time in words that name the Triaged Location or
     * the Triaged Category: a Category added in Browse under Oslo's name, a Location added in Triage under it, and Paris renamed
     * to it answer their forms with the error, as does a Location added in Browse under Nordics' name. Oslo and Nordics stay
     * triaged. Spain's name, once Spain is adopted, is refused with no word of Triage.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val locations = testApp.service.location
        val italy = locations.addCategory("Italy", fromTriage = true)
        val rome = locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId), fromTriage = true)
        val spain = locations.addCategory("Spain", fromTriage = true)
        val oslo = locations.addLocation("Oslo", 59.9, 10.7, fromTriage = true)
        val nordics = locations.addCategory("Nordics", fromTriage = true)
        val parisLocation = locations.addLocation("Paris", 48.85, 2.35)
        val before = locations.getAll.size
        val view = Api.Field.Search.VIEW
        def send(method: requests.Requester, path: String, json: ujson.Obj) = method(
          s"$host/htmx/location/r/$repoId/$path",
          headers = jsonHeaders,
          data = json.toString,
          cookies = testContext.cookies,
          check = false)
        def place(name: String, opened: String) =
          ujson.Obj("name" -> name, "latitude" -> "1.5", "longitude" -> "2.5", "categoryId" -> "", view -> opened)

        val adoptedLocation = send(requests.post, "add", place("ROME", Const.Search.View.DEFAULT))

        adoptedLocation.statusCode shouldBe 200
        adoptedLocation.text() shouldBe ""
        successDetail(adoptedLocation)(Api.Field.ADOPTED).bool shouldBe true
        successDetail(adoptedLocation)(Api.Field.ADDED_NAME).str shouldBe "Rome"
        successDetail(adoptedLocation)(Api.Field.Location.CATEGORY_ID).str shouldBe italy.persistedId
        val stored = locations.getById(rome.persistedId)
        stored.latitude shouldBe Some(41.9)
        stored.longitude shouldBe Some(12.5)
        stored.categoryId shouldBe Some(italy.persistedId)
        stored.isTriaged shouldBe false
        locations.getById(italy.persistedId).isTriaged shouldBe false

        val adoptedCategory =
          send(requests.post, "add-category", ujson.Obj("name" -> "SPAIN", view -> Const.Search.View.DEFAULT))

        adoptedCategory.statusCode shouldBe 200
        adoptedCategory.text() shouldBe ""
        successDetail(adoptedCategory)(Api.Field.ADOPTED).bool shouldBe true
        successDetail(adoptedCategory)(Api.Field.ADDED_NAME).str shouldBe "Spain"
        locations.getById(spain.persistedId).isTriaged shouldBe false
        locations.getAll.size shouldBe before

        val otherKind = send(requests.post, "add-category", ujson.Obj("name" -> "oslo", view -> Const.Search.View.DEFAULT))
        val inTriage = send(requests.post, "add", place("OSLO", Const.Search.View.TRIAGE))
        val renamed = send(requests.put, "rename", ujson.Obj("id" -> parisLocation.persistedId, "name" -> "oslo"))
        for ((response, form) <- List(otherKind -> "addCategory", inTriage -> "addLocation", renamed -> "renameLocation"))
          withClue(s"[$form]: ") {
            validation(response, form)
            response.text() should include(Const.Msg.Err.LOCATION_NAME_TRIAGED)
          }

        val overCategory = send(requests.post, "add", place("nordics", Const.Search.View.DEFAULT))
        validation(overCategory, "addLocation")
        overCategory.text() should include(Const.Msg.Err.CATEGORY_NAME_TRIAGED)

        val overAdopted = send(requests.post, "add", place("spain", Const.Search.View.DEFAULT))
        validation(overAdopted, "addLocation")
        (overAdopted.text() should not).include("Triaged")

        locations.getById(oslo.persistedId).isTriaged shouldBe true
        locations.getById(nordics.persistedId).isTriaged shouldBe true
        locations.getById(parisLocation.persistedId).name shouldBe "Paris"
        locations.getAll.size shouldBe before
    }
  }

  test("The Location dialogs include Triaged Categories and Locations when triaged items are visible") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Category Italy, of Browse, holding Rome, added in Browse; the Category Japan, added
     * in Triage, holding Kyoto, added in Triage; and Pier, added in Triage, at the top level. Each dialog that offers a list is
     * requested with no view, with Browse's, with `triaged=true` and with Triage's view.
     *
     * Assertions:
     *
     * Opened with no view or with Browse's alone, each dialog offers Italy alone as a Category, and the Set location dialog Rome
     * alone as a Location, and no form carries the triaged field. Opened with `triaged=true` or with Triage's view, they offer
     * both Categories, and Rome, Kyoto and Pier, and each form carries the hidden triaged field. A refused submit that carries
     * the field answers the form with the triaged ones offered and the field kept; one without it offers them no more than its
     * dialog did.
     *
     * Edge cases:
     *
     * The Move dialog of Kyoto opened with the triaged ones shows its triaged Category selected. `triaged=false` is treated like
     * no `triaged`, and a non-boolean `triaged` is a 400. The Add location dialog opened in Triage keeps Triage's view field
     * beside the triaged one.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val locations = testApp.service.location
        val italy = locations.addCategory("Italy")
        val rome = locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId))
        val japan = locations.addCategory("Japan", fromTriage = true)
        val kyoto = locations.addLocation("Kyoto", 35.0, 135.8, Some(japan.persistedId), fromTriage = true)
        val pier = locations.addLocation("Pier", 1, 2, fromTriage = true)
        val (view, triaged) = (Api.Field.Search.VIEW, Api.Field.Search.TRIAGED)
        val triagedField = s"""type="hidden" name="$triaged" value="true""""

        def dialog(path: String, params: Map[String, String]): requests.Response =
          requests.get(
            s"$host/htmx/location/r/$repoId/dialogs/$path",
            params = params,
            cookies = testContext.cookies,
            check = false)
        def send(method: String, path: String, json: ujson.Obj): requests.Response =
          requests.send(method)(
            s"$host/htmx/location/r/$repoId/$path",
            headers = jsonHeaders,
            data = json.toString,
            cookies = testContext.cookies,
            check = false)

        /** The IDs a form's select offers, its choices of none left out */
        def offered(html: String): Set[String] =
          """<option value="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toSet - Api.Field.Location.NONE

        val moveRome = Map("id" -> rome.persistedId)
        val categories = Set(italy.persistedId, japan.persistedId)
        val everything = categories ++ Set(rome, kyoto, pier).map(_.persistedId)
        val hiding = List(Map.empty[String, String], Map(view -> Const.Search.View.DEFAULT), Map(triaged -> "false"))
        val showing = List(
          Map(triaged -> "true"),
          Map(view -> Const.Search.View.TRIAGE),
          Map(view -> Const.Search.View.DEFAULT, triaged -> "true"))

        for (params <- hiding) withClue(s"$params: ") {
          for ((path, extra) <- List("add-location" -> Map.empty[String, String], "move-location" -> moveRome)) {
            val form = dialog(path, params ++ extra).text()
            offered(form) shouldBe Set(italy.persistedId)
            (form should not).include(s"""name="$triaged"""")
          }
          val membership = dialog("set-location", params).text()
          offered(membership) shouldBe Set(italy.persistedId, rome.persistedId)
          (membership should not).include(s"""name="$triaged"""")
        }
        for (params <- showing) withClue(s"$params: ") {
          for ((path, extra) <- List("add-location" -> Map.empty[String, String], "move-location" -> moveRome)) {
            val form = dialog(path, params ++ extra).text()
            offered(form) shouldBe categories
            form should include(triagedField)
          }
          val membership = dialog("set-location", params).text()
          offered(membership) shouldBe everything
          membership should include("Japan › Kyoto")
          membership should include(triagedField)
        }

        val moveKyoto = dialog("move-location", Map("id" -> kyoto.persistedId, triaged -> "true")).text()
        moveKyoto should include(s"""value="${japan.persistedId}" selected""")
        dialog("add-location", Map(view -> Const.Search.View.TRIAGE)).text() should include(viewField(Const.Search.View.TRIAGE))
        for (
          (path, extra) <- List(
            "add-location" -> Map.empty[String, String],
            "move-location" -> moveRome,
            "set-location" -> Map.empty[String, String])
        )
          withClue(s"[$path]: ")(dialog(path, extra + (triaged -> "maybe")).statusCode shouldBe 400)

        // Each refusal: a blank name, a Location given as the Category, and no selection
        val refusals = List(
          ("POST", "add", "addLocation", ujson.Obj("name" -> " ", "latitude" -> "1", "longitude" -> "2"), categories),
          ("PUT", "move", "moveLocation", ujson.Obj("id" -> rome.persistedId, "categoryId" -> pier.persistedId), categories),
          ("PUT", "assets", "setLocation", ujson.Obj("targetId" -> rome.persistedId, "assetIds" -> ""), everything)
        )
        for ((method, path, form, json, whole) <- refusals) withClue(s"[$path]: ") {
          val hidden = send(method, path, json)
          validation(hidden, form)
          if (form == "setLocation") plain(hidden.text()) should include(Const.Msg.Err.ASSET_SELECTION_REQUIRED)
          offered(hidden.text()) shouldBe whole.intersect(Set(italy.persistedId, rome.persistedId))
          (hidden.text() should not).include(s"""name="$triaged"""")

          json(triaged) = "true"
          val shown = send(method, path, json)
          validation(shown, form)
          offered(shown.text()) shouldBe whole
          shown.text() should include(triagedField)
        }
    }
  }

  /** A live asset in the folder, created without an import */
  private def asset(folder: Folder, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(
      testContext.makeAsset(repository = Some(testContext.repositories.head), folder = Some(folder), isTriaged = isTriaged))

  /** The submit of the Set location dialog, in the first repository */
  private def putAssets(host: String, body: ujson.Obj): requests.Response =
    requests.put(
      s"$host/htmx/location/r/${testContext.repositories.head.persistedId}/assets",
      headers = jsonHeaders,
      data = body.toString,
      cookies = testContext.cookies,
      check = false
    )

  private val search = Api.Field.Search
  private val ofBrowse: (String, ujson.Value) = search.VIEW -> Const.Search.View.DEFAULT
  private val ofTriage: (String, ujson.Value) = search.VIEW -> Const.Search.View.TRIAGE

  test("Adding search results to the requested Location skips the Exclusions") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and one in Triage, the Location
     * "Lisbon", which holds one of the three, the Location "Porto", and the Triaged Locations "Faro" and "Sintra". Each submit
     * carries a search and the Location as `targetId`, as the dialog of a whole search sends them.
     *
     * Assertions:
     *
     * The add of Trips in Browse to Lisbon, one of the three excluded, adds the one other asset that was not a member, and the
     * success detail is the number added, with an Undo unless that is 0. The add to Faro adds the three and takes Faro into
     * Browse; the one of Trips in Triage to Sintra adds the triaged asset alone and leaves Sintra triaged.
     *
     * Edge cases:
     *
     * Repeating the add reports 0. A search narrowed to the Location Lisbon takes its assets out of it and into Porto, the
     * target.
     */
    testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val List(first, second, third) = List.fill(3)(asset(trips))
    val triaged = asset(trips, isTriaged = true)
    val locations = testApp.service.location
    val lisbon = locations.addLocation("Lisbon", 38.7, -9.1).persistedId
    val porto = locations.addLocation("Porto", 41.1, -8.6).persistedId
    val faro = locations.addLocation("Faro", 37.0, -7.9, fromTriage = true).persistedId
    val sintra = locations.addLocation("Sintra", 38.8, -9.4, fromTriage = true).persistedId
    locations.setLocation(lisbon, Set(first.persistedId))

    withServer(App) {
      host =>
        def added(response: requests.Response): Int = {
          response.statusCode shouldBe 200
          response.text() shouldBe ""
          val detail = successDetail(response)
          val added = detail("set").num.toInt
          detail.obj.contains("undo") shouldBe added > 0
          added
        }
        def inTrips(view: (String, ujson.Value), target: String, others: (String, ujson.Value)*) =
          ujson.Obj(
            view,
            (others :+ (search.FOLDER_ID -> ujson.Str(trips.persistedId)) :+ (Api.Field.TARGET_ID -> ujson.Str(target)))*)

        val toLisbon = inTrips(ofBrowse, lisbon, Api.Field.EXCEPT_IDS -> third.persistedId)
        added(putAssets(host, toLisbon)) shouldBe 1
        locations.getAssetIds(lisbon) shouldBe Set(first.persistedId, second.persistedId)
        added(putAssets(host, toLisbon)) shouldBe 0

        added(putAssets(host, ujson.Obj(ofBrowse, search.LOCATION_ID -> lisbon, Api.Field.TARGET_ID -> porto))) shouldBe 2
        locations.getAssetIds(porto) shouldBe Set(first.persistedId, second.persistedId)
        locations.getAssetIds(lisbon) shouldBe empty

        added(putAssets(host, inTrips(ofBrowse, faro))) shouldBe 3
        locations.getById(faro).isTriaged shouldBe false
        added(putAssets(host, inTrips(ofTriage, sintra))) shouldBe 1
        locations.getAssetIds(sintra) shouldBe Set(triaged.persistedId)
        locations.getById(sintra).isTriaged shouldBe true
    }
  }

  test("Set creates a Location for picked assets and for a whole search without the Exclusions") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and one in Triage, the Category
     * "Portugal" and the Triaged Location "Sintra". Each submit has an empty `targetId` with a name and a pin, for picked assets
     * or a search of Trips, from Browse or from Triage.
     *
     * Assertions:
     *
     * Each creates the Location, trimmed, in the Category sent, with the picked assets or those that match but the Exclusion. The
     * success detail has the numbers, the Location as stored, that it was created and an Undo. Only those submitted from Triage
     * are triaged.
     *
     * Edge cases:
     *
     * Sintra's name from Browse sets the asset to Sintra, and the detail says that it was adopted. An existing Location is set
     * although the fields of a new one are sent with it, blank, and the detail says neither.
     */
    testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val List(first, second, third) = List.fill(3)(asset(trips))
    val triaged = asset(trips, isTriaged = true)
    val locations = testApp.service.location
    val portugal = locations.addCategory("Portugal").persistedId
    val sintra = locations.addLocation("Sintra", 38.8, -9.4, fromTriage = true).persistedId

    withServer(App) {
      host =>
        def picked(view: (String, ujson.Value), asset: Asset) = ujson.Obj(view, Api.Field.ASSET_IDS -> asset.persistedId)
        def inTrips(view: (String, ujson.Value)) = ujson.Obj(view, search.FOLDER_ID -> trips.persistedId)
        def set(
            subject: ujson.Obj,
            name: String,
            categoryId: String = "",
            targetId: String = "",
            pin: (String, String) = ("41.15", "-8.61")) = {
          subject.value ++= ujson
            .Obj(
              Api.Field.TARGET_ID -> targetId,
              "name" -> name,
              "latitude" -> pin._1,
              "longitude" -> pin._2,
              "categoryId" -> categoryId)
            .value
          val response = putAssets(host, subject)
          response.statusCode shouldBe 200
          response.text() shouldBe ""
          val detail = successDetail(response)
          detail.obj.remove("undo") should not be empty
          detail
        }
        def answer(name: String, set: Int, replaced: Int, created: Boolean = false, adopted: Boolean = false): ujson.Obj = {
          val location = locations.getAll.find(_.name == name).get
          ujson.Obj(
            "set" -> set,
            "replaced" -> replaced,
            "locationId" -> location.persistedId,
            "name" -> name,
            "categoryId" -> location.categoryId.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
            "created" -> created,
            "adopted" -> adopted
          )
        }
        def assetsIn(name: String): Set[String] = locations.getAssetIds(locations.getAll.find(_.name == name).get.persistedId)

        set(picked(ofBrowse, first), " Porto ", portugal) shouldBe answer("Porto", set = 1, replaced = 0, created = true)
        assetsIn("Porto") shouldBe Set(first.persistedId)
        val porto = locations.getAll.find(_.name == "Porto").get
        (porto.categoryId, porto.latitude, porto.longitude) shouldBe (Some(portugal), Some(41.15), Some(-8.61))

        val butThird = inTrips(ofBrowse)
        butThird(Api.Field.EXCEPT_IDS) = third.persistedId
        set(butThird, "Braga") shouldBe answer("Braga", set = 2, replaced = 1, created = true)
        assetsIn("Braga") shouldBe Set(first.persistedId, second.persistedId)

        set(picked(ofTriage, triaged), "Faro") shouldBe answer("Faro", set = 1, replaced = 0, created = true)
        set(inTrips(ofTriage), "Lagos") shouldBe answer("Lagos", set = 1, replaced = 1, created = true)
        assetsIn("Lagos") shouldBe Set(triaged.persistedId)
        locations.getAll.filter(_.isTriaged).map(_.name).toSet shouldBe Set("Sintra", "Faro", "Lagos")

        set(picked(ofBrowse, third), "SINTRA", portugal) shouldBe answer("Sintra", set = 1, replaced = 0, adopted = true)
        locations.getById(sintra).isTriaged shouldBe false

        val existing = set(picked(ofBrowse, third), name = "", targetId = porto.persistedId, pin = ("", ""))
        existing shouldBe answer("Porto", set = 1, replaced = 1)
    }
  }

  test("None in the Set location dialog clears the Location of picked assets and of a whole search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding two assets in Porto and one in Braga. Each submit has the
     * dialog's None as its target, for a picked asset or a search of Trips with an Exclusion.
     *
     * Assertions:
     *
     * The assets named or matched are in no Location, and the Exclusion stays in its own. The success detail counts those that
     * had one and has an Undo, which puts them back.
     *
     * Edge cases:
     *
     * Clearing an asset that has no Location counts none and has no Undo.
     */
    testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val List(first, second, third) = List.fill(3)(asset(trips))
    val locations = testApp.service.location
    val List(porto, braga) = List("Porto", "Braga").map(locations.addLocation(_, 41.15, -8.61).persistedId)
    locations.setLocation(porto, Set(first.persistedId, second.persistedId))
    locations.setLocation(braga, Set(third.persistedId))
    def held = List(porto, braga).map(locations.getAssetIds)

    withServer(App) {
      host =>
        def clear(subject: ujson.Obj): (Int, Option[String]) = {
          subject(Api.Field.TARGET_ID) = Api.Field.Location.NONE
          val response = putAssets(host, subject)
          response.statusCode shouldBe 200
          val detail = successDetail(response)
          (detail("cleared").num.toInt, detail.obj.get("undo").map(_.str))
        }

        val picked = ujson.Obj(ofBrowse, Api.Field.ASSET_IDS -> first.persistedId)
        val (cleared, _) = clear(picked)
        cleared shouldBe 1
        held shouldBe List(Set(second.persistedId), Set(third.persistedId))
        clear(picked) shouldBe (0, None)

        val search =
          ujson.Obj(ofBrowse, Api.Field.Search.FOLDER_ID -> trips.persistedId, Api.Field.EXCEPT_IDS -> second.persistedId)
        val (matched, undo) = clear(search)
        matched shouldBe 1
        held shouldBe List(Set(second.persistedId), Set.empty)

        val undone = requests.post(
          s"$host/api/undo/r/${testContext.repository.persistedId}",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.Obj("undo" -> undo.get).toString,
          cookies = testContext.cookies
        )
        ujson.read(undone.text())("isUndone").bool shouldBe true
        held shouldBe List(Set(second.persistedId), Set(third.persistedId))
    }
  }

  test("A rejected attempt to add search results to a Location preserves the search, Exclusions and count in the form") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, the Category "Portugal", the Location
     * "Lisbon" in it and the Triaged Location "Faro", and a second repository with the Location "Elsewhere". Each submit carries
     * a search of Trips with an Exclusion.
     *
     * Assertions:
     *
     * An invalid ID, an unknown one, the other repository's and a Category each replace the submitted form with one that shows
     * the error, and add nothing. Its hidden fields are only the submitted filters and Exclusion, and it still asks whether to
     * set the Location of 2 assets without mentioning the Exclusion. Its select, still `targetId`, offers Lisbon by its path, a
     * new Location, and Faro too for a search that shows the triaged items.
     *
     * Edge cases:
     *
     * A search of Triage, which holds no asset of Trips, says there is nothing to set, with no action. No form names the other
     * repository's Location.
     */
    val repo = testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val matched = List.fill(3)(asset(trips))
    val locations = testApp.service.location
    val portugal = locations.addCategory("Portugal")
    val lisbon = locations.addLocation("Lisbon", 38.7, -9.1, Some(portugal.persistedId)).persistedId
    val faro = locations.addLocation("Faro", 37.0, -7.9, fromTriage = true).persistedId
    val theirs = testContext.persistRepository()
    testApp.service.repository.switchContextToRepository(theirs)
    val elsewhere = locations.addLocation("Elsewhere", 3, 4).persistedId
    testApp.service.repository.switchContextToRepository(repo)

    withServer(App) {
      host =>
        val carried = Map(
          search.VIEW -> Const.Search.View.DEFAULT,
          search.FOLDER_ID -> trips.persistedId,
          Api.Field.EXCEPT_IDS -> matched.head.persistedId)
        def refused(target: String, fields: Map[String, String]): String = {
          val body = fields + (Api.Field.TARGET_ID -> target)
          val response = putAssets(host, ujson.Obj.from(body.view.mapValues(ujson.Str(_))))
          response.headers("hx-retarget") shouldBe Seq("this")
          response.text() should include("""id="setLocation"""")
          response.text() shouldNot include("Elsewhere")
          response.text()
        }
        val before = testContext.rowsOf(repo)

        val showing = carried + (search.TRIAGED -> "true")
        for (
          target <- List("bad-id", UUID.randomUUID.toString, elsewhere, portugal.persistedId);
          (fields, offered) <- List(carried -> Set(lisbon), showing -> Set(lisbon, faro))
        ) withClue(s"[$target], $fields: ") {
          val form = refused(target, fields)
          form should include("""class="error"""")
          plain(form) should startWith("Set the Location of all 2 assets?")
          hiddenFieldsOf(form) should have size fields.size
          hiddenFieldsOf(form).toMap shouldBe fields
          offeredIn(selectIn(form, Api.Field.TARGET_ID)).toSet shouldBe offered ++ Set(Api.Field.Location.NONE, "")
          form should include("Portugal › Lisbon")
        }

        val nothing = refused("bad-id", carried + (search.VIEW -> Const.Search.View.TRIAGE))
        plain(nothing) shouldBe "There is nothing to set."
        nothing shouldNot include("<button")
        testContext.rowsOf(repo) shouldBe before
    }
  }

  test("A refused new Location answers with its form as sent, for picked assets and for a whole search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse, the Category "Portugal" and the
     * Location "Lisbon". The new Location "Porto" is sent with an empty `targetId`, a pin and the Category: from Triage over two
     * picked assets, from Browse over the two with the field that says that the form states a number, and over a search of Trips
     * with an Exclusion.
     *
     * Assertions:
     *
     * A blank name, Lisbon's in another case, no pin and a Category that is gone each answer with the submitted form: a new
     * Location still chosen, the fields of one showing, and the name, pin and Category as sent. The error is at the refused
     * field, which takes the focus. The hidden fields are those sent, the forms that stated a number state 2, and no row changes.
     *
     * Edge cases:
     *
     * The Category that is gone is not offered, so none is chosen.
     */
    val repo = testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val matched = List.fill(3)(asset(trips)).map(_.persistedId)
    val portugal = testApp.service.location.addCategory("Portugal").persistedId
    testApp.service.location.addLocation("Lisbon", 38.7, -9.1)

    val picked = Map(Api.Field.ASSET_IDS -> matched.tail.mkString(","))
    val inTriage = Map(search.VIEW -> Const.Search.View.TRIAGE, search.TRIAGED -> "true")
    val inBrowse = Map(search.VIEW -> Const.Search.View.DEFAULT)
    val searched = inBrowse ++ Map(search.FOLDER_ID -> trips.persistedId, Api.Field.EXCEPT_IDS -> matched.head)
    val subjects =
      List((picked ++ inTriage) -> false, (picked ++ inBrowse + (Api.Field.IS_COUNTED -> "true")) -> true, searched -> true)

    val sent = Map("name" -> "Porto", "latitude" -> "41.15", "longitude" -> "-8.61", "categoryId" -> portugal)
    val (atName, atCategory, atMap) = (1, 2, 3)
    val refusals = List(
      (Map("name" -> ""), atName, "#field-name"),
      (Map("name" -> "LISBON"), atName, "#field-name"),
      (Map("categoryId" -> UUID.randomUUID.toString), atCategory, "#field-categoryId"),
      (Map("latitude" -> "", "longitude" -> ""), atMap, "#locationEditorMap")
    )

    withServer(App) {
      host =>
        val before = testContext.rowsOf(repo)
        for ((subject, isCounted) <- subjects; (refused, at, focus) <- refusals) withClue(s"$subject, $refused: ") {
          val fields = sent ++ refused
          val body = subject ++ fields + (Api.Field.TARGET_ID -> "")
          val response = putAssets(host, ujson.Obj.from(body.view.mapValues(ujson.Str(_))))
          validation(response, "setLocation")
          val form = response.text()

          plain(form).startsWith("Set the Location of all 2 assets?") shouldBe isCounted
          hiddenFieldsOf(form).toMap shouldBe subject
          chosenIn(selectIn(form, Api.Field.TARGET_ID)) shouldBe Some("")
          showsNewFields(form) shouldBe true
          for (name <- List("name", "latitude", "longitude")) withClue(s"$name: ") {
            form should include.regex(s"""name="$name"[^>]*value="${fields(name)}"""")
          }
          chosenIn(selectIn(form, "categoryId")) shouldBe Some(if (at == atCategory) "" else portugal)

          val parts = form.split("""id="locationFields"|for="field-categoryId"|class="location-editor-fields"""").toList
          parts.map(errorsIn(_).size) shouldBe List.tabulate(4)(part => if (part == at) 1 else 0)
          form should include(s"""data-app-dialog-autofocus-selector="$focus"""")
          testContext.rowsOf(repo) shouldBe before
        }
    }
  }

  test("With no Location to offer, the Set location dialog opens on the fields of a new one") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Category "Italy" and no Location, and then with the Location "Rome".
     *
     * Assertions:
     *
     * With no Location the select offers a new one alone, the fields of a new one show, the name takes the focus, and Set is
     * enabled. With Rome the select offers it, then None, before a new one, shows it and takes the focus, and the fields are
     * hidden.
     */
    testContext.persistRepository()
    login()
    testApp.service.location.addCategory("Italy")

    withServer(App) {
      host =>
        def opensWith(offered: List[String], focus: String, showsNew: Boolean): Unit = {
          val form = requests
            .get(
              s"$host/htmx/location/r/${testContext.repository.persistedId}/dialogs/set-location",
              cookies = testContext.cookies,
              check = false)
            .text()
          offeredIn(selectIn(form, Api.Field.TARGET_ID)) shouldBe offered
          chosenIn(selectIn(form, Api.Field.TARGET_ID)) shouldBe offered.headOption
          showsNewFields(form) shouldBe showsNew
          form should include(s"""data-app-dialog-autofocus-selector="$focus"""")
          form should include("""<button type="submit" class="action-button primary">Set</button>""")
        }

        opensWith(List(""), "#field-name", showsNew = true)
        val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5).persistedId
        opensWith(List(rome, Api.Field.Location.NONE, ""), "#field-targetId", showsNew = false)
    }
  }

  /** Whether the fields of a new Location are in the Set location form, and not hidden */
  private def showsNewFields(form: String): Boolean =
    """id="locationFields"([^>]*)>""".r.findFirstMatchIn(form).exists(tag => !tag.group(1).contains("hidden"))

  test("Adding assets to a Location requires either picked assets or a valid search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding two assets, and the Location "Lisbon". Each body would add to
     * Lisbon if its error were ignored.
     *
     * Assertions:
     *
     * None of these changes a row. A body with picked assets and any search field (its Exclusions or a filter) is a plain-text
     * 400 that names both. A malformed search is a plain-text 400: no view, the Trash's, an unknown subset, a Location or an
     * Exclusion that is not an ID, and a missing or non-text target. So are picked assets with no target. A description is a
     * plain-text 409 that says why, not an error of the Location. A body with neither is refused as a search with no view.
     *
     * Edge cases:
     *
     * The hidden `view` and `triaged` fields of the dialog of picked assets say where it was opened and are not search fields:
     * picked assets sent with them are added.
     */
    val repo = testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val picked = asset(trips)
    asset(trips)
    val lisbon = testApp.service.location.addLocation("Lisbon", 38.7, -9.1).persistedId

    withServer(App) {
      host =>
        val before = testContext.rowsOf(repo)
        def refused(body: Map[String, ujson.Value], status: Int): String = {
          val response = putAssets(host, ujson.Obj.from(body))
          response.statusCode shouldBe status
          response.headers("content-type").head should startWith("text/plain")
          testContext.rowsOf(repo) shouldBe before
          response.text()
        }

        val ofPicked = Map[String, ujson.Value](
          Api.Field.TARGET_ID -> lisbon,
          Api.Field.ASSET_IDS -> picked.persistedId,
          ofBrowse,
          search.TRIAGED -> "true")
        val ofSearch =
          List[(String, ujson.Value)](
            search.LOCATION_ID -> lisbon,
            Api.Field.EXCEPT_IDS -> picked.persistedId,
            search.FOLDER_ID -> trips.persistedId,
            search.ALBUM_ID -> "")
        for (field <- ofSearch) withClue(s"beside $field: ") {
          refused(ofPicked + field, 400) should include(Api.Field.ASSET_IDS)
        }

        val valid = Map[String, ujson.Value](ofBrowse, search.FOLDER_ID -> trips.persistedId, Api.Field.TARGET_ID -> lisbon)
        val malformed = List[Map[String, ujson.Value]](
          valid - search.VIEW,
          valid + (search.VIEW -> Const.Search.View.TRASHBIN),
          valid + (search.SUBSET -> "everything"),
          valid + (search.LOCATION_ID -> ","),
          valid + (Api.Field.EXCEPT_IDS -> "not-an-id"),
          valid - Api.Field.TARGET_ID,
          valid + (Api.Field.TARGET_ID -> 5)
        )
        for (body <- malformed) withClue(s"$body: ")(refused(body, 400))

        refused(valid - search.FOLDER_ID + (search.DESCRIBE -> "a dog on a beach"), 409) shouldBe
          Const.Msg.Err.WHOLE_SEARCH_DESCRIBED

        refused(ofPicked - Api.Field.ASSET_IDS - search.VIEW, 400) should include(search.VIEW)
        refused(ofPicked - Api.Field.TARGET_ID, 400) should include(Api.Field.TARGET_ID)

        // The rest of either body above is valid
        successDetail(putAssets(host, ujson.Obj.from(ofPicked)))("set").num shouldBe 1
        successDetail(putAssets(host, ujson.Obj.from(valid)))("set").num shouldBe 1
    }
  }

  private def viewField(view: String): String = s"""type="hidden" name="${Api.Field.Search.VIEW}" value="$view""""

  /** The JSON a dialog operation's success adds to its declared detail */
  private def successDetail(response: requests.Response): ujson.Value =
    ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)

  test("Missing or malformed action IDs return 400, and another Library's Location IDs return 404 for dialogs and mutations") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second repository holding the Location "Elsewhere".
     *
     * Assertions:
     *
     * A rename or move with an empty or malformed ID is a 400. Every dialog and mutation addressed to the other repository's
     * Location is a 404 and leaves it unchanged.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()
    withServer(App) {
      host =>
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val foreign = testApp.service.location.addLocation("Elsewhere", 3, 4)
        testApp.service.repository.switchContextToRepository(repo)
        for (action <- List("rename", "move"); id <- List("", "bad-id")) {
          withClue(s"$action with id '$id': ") {
            val response = requests.put(
              s"$host/htmx/location/r/$repoId/$action",
              headers = jsonHeaders,
              data = ujson.Obj("id" -> id, "name" -> "Changed").toString,
              cookies = testContext.cookies,
              check = false
            )
            response.statusCode shouldBe 400
          }
        }
        for (dialog <- List("rename-location", "delete-location", "move-location")) {
          withClue(s"$dialog: ") {
            requests
              .get(
                s"$host/htmx/location/r/$repoId/dialogs/$dialog",
                params = Map("id" -> foreign.persistedId),
                cookies = testContext.cookies,
                check = false)
              .statusCode shouldBe 404
          }
        }
        for (action <- List("rename", "move")) {
          withClue(s"$action: ") {
            requests
              .put(
                s"$host/htmx/location/r/$repoId/$action",
                headers = jsonHeaders,
                data = ujson.Obj("id" -> foreign.persistedId, "name" -> "Changed").toString,
                cookies = testContext.cookies,
                check = false
              )
              .statusCode shouldBe 404
          }
        }
        requests
          .delete(
            s"$host/htmx/location/r/$repoId/",
            params = Map("id" -> foreign.persistedId),
            cookies = testContext.cookies,
            check = false)
          .statusCode shouldBe 404
        testApp.service.repository.switchContextToRepository(otherRepo)
        testApp.service.location.getById(foreign.persistedId).name shouldBe "Elsewhere"
    }
  }

  test("Location action routes require authentication") {

    /**
     * Setup:
     *
     * A repository, and a client that has not logged in and accepts JSON, so it gets a 401 instead of a redirect to the login
     * page.
     *
     * Assertions:
     *
     * The Locations tab, every Location dialog and every Location action answer 401.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val headers = Map("Accept" -> "application/json")
    withServer(App) {
      host =>
        List(
          "tab",
          "dialogs/add-location",
          "dialogs/add-category",
          "dialogs/rename-location",
          "dialogs/delete-location",
          "dialogs/move-location",
          "dialogs/set-location"
        ).foreach {
          path =>
            withClue(s"GET $path: ") {
              requests
                .get(s"$host/htmx/location/r/$repoId/$path", params = Map("id" -> repoId), headers = headers, check = false)
                .statusCode shouldBe 401
            }
        }
        List("add", "add-category").foreach {
          path =>
            withClue(s"POST $path: ") {
              requests.post(s"$host/htmx/location/r/$repoId/$path", headers = headers, check = false).statusCode shouldBe 401
            }
        }
        List("rename", "move", "assets").foreach {
          path =>
            withClue(s"PUT $path: ") {
              requests.put(s"$host/htmx/location/r/$repoId/$path", headers = headers, check = false).statusCode shouldBe 401
            }
        }
        requests
          .delete(s"$host/htmx/location/r/$repoId/", params = Map("id" -> repoId), headers = headers, check = false)
          .statusCode shouldBe 401
    }
  }

  private def locationRowsUrl(host: String): String = s"$host/htmx/location/r/${testContext.repositories.head.persistedId}/rows"

  /** The Location row of the asset's cell in a page of results */
  private def cellRowOf(page: String, asset: Asset): String = divIn(cellsOf(List(page), asset).head, """<div class="location"""")

  test("The Location rows route returns each asset's grid row or a hidden empty one") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Category "Italy" holding the Location "Rome", and the top-level Location "Alba". An
     * asset in Rome, one in Alba, one in no Location, and an asset of another Library in a Location of its own. Their Location
     * rows are requested together, with an unknown ID and one of the IDs twice.
     *
     * Assertions:
     *
     * The answer holds an entry for each asset asked for, once, keyed by its ID in `data-app-asset-id`, in the order of the IDs,
     * and nothing else. The entry of an asset in a Location holds the same Location row as its cell in Browse's results, which
     * names its Location. Every other entry holds the hidden, empty row of an asset in no Location.
     *
     * Edge cases:
     *
     * The asset in no Location, the other Library's and the unknown ID each have the hidden empty row. An empty list of IDs is
     * answered with no entry.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val locations = testApp.service.location
        val italy = locations.addCategory("Italy")
        val rome = locations.addLocation("Rome", 1, 2, Some(italy.persistedId))
        val alba = locations.addLocation("Alba", 1, 2)
        val inRome = testContext.insertAssetAt(rome)
        val inAlba = testContext.insertAssetAt(alba)
        val inNone = testContext.insertAsset()
        val grid = requests.get(s"$host/htmx/search/r/$repoId", cookies = testContext.cookies).text()

        val mine = testContext.repository
        val otherLibrary = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherLibrary)
        val foreign = testContext.insertAssetAt(locations.addLocation("Elsewhere", 3, 4), repository = Some(otherLibrary))
        testApp.service.repository.switchContextToRepository(mine)
        val unknownId = UUID.randomUUID.toString

        val hiddenEmpty = List(inNone, foreign).map(_.persistedId) :+ unknownId
        val asked = List(inRome, inAlba).map(_.persistedId) ++ hiddenEmpty
        val entries = rowEntriesOf(rowsOf(locationRowsUrl(host), asked :+ inRome.persistedId))
        entries.map(_._1) shouldBe asked.sorted

        val held = entries.map((id, row) => id -> row.trim).toMap
        for ((asset, name) <- List(inRome -> "Rome", inAlba -> "Alba")) withClue(s"${asset.fileName}: ") {
          held(asset.persistedId) shouldBe cellRowOf(grid, asset)
          held(asset.persistedId) should include(name)
        }
        for (id <- hiddenEmpty) withClue(s"$id: ")(held(id) shouldBe cellRowOf(grid, inNone))

        rowEntriesOf(rowsOf(locationRowsUrl(host), Nil)) shouldBe Nil
    }
  }

  test("The Location rows route accepts only a list of up to 500 asset UUIDs") {

    /**
     * Setup:
     *
     * A logged-in user's repository. Requests for the Location rows of 500 unknown IDs and of 501, and requests that are not an
     * array of UUIDs under `assetIds`.
     *
     * Assertions:
     *
     * The 500 each get an entry. The 501, a request with no `assetIds`, one whose `assetIds` is not an array, one with a non-UUID
     * entry, a body that is not JSON, and a form are each refused with a 400 in plain text.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val ids = List.fill(Const.Search.MAX_ROW_ASSETS + 1)(UUID.randomUUID.toString)
        Const.Search.MAX_ROW_ASSETS shouldBe 500

        rowEntriesOf(rowsOf(locationRowsUrl(host), ids.tail)).size shouldBe 500

        val refused = List(
          "501" -> rowsOf(locationRowsUrl(host), ids),
          "no assetIds" -> postRows(locationRowsUrl(host), "{}"),
          "assetIds no array" -> postRows(locationRowsUrl(host), ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> ids.head))),
          "an entry no UUID" -> rowsOf(locationRowsUrl(host), List(ids.head, "not-a-uuid")),
          "no JSON" -> postRows(locationRowsUrl(host), "assetIds=" + ids.head),
          "a form" -> postRows(locationRowsUrl(host), "assetIds=" + ids.head, contentType = "application/x-www-form-urlencoded")
        )
        for ((what, response) <- refused) withClue(s"$what: ") {
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
        }
    }
  }

  test("The Location rows route allows any User but no Guests") {

    /**
     * Setup:
     *
     * A Library with an asset in the Location "Alba", and two accounts logged in to it: a Guest and a User holding no Permission.
     *
     * Assertions:
     *
     * The Guest gets a plain-text 403. The User gets the asset's Location row, which names Alba.
     */
    val library = testContext.persistRepository()
    val asset = testContext.insertAssetAt(testApp.service.location.addLocation("Alba", 1, 2))

    withServer(App) {
      host =>
        val url = locationRowsUrl(host)
        val guest = rowsOf(url, List(asset.persistedId), sessionOf(host, library, AccountType.Guest, Permissions.none))
        guest.statusCode shouldBe 403
        guest.headers("content-type").head should include("text/plain")

        val user = sessionOf(host, library, AccountType.User, Permissions.none)
        val member = rowEntriesOf(rowsOf(url, List(asset.persistedId), user))
        member.map(_._1) shouldBe List(asset.persistedId)
        member.head._2 should include("Alba")
    }
  }
}
