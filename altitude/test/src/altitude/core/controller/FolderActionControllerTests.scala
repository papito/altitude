package altitude.core.controller

import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.radiosIn
import altitude.test.Markup.shown
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ contain, include, not, should, shouldBe }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.Folder
import altitude.core.models.Repository
import altitude.core.util.BatchOp

@DoNotDiscover class FolderActionControllerTests extends ControllerTestCore {

  test("Add folder dialog renders") {

    /**
     * Setup:
     *
     * A logged-in user's repository, with its root folder as the new folder's parent.
     *
     * Assertions:
     *
     * The add folder dialog renders its form.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val response = requests.get(
          s"$host/htmx/folder/r/$repoId/dialogs/add-folder",
          params = Map("parentId" -> testContext.repository.rootFolderId),
          cookies = testContext.cookies,
          check = false
        )

        response.statusCode shouldBe 200
        response.text() should include("""id="addFolder"""")
    }
  }

  test("Rename folder dialog renders") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one folder, "to-rename".
     *
     * Assertions:
     *
     * The rename folder dialog renders its form with the folder's name.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folder: Folder = testApp.service.folder.add("to-rename")

        val response = requests.get(
          s"$host/htmx/folder/r/$repoId/dialogs/rename-folder",
          params = Map("id" -> folder.persistedId),
          cookies = testContext.cookies,
          check = false)

        response.statusCode shouldBe 200
        response.text() should include("""id="renameFolder"""")
        response.text() should include(folder.name)
    }
  }

  test("Delete folder dialog renders") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one folder, "to-delete".
     *
     * Assertions:
     *
     * The delete folder dialog renders and names the folder.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folder: Folder = testApp.service.folder.add("to-delete")

        val response = requests.get(
          s"$host/htmx/folder/r/$repoId/dialogs/delete-folder",
          params = Map("id" -> folder.persistedId),
          cookies = testContext.cookies,
          check = false)

        response.statusCode shouldBe 200
        response.text() should include("""id="deleteFolder"""")
        response.text() should include(folder.name)
    }
  }

  test("The Move to folder dialog of picked assets lists the tree, the Triaged folders where triaged assets are in scope") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" and "Lisbon" in it, the folder "Summer", the Triaged folder "Drafts"
     * and, in the Trash, the folder "Gone". The dialog is opened with no view, with Browse's and with Triage's, and with the
     * triaged items shown and hidden.
     *
     * Assertions:
     *
     * Each is the dialog's form of picked assets, whose hidden `assetIds` the page fills, submitting to the move's route. It
     * offers the root folder, Summer, Trips and Lisbon, none of them chosen. Opened with `triaged=true` or with Triage's view it
     * offers Drafts too, in its place, and carries the hidden triaged field, which no other form does. Every form carries the
     * view it was opened in as a hidden field.
     *
     * Edge cases:
     *
     * Gone is never offered. `triaged=false` reads as none does, and a `triaged` that is no boolean is a 400. The view carried is
     * Browse's for any view but Triage's, and for none.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val trips = folders.add("Trips")
        val lisbon = folders.add("Lisbon", trips.id)
        val summer = folders.add("Summer")
        val drafts = folders.add("Drafts", fromTriage = true)
        testApp.service.library.deleteFolderById(folders.add("Gone").persistedId)

        def dialog(params: (String, String)*): requests.Response =
          folderRoute(requests.get, host, repoId, "dialogs/move-to-folder", params.toMap)
        val inBrowse = Api.Field.Search.VIEW -> Const.Search.View.DEFAULT
        val inTriage = Api.Field.Search.VIEW -> Const.Search.View.TRIAGE
        val withTriaged = Api.Field.Search.TRIAGED -> "true"
        val picked = Api.Field.ASSET_IDS -> ""
        val sorted = List(summer, trips, lisbon)

        for (
          (params, offered, fields) <- List(
            (Nil, sorted, List(picked, inBrowse)),
            (List(inBrowse), sorted, List(picked, inBrowse)),
            (List(Api.Field.Search.VIEW -> "bogus"), sorted, List(picked, inBrowse)),
            (List(Api.Field.Search.TRIAGED -> "false"), sorted, List(picked, inBrowse)),
            (List(withTriaged), drafts :: sorted, List(picked, inBrowse, withTriaged)),
            (List(inBrowse, withTriaged), drafts :: sorted, List(picked, inBrowse, withTriaged)),
            (List(inTriage), drafts :: sorted, List(picked, inTriage, withTriaged))
          )
        ) withClue(s"$params: ") {
          val response = dialog(params*)
          response.statusCode shouldBe 200
          val form = shown(response.text())
          form should include("""id="moveToFolder"""")
          form should include(s"""data-app-modal-title="${Const.UI.MOVE_ASSETS_DIALOG_TITLE}"""")
          form should include(s"""hx-post="${BatchOp.Move.submitUrl(repoId)}"""")
          hiddenFieldsOf(form) shouldBe fields
          radiosIn(form) shouldBe repo.rootFolderId :: offered.map(_.persistedId)
          (form should not).include(" checked")
          (form should not).include("of these results")
        }

        dialog(Api.Field.Search.TRIAGED -> "maybe").statusCode shouldBe 400
    }
  }

  test("Add folder validation error replaces the dialog form in place") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a blank folder name added under the root folder.
     *
     * Assertions:
     *
     * The answer is the add form carrying the error, in place of the submitted one.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val payload = ujson.Obj(
          Api.Field.Folder.NAME -> "",
          Api.Field.Folder.PARENT_ID -> testContext.repository.rootFolderId
        )

        val response = requests.post(
          s"$host/htmx/folder/r/$repoId/add",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(payload),
          cookies = testContext.cookies,
          check = false
        )

        response.statusCode shouldBe 200
        response.headers("hx-retarget") shouldBe Seq("this")
        response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
        response.text() should include("""id="addFolder"""")
        response.text() should include("""class="error"""")
    }
  }

  test("Rename folder validation error replaces the dialog form in place") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one folder, "to-rename", renamed to a blank name.
     *
     * Assertions:
     *
     * The answer is the rename form carrying the error, in place of the submitted one.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folder: Folder = testApp.service.folder.add("to-rename")
        val payload = ujson.Obj(
          Api.Field.Folder.NAME -> "",
          Api.Field.ID -> folder.persistedId
        )

        val response = requests.put(
          s"$host/htmx/folder/r/$repoId/rename",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(payload),
          cookies = testContext.cookies,
          check = false
        )

        response.statusCode shouldBe 200
        response.headers("hx-retarget") shouldBe Seq("this")
        response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
        response.text() should include("""id="renameFolder"""")
        response.text() should include("""class="error"""")
    }
  }

  test("A folder name the service refuses once in NFC replaces the dialog form in place, with the error") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one folder, "to-rename". A name of 250 U+FB2C is added and renamed to: 250 characters as
     * typed, which passes the form's length check, and 750 in NFC.
     *
     * Assertions:
     *
     * Each answer is its dialog's form carrying the too-long error, in place of the submitted one, and no folder is added or
     * renamed.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    val max = Api.Constraints.MAX_FOLDER_NAME_LENGTH
    // U+FB2C is a composition exclusion: three code points in NFC
    val name = "\uFB2C" * max

    withServer(App) {
      host =>
        val folder: Folder = testApp.service.folder.add("to-rename")
        val added = folderRoute(
          requests.post,
          host,
          repoId,
          "add",
          body =
            Some(ujson.Obj(Api.Field.Folder.NAME -> name, Api.Field.Folder.PARENT_ID -> testContext.repository.rootFolderId)))
        val renamed = folderRoute(
          requests.put,
          host,
          repoId,
          "rename",
          body = Some(ujson.Obj(Api.Field.Folder.NAME -> name, Api.Field.ID -> folder.persistedId)))

        for ((response, formId) <- List(added -> "addFolder", renamed -> "renameFolder")) withClue(s"[$formId]: ") {
          response.statusCode shouldBe 200
          response.headers("hx-retarget") shouldBe Seq("this")
          response.text() should include(s"""id="$formId"""")
          response.text() should include(Const.Msg.Err.VALUE_TOO_LONG.format(max))
        }

        testApp.service.folder.getById(folder.persistedId).name shouldBe "to-rename"
        testApp.service.folder.getTree().children.map(_.name) shouldBe List("to-rename")
    }
  }

  test("The add folder dialog carries the view it was opened in as a hidden field, Browse's for any view but Triage") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and the add folder dialog requested for the root folder with each view.
     *
     * Assertions:
     *
     * Requested with Triage's view, the form's hidden view field is Triage's. A blank name submitted with that field answers the
     * form with the field still Triage's.
     *
     * Edge cases:
     *
     * Requested with Browse's view, the Trash's, an unknown view or none, the field is Browse's.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        def dialog(view: Option[String]): String = {
          val params = Map("parentId" -> repo.rootFolderId) ++ view.map(Api.Field.Search.VIEW -> _)
          val response = folderRoute(requests.get, host, repoId, "dialogs/add-folder", params)
          response.statusCode shouldBe 200
          response.text()
        }

        dialog(Some(Const.Search.View.TRIAGE)) should include(viewField(Const.Search.View.TRIAGE))

        for (view <- List(Some(Const.Search.View.DEFAULT), Some(Const.Search.View.TRASHBIN), Some("bogus"), None))
          withClue(s"[$view]: ") {
            dialog(view) should include(viewField(Const.Search.View.DEFAULT))
          }

        val refused = folderRoute(
          requests.post,
          host,
          repoId,
          "add",
          body = Some(
            ujson.Obj(
              Api.Field.Folder.NAME -> "",
              Api.Field.Folder.PARENT_ID -> repo.rootFolderId,
              Api.Field.Search.VIEW -> Const.Search.View.TRIAGE))
        )

        refused.headers("hx-retarget") shouldBe Seq("this")
        refused.text() should include(viewField(Const.Search.View.TRIAGE))
    }
  }

  test("A folder added from Triage's dialog is a Triaged folder, and one added from any other view is not") {

    /**
     * Setup:
     *
     * A logged-in user's repository. Folders are added under the root with the form's view field set to Triage's, to Browse's, to
     * the Trash's, to an unknown view, to a value that is no text, and left out.
     *
     * Assertions:
     *
     * Each add succeeds with a success detail that says nothing was adopted and names the folder as stored, trimmed. Only the
     * folder added with Triage's view is a Triaged folder.
     *
     * Edge cases:
     *
     * A folder added with Browse's view is not triaged although the body also says that triaged items are shown: the switch plays
     * no part.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        def add(name: String, extra: (String, ujson.Value)*): requests.Response = {
          val body = ujson.Obj(Api.Field.Folder.NAME -> s" $name ", Api.Field.Folder.PARENT_ID -> repo.rootFolderId)
          extra.foreach((field, value) => body(field) = value)
          folderRoute(requests.post, host, repoId, "add", body = Some(body))
        }
        val view = Api.Field.Search.VIEW

        val answers = List(
          "Triage" -> add("Triage", view -> Const.Search.View.TRIAGE),
          "Browse" -> add("Browse", view -> Const.Search.View.DEFAULT, Api.Field.Search.TRIAGED -> "true"),
          "Trash" -> add("Trash", view -> Const.Search.View.TRASHBIN),
          "Unknown" -> add("Unknown", view -> "bogus"),
          "No text" -> add("No text", view -> true),
          "Missing" -> add("Missing")
        )

        for ((name, response) <- answers) withClue(s"[$name]: ") {
          response.statusCode shouldBe 200
          response.text() shouldBe ""
          val detail = successDetail(response)
          detail(Api.Field.ADOPTED).bool shouldBe false
          detail(Api.Field.ADDED_NAME).str shouldBe name
        }

        val triaged = testApp.service.folder.getAll.filter(_.isTriaged).map(_.name)
        triaged shouldBe List("Triage")
        testApp.service.folder.getTree(showTriaged = true).children.map(_.name) shouldBe answers.map(_._1).sorted
    }
  }

  test("Adding in Browse the name of a Triaged folder succeeds, saying the folder was adopted") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folders Trips and Drafts added in Triage and Work added in Browse. TRIPS is added
     * under the root with Browse's view.
     *
     * Assertions:
     *
     * The add succeeds like any other, and its success detail says the folder was adopted and names it as stored, Trips. Trips is
     * no longer a Triaged folder, and no folder was added.
     *
     * Edge cases:
     *
     * A name a Triaged folder holds is still refused where nothing adopts it, each time in words that name the Triaged folder:
     * adding Drafts' name with Triage's view and renaming Work to it answer their forms with the error, and moving a folder named
     * Drafts beside it is a 409 with the same words. Drafts stays triaged.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val trips = folders.add("Trips", fromTriage = true)
        val drafts = folders.add("Drafts", fromTriage = true)
        val work = folders.add("Work")
        val nested = folders.add("Drafts", work.id)
        val before = folders.getAll.size
        def add(name: String, view: String): requests.Response = folderRoute(
          requests.post,
          host,
          repoId,
          "add",
          body = Some(
            ujson
              .Obj(Api.Field.Folder.NAME -> name, Api.Field.Folder.PARENT_ID -> repo.rootFolderId, Api.Field.Search.VIEW -> view))
        )

        val adopted = add("TRIPS", Const.Search.View.DEFAULT)

        adopted.statusCode shouldBe 200
        adopted.text() shouldBe ""
        adopted.headers.get("hx-retarget") shouldBe None
        successDetail(adopted)(Api.Field.ADOPTED).bool shouldBe true
        successDetail(adopted)(Api.Field.ADDED_NAME).str shouldBe "Trips"
        folders.getById(trips.persistedId).isTriaged shouldBe false
        folders.getAll.size shouldBe before

        val addedInTriage = add("drafts", Const.Search.View.TRIAGE)
        val renamed = folderRoute(
          requests.put,
          host,
          repoId,
          "rename",
          body = Some(ujson.Obj(Api.Field.Folder.NAME -> "drafts", Api.Field.ID -> work.persistedId)))
        for ((response, formId) <- List(addedInTriage -> "addFolder", renamed -> "renameFolder")) withClue(s"[$formId]: ") {
          response.statusCode shouldBe 200
          response.headers("hx-retarget") shouldBe Seq("this")
          response.text() should include(s"""id="$formId"""")
          response.text() should include(Const.Msg.Err.FOLDER_NAME_TRIAGED)
        }

        val moved = folderRoute(
          requests.put,
          host,
          repoId,
          "move",
          Map(Api.Field.Folder.MOVED_FOLDER_ID -> nested.persistedId, Api.Field.Folder.NEW_PARENT_ID -> repo.rootFolderId))
        moved.statusCode shouldBe 409
        moved.text() shouldBe Const.Msg.Err.FOLDER_NAME_TRIAGED

        folders.getById(drafts.persistedId).isTriaged shouldBe true
        folders.getById(work.persistedId).name shouldBe "Work"
        folders.getById(nested.persistedId).parentId shouldBe work.persistedId
        folders.getAll.size shouldBe before
    }
  }

  /** The hidden field an add dialog carries its view in */
  private def viewField(view: String): String = s"""type="hidden" name="${Api.Field.Search.VIEW}" value="$view""""

  /** The JSON a dialog operation's success adds to its declared detail */
  private def successDetail(response: requests.Response): ujson.Value =
    ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head)

