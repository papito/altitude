package altitude.core.controller

import altitude.test.Markup.chosenIn
import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.offeredIn
import altitude.test.Markup.plain
import altitude.test.Markup.valuesOf
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.Album
import altitude.core.models.Asset
import altitude.core.models.Folder

@DoNotDiscover class AlbumActionControllerTests extends ControllerTestCore {
  private val jsonHeaders = Map("Content-Type" -> "application/json")

  /** A refused submission answers with the dialog's form carrying an error, replacing the submitted form in place */
  private def validation(response: requests.Response, form: String): Unit = {
    response.statusCode shouldBe 200
    response.headers("hx-retarget") shouldBe Seq("this")
    response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
    response.text() should include(s"""id="$form"""")
    response.text() should include("""class="error"""")
  }

  test("The Albums tab and its dialogs render") {

    /**
     * Setup:
     *
     * A logged-in account and a Library containing the album "holiday".
     *
     * Assertions:
     *
     * The Albums tab provides the list, action and empty-state hosts for the client. The add, rename and delete dialogs render,
     * and the latter two identify the album.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val album: Album = testApp.service.album.add("holiday")

        val tab = requests.get(s"$host/htmx/album/r/$repoId/tab", cookies = testContext.cookies, check = false)
        tab.statusCode shouldBe 200
        tab.text() should include("""id="albumList"""")
        // The add controls are built client-side into these hosts
        tab.text() should include("""id="albumActions"""")
        tab.text() should include("""id="noAlbums"""")

        val add = requests.get(s"$host/htmx/album/r/$repoId/dialogs/add-album", cookies = testContext.cookies, check = false)
        add.statusCode shouldBe 200
        add.text() should include("""id="addAlbum"""")

        val rename = requests.get(
          s"$host/htmx/album/r/$repoId/dialogs/rename-album",
          params = Map("id" -> album.persistedId),
          cookies = testContext.cookies,
          check = false)
        rename.statusCode shouldBe 200
        rename.text() should include("""id="renameAlbum"""")
        rename.text() should include(album.name)

        val delete = requests.get(
          s"$host/htmx/album/r/$repoId/dialogs/delete-album",
          params = Map("id" -> album.persistedId),
          cookies = testContext.cookies,
          check = false)
        delete.statusCode shouldBe 200
        delete.text() should include("""id="deleteAlbum"""")
        delete.text() should include(album.name)
    }
  }

  test("Adding an album succeeds, and a validation error replaces the dialog form in place") {

    /**
     * Setup:
     *
     * A logged-in user's repository with no albums.
     *
     * Assertions:
     *
     * A valid name creates the album, trimmed, with an empty response. A blank or duplicate name creates nothing and answers with
     * the add form carrying the error, in place of the submitted one.
     *
     * Edge cases:
     *
     * A name that differs from an existing one only by case is a duplicate.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        def post(name: String) = requests.post(
          s"$host/htmx/album/r/$repoId/add",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Album.NAME -> name)),
          cookies = testContext.cookies,
          check = false
        )

        val created = post("  Holiday ")
        created.statusCode shouldBe 200
        created.text() shouldBe ""
        testApp.service.album.getAll.map(_.name) shouldEqual List("Holiday")

        val blank = post("")
        blank.statusCode shouldBe 200
        blank.headers("hx-retarget") shouldBe Seq("this")
        blank.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
        blank.text() should include("""id="addAlbum"""")
        blank.text() should include("""class="error"""")

        val duplicate = post("holiday")
        duplicate.headers("hx-retarget") shouldBe Seq("this")
        duplicate.text() should include("""class="error"""")
        testApp.service.album.getAll.length shouldBe 1
    }
  }

  test("An album can be renamed and deleted") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one album, "before".
     *
     * Assertions:
     *
     * A rename persists the new name, a blank name answers with the rename form carrying the error, and a delete removes the
     * album and names an Undo in its success detail.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val album: Album = testApp.service.album.add("before")

        val renamed = requests.put(
          s"$host/htmx/album/r/$repoId/rename",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Album.NAME -> "after", Api.Field.ID -> album.persistedId)),
          cookies = testContext.cookies,
          check = false
        )
        renamed.statusCode shouldBe 200
        (testApp.service.album.getById(album.persistedId): Album).name shouldEqual "after"

        val invalid = requests.put(
          s"$host/htmx/album/r/$repoId/rename",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Album.NAME -> "", Api.Field.ID -> album.persistedId)),
          cookies = testContext.cookies,
          check = false
        )
        invalid.headers("hx-retarget") shouldBe Seq("this")
        invalid.text() should include("""id="renameAlbum"""")
        invalid.text() should include("""class="error"""")

        val deleted = requests.delete(
          s"$host/htmx/album/r/$repoId/",
          params = Map("id" -> album.persistedId),
          cookies = testContext.cookies,
          check = false)
        deleted.statusCode shouldBe 200
        ujson.read(deleted.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head).obj.keySet shouldBe Set("undo")
        testApp.service.album.getAll shouldEqual List()
    }
  }

  test("Renaming an album with a missing or malformed ID returns a plain-text 400 and leaves the album unchanged") {

    /**
     * Setup:
     *
     * A Library with one album, "before". A rename to a valid name is sent with no ID, with an empty ID and with an ID that is no
     * UUID.
     *
     * Assertions:
     *
     * Each response is a plain-text 400, not the rename form, and the album keeps its name.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val album: Album = testApp.service.album.add("before")
        val named = ujson.Obj(Api.Field.Album.NAME -> "after")

        for (id <- List(None, Some(""), Some("bad-id"))) withClue(s"ID $id: ") {
          val body = ujson.Obj.from(named.value ++ id.map(Api.Field.ID -> ujson.Str(_)))
          val response = requests.put(
            s"$host/htmx/album/r/$repoId/rename",
            headers = jsonHeaders,
            data = ujson.write(body),
            cookies = testContext.cookies,
            check = false)

          response.statusCode shouldBe 400
          response.headers("content-type") shouldBe Seq("text/plain")
        }

        (testApp.service.album.getById(album.persistedId): Album).name shouldBe "before"
    }
  }

  test("An album name that fails validation after NFC normalization re-renders the form with its error") {

    /**
     * Setup:
     *
     * A Library with an album and a submitted name of 250 U+FB2C characters, which expands to 750 in NFC.
     *
     * Assertions:
     *
     * Add and rename both replace the submitted form with the too-long error. The original album remains the only one.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    val max = Api.Constraints.MAX_ALBUM_NAME_LENGTH
    // U+FB2C is a composition exclusion: three code points in NFC
    val name = "\uFB2C" * max

    withServer(App) {
      host =>
        val album: Album = testApp.service.album.add("before")
        val added = requests.post(
          s"$host/htmx/album/r/$repoId/add",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Album.NAME -> name)),
          cookies = testContext.cookies,
          check = false
        )
        val renamed = requests.put(
          s"$host/htmx/album/r/$repoId/rename",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Album.NAME -> name, Api.Field.ID -> album.persistedId)),
          cookies = testContext.cookies,
          check = false
        )

        for ((response, formId) <- List(added -> "addAlbum", renamed -> "renameAlbum")) withClue(s"[$formId]: ") {
          response.statusCode shouldBe 200
          response.headers("hx-retarget") shouldBe Seq("this")
          response.text() should include(s"""id="$formId"""")
          response.text() should include(Const.Msg.Err.VALUE_TOO_LONG.format(max))
        }

        testApp.service.album.getAll.map(_.name) shouldEqual List("before")
    }
  }

  test("The Add to album dialog lists the albums and offers a new one") {

    /**
     * Setup:
     *
     * A logged-in user's repository, first with no albums, then with the albums "holiday" and "beach".
     *
     * Assertions:
     *
     * The dialog lists every album, its name in `data-name`, then the new album option. With albums, the album select takes the
     * focus and the new name field is hidden; with none, the new name field shows and takes the focus.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        def dialog() = {
          val response =
            requests.get(s"$host/htmx/album/r/$repoId/dialogs/add-to-album", cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          response.text()
        }

        val empty = dialog()
        empty should include("""id="addToAlbum"""")
        empty should include(s"""data-app-modal-title="${Const.UI.ADD_TO_ALBUM_DIALOG_TITLE}"""")
        empty should include(Const.UI.NEW_ALBUM_OPTION)
        empty should include("""data-app-dialog-autofocus-selector="#field-newAlbumName"""")
        (empty should not).include("""id="newAlbum" hidden""")

        testApp.service.album.add("holiday")
        testApp.service.album.add("beach")

        val listed = dialog()
        listed should include("""data-name="holiday"""")
        listed should include("""data-name="beach"""")
        listed should include(Const.UI.NEW_ALBUM_OPTION)
        listed should include("""data-app-dialog-autofocus-selector="#field-targetId"""")
        listed should include("""id="newAlbum" hidden""")
    }
  }

  test("The album options match the typed text, and offer to create an album when none has that name") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the albums "Trip 10", "Trip 2", "Holiday" and "Rome -2024", and a second repository with
     * the album "Elsewhere".
     *
     * Assertions:
     *
     * With nothing typed, the route offers every album by name, in natural order. Typed text keeps the albums that match it. When
     * no album has the typed name, the last option has an empty ID and carries that name, trimmed.
     *
     * Edge cases:
     *
     * A name that differs only by case is taken, and one that reads as a search with an exclusion still finds its album. An album
     * of the other repository takes no name. A name that an album cannot have is not offered. The option to create comes after
     * the first 50 matches.
     */
    val repo = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        testApp.service.repository.switchContextToRepository(testContext.persistRepository())
        testApp.service.album.add("Elsewhere")
        testApp.service.repository.switchContextToRepository(repo)
        val names = List("Trip 10", "Trip 2", "Holiday", "Rome -2024")
        val idOf = names.map(name => name -> testApp.service.album.add(name).persistedId).toMap

        def offered(typed: String): List[(String, String)] = {
          val response = requests.get(
            s"$host/htmx/album/r/${repo.persistedId}/options",
            params = Map("q" -> typed),
            headers = Map("Accept-Encoding" -> "identity"),
            cookies = testContext.cookies,
            check = false
          )
          response.statusCode shouldBe 200
          valuesOf(response.text(), "data-option-own-name").zip(valuesOf(response.text(), "data-option-id"))
        }
        def albums(names: String*): List[(String, String)] = names.toList.map(name => name -> idOf(name))
        def create(name: String): (String, String) = name -> ""

        val tooLong = "a" * (Api.Constraints.MAX_ALBUM_NAME_LENGTH + 1)
        for (
          (typed, expected) <- List(
            "" -> albums("Holiday", "Rome -2024", "Trip 2", "Trip 10"),
            "  " -> albums("Holiday", "Rome -2024", "Trip 2", "Trip 10"),
            " tri " -> (albums("Trip 2", "Trip 10") :+ create("tri")),
            "hOLIDAY" -> albums("Holiday"),
            "rome -2024" -> albums("Rome -2024"),
            "elsewhere" -> List(create("elsewhere")),
            "<b>\"Sea\" & sun</b>" -> List(create("<b>\"Sea\" & sun</b>")),
            tooLong -> Nil,
            "sea\u0007side" -> Nil
          )
        ) withClue(s"[$typed]: ") {
          offered(typed) shouldBe expected
        }

        for (number <- 1 to Const.Search.MAX_FILTER_OPTIONS + 1) testApp.service.album.add(s"Walk $number")
        val capped = offered("walk")
        capped.size shouldBe Const.Search.MAX_FILTER_OPTIONS + 1
        capped.last shouldBe create("walk")
    }
  }

  test("The selection is added to an album, or to a new album the dialog creates") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the album "Holiday" and two imported assets, and a second repository with the album
     * "Elsewhere". The selection is a comma-separated `assetIds` field, as the dialog posts it.
     *
     * Assertions:
     *
     * Adding to an album writes the memberships, and the success detail reports the count added, the album's ID and name, and
     * that no album was created. A name with no album ID creates that album, trimmed, with the selection. A refused submission
     * answers with the form carrying the error and changes nothing.
     *
     * Edge cases:
     *
     * A repeated add reports 0. Refused: a new name taken in another case, neither an album nor a name, a malformed album or
     * asset ID, an empty selection, the other repository's album.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val foreign: Album = testApp.service.album.add("Elsewhere")
        testApp.service.repository.switchContextToRepository(repo)

        val album: Album = testApp.service.album.add("Holiday")
        val first = testContext.persistAsset(repository = Some(repo))
        val second = testContext.persistAsset(repository = Some(repo))
        val selection = s"${first.persistedId},${second.persistedId}"

        def put(payload: ujson.Obj) = requests.put(
          s"$host/htmx/album/r/$repoId/assets",
          headers = jsonHeaders,
          data = payload.toString,
          cookies = testContext.cookies,
          check = false)
        def detail(response: requests.Response): ujson.Value =
          ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)

