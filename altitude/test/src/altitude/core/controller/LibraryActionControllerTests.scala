package altitude.core.controller

import altitude.test.InterceptedHttp
import altitude.test.Markup.chosenIn
import altitude.test.Markup.divIn
import altitude.test.Markup.errorsIn
import altitude.test.Markup.offeredIn
import altitude.test.Markup.plain
import altitude.test.Markup.strongIn
import altitude.test.Markup.textFieldIn
import altitude.test.Markup.valuesOf
import altitude.test.StandInObjectStore
import altitude.test.TestContext
import altitude.test.TestObjectStore
import java.net.HttpCookie
import org.scalatest.Assertions.fail
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, empty, have, include, not, should, shouldBe }
import software.amazon.awssdk.http.HttpExecuteResponse
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest

import altitude.core.Api
import altitude.core.App
import altitude.core.Const as C
import altitude.core.ObjectStoreException.Reason
import altitude.core.RequestContext
import altitude.core.models.AccountType
import altitude.core.models.Feature
import altitude.core.models.HistoryAction
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Storage
import altitude.core.service.filestore.StorageState
import altitude.core.util.Util

/**
 * The New library dialog and create: who may create, the redirect to the new Library, the name rule's errors, and the choice of
 * the Storage
 */
@DoNotDiscover class LibraryActionControllerTests extends ControllerTestCore {

  private def dialogUrl(host: String, repoId: String) = s"$host/htmx/library/r/$repoId/dialogs/new"

  private def create(
      host: String,
      repoId: String,
      name: String,
      headers: Map[String, String] = Map.empty,
      storage: Option[String] = Some(Storage.ThisServer.name),
      features: Map[String, ujson.Value] = Map.empty): requests.Response =
    requests.post(
      s"$host/htmx/library/r/$repoId/new",
      headers = Map("Content-Type" -> "application/json") ++ headers,
      data = ujson.write(ujson.Obj.from(
        Map[String, ujson.Value](Api.Field.Library.NAME -> name) ++ storage.map(Api.Field.STORAGE -> ujson.Str(_)) ++ features)),
      cookies = testContext.cookies,
      maxRedirects = 0,
      check = false
    )