  /** A request of a folder route, with a JSON body when given */
  private def folderRoute(
      method: requests.Requester,
      host: String,
      repoId: String,
      path: String,
      params: Map[String, String] = Map.empty,
      body: Option[ujson.Obj] = None): requests.Response = {
    val url = s"$host/htmx/folder/r/$repoId/$path"
    body match {
      case Some(json) =>
        method(
          url,
          params = params,
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(json),
          cookies = testContext.cookies,
          check = false)
      case None => method(url, params = params, cookies = testContext.cookies, check = false)
    }
  }

  /** A second repository of the logged-in user's holding the folder "Eve's folder"; the context is `repo` again on return */
  private def othersFolder(repo: Repository): (Repository, Folder) = {
    val otherRepo = testContext.persistRepository()
    testApp.service.repository.switchContextToRepository(otherRepo)
    val folder: Folder = testApp.service.folder.add("Eve's folder")
    testApp.service.repository.switchContextToRepository(repo)
    (otherRepo, folder)
  }

  test("Every folder route that takes a folder ID is a 404 for an unknown ID and for another repository's") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Mine", and a second repository of theirs with the folder "Eve's folder".
     *
     * Assertions:
     *
     * Through the first repository, the rename and delete dialogs and actions, and a move into "Mine", answer 404 for an unknown
     * folder ID and for "Eve's folder", as does moving the second repository's root. No answer carries the other repository's
     * folder name, and no row of either repository changes.
     *
     * Edge cases:
     *
     * Moving "Mine" into "Eve's folder" is a 400, as for an unknown destination.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val mine: Folder = testApp.service.folder.add("Mine")
        val (otherRepo, eves) = othersFolder(repo)
        val unknownId = java.util.UUID.randomUUID.toString
        val ownBefore = testContext.rowsOf(repo)
        val othersBefore = testContext.rowsOf(otherRepo)