        val membership = put(ujson.Obj(Api.Field.TARGET_ID -> album.persistedId, Api.Field.ASSET_IDS -> selection))
        membership.statusCode shouldBe 200
        membership.text() shouldBe ""
        detail(membership)("added").num shouldBe 2
        detail(membership)(Api.Field.Album.ALBUM_ID).str shouldBe album.persistedId
        detail(membership)(Api.Field.Album.NAME).str shouldBe "Holiday"
        detail(membership)("created").bool shouldBe false
        testApp.service.album.getAssetIds(album.persistedId) shouldBe Set(first.persistedId, second.persistedId)

        val repeat = put(ujson.Obj(Api.Field.TARGET_ID -> album.persistedId, Api.Field.ASSET_IDS -> first.persistedId))
        detail(repeat)("added").num shouldBe 0

        val created =
          put(ujson.Obj(Api.Field.TARGET_ID -> "", Api.Field.Album.NAME -> "  Beach ", Api.Field.ASSET_IDS -> selection))
        created.statusCode shouldBe 200
        detail(created)("added").num shouldBe 2
        detail(created)(Api.Field.Album.NAME).str shouldBe "Beach"
        detail(created)("created").bool shouldBe true
        val beachId = detail(created)(Api.Field.Album.ALBUM_ID).str
        testApp.service.album.getAssetIds(beachId) shouldBe Set(first.persistedId, second.persistedId)