  /**
   * A refused create: the dialog's form replaces the submitted one in place, with `error` alone under its field, and `typed` and
   * the Storage as they were submitted
   */
  private def assertRefused(
      response: requests.Response,
      error: String,
      typed: String,
      storage: String = Storage.ThisServer.name): Unit =
    withClue(s"[$typed]: ") {
      response.statusCode shouldBe 200
      response.headers("hx-retarget") shouldBe Seq("this")
      response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
      response.headers.get("hx-redirect") shouldBe None
      response.text() should include("""id="newLibrary"""")
      errorsIn(response.text()) shouldBe List(error)
      response.text() should include(s"""value="$typed"""")
      chosenIn(response.text()) shouldBe Some(storage)
    }

  private def allLibraryNames: List[String] = testApp.service.repository.getAll.map(_.name).sorted

  test("An Admin opens the New library dialog") {

    /**
     * Setup:
     *
     * An Admin, logged in to a Library.
     *
     * Assertions:
     *
     * The dialog is a modal form under its title, with an empty name field, posting to the create route of the Library it was
     * opened from, with a submit button and Cancel.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val response = requests.get(dialogUrl(host, repoId), cookies = testContext.cookies, check = false)

        response.statusCode shouldBe 200
        response.text() should include("""id="newLibrary"""")
        response.text() should include("""data-app-fragment="modal"""")
        response.text() should include(s"""data-app-modal-title="${C.UI.NEW_LIBRARY_DIALOG_TITLE}"""")
        response.text() should include(s"""hx-post="/htmx/library/r/$repoId/new"""")
        response.text() should include(s"""name="${Api.Field.Library.NAME}"""")
        response.text() should include("""value=""""")
        response.text() should include("""<button type="submit"""")
        response.text() should include("""class="action-button cancel"""")
    }
  }

  test("Users and Guests cannot open the New library dialog or create a Library") {

    /**
     * Setup:
     *
     * A User, then a Guest, each logged in to a Library it holds a grant in.
     *
     * Assertions:
     *
     * Both the dialog and the create answer 403, and no Library is added.
     */
    for (accountType <- List(AccountType.User, AccountType.Guest)) {
      testContext = new TestContext(testApp)
      val repoId = loginAs(accountType, Permissions.none)
      val before = allLibraryNames

      withServer(App) {
        host =>
          withClue(s"[$accountType]: ") {
            requests.get(dialogUrl(host, repoId), cookies = testContext.cookies, check = false).statusCode shouldBe 403
            create(host, repoId, "Client Smith").statusCode shouldBe 403
            allLibraryNames shouldBe before
          }
      }
    }
  }

  test("Creating a Library without a session returns 401 and creates nothing") {

    /**
     * Setup:
     *
     * A Library, and no login.
     *
     * Assertions:
     *
     * The create, from a client accepting JSON, answers 401, and no Library is added.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val before = allLibraryNames

    withServer(App) {
      host =>
        create(host, repoId, "Client Smith", headers = Map("Accept" -> "application/json")).statusCode shouldBe 401
        allLibraryNames shouldBe before
    }
  }

  test("Creating a Library gives the Admin access and opens its Import page, which records it as active") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, recorded as the last active one, creates a Library whose name has spaces around it and a
     * tab inside.
     *
     * Assertions:
     *
     * The create answers an `HX-Redirect` to the new Library's Import page, and the Library is stored with the name normalized.
     * The last active Library stays the first until the new one's Import page loads.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val admin = testContext.user
    lastActiveRepoIdOf(admin) shouldBe Some(repoId)

    withServer(App) {
      host =>
        val response = create(host, repoId, "  Client \t Smith ")
        response.statusCode shouldBe 200

        val created = testApp.service.repository.getAccessibleTo(admin).find(_.persistedId != repoId).get
        created.name shouldBe "Client Smith"
        response.headers.get("hx-redirect").map(_.head) shouldBe Some(s"/pipeline/r/${created.persistedId}")

        lastActiveRepoIdOf(admin) shouldBe Some(repoId)
        requests
          .get(s"$host/pipeline/r/${created.persistedId}", cookies = testContext.cookies, check = false)
          .statusCode shouldBe 200
        lastActiveRepoIdOf(admin) shouldBe Some(created.persistedId)
    }
  }

  test("The New library dialog asks which Features the Library has, and opens on the Defaults") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, on a server whose Defaults have People off. The dialog is opened, and its form submitted
     * with People and Albums checked and the two others unchecked: first with a name that is refused, then with a valid one.
     *
     * Assertions:
     *
     * The dialog has every Feature but People checked. The refused form keeps the choices. The new Library has People and Albums
     * alone, and the Library that the Admin came from follows the Defaults as before.
     *
     * Edge cases:
     *
     * A request that does not say that it showed the Features gets a Library that follows the Defaults.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val library = testContext.repository

    withServer(App) {
      host =>
        def created(name: String): Repository = testApp.service.repository.getAll.find(_.name == name).get
        val names = List("Client Smith", "Client Jones").map(name => s"$name ${Util.randomStr(8)}")

        App.altitude.settings.save(Map(Feature.People.setting -> "false"))
        try {
          featuresAsked(requests.get(dialogUrl(host, repoId), cookies = testContext.cookies).text()) shouldBe
            Feature.values.map(feature => feature -> (feature != Feature.People)).toMap

          val chosen = featureFields(Feature.People, Feature.Albums)
          val expected = Feature.values.map(feature => feature -> Set(Feature.People, Feature.Albums)(feature)).toMap
          featuresAsked(create(host, repoId, "C", features = chosen).text()) shouldBe expected

          create(host, repoId, names.head, features = chosen).headers.contains("hx-redirect") shouldBe true
          featuresOn(created(names.head)) shouldBe Set(Feature.People, Feature.Albums)
          featuresOn(library) shouldBe Feature.values.toSet - Feature.People

          create(host, repoId, names.last).headers.contains("hx-redirect") shouldBe true
          featuresOn(created(names.last)) shouldBe Feature.values.toSet - Feature.People
        } finally App.altitude.settings.save(Map(Feature.People.setting -> "true"))
    }
  }

  test("A User with Create Libraries can create and open a Library with every Permission") {

    /**
     * Setup:
     *
     * A User with the Create Libraries flag, logged in to a Library it holds Import in; it creates a Library.
     *
     * Assertions:
     *
     * The new Library's Import page answers 200 with the same session: the creator holds every Permission there, and the session
     * picks the grant up at its next request.
     */
    val account = testContext.persistUser(Some(testContext.makeUser().copy(canCreateLibraries = true)))
    val repoId = testContext.persistRepository().persistedId
    testContext.grant(account, testContext.repository, Permissions.of(Permission.Import))
    login()

    withServer(App) {
      host =>
        val response = create(host, repoId, s"Created by a User ${Util.randomStr(6)}")
        val created = response.headers.get("hx-redirect").map(_.head).getOrElse(fail("no HX-Redirect"))

        val page = requests.get(s"$host$created", cookies = testContext.cookies, check = false, maxRedirects = 0)
        page.statusCode shouldBe 200
        val createdId = created.stripPrefix("/pipeline/r/")
        testContext.grantOf(account, createdId) shouldBe Some(Permissions.all)
    }
  }

  test("Revoking Create Libraries after login prevents Library creation with a 403") {

    /**
     * Setup:
     *
     * A User with the Create Libraries flag, logged in; its flag is then cleared in the database.
     *
     * Assertions:
     *
     * The create answers 403 naming the flag, and adds no Library.
     */
    val account = testContext.persistUser(Some(testContext.makeUser().copy(canCreateLibraries = true)))
    val repoId = testContext.persistRepository().persistedId
    testContext.grant(account, testContext.repository, Permissions.of(Permission.Import))
    login()
    testApp.txManager.withTransaction {
      testApp.DAO.user
        .updateByBySql("UPDATE account SET can_create_libraries = ? WHERE id = ?", List(false, account.persistedId)): Unit
    }
    val before = allLibraryNames

    withServer(App) {
      host =>
        val refused = create(host, repoId, s"Unflagged ${Util.randomStr(6)}")
        refused.statusCode shouldBe 403
        refused.text() should include(C.Msg.Err.FORBIDDEN_LIBRARY_CREATOR)
        allLibraryNames shouldBe before
    }
  }

  test("An invalid Library name re-renders the form with the submitted name and its error") {

    /**
     * Setup:
     *
     * An Admin, logged in to a Library, who submits names empty, of one character, of 81, and with a control character inside or
     * at the end.
     *
     * Assertions:
     *
     * Each answers the form with the rule's error under the field and the typed name kept; no Library is added.
     *
     * Edge cases:
     *
     * The control character at the end is refused, not trimmed away.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val before = allLibraryNames
    val tooLong = "x" * 81

    withServer(App) {
      host =>
        assertRefused(create(host, repoId, ""), "Enter a name for the library", "")
        assertRefused(create(host, repoId, "C"), "Use at least 2 characters", "C")
        assertRefused(create(host, repoId, tooLong), "Use at most 80 characters", tooLong)
        assertRefused(create(host, repoId, "Client\u0007Smith"), C.Msg.Err.CONTROL_CHARACTERS, "Client\u0007Smith")
        assertRefused(create(host, repoId, "Client Smith\u0007"), C.Msg.Err.CONTROL_CHARACTERS, "Client Smith\u0007")
        allLibraryNames shouldBe before
    }
  }

  test("A duplicate Library name re-renders the form with the submitted name and its error") {

    /**
     * Setup:
     *
     * An Admin, logged in, beside the Libraries "Client Smith" and "Studio Jones".
     *
     * Assertions:
     *
     * Each answers the form saying a library by the normalized name exists, with the typed name kept; no Library is added.
     *
     * Edge cases:
     *
     * Names differing from a held one only in case or spacing, against either held name.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    addLibrary("Client Smith", testContext.user)
    addLibrary("Studio Jones", testContext.user)
    val before = allLibraryNames

    withServer(App) {
      host =>
        assertRefused(create(host, repoId, "client smith"), "A library named “client smith” already exists", "client smith")
        assertRefused(create(host, repoId, "Client   Smith"), "A library named “Client Smith” already exists", "Client   Smith")
        assertRefused(create(host, repoId, "STUDIO JONES"), "A library named “STUDIO JONES” already exists", "STUDIO JONES")
        allLibraryNames shouldBe before
    }
  }

  test("An Admin renames the Library that the request names, and stays in the one the page was in") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library, beside the Library "Client Smith". The Admin submits a taken name for the second, then a
     * free one, which goes back to the page.
     *
     * Assertions:
     *
     * The dialog holds the second Library's name. The taken name answers the form with its error and the typed name. The free one
     * renames the second Library alone, answers a redirect to the Libraries page in the first, and shows there and in the menu.
     * The history of the second has that rename by the Admin, and that of the first has none.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val first = testContext.repository
    val other = addLibrary("Client Smith", testContext.user)

    withServer(App) {
      host =>
        val url = s"$host/htmx/library/r/${other.persistedId}"
        def rename(name: String): requests.Response =
          requests.post(
            s"$url/rename",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.Library.NAME -> name)),
            cookies = testContext.cookies,
            check = false
          )

        valuesOf(textFieldIn(requests.get(s"$url/dialogs/rename", cookies = testContext.cookies).text()), "value") shouldBe List(
          "Client Smith")

        val refused = rename(first.name)
        refused.headers("hx-retarget") shouldBe Seq("this")
        errorsIn(refused.text()) should have size 1
        valuesOf(textFieldIn(refused.text()), "value") shouldBe List(first.name)

        val page = rename("Client Jones").headers("hx-redirect").head
        page shouldBe s"/settings/libraries/r/$repoId"
        allLibraryNames shouldBe List(first.name, "Client Jones").sorted
        val shown = requests.get(s"$host$page", cookies = testContext.cookies).text()
        (shown should not).include("Client Smith")
        "Client Jones".r.findAllIn(divIn(shown, """<div id="libraryMenuHost"""")) should not be empty

        def historyOf(library: Repository) = RequestContext.repository.withValue(Some(library))(testContext.historyEntries)
        historyOf(other).map(entry => (entry.action, entry.actor.map(_.id), entry.detail.names)) shouldBe List(
          (HistoryAction.LibraryRenamed, Some(testContext.user.persistedId), List("Client Smith", "Client Jones")))
        historyOf(first) shouldBe empty
    }
  }

  test("An Admin deletes a Library by typing its name, but not one whose Object store is out") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with an asset, beside the Library "Client Smith", whose Object store is out. The Admin
     * submits the delete of the first with the second's name, that of the second with its name, and that of the first with its
     * own.
     *
     * Assertions:
     *
     * The dialog names the Library, and no name is filled in. The wrong name answers the form with its error and what was typed,
     * and the Object store that is out a 503: both Libraries stay. The delete answers a redirect to the Libraries page in the
     * second, which lists it alone, and the first is a 404 from then on.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val first = testContext.repository
    testContext.insertAsset()
    val last = addLibrary("Client Smith", testContext.user)

    withServer(App) {
      host =>
        def delete(library: Repository, typed: String): requests.Response =
          requests.post(
            s"$host/htmx/library/r/${library.persistedId}/delete",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.Library.NAME -> typed)),
            cookies = testContext.cookies,
            check = false
          )

        val dialog = requests.get(s"$host/htmx/library/r/$repoId/dialogs/delete", cookies = testContext.cookies).text()
        strongIn(dialog).map(plain) shouldBe List(first.name, "1 asset")
        valuesOf(textFieldIn(dialog), "value") shouldBe List("")

        val refused = delete(first, last.name)
        refused.headers("hx-retarget") shouldBe Seq("this")
        errorsIn(refused.text()) should have size 1
        valuesOf(textFieldIn(refused.text()), "value") shouldBe List(last.name)
        cutOff(last)
        delete(last, last.name).statusCode shouldBe 503
        allLibraryNames shouldBe List(first.name, last.name).sorted

        val page = delete(first, first.name).headers("hx-redirect").head
        page shouldBe s"/settings/libraries/r/${last.persistedId}"
        allLibraryNames shouldBe List(last.name)
        (requests.get(s"$host$page", cookies = testContext.cookies).text() should not).include(repoId)
        requests.get(s"$host/r/$repoId", cookies = testContext.cookies, check = false).statusCode shouldBe 404
    }
  }

  test("The last Library cannot be deleted") {

    /**
     * Setup:
     *
     * An Admin logged in to the only Library, who types its name.
     *
     * Assertions:
     *
     * The delete answers 409 and the Library stays.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val name = testContext.repository.name

    withServer(App) {
      host =>
        requests
          .post(
            s"$host/htmx/library/r/$repoId/delete",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.Library.NAME -> name)),
            cookies = testContext.cookies,
            check = false
          )
          .statusCode shouldBe 409
        allLibraryNames shouldBe List(name)
    }
  }

  test("A Library needs a Storage choice where the server has an Object store") {

    /**
     * Setup:
     *
     * An Admin, logged in to a Library of a server with an Object store, who opens the New library dialog and submits it with no
     * Storage, an empty one, and one that the server does not have.
     *
     * Assertions:
     *
     * The dialog offers This server and the Object store, with nothing chosen. Each submission answers the form with the error
     * under the field, the typed name kept and nothing chosen; no Library is added.
     *
     * Edge cases:
     *
     * An error of the name shows together with that of the Storage.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val before = allLibraryNames

    withServer(App) {
      host =>
        val dialog = requests.get(dialogUrl(host, repoId), cookies = testContext.cookies).text()
        offeredIn(dialog) shouldBe List("", Storage.ThisServer.name, TestObjectStore.NAME)
        chosenIn(dialog) shouldBe Some("")

        for (
          (storage, error) <- List(
            None -> C.Msg.Err.STORAGE_REQUIRED,
            Some("") -> C.Msg.Err.STORAGE_REQUIRED,
            Some("gone") -> C.Msg.Err.STORAGE_GONE.format("gone"))
        ) assertRefused(create(host, repoId, "Client Smith", storage = storage), error, "Client Smith", storage = "")

        errorsIn(create(host, repoId, "C", storage = None).text()) shouldBe
          List(C.Msg.Err.LIBRARY_NAME_TOO_SHORT.format(2), C.Msg.Err.STORAGE_REQUIRED)
        allLibraryNames shouldBe before
    }
  }

  test("A Library is created on an Object store only once that has passed its check") {

    /**
     * Setup:
     *
     * An Admin, logged in to a Library, who creates one on the server's Object store.
     *
     * Mocks:
     *
     * The Object store, which first cannot be connected to, then refuses the keys, does not list what it has, and gives back
     * something else than was stored, and at last works.
     *
     * Assertions:
     *
     * Each fault answers the form with why, under the Storage, which stays chosen. No Library is added and the Object store has
     * no file. Once it works, the Library is added with its Storage, and the Object store has its marker alone.
     *
     * Edge cases:
     *
     * A name that is taken is found out after the check. The Object store then has no file of the refused Library.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    addLibrary("Client Smith", testContext.user)
    val before = allLibraryNames
    val bucket = new StandInObjectStore

    def createOnObjectStore(host: String, name: String)(answer: SdkHttpRequest => Option[HttpExecuteResponse]) =
      serverFileStores.answering(answer)(create(host, repoId, name, storage = Some(TestObjectStore.NAME)))

    withServer(App) {
      host =>
        val faults = List[(Reason, SdkHttpRequest => Option[HttpExecuteResponse])](
          Reason.Unreachable -> (_ => None),
          Reason.Refused -> (_ => Some(InterceptedHttp.refusal(403, "InvalidAccessKeyId"))),
          Reason.Other -> {
            request =>
              if (request.firstMatchingRawQueryParameter("prefix").isPresent)
                Some(InterceptedHttp.response(200, "<ListBucketResult></ListBucketResult>".getBytes))
              else bucket(request)
          },
          Reason.Other -> {
            request =>
              if (request.method == SdkHttpMethod.GET) Some(InterceptedHttp.response(200, "{}".getBytes)) else bucket(request)
          }
        )
        for ((reason, answer) <- faults) {
          val refused = createOnObjectStore(host, "Studio Jones")(answer)
          assertRefused(refused, C.Msg.Err.STORAGE_CHECK_FAILED.format(reason.cause), "Studio Jones", TestObjectStore.NAME)
          allLibraryNames shouldBe before
          bucket.names shouldBe empty
        }

        val taken = createOnObjectStore(host, "client smith")(bucket)
        assertRefused(taken, C.Msg.Err.LIBRARY_NAME_TAKEN.format("client smith"), "client smith", TestObjectStore.NAME)
        allLibraryNames shouldBe before
        bucket.names shouldBe empty

        createOnObjectStore(host, "Studio Jones")(bucket).headers.get("hx-redirect") should not be None
        val created = testApp.service.repository.getAll.find(_.name == "Studio Jones").get
        created.storage shouldBe Some(Storage.OnObjectStore(TestObjectStore.NAME))
        bucket.names shouldBe Set(s"${created.persistedId}/library.json")
    }
  }

  test("An Admin has the server take over the files of a Library that another server uses") {

    /**
     * Setup:
     *
     * A Library on the server's Object store, which an Admin and a User with every Permission can see, each logged in.
     *
     * Mocks:
     *
     * The Object store, whose marker of the Library names another server until this one stores its own.
     *
     * Assertions:
     *
     * The Admin's page offers the dialog, which names the Library. Once it is confirmed the marker names this server, the Library
     * is Reachable, and the browser is sent to it. The User's page offers nothing, and both routes refuse the User.
     *
     * Edge cases:
     *
     * While the Object store does not answer, the dialog comes back with why, and the marker still names the other server.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val (dialogPath, takeOverPath) =
      (s"/htmx/library/r/$repoId/dialogs/take-over-files", s"/htmx/library/r/$repoId/take-over-files")
    @volatile var isOurs = false
    @volatile var isOut = false

    withServer(App) {
      host =>
        val admin = cookiesOf(host, testContext.persistAdmin())
        val user = sessionOf(host, library, AccountType.User, Permissions.all)
        def get(path: String, cookies: Map[String, HttpCookie]) = requests.get(s"$host$path", cookies = cookies, check = false)
        def takeOver(cookies: Map[String, HttpCookie]) =
          requests.post(
            s"$host$takeOverPath",
            headers = Map("Accept-Encoding" -> "identity"),
            cookies = cookies,
            maxRedirects = 0,
            check = false)

        serverFileStores.answering {
          request =>
            val isMarker = request.encodedPath.endsWith("/library.json")
            if (isOut || !isMarker) None
            else if (request.method == SdkHttpMethod.PUT) {
              isOurs = true
              Some(InterceptedHttp.response(200, Array.emptyByteArray))
            } else if (isOurs) serverFileStores.markerFor(request)
            else Some(InterceptedHttp.response(200, s"""{"id": "$repoId", "server_id": "another"}""".getBytes))
        } {
          val onObjectStore = cutOff(library)
          get(s"/r/$repoId", admin).text() should include(dialogPath)
          (get(s"/r/$repoId", user).text() should not).include(dialogPath)
          List(get(dialogPath, user), takeOver(user)).map(_.statusCode) shouldBe List(403, 403)

          val dialog = get(dialogPath, admin).text()
          dialog should include(library.name)
          dialog should include(takeOverPath)

          isOut = true
          val refused = takeOver(admin)
          refused.statusCode shouldBe 200
          refused.headers.get("hx-retarget").map(_.head) shouldBe Some("this")
          refused.text() should include(Reason.Unreachable.cause)
          isOurs shouldBe false
          isOut = false

          takeOver(admin).headers.get("hx-redirect").map(_.head) shouldBe Some(s"/r/$repoId")
          isOurs shouldBe true
          serverFileStores.stateOf(onObjectStore) shouldBe StorageState.Reachable
        }
    }
  }
}