        def move(movedId: String, destId: String): requests.Response =
          folderRoute(
            requests.put,
            host,
            repoId,
            "move",
            Map(Api.Field.Folder.MOVED_FOLDER_ID -> movedId, Api.Field.Folder.NEW_PARENT_ID -> destId))

        for (id <- List(unknownId, eves.persistedId)) withClue(s"[$id]: ") {
          val answers = List(
            folderRoute(requests.get, host, repoId, "dialogs/rename-folder", Map("id" -> id)),
            folderRoute(requests.get, host, repoId, "dialogs/delete-folder", Map("id" -> id)),
            folderRoute(
              requests.put,
              host,
              repoId,
              "rename",
              body = Some(ujson.Obj(Api.Field.Folder.NAME -> "Renamed", Api.Field.ID -> id))),
            move(id, mine.persistedId),
            folderRoute(requests.delete, host, repoId, "", Map("id" -> id))
          )
          for (answer <- answers) {
            answer.statusCode shouldBe 404
            (answer.text() should not).include("Eve")
          }
        }

        val othersRoot = move(otherRepo.rootFolderId, mine.persistedId)
        othersRoot.statusCode shouldBe 404
        (othersRoot.text() should not).include("Eve")

        for (destId <- List(unknownId, eves.persistedId)) withClue(s"[$destId]: ") {
          val answer = move(mine.persistedId, destId)
          answer.statusCode shouldBe 400
          (answer.text() should not).include("Eve")
        }