        validation(
          put(ujson.Obj(Api.Field.TARGET_ID -> "", Api.Field.Album.NAME -> "holiday", Api.Field.ASSET_IDS -> selection)),
          "addToAlbum")
        validation(
          put(ujson.Obj(Api.Field.TARGET_ID -> "", Api.Field.Album.NAME -> " ", Api.Field.ASSET_IDS -> selection)),
          "addToAlbum")
        validation(put(ujson.Obj(Api.Field.TARGET_ID -> "bad-id", Api.Field.ASSET_IDS -> selection)), "addToAlbum")
        validation(put(ujson.Obj(Api.Field.TARGET_ID -> album.persistedId, Api.Field.ASSET_IDS -> "bad-id")), "addToAlbum")
        validation(put(ujson.Obj(Api.Field.TARGET_ID -> album.persistedId, Api.Field.ASSET_IDS -> " , ")), "addToAlbum")
        validation(put(ujson.Obj(Api.Field.TARGET_ID -> foreign.persistedId, Api.Field.ASSET_IDS -> selection)), "addToAlbum")

        testApp.service.album.getAll.map(_.name) shouldEqual List("Beach", "Holiday")
    }
  }

  /** A live asset in the folder, created without an import */
  private def asset(folder: Folder, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(
      testContext.makeAsset(repository = Some(testContext.repositories.head), folder = Some(folder), isTriaged = isTriaged))

  private def idsOf(assets: Asset*): String = assets.map(_.persistedId).mkString(",")

  private def put(host: String, body: ujson.Obj): requests.Response =
    requests.put(
      s"$host/htmx/album/r/${testContext.repositories.head.persistedId}/assets",
      headers = jsonHeaders,
      data = body.toString,
      cookies = testContext.cookies,
      check = false
    )

  private val search = Api.Field.Search
  private val ofBrowse: (String, ujson.Value) = search.VIEW -> Const.Search.View.DEFAULT

  test("Search results can be added to an existing or new album while skipping the Exclusions") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets in Browse and a triaged one, an asset in another
     * folder, and the albums "Holiday", which holds one of the three, and "Portfolio". Each submit carries the search of Trips in
     * Browse and the album as `targetId`, as the dialog of a whole search sends them.
     *
     * Assertions:
     *
     * With one of the three excluded, the add to Holiday adds the one other asset that was not a member, and the success detail
     * reports that count, the album's ID and name, and that no album was created. With an empty album ID and a name, an album of
     * that name, trimmed, is created with the three, and the detail says so.
     *
     * Edge cases:
     *
     * Repeating the add reports 0. A search narrowed to the album Holiday adds its assets to Portfolio, the target. The triaged
     * asset, which no search of Browse matches, and the asset in the other folder are in no album.
     */
    testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val List(first, second, third) = List.fill(3)(asset(trips))
    asset(trips, isTriaged = true)
    asset(testApp.service.folder.add("Scans"))
    val holiday = testApp.service.album.add("Holiday")
    val portfolio = testApp.service.album.add("Portfolio")
    testApp.service.album.addAssets(holiday.persistedId, Set(first.persistedId))

    withServer(App) {
      host =>
        /** The success detail, which names an Undo exactly when assets were added */
        def detailOf(response: requests.Response): ujson.Value = {
          response.statusCode shouldBe 200
          response.text() shouldBe ""
          val detail = ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)
          detail.obj.remove("undo").isDefined shouldBe detail("added").num > 0
          detail
        }
        def detail(album: Album, added: Int, created: Boolean): ujson.Obj =
          ujson.Obj("albumId" -> album.persistedId, "name" -> album.name, "added" -> added, "created" -> created)
        def members(album: Album): Set[String] = testApp.service.album.getAssetIds(album.persistedId)

        def toHoliday = ujson.Obj(
          ofBrowse,
          search.FOLDER_ID -> trips.persistedId,
          Api.Field.EXCEPT_IDS -> third.persistedId,
          Api.Field.TARGET_ID -> holiday.persistedId)
        detailOf(put(host, toHoliday)) shouldBe detail(holiday, added = 1, created = false)
        members(holiday) shouldBe Set(first.persistedId, second.persistedId)
        detailOf(put(host, toHoliday)) shouldBe detail(holiday, added = 0, created = false)

        val created = detailOf(
          put(
            host,
            ujson.Obj(
              ofBrowse,
              search.FOLDER_ID -> trips.persistedId,
              Api.Field.TARGET_ID -> "",
              Api.Field.Album.NAME -> "  Beach ")))
        val beach = testApp.service.album.getAll.find(_.name == "Beach").get
        created shouldBe detail(beach, added = 3, created = true)
        members(beach) shouldBe Set(first, second, third).map(_.persistedId)

        val ofHoliday =
          ujson.Obj(ofBrowse, search.ALBUM_ID -> holiday.persistedId, Api.Field.TARGET_ID -> portfolio.persistedId)
        detailOf(put(host, ofHoliday)) shouldBe detail(portfolio, added = 2, created = false)
        members(portfolio) shouldBe members(holiday)
    }
  }

  test("A rejected attempt to add search results preserves the search, Exclusions, count and target in the form") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding three assets, and the album "Holiday", and a second
     * repository with the album "Elsewhere". Each submit carries the search of Trips with an Exclusion.
     *
     * Assertions:
     *
     * A blank name for a new album, a name taken in another case, an invalid album ID, an unknown album and the other
     * repository's each replace the submitted form with one that shows the error, and create and add nothing. Its hidden fields
     * are still the submitted filters and Exclusion, it still counts 2 assets without mentioning the Exclusion, and its select,
     * still `targetId`, offers Holiday and a new album. A refused name leaves the new album chosen and the name as typed.
     *
     * Edge cases:
     *
     * The count is current: once another asset arrives in Trips it says 3, and with every match excluded the form says there is
     * nothing to add and has no action. No form names the other repository's album.
     */
    val repo = testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val matched = List.fill(3)(asset(trips))
    val holiday = testApp.service.album.add("Holiday")
    val theirs = testContext.persistRepository()
    testApp.service.repository.switchContextToRepository(theirs)
    val elsewhere = testApp.service.album.add("Elsewhere")
    testApp.service.repository.switchContextToRepository(repo)

    withServer(App) {
      host =>
        val carried = Map(
          search.VIEW -> Const.Search.View.DEFAULT,
          search.FOLDER_ID -> trips.persistedId,
          Api.Field.EXCEPT_IDS -> matched.head.persistedId)
        def refused(target: String, name: String = "", fields: Map[String, String] = carried): String = {
          val body = fields ++ Map(Api.Field.TARGET_ID -> target, Api.Field.Album.NAME -> name)
          val response = put(host, ujson.Obj.from(body.view.mapValues(ujson.Str(_))))
          response.headers("hx-retarget") shouldBe Seq("this")
          response.text() should include("""id="addToAlbum"""")
          response.text()
        }
        val before = testContext.rowsOf(repo)

        val refusals = List(
          "" -> " ",
          "" -> "holiday",
          "bad-id" -> "",
          UUID.randomUUID.toString -> "",
          elsewhere.persistedId -> ""
        )
        for ((target, name) <- refusals) withClue(s"[$target], [$name]: ") {
          val form = refused(target, name)
          form should include("""class="error"""")
          plain(form) should include("2 assets")
          hiddenFieldsOf(form).toMap shouldBe carried
          form should include(s"""name="${Api.Field.TARGET_ID}"""")
          offeredIn(form) shouldBe List(holiday.persistedId, "")
          form shouldNot include("Elsewhere")
          if (target.isEmpty) {
            chosenIn(form) shouldBe Some("")
            form should include(s"""value="${name.trim}"""")
          }
        }

        asset(trips)
        plain(refused("", "holiday")) should include("3 assets")
        val nothing = refused("", "holiday", carried + (Api.Field.EXCEPT_IDS -> idsOf(testContext.assets*)))
        plain(nothing) shouldBe "There is nothing to add."
        nothing shouldNot include("<button")

        testApp.service.album.getAll.map(album => album.name -> album.numOfAssets) shouldBe List("Holiday" -> 0)
        before("album") shouldBe testContext.rowsOf(repo)("album")
    }
  }

  test("Adding assets to an album requires either picked assets or a valid search") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" holding two assets, and the album "Holiday". Each body could create
     * the album "Fallback" or add to Holiday if its error were ignored.
     *
     * Assertions:
     *
     * None of these changes a row. A body with picked assets and any search field (the view, the target, the Exclusions or a
     * filter), whatever its value, is a plain-text 400 that names both. A malformed search is a plain-text 400: a missing,
     * unknown, non-text or Trash view, an unknown subset, a non-text folder, a Person or an Exclusion that is not an ID, and a
     * missing or non-text album. A description is a plain-text 409 that says why. A body with neither is refused as a search with
     * no view.
     *
     * Edge cases:
     *
     * An empty `assetIds` beside a search counts as both, not as a search alone. A body that is not a JSON object is a 400.
     */
    val repo = testContext.persistRepository()
    login()
    val trips = testApp.service.folder.add("Trips")
    val picked = asset(trips)
    asset(trips)
    val holiday = testApp.service.album.add("Holiday").persistedId

    withServer(App) {
      host =>
        val before = testContext.rowsOf(repo)
        def refused(body: ujson.Obj, status: Int): String = {
          val response = put(host, body)
          response.statusCode shouldBe status
          response.headers("content-type").head should startWith("text/plain")
          testContext.rowsOf(repo) shouldBe before
          response.text()
        }

        // Names Holiday as the form of picked assets does, and a new album in case Holiday's ID is ignored
        def named = ujson.Obj(Api.Field.TARGET_ID -> holiday, Api.Field.Album.NAME -> "Fallback")
        val ofSearch: List[(String, ujson.Value)] = List(
          ofBrowse,
          search.VIEW -> "",
          search.VIEW -> ujson.Null,
          search.ALBUM_ID -> holiday,
          Api.Field.EXCEPT_IDS -> picked.persistedId,
          Api.Field.EXCEPT_IDS -> "",
          search.FOLDER_ID -> trips.persistedId,
          search.LOCATION_ID -> "",
          search.TRIAGED -> "true"
        )
        for (ids <- List(picked.persistedId, ""); (field, value) <- ofSearch) withClue(s"[$ids] beside $field=$value: ") {
          val both = named
          both(Api.Field.ASSET_IDS) = ids
          both(field) = value
          refused(both, 400) should include(Api.Field.ASSET_IDS)
        }

        val valid = Map[String, ujson.Value](
          ofBrowse,
          search.FOLDER_ID -> trips.persistedId,
          Api.Field.TARGET_ID -> "",
          Api.Field.Album.NAME -> "Fallback")
        val malformed = List[Map[String, ujson.Value]](
          valid - search.VIEW,
          valid + (search.VIEW -> "nowhere"),
          valid + (search.VIEW -> 5),
          valid + (search.VIEW -> Const.Search.View.TRASHBIN),
          valid + (search.SUBSET -> "everything"),
          valid + (search.FOLDER_ID -> 5),
          valid + (search.PERSON_ID -> ""),
          valid + (Api.Field.EXCEPT_IDS -> "not-an-id"),
          valid - Api.Field.TARGET_ID,
          valid + (Api.Field.TARGET_ID -> 5)
        )
        for (body <- malformed) withClue(s"$body: ")(refused(ujson.Obj.from(body), 400))

        val described: Map[String, ujson.Value] = valid - search.FOLDER_ID + (search.DESCRIBE -> "a dog on a beach")
        refused(ujson.Obj.from(described), 409) shouldBe Const.Msg.Err.WHOLE_SEARCH_DESCRIBED

        refused(named, 400) should include(search.VIEW)

        for (body <- List("[]", "no JSON")) withClue(s"[$body]: ") {
          requests
            .put(
              s"$host/htmx/album/r/${repo.persistedId}/assets",
              headers = jsonHeaders,
              data = body,
              cookies = testContext.cookies,
              check = false)
            .statusCode shouldBe 400
        }

        // The rest of the search's body above is valid
        put(host, ujson.Obj.from(valid)).statusCode shouldBe 200
        testApp.service.album.getAll.map(album => album.name -> album.numOfAssets) shouldBe List("Fallback" -> 2, "Holiday" -> 0)
    }
  }

  test("The Add to album routes require authentication") {

    /**
     * Setup:
     *
     * A repository, and a client that accepts JSON and has not logged in, so it gets a 401 instead of a login redirect.
     *
     * Assertions:
     *
     * The Add to album dialog and the membership action answer 401.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val headers = Map("Accept" -> "application/json")

    withServer(App) {
      host =>
        requests
          .get(s"$host/htmx/album/r/$repoId/dialogs/add-to-album", headers = headers, check = false)
          .statusCode shouldBe 401
        requests.put(s"$host/htmx/album/r/$repoId/assets", headers = headers, check = false).statusCode shouldBe 401
    }
  }

  test("Every album route that takes an ID returns 404 for unknown albums and albums in another Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second repository of theirs with the album "Eve's album" holding an asset.
     *
     * Assertions:
     *
     * Through the first repository, the rename and delete dialogs and actions answer 404 for an unknown album ID and for "Eve's
     * album", and no answer carries its name. No row of either repository changes.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val eves: Album = testApp.service.album.add("Eve's album")
        val asset = testContext.insertAsset(testContext.makeAsset(repository = Some(otherRepo)))
        testApp.service.album.addAssets(eves.persistedId, Set(asset.persistedId))
        testApp.service.repository.switchContextToRepository(repo)
        val ownBefore = testContext.rowsOf(repo)
        val othersBefore = testContext.rowsOf(otherRepo)

        for (id <- List(java.util.UUID.randomUUID.toString, eves.persistedId)) withClue(s"[$id]: ") {
          val answers = List(
            requests.get(
              s"$host/htmx/album/r/$repoId/dialogs/rename-album",
              params = Map("id" -> id),
              cookies = testContext.cookies,
              check = false),
            requests.get(
              s"$host/htmx/album/r/$repoId/dialogs/delete-album",
              params = Map("id" -> id),
              cookies = testContext.cookies,
              check = false),
            requests.put(
              s"$host/htmx/album/r/$repoId/rename",
              headers = jsonHeaders,
              data = ujson.write(ujson.Obj(Api.Field.Album.NAME -> "Renamed", Api.Field.ID -> id)),
              cookies = testContext.cookies,
              check = false
            ),
            requests.delete(
              s"$host/htmx/album/r/$repoId/",
              params = Map("id" -> id),
              cookies = testContext.cookies,
              check = false)
          )
          for (answer <- answers) {
            answer.statusCode shouldBe 404
            (answer.text() should not).include("Eve")
          }
        }

        testContext.rowsOf(repo) shouldBe ownBefore
        testContext.rowsOf(otherRepo) shouldBe othersBefore
    }
  }
}
