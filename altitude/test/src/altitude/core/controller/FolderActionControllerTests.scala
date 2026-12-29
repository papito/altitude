package altitude.core.controller

import altitude.test.Markup.errorsIn
import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.radiosIn
import altitude.test.Markup.shown
import altitude.test.Markup.textFieldIn
import altitude.test.Markup.valuesOf
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ contain, include, not, should, shouldBe }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.Folder
import altitude.core.models.Repository
import altitude.core.models.WatchFolder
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
     * The add folder dialog renders its form with one empty field, which has the focus, and the link that brings more. While a
     * submit is pending, another one is dropped and the form's buttons, including the link, are disabled.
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
        val form = AddForm(response)
        form.fields shouldBe List(NameField(Api.Field.Folder.NAME, "Folder name", "", None))
        form.bringsSeveral shouldBe true
        form.focused shouldBe Api.Field.Folder.NAME
        form.errors shouldBe Nil
        response.text() should include("""hx-sync="drop"""")
        response.text() should include("""hx-disable="findAll button"""")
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

  test("The Move to folder dialog includes Triaged folders when the picked assets' scope includes triaged items") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "Trips" and "Lisbon" in it, the folder "Summer", the Triaged folder "Drafts",
     * the External folder "Archive" with a folder "Scans" in it and, in the Trash, the folder "Gone". The dialog is opened with
     * no view, with Browse's and with Triage's, and with the triaged items shown and hidden.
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
     * Neither Gone, Archive nor Scans is ever offered. `triaged=false` is treated like no `triaged`, and a non-boolean `triaged`
     * is a 400. The view carried is Browse's for no view and for any but Triage's.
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
        val archive = addExternalFolder("Archive")
        folders.ensurePath(archive.folderId, Seq("Scans"), archive.id)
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
        }

        dialog(Api.Field.Search.TRIAGED -> "maybe").statusCode shouldBe 400
    }
  }

  test("Renaming a folder with a missing or malformed ID returns a plain-text 400 and leaves the folder unchanged") {

    /**
     * Setup:
     *
     * A Library with one folder, "to-rename". A rename to a valid name is sent with no ID, with an empty ID and with an ID that
     * is no UUID.
     *
     * Assertions:
     *
     * Each response is a plain-text 400, not the rename form, and the folder keeps its name.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folder: Folder = testApp.service.folder.add("to-rename")
        val named = ujson.Obj(Api.Field.Folder.NAME -> "renamed")

        for (id <- List(None, Some(""), Some("bad-id"))) withClue(s"ID $id: ") {
          val body = ujson.Obj.from(named.value ++ id.map(Api.Field.ID -> ujson.Str(_)))
          val response = folderRoute(requests.put, host, repoId, "rename", body = Some(body))

          response.statusCode shouldBe 400
          response.headers("content-type") shouldBe Seq("text/plain")
        }

        testApp.service.folder.getById(folder.persistedId).name shouldBe "to-rename"
    }
  }

  test("A folder name that fails validation after NFC normalization re-renders the form with its error") {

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

  test("The Add folder dialog submits Triage as its view when opened there and Browse elsewhere") {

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

  test("The Add folder form adds the filled names together up to the field limit") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips. The Add folder form is submitted for Trips with a name in its first
     * field alone; with the additional fields, of which one is filled and the others are empty or blank; and with all five filled
     * and a sixth name beside them, in a field the form does not have.
     *
     * Assertions:
     *
     * Each answers as a success that adopted nothing, and Trips holds the filled names of the form's own fields, trimmed, each a
     * folder: one, two and five.
     *
     * Edge cases:
     *
     * The sixth name is added nowhere.
     */
    val repo = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val trips = folders.add("Trips")
        val forms = List(
          (List("Rome"), Map.empty[String, String], List("Rome")),
          (List("Oslo", "", "   ", " Bern ", ""), Map.empty[String, String], List("Bern", "Oslo")),
          (List("Cork", "Lima", "Nice", "Kyiv", "Riga"), Map("name6" -> "Sixth"), List("Cork", "Kyiv", "Lima", "Nice", "Riga"))
        )

        var held = List.empty[String]
        for ((names, extra, added) <- forms) withClue(s"$names: ") {
          val response = addNames(host, repo.persistedId, trips.persistedId, names, extra)

          response.statusCode shouldBe 200
          response.text() shouldBe ""
          response.headers.get("hx-retarget") shouldBe None
          adoptedIn(response) shouldBe Nil
          held ++= added
          folders.getChildrenRecursive(trips.persistedId).map(_.name).sorted shouldBe held.sorted
        }
        (folders.getAll.map(_.name) should not).contain("Sixth")
    }
  }

  test("An invalid name prevents all folders from being added, and each invalid field shows its own error") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Rome. The Add folder form is submitted for the root folder with refused names
     * among others that could be added.
     *
     * Assertions:
     *
     * Each answer replaces the submitted form, with every submitted name, trimmed, in its own field, and at every refused one its
     * own reason and no other error: a name that a folder there already has, one too long, one with a control character and one
     * that differs from another field's only by case, all in one form. The focus is in the first refused field. No row changes.
     *
     * Edge cases:
     *
     * An empty first name is refused at the first field although others are filled, beside the reason of another refused name.
     */
    val repo = testContext.persistRepository()
    login()
    val max = Api.Constraints.MAX_FOLDER_NAME_LENGTH
    val taken = Const.Msg.Err.FOLDER_NAME_EXISTS
    val refused = List(
      List(
        "Athens" -> None,
        "ROME" -> Some(taken),
        "x" * (max + 1) -> Some(Const.Msg.Err.VALUE_TOO_LONG.format(max)),
        "a\u0007b" -> Some(Const.Msg.Err.CONTROL_CHARACTERS),
        " athens " -> Some(Const.Msg.Err.FOLDER_NAME_REPEATED)
      ),
      List("Athens" -> None, "Oslo" -> None, "" -> None, "rome" -> Some(taken), "" -> None),
      List(
        "" -> Some(Const.Msg.Err.VALUE_TOO_SHORT.format(Api.Constraints.MIN_FOLDER_NAME_LENGTH)),
        "Oslo" -> None,
        "Rome" -> Some(taken),
        "" -> None,
        "" -> None)
    )

    withServer(App) {
      host =>
        testApp.service.folder.add("Rome")
        val before = testContext.rowsOf(repo)

        for (names <- refused) withClue(s"$names: ") {
          val form = AddForm.again(addNames(host, repo.persistedId, repo.rootFolderId, names.map(_._1)))

          form.fields.map(field => field.value -> field.error) shouldBe names.map((name, why) => name.trim -> why)
          form.fields.map(_.name) shouldBe nameFields
          form.errors shouldBe names.flatMap(_._2)
          form.focused shouldBe nameFields(names.indexWhere(_._2.isDefined))
          testContext.rowsOf(repo) shouldBe before
        }
    }
  }

  test("A rejected Add folder form preserves whether the additional fields were expanded") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Rome, the External folder Archive and, in the Trash, the folder Trips. The
     * Add folder form is submitted with an empty first name and no other field, with all five fields empty, and with Rome's name
     * and two additional fields, one of them filled.
     *
     * Assertions:
     *
     * Sent with its first field alone the form comes back with one field and the link to add several. Sent with additional
     * fields, filled or not, it comes back with all five, each with a label of its own, and no link.
     *
     * Edge cases:
     *
     * A refused parent (in the Trash, an External folder's, or not a folder of the repository) has its reason in the form once,
     * not at a name, with the focus in the first field; a name refused with it has its own reason.
     */
    val repo = testContext.persistRepository()
    login()
    val required = Const.Msg.Err.VALUE_TOO_SHORT.format(Api.Constraints.MIN_FOLDER_NAME_LENGTH)
    val labels = List("Folder name", "Folder name 2", "Folder name 3", "Folder name 4", "Folder name 5")

    withServer(App) {
      host =>
        testApp.service.folder.add("Rome")
        val trips = testApp.service.folder.add("Trips")
        testApp.service.library.deleteFolderById(trips.persistedId)
        val archive = addExternalFolder("Archive")
        val before = testContext.rowsOf(repo)
        def answered(names: List[String], parentId: String = repo.rootFolderId): AddForm =
          AddForm.again(addNames(host, repo.persistedId, parentId, names))

        val one = answered(List(""))
        one.fields shouldBe List(NameField(Api.Field.Folder.NAME, "Folder name", "", Some(required)))
        one.bringsSeveral shouldBe true

        for (names <- List(List("", "", "", "", ""), List("Rome", "", "Oslo"))) withClue(s"$names: ") {
          val several = answered(names)
          several.fields.map(_.name) shouldBe nameFields
          several.fields.map(_.label) shouldBe labels
          several.fields.map(_.value) shouldBe names.padTo(nameFields.size, "")
          several.fields.flatMap(_.error).size shouldBe 1
          several.bringsSeveral shouldBe false
        }

        val parents = List(
          trips.persistedId -> Const.Msg.Err.PARENT_FOLDER_IN_TRASH,
          archive.folderId -> Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY,
          java.util.UUID.randomUUID.toString -> Const.Msg.Err.PARENT_FOLDER_NOT_FOUND
        )
        for ((parentId, why) <- parents) withClue(s"$why: ") {
          val refused = answered(List("Athens", "Oslo"), parentId)
          refused.errors shouldBe List(why)
          refused.fields.flatMap(_.error) shouldBe Nil
          refused.fields.map(_.value) shouldBe List("Athens", "Oslo", "", "", "")
          refused.focused shouldBe Api.Field.Folder.NAME

          val both = answered(List("", "Oslo"), parentId)
          both.errors shouldBe List(required, why)
          both.fields.flatMap(_.error) shouldBe List(required)
        }
        testContext.rowsOf(repo) shouldBe before
    }
  }

  test("A non-text name is rejected at its field whether it is the first or an additional name") {

    /**
     * Setup:
     *
     * A logged-in user's repository. The Add folder route is sent names by hand: for each of a number, a truth value, a null, a
     * list and an object, one request with it as the second name beside Oslo, and one with it as the first beside Bern.
     *
     * Assertions:
     *
     * Each answers the form with the missing-name error at that value's field and no other error, and adds nothing.
     */
    val repo = testContext.persistRepository()
    login()
    val noText = List[ujson.Value](5, true, ujson.Null, ujson.Arr("Rome"), ujson.Obj("name" -> "Rome"))

    withServer(App) {
      host =>
        val before = testContext.rowsOf(repo)

        for (value <- noText; sent <- List(List[ujson.Value]("Oslo", value), List[ujson.Value](value, "Bern")))
          withClue(s"$sent: ") {
            val body = ujson.Obj.from(nameFields.zip(sent) :+ (Api.Field.Folder.PARENT_ID -> ujson.Str(repo.rootFolderId)))
            val form = AddForm.again(folderRoute(requests.post, host, repo.persistedId, "add", body = Some(body)))

            form.fields.map(_.error) shouldBe
              sent.map(name => Option.when(name == value)(Const.Msg.Err.VALUE_REQUIRED)).padTo(nameFields.size, None)
            form.errors shouldBe List(Const.Msg.Err.VALUE_REQUIRED)
            testContext.rowsOf(repo) shouldBe before
          }
    }
  }

  test("The Add folder form can reject inputs outside its bounds while another transaction is writing") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Rome and, in the Trash, the folder Trips. A transaction that has added a
     * folder is held open while the Add folder form is submitted with an empty first name: beside Rome's name, for the root
     * folder, and alone, for Trips.
     *
     * Assertions:
     *
     * Each is answered before the transaction ends, with every reason for its refusal: the first for the empty name and Rome's,
     * the second for the empty name and the parent.
     *
     * Edge cases:
     *
     * On SQLite the transaction holds the only writer, so a refusal that began a write would fail after waiting for it.
     */
    val repo = testContext.persistRepository()
    login()
    val required = Const.Msg.Err.VALUE_TOO_SHORT.format(Api.Constraints.MIN_FOLDER_NAME_LENGTH)

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        folders.add("Rome")
        val trips = folders.add("Trips")
        testApp.service.library.deleteFolderById(trips.persistedId)
        def errorsOf(parentId: String, names: String*): List[String] =
          AddForm.again(addNames(host, repo.persistedId, parentId, names)).errors

        testApp.txManager.withTransaction {
          folders.add("Oslo")

          errorsOf(repo.rootFolderId, "", "Rome") shouldBe List(required, Const.Msg.Err.FOLDER_NAME_EXISTS)
          errorsOf(trips.persistedId, "") shouldBe List(required, Const.Msg.Err.PARENT_FOLDER_IN_TRASH)
        }
    }
  }

  test("Adding several folder names reports which Triaged folders were adopted") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Triaged folders Trips and Drafts. The Add folder form is submitted for the root
     * folder with Browse's view and the names DRAFTS, New and trips.
     *
     * Assertions:
     *
     * The success detail names the two adopted folders as they are stored, in the order of the names, and not the new one. All
     * three are folders of Browse.
     */
    val repo = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        for (name <- List("Trips", "Drafts")) folders.add(name, fromTriage = true)

        val response = addNames(
          host,
          repo.persistedId,
          repo.rootFolderId,
          List("DRAFTS", "New", "trips"),
          Map(Api.Field.Search.VIEW -> Const.Search.View.DEFAULT))

        response.statusCode shouldBe 200
        adoptedIn(response) shouldBe List("Drafts", "Trips")
        folders.getTree().children.map(_.name) shouldBe List("Drafts", "New", "Trips")
    }
  }

  test("Only folders added from the Triage dialog are triaged") {

    /**
     * Setup:
     *
     * A logged-in user's repository. Folders are added under the root with the form's view field set to Triage's, to Browse's, to
     * the Trash's, to an unknown view, to a non-text value, and left out.
     *
     * Assertions:
     *
     * Each add succeeds with a success detail that names no adopted folder, and the folder is stored under its name, trimmed.
     * Only the folder added with Triage's view is a Triaged folder.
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
          adoptedIn(response) shouldBe Nil
        }

        val triaged = testApp.service.folder.getAll.filter(_.isTriaged).map(_.name)
        triaged shouldBe List("Triage")
        testApp.service.folder.getTree(showTriaged = true).children.map(_.name) shouldBe answers.map(_._1).sorted
    }
  }

  test("Adding a Triaged folder's name in Browse adopts that folder and reports the adoption") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folders Trips and Drafts added in Triage and Work added in Browse. TRIPS is added
     * under the root with Browse's view.
     *
     * Assertions:
     *
     * The add succeeds like any other, and its success detail names the adopted folder as stored, Trips. Trips is no longer a
     * Triaged folder, and no folder was added.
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
        adoptedIn(adopted) shouldBe List("Trips")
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

  private def viewField(view: String): String = s"""type="hidden" name="${Api.Field.Search.VIEW}" value="$view""""

  /** The names an add of folders answers as adopted, which is all its success detail says */
  private def adoptedIn(response: requests.Response): List[String] = {
    val detail = ujson.read(response.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head).obj
    detail.keySet shouldBe Set(Api.Field.ADOPTED_NAMES)
    detail(Api.Field.ADOPTED_NAMES).arr.map(_.str).toList
  }

  /** A field of a folder's name as a form shows it, with its error when it is marked as invalid */
  private case class NameField(name: String, label: String, value: String, error: Option[String])

  /** What an Add folder form shows, without what its templates hold */
  private class AddForm(html: String) {
    html should include("""id="addFolder"""")

    /** Each in its order, the block of one ending where the next field starts */
    val fields: List[NameField] = html.split("""(?=<input type="text")""").toList.tail.map {
      block =>
        val field = textFieldIn(block)
        def of(attribute: String): String = valuesOf(field, attribute).headOption.getOrElse("")
        NameField(
          of("name"),
          of("aria-label"),
          of("value"),
          Option.when(of("class").split(" ").contains("error"))(errorsIn(block).head))
    }

    val errors: List[String] = errorsIn(html)

    /** Whether it offers the link that brings the additional fields */
    val bringsSeveral: Boolean = html.contains("bringAdditional(")

    val focused: String = {
      val selector = valuesOf(html, "data-app-dialog-autofocus-selector").head
      val tag = s"""<input type="text"[^>]*\\sid="${selector.stripPrefix("#")}"[^>]*>""".r.findFirstIn(html)
      valuesOf(tag.get, "name").head
    }
  }

  private object AddForm {
    def apply(response: requests.Response): AddForm = new AddForm(shown(response.text()))

    /** The form a refused add is answered with, in place of the one sent */
    def again(response: requests.Response): AddForm = {
      response.statusCode shouldBe 200
      response.headers("hx-retarget") shouldBe Seq("this")
      response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
      response.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
      apply(response)
    }
  }

  /** The fields of the names in the Add folder form, the first one and the additional ones */
  private val nameFields: List[String] = Api.Field.Folder.NAME :: Api.Field.Folder.ADDITIONAL_NAMES

  /** Submits the Add folder form with each name in its field: with one name it is the form of one field */
  private def addNames(
      host: String,
      repoId: String,
      parentId: String,
      names: Seq[String],
      extra: Map[String, String] = Map.empty): requests.Response = {
    val sent = nameFields.zip(names).toMap ++ extra + (Api.Field.Folder.PARENT_ID -> parentId)
    folderRoute(requests.post, host, repoId, "add", body = Some(ujson.Obj.from(sent.view.mapValues(ujson.Str(_)))))
  }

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

  test("Every folder route that takes an ID returns 404 for an unknown folder or a folder in another Library") {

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

  test("Adding a folder requires an existing parent in the same Library") {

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

  test("A folder request without a parent or a JSON body is rejected and adds nothing") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and adds that no page sends: with no parent, with one that is not an ID, and with a body
     * that is not JSON.
     *
     * Assertions:
     *
     * The first two answer the add form saying what is wrong with the parent, and the last is a 400. No row changes.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val before = testContext.rowsOf(repo)
        val parents = List(
          ujson.Obj(Api.Field.Folder.NAME -> "New") -> Const.Msg.Err.VALUE_REQUIRED,
          ujson.Obj(Api.Field.Folder.NAME -> "New", Api.Field.Folder.PARENT_ID -> "../etc") -> Const.Msg.Err.VALUE_NOT_A_UUID
        )
        for ((body, message) <- parents) withClue(s"$body: ") {
          val response = folderRoute(requests.post, host, repoId, "add", body = Some(body))
          (response.statusCode, response.headers("hx-retarget")) shouldBe (200, Seq("this"))
          response.text() should include("""id="addFolder"""")
          response.text() should include(message)
        }

        val malformed = requests.post(
          s"$host/htmx/folder/r/$repoId/add",
          headers = Map("Content-Type" -> "application/json"),
          data = "{",
          cookies = testContext.cookies,
          check = false)
        (malformed.statusCode, malformed.text()) shouldBe (400, Const.Msg.Err.MALFORMED_JSON)
        testContext.rowsOf(repo) shouldBe before
    }
  }

  test("Explorer routes return 409 for writes to External folders, with the reason and submitted name in the form") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the External folder "Archive" and the folder "Scans" in it, and the folder "Trips" with
     * a folder "Archive" in it.
     *
     * Assertions:
     *
     * A rename of Archive or of Scans, a move of either to the top level or into Trips, a move of Trips into either, and a delete
     * of either are each a plain-text 409, which the client shows as a warning, saying that an External folder cannot be changed
     * here.
     *
     * Edge cases:
     *
     * Archive's name is taken at the top level: an add of it, alone and beside another name, answers the add form, and a rename
     * of Trips to it the rename form, each saying at the name's field that an External folder has it; a move of Trips' folder to
     * the top level is a 409 with the same words. No row changes.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val external = addExternalFolder("Archive")
        val scans = folders.ensurePath(external.folderId, Seq("Scans"), external.id).persistedId
        val trips = folders.add("Trips").persistedId
        val nested = folders.add("Archive", Some(trips)).persistedId
        val before = testContext.rowsOf(repo)

        def rename(id: String, name: String): requests.Response =
          folderRoute(
            requests.put,
            host,
            repoId,
            "rename",
            body = Some(ujson.Obj(Api.Field.Folder.NAME -> name, Api.Field.ID -> id)))
        def move(movedId: String, destId: String): requests.Response =
          folderRoute(
            requests.put,
            host,
            repoId,
            "move",
            Map(Api.Field.Folder.MOVED_FOLDER_ID -> movedId, Api.Field.Folder.NEW_PARENT_ID -> destId))

        for (id <- List(external.folderId, scans)) withClue(s"[$id]: ") {
          val answers = List(
            rename(id, "Renamed"),
            move(id, trips),
            move(id, repo.rootFolderId),
            move(trips, id),
            folderRoute(requests.delete, host, repoId, "", Map("id" -> id)))
          for (answer <- answers) {
            answer.statusCode shouldBe 409
            answer.headers("content-type") shouldBe Seq("text/plain")
            answer.text() shouldBe Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY
          }
        }

        val taken = Const.Msg.Err.FOLDER_NAME_EXTERNAL
        for ((names, errors) <- List(List("archive") -> List(Some(taken)), List("Oslo", "archive") -> List(None, Some(taken))))
          AddForm.again(addNames(host, repoId, repo.rootFolderId, names)).fields.map(_.error).take(names.size) shouldBe errors
        val renamed = rename(trips, "Archive")
        renamed.headers("hx-retarget") shouldBe Seq("this")
        errorsIn(renamed.text()) shouldBe List(taken)
        val moved = move(nested, repo.rootFolderId)
        (moved.statusCode, moved.text()) shouldBe (409, taken)

        testContext.rowsOf(repo) shouldBe before
    }
  }

  test("Adding a folder under a folder in Trash re-renders the form with an error") {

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

  test("Deleting a folder only if empty deletes it when nothing in its subtree needs a confirmation") {

    /**
     * Setup:
     *
     * A logged-in user's repository with five folders, each holding a subfolder. The subfolders hold, in order: nothing, a
     * recycled asset, a sorted asset, a triaged asset, and nothing but the files that a Watch folder sorts into it.
     *
     * Assertions:
     *
     * Asked to delete each folder only if it is empty, the server deletes the first two with their subfolders, and answers with
     * an Undo. It refuses the other three with a 409, and leaves their folders and assets as they were.
     */
    val repo = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val library = testApp.service.library
        def withChild(name: String): (Folder, Folder) = {
          val parent = folders.add(name)
          (parent, folders.add("Inner", Some(parent.persistedId)))
        }
        def isRecycled(folder: Folder): Boolean = folders.getById(folder.persistedId).isRecycled
        def deleteIfEmpty(folder: Folder): requests.Response =
          folderRoute(
            requests.delete,
            host,
            repo.persistedId,
            "",
            Map(Api.Field.ID -> folder.persistedId, Api.Field.Folder.ONLY_EMPTY -> "true"))

        val empty = withChild("Empty")
        val trashed = withChild("Trashed")
        library.recycleAssets(Set(testContext.insertAssetIn(trashed._2).persistedId))
        val sorted = withChild("Sorted")
        val triaged = withChild("Triaged")
        val assets = List(testContext.insertAssetIn(sorted._2), testContext.insertAssetIn(triaged._2, isTriaged = true))
        val watched = withChild("Watched")
        testApp.txManager.withTransaction {
          testApp.DAO.watchFolder.add(
            WatchFolder(
              name = "Scanner",
              path = "/nonexistent/scanner",
              destFolderId = watched._2.id,
              isPaused = true,
              accountId = testContext.user.persistedId))
        }

        for ((parent, child) <- List(empty, trashed)) withClue(s"${parent.name}: ") {
          val answer = deleteIfEmpty(parent)
          answer.statusCode shouldBe 200
          answer.headers(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase).head should include(Api.Field.Undo.UNDO)
          List(parent, child).map(isRecycled) shouldBe List(true, true)
        }

        for ((parent, child) <- List(sorted, triaged, watched)) withClue(s"${parent.name}: ") {
          deleteIfEmpty(parent).statusCode shouldBe 409
          List(parent, child).map(isRecycled) shouldBe List(false, false)
        }
        assets.map(asset => testApp.service.asset.getById(asset.persistedId).isRecycled) shouldBe List(false, false)
    }
  }
}