        testContext.rowsOf(repo) shouldBe ownBefore
        testContext.rowsOf(otherRepo) shouldBe othersBefore
    }
  }

  test("A folder is not added under another repository's folder, nor under one that does not exist") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second repository of theirs with the folder "Eve's folder".
     *
     * Assertions:
     *
     * Adding "New" through the first repository under "Eve's folder" or an unknown folder ID answers the add form saying the
     * parent does not exist, naming nothing of the other repository. No row of either repository changes.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val (otherRepo, eves) = othersFolder(repo)
        val ownBefore = testContext.rowsOf(repo)
        val othersBefore = testContext.rowsOf(otherRepo)

        for (parentId <- List(java.util.UUID.randomUUID.toString, eves.persistedId)) withClue(s"[$parentId]: ") {
          val response = folderRoute(
            requests.post,
            host,
            repoId,
            "add",
            body = Some(ujson.Obj(Api.Field.Folder.NAME -> "New", Api.Field.Folder.PARENT_ID -> parentId)))

          response.statusCode shouldBe 200
          response.headers("hx-retarget") shouldBe Seq("this")
          response.text() should include("""id="addFolder"""")
          response.text() should include(Const.Msg.Err.PARENT_FOLDER_NOT_FOUND)
          (response.text() should not).include("Eve")
        }

        testContext.rowsOf(repo) shouldBe ownBefore
        testContext.rowsOf(otherRepo) shouldBe othersBefore
    }
  }

  test("A folder added under a folder in the Trash answers the add form saying so") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips, deleted, as a dialog opened before the delete still offers it.
     *
     * Assertions:
     *
     * Adding "Summer" under Trips answers the add form saying the parent folder is in the Trash, and adds no folder.
     */
    val repo = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        testApp.service.library.deleteFolderById(trips.persistedId)

        val response = folderRoute(
          requests.post,
          host,
          repo.persistedId,
          "add",
          body = Some(ujson.Obj(Api.Field.Folder.NAME -> "Summer", Api.Field.Folder.PARENT_ID -> trips.persistedId)))

        response.statusCode shouldBe 200
        response.headers("hx-retarget") shouldBe Seq("this")
        response.text() should include("""id="addFolder"""")
        response.text() should include(Const.Msg.Err.PARENT_FOLDER_IN_TRASH)
        (testApp.service.folder.getAll.map(_.name) should not).contain("Summer")
    }
  }
}
