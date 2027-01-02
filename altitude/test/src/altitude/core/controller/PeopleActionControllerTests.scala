package altitude.core.controller

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ contain, include, not, should, shouldBe }
import play.twirl.api.HtmlFormat

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.models.AccountType
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person

@DoNotDiscover class PeopleActionControllerTests extends ControllerTestCore {

  private def listPeople(
      host: String,
      repoId: String,
      buckets: String,
      params: Map[String, String] = Map.empty): requests.Response =
    requests.get(
      s"$host/htmx/people/r/$repoId/list",
      params = params + ("buckets" -> buckets),
      cookies = testContext.cookies,
      check = false)

  /** The rename dialog the People tab's pencil opens for the Person with this ID */
  private def renameDialog(
      host: String,
      repoId: String,
      personId: String,
      params: Map[String, String] = Map.empty): requests.Response =
    requests.get(
      s"$host/htmx/people/r/$repoId/dialogs/rename-person",
      params = params + ("personId" -> personId),
      cookies = testContext.cookies,
      check = false)

  /** Renames the Person with this ID through the rename dialog's route, from `pane` when one is given */
  private def renameInDialog(
      host: String,
      repoId: String,
      personId: String,
      name: String,
      pane: Option[String] = None): requests.Response = {
    val body = ujson.Obj(Api.Field.Person.NAME -> name)
    pane.foreach(paneName => body(Api.Field.Person.PANE) = ujson.Str(paneName))
    requests.put(
      s"$host/htmx/people/r/$repoId/p/$personId/rename",
      headers = Map("Content-Type" -> "application/json"),
      data = ujson.write(body),
      cookies = testContext.cookies,
      check = false
    )
  }

  /** The response is the rename dialog's form again, sent to replace the submitted one, with an error in it */
  private def renameDialogRefused(response: requests.Response): Unit = {
    response.statusCode shouldBe 200
    response.headers("hx-retarget") shouldBe Seq("this")
    response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
    response.text() should include("""id="renamePerson"""")
    response.text() should include("""class="error"""")
  }

  /** The response completes the rename dialog's operation: an empty body, sent to replace nothing */
  private def renameDialogSaved(response: requests.Response): Unit = {
    response.statusCode shouldBe 200
    response.text() shouldBe ""
    response.headers.keys should not contain "hx-retarget"
  }

  /** The number the list shows on the Person's cell, when the Person is listed */
  private def listedCount(html: String, person: Person): Option[Int] =
    s"""(?s)data-person-id="${person.persistedId}".*?<span class="count"> \\((-?\\d+)\\)</span>""".r
      .findFirstMatchIn(html)
      .map(_.group(1).toInt)

  test("Assignable people are active people who are not bad matches, with named people first and Hidden people marked") {

    /**
     * Setup:
     *
     * A logged-in user's repository with People named "Zoe" and "adam", a hidden "Mia", two unnamed People with a Face each, one
     * more merged into the first of them, and a bad-match Person.
     *
     * Assertions:
     *
     * The assignable list holds one option per person, each with its cover, in the order adam, Mia, Zoe, then the unnamed people
     * by sort name. Mia's is marked hidden, and only the named people's are marked named. The merged-away and the bad-match
     * people are absent.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val zoe = testApp.service.person.addPerson(Person(name = Some("Zoe")))
        val adam = testApp.service.person.addPerson(Person(name = Some("adam")))
        val mia = testApp.service.person.addPerson(Person(name = Some("Mia")))
        val unknown1 = testApp.service.person.addPerson(Person())
        val mergedAway = testApp.service.person.addPerson(Person())
        val unknown2 = testApp.service.person.addPerson(Person())
        val badMatch = testApp.service.person.addPerson(Person())
        List(zoe, adam, mia, unknown1, mergedAway, unknown2, badMatch).foreach(testContext.addTestFacesAndAssets(_))
        testApp.service.person.setVisibility(mia, isHidden = true)
        testApp.service.person.merge(dest = unknown1, source = mergedAway)
        testApp.service.person.markAsBadMatch(badMatch)

        val response = requests.get(s"$host/htmx/people/r/$repoId/assignable", cookies = testContext.cookies, check = false)

        response.statusCode shouldBe 200
        val html = response.text()
        val optionIds = """data-person-id="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toList
        optionIds shouldBe List(adam, mia, zoe, unknown1, unknown2).map(_.persistedId)
        html should include(s"""data-person-id="${mia.persistedId}"""")
        """data-person-id="[^"]+"\s+data-person-name="Mia"\s+data-person-hidden""".r.findFirstIn(html).isDefined shouldBe true
        // Whether its Person is named decides the combobox's merge or move
        def optionTag(person: Person): String =
          s"""<li role="option"\\s+data-person-id="${person.persistedId}"[^>]*>""".r.findFirstIn(html).get
        List(adam, mia, zoe).foreach(named => optionTag(named) should include("""data-person-named="true""""))
        List(unknown1, unknown2).foreach(nameless => (optionTag(nameless) should not).include("data-person-named"))
        html should include(s"/${Const.DataStore.FACE}/${testApp.service.person.getById(adam.persistedId).coverFaceId.get}")
    }
  }

  test("With a Face selected, the Suggested group lists the nearest people once each") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Face of an unnamed Person, Faces of "Zoe" about 0.29 away and of "adam" about 0.05
     * away, the Face of a hidden "Mia" about 1 away, past the threshold, and another unnamed Person.
     *
     * Assertions:
     *
     * Asked with the Face, the list opens with the Suggested group, adam then Zoe, marked suggested under the group's heading,
     * then the rest in their order: Mia and the other unnamed Person. No Person is listed twice, and the Face's own Person is not
     * an option. Asked without a Face, the list holds every live Person, the Face's own among them, with no group and no
     * suggested mark. An unknown Face is a 404.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val vector = TestContext.unitVector(31)
        val other = TestContext.unitVector(32)
        val asset = testContext.persistAsset()
        val current = testApp.service.person.addPerson(Person())
        val face = testContext.addTestFace(current, asset, vector)
        val zoe = testApp.service.person.addPerson(Person(name = Some("Zoe")))
        testContext.addTestFace(zoe, asset, TestContext.between(vector, other, 1))
        val adam = testApp.service.person.addPerson(Person(name = Some("adam")))
        testContext.addTestFace(adam, asset, TestContext.between(vector, other, 3))
        val mia = testApp.service.person.addPerson(Person(name = Some("Mia")))
        testContext.addTestFace(mia, asset, other)
        testApp.service.person.setVisibility(mia, isHidden = true)
        val unknown = testApp.service.person.addPerson(Person())
        testContext.addTestFacesAndAssets(unknown)

        def list(params: Map[String, String]): requests.Response =
          requests.get(s"$host/htmx/people/r/$repoId/assignable", params = params, cookies = testContext.cookies, check = false)

        val response = list(Map("faceId" -> face.persistedId))

        response.statusCode shouldBe 200
        val html = response.text()
        val optionIds = """data-person-id="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toList
        optionIds shouldBe List(adam, zoe, mia, unknown).map(_.persistedId)
        (html should not).include(current.persistedId)
        val suggestedIds = """data-person-id="([^"]+)"[^>]*data-suggested""".r.findAllMatchIn(html).map(_.group(1)).toList
        suggestedIds shouldBe List(adam, zoe).map(_.persistedId)
        html should include("""role="group" aria-labelledby="suggestedPeopleHeading"""")
        html should include("""id="suggestedPeopleHeading"""")

        val plain = list(Map.empty).text()
        """data-person-id="([^"]+)"""".r.findAllMatchIn(plain).map(_.group(1)).toList shouldBe
          List(adam, mia, zoe, current, unknown).map(_.persistedId)
        (plain should not).include("data-suggested")
        (plain should not).include("""role="group"""")

        list(Map("faceId" -> java.util.UUID.randomUUID.toString)).statusCode shouldBe 404
    }
  }

  test("A person's results title is served on its own, with no face count") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" with Faces on two assets, and a second repository of theirs with a
     * Person named "Eve".
     *
     * Assertions:
     *
     * The title route answers with the person's results title, naming Bob with no subtitle, so with no face count. Bob's name is
     * the control that opens his rename dialog in the popover dialog, asking with no pane. An unknown person is a 404, and so is
     * the other repository's Eve, whose name the answer does not carry.
     *
     * Edge cases:
     *
     * Carl, discarded as a bad match, has a title whose name is plain text, since his rename dialog would be a 404.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        testContext.addTestFacesAndAssets(bob, assetCount = 2)
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
        testApp.service.repository.switchContextToRepository(repo)

        val response =
          requests.get(s"$host/htmx/people/r/$repoId/p/${bob.persistedId}/title", cookies = testContext.cookies, check = false)

        response.statusCode shouldBe 200
        val nameCtrl = """(?s)<button[^>]*id="personName"[^>]*>""".r.findFirstIn(response.text()).get
        nameCtrl should include(s"""hx-get="/htmx/people/r/$repoId/dialogs/rename-person"""")
        nameCtrl should include("""hx-target="#popoverContent"""")
        nameCtrl should include(s"""hx-vals='{"personId": "${bob.persistedId}"}'""")
        response.text() should include("Bob")
        (response.text() should not).include("""class="subtitle"""")

        val carl = testApp.service.person.addPerson(Person(name = Some("Carl")))
        testApp.service.person.markAsBadMatch(carl)
        val discarded =
          requests.get(s"$host/htmx/people/r/$repoId/p/${carl.persistedId}/title", cookies = testContext.cookies, check = false)
        discarded.statusCode shouldBe 200
        discarded.text() should include("""<span id="personName" title="Carl">Carl</span>""")
        (discarded.text() should not).include("dialogs/rename-person")

        requests
          .get(s"$host/htmx/people/r/$repoId/p/${java.util.UUID.randomUUID}/title", cookies = testContext.cookies, check = false)
          .statusCode shouldBe 404
        val foreign =
          requests.get(s"$host/htmx/people/r/$repoId/p/${eve.persistedId}/title", cookies = testContext.cookies, check = false)
        foreign.statusCode shouldBe 404
        (foreign.text() should not).include("Eve")
    }
  }

  test("A Person's count on the People list follows the current triage filter") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" with one sorted and two triaged assets, and a hidden Person named
     * "Mia" with one sorted and one triaged asset.
     *
     * Assertions:
     *
     * With no `triaged` parameter Bob reads (1), and with `triaged=true` (3). Mia reads (1) and (2), followed by a visually
     * hidden ", hidden".
     *
     * Edge cases:
     *
     * Only `true` shows triaged items: `triaged=false` reads as the default does.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        testContext.addTestFacesAndAssets(bob)
        testContext.addTestFacesAndAssets(bob, assetCount = 2, isTriaged = true)
        val mia = testApp.service.person.addPerson(Person(name = Some("Mia")))
        testContext.addTestFacesAndAssets(mia)
        testContext.addTestFacesAndAssets(mia, isTriaged = true)
        testApp.service.person.setVisibility(mia, isHidden = true)
        val buckets = s"${Const.PeopleBucket.MATCHED},${Const.PeopleBucket.HIDDEN}"

        val hidden = listPeople(host, repoId, buckets)
        hidden.statusCode shouldBe 200
        listedCount(hidden.text(), bob) shouldBe Some(1)
        hidden.text() should include("""Mia</span><span class="count"> (1)</span><span class="visually-hidden">, hidden</span>""")

        val shown = listPeople(host, repoId, buckets, Map("triaged" -> "true"))
        shown.statusCode shouldBe 200
        listedCount(shown.text(), bob) shouldBe Some(3)
        shown.text() should include("""Mia</span><span class="count"> (2)</span><span class="visually-hidden">, hidden</span>""")

        val notShown = listPeople(host, repoId, buckets, Map("triaged" -> "false"))
        notShown.statusCode shouldBe 200
        listedCount(notShown.text(), bob) shouldBe Some(1)
    }
  }

  test("A Person with only triaged assets is left off the People list until triaged items are shown") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Ann" with a sorted asset and a Person named "Eve" with two triaged
     * assets only.
     *
     * Assertions:
     *
     * By default the list holds Ann and not Eve; with `triaged=true` it holds both, Eve reading (2).
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val ann = testApp.service.person.addPerson(Person(name = Some("Ann")))
        testContext.addTestFacesAndAssets(ann)
        val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
        testContext.addTestFacesAndAssets(eve, assetCount = 2, isTriaged = true)

        val hidden = listPeople(host, repoId, Const.PeopleBucket.MATCHED)
        hidden.statusCode shouldBe 200
        listedCount(hidden.text(), ann) shouldBe Some(1)
        (hidden.text() should not).include(eve.persistedId)

        val shown = listPeople(host, repoId, Const.PeopleBucket.MATCHED, Map("triaged" -> "true"))
        shown.statusCode shouldBe 200
        listedCount(shown.text(), ann) shouldBe Some(1)
        listedCount(shown.text(), eve) shouldBe Some(2)
    }
  }

  test("The People list explains when the triage filter hides all entries") {

    /**
     * Setup:
     *
     * A logged-in user's repository, first with no people at all and then with one Person, "Eve", who has only triaged assets.
     *
     * Assertions:
     *
     * With no people the list says no one is in the buckets. With Eve, the list by default says everyone is only in triaged items
     * instead; with `triaged=true` it lists Eve and says neither.
     *
     * Edge cases:
     *
     * The Hidden bucket, which Eve is not in, says no one is there and nothing of triage.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    val noOne = "No people match these filters."
    val onlyTriaged = "Turn on Show triaged items to see people who appear only in Triage."

    withServer(App) {
      host =>
        val noPeople = listPeople(host, repoId, Const.PeopleBucket.MATCHED).text()
        noPeople should include(noOne)
        (noPeople should not).include(onlyTriaged)

        val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
        testContext.addTestFacesAndAssets(eve, assetCount = 2, isTriaged = true)

        val leftOff = listPeople(host, repoId, Const.PeopleBucket.MATCHED).text()
        leftOff should include(onlyTriaged)
        (leftOff should not).include(noOne)

        val shown = listPeople(host, repoId, Const.PeopleBucket.MATCHED, Map("triaged" -> "true")).text()
        listedCount(shown, eve) shouldBe Some(2)
        (shown should not).include(onlyTriaged)
        (shown should not).include(noOne)

        val emptyBucket = listPeople(host, repoId, Const.PeopleBucket.HIDDEN).text()
        emptyBucket should include(noOne)
        (emptyBucket should not).include(onlyTriaged)
    }
  }

  test("The People list does not mention Triage to a Guest") {

    /**
     * Setup:
     *
     * A Guest's repository with one Person, "Eve", who has only triaged assets.
     *
     * Assertions:
     *
     * The list says no one is in the buckets, and neither names Eve nor speaks of Triage.
     */
    val repoId = loginAs(AccountType.Guest, Permissions.none)
    val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
    testContext.addTestFacesAndAssets(eve, assetCount = 2, isTriaged = true)

    withServer(App) {
      host =>
        val listed = listPeople(host, repoId, Const.PeopleBucket.MATCHED)
        listed.statusCode shouldBe 200
        listed.text() should include("No people match these filters.")
        (listed.text() should not).include(eve.persistedId)
        (listed.text().toLowerCase should not).include("triage")
    }
  }

  test("A non-boolean triaged parameter returns 400 on the People list") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * The list answers `triaged=nope` with a 400 for the value, not for an unknown parameter, and the request without it with a
     * 200.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val refused = listPeople(host, repoId, Const.PeopleBucket.MATCHED, Map("triaged" -> "nope"))
        refused.statusCode shouldBe 400
        // Cask also answers 400 for a parameter the route does not declare
        (refused.text() should not).include("Unknown argument")
        listPeople(host, repoId, Const.PeopleBucket.MATCHED).statusCode shouldBe 200
    }
  }

  test("The People list's rename button ID identifies its pane") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" with a sorted asset.
     *
     * Assertions:
     *
     * Listed with `pane=main`, Bob's cell holds a "Rename Bob" pencil that requests the rename dialog and anchors it by an ID
     * carrying the pane and Bob's ID. With `pane=duplicate` the ID carries that pane, so the two panes' copies of one Person
     * never share an ID.
     *
     * Edge cases:
     *
     * No `pane` means the Main pane. An unknown `pane` is a 400 for the value, not for an unknown parameter.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        testContext.addTestFacesAndAssets(bob)
        val mainAnchor = s"personRenameCtrl-main-${bob.persistedId}"
        val duplicateAnchor = s"personRenameCtrl-duplicate-${bob.persistedId}"

        val main = listPeople(host, repoId, Const.PeopleBucket.MATCHED, Map("pane" -> "main"))
        main.statusCode shouldBe 200
        main.text() should include(s"""id="$mainAnchor"""")
        main.text() should include(s"""data-app-dialog-anchor="$mainAnchor"""")
        main.text() should include("""aria-label="Rename Bob"""")
        main.text() should include(s"/htmx/people/r/$repoId/dialogs/rename-person")
        (main.text() should not).include(duplicateAnchor)

        val duplicate = listPeople(host, repoId, Const.PeopleBucket.MATCHED, Map("pane" -> "duplicate"))
        duplicate.statusCode shouldBe 200
        duplicate.text() should include(s"""id="$duplicateAnchor"""")
        duplicate.text() should include(s"""data-app-dialog-anchor="$duplicateAnchor"""")
        (duplicate.text() should not).include(mainAnchor)

        val noPane = listPeople(host, repoId, Const.PeopleBucket.MATCHED)
        noPane.statusCode shouldBe 200
        noPane.text() should include(s"""id="$mainAnchor"""")

        val refused = listPeople(host, repoId, Const.PeopleBucket.MATCHED, Map("pane" -> "side"))
        refused.statusCode shouldBe 400
        // Cask also answers 400 for a parameter the route does not declare
        (refused.text() should not).include("Unknown argument")
    }
  }

  test("A Person with no cover shows a placeholder on the People list, in the results title and in the merge modal") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Alice" with Faces on three assets and no cover, as a deleted cover Face
     * would leave her, and a Person named "Bob" with a cover.
     *
     * Assertions:
     *
     * The People list, Alice's results title and the merge modal of the two render the no-cover placeholder for Alice and no face
     * URL missing its Face ID. Bob's cover is still his face's URL.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val alice: Person = testApp.service.person.addPerson(Person(name = Some("Alice")))
        testContext.addTestFacesAndAssets(alice, assetCount = 3)
        testApp.service.person.updateById(alice.persistedId, Map(FieldConst.Person.COVER_FACE_ID -> None))
        val bob: Person = testApp.service.person.addPerson(Person(name = Some("Bob")))
        testContext.addTestFacesAndAssets(bob)
        val bobsCover = testApp.service.person.getById(bob.persistedId).coverFaceId.get

        // The end of a face URL rendered with no Face ID
        val emptyFaceUrl = s"/${Const.DataStore.FACE}/" + '"'
        def get(path: String, params: Map[String, String] = Map.empty): String = {
          val response = requests.get(s"$host$path", params = params, cookies = testContext.cookies, check = false)
          response.statusCode shouldBe 200
          response.text()
        }

        val list = get(s"/htmx/people/r/$repoId/list")
        val title = get(s"/htmx/people/r/$repoId/p/${alice.persistedId}/title")
        val modal = get(
          s"/htmx/people/r/$repoId/modals/merge",
          Map("mergeSourceId" -> alice.persistedId, "mergeDestId" -> bob.persistedId, "keepDirection" -> "true"))

        List("list" -> list, "title" -> title, "modal" -> modal).foreach {
          case (view, html) =>
            withClue(s"$view: ") {
              html should include("""class="no-cover"""")
              (html should not).include(emptyFaceUrl)
            }
        }
        list should include(s"/${Const.DataStore.FACE}/$bobsCover")
        modal should include(s"/${Const.DataStore.FACE}/$bobsCover")
    }
  }

  test("The rename dialog renders for a Person with the current name") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob".
     *
     * Assertions:
     *
     * The rename dialog for Bob is an HTML document holding a titled modal form with "Bob" in its field, submitting to Bob's
     * rename route and announcing the name edit with his ID on success. With `pane=duplicate`, it returns focus to Bob's pencil
     * in that pane and its form sends the pane back.
     *
     * Edge cases:
     *
     * With no `pane`, as the results title asks, it names no control to return focus to and its form sends no pane. An unknown
     * `pane` is a 400.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val bob: Person = testApp.service.person.addPerson(Person(name = Some("Bob")))

        val response = renameDialog(host, repoId, bob.persistedId)

        response.statusCode shouldBe 200
        response.headers("content-type").head should include("text/html")
        val text = response.text()
        text.startsWith("<!doctype html>") shouldBe true
        text should include("""id="renamePerson"""")
        text should include("""data-app-fragment="modal"""")
        text should include(s"""data-app-modal-title="${Const.UI.RENAME_PERSON_DIALOG_TITLE}"""")
        text should include("""value="Bob"""")
        text should include(s"""hx-put="/htmx/people/r/$repoId/p/${bob.persistedId}/rename"""")
        text should include("""data-app-success-event="PERSON_NAME_EDITED_EVENT"""")
        text should include(s"""data-app-success-detail='{"personId":"${bob.persistedId}"}'""")
        (text should not).include("data-app-dialog-return-focus")
        (text should not).include("""name="pane"""")

        val duplicate = renameDialog(host, repoId, bob.persistedId, Map("pane" -> "duplicate"))
        duplicate.statusCode shouldBe 200
        duplicate.text() should include(s"""data-app-dialog-return-focus="#personRenameCtrl-duplicate-${bob.persistedId}"""")
        duplicate.text() should include("""name="pane" value="duplicate"""")

        renameDialog(host, repoId, bob.persistedId, Map("pane" -> "side")).statusCode shouldBe 400
    }
  }

  test("Saving a new name in the rename dialog succeeds with an empty response") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob".
     *
     * Assertions:
     *
     * Renaming him "Robert" through the dialog's route answers an empty body that replaces nothing, completing the dialog, and
     * stores "Robert".
     *
     * Edge cases:
     *
     * A name sent with spaces around it, " Bobby ", is saved trimmed. A body that also carries Ann's ID still renames Bob, the
     * Person of the path, and leaves Ann as she was.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val bob: Person = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val ann: Person = testApp.service.person.addPerson(Person(name = Some("Ann")))

        renameDialogSaved(renameInDialog(host, repoId, bob.persistedId, "Robert"))
        testApp.service.person.getById(bob.persistedId).name shouldBe Some("Robert")

        renameDialogSaved(renameInDialog(host, repoId, bob.persistedId, " Bobby "))
        testApp.service.person.getById(bob.persistedId).name shouldBe Some("Bobby")

        val withAnotherId = requests.put(
          s"$host/htmx/people/r/$repoId/p/${bob.persistedId}/rename",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Person.NAME -> "Rob", Api.Field.ID -> ann.persistedId)),
          cookies = testContext.cookies,
          check = false
        )
        renameDialogSaved(withAnotherId)
        testApp.service.person.getById(bob.persistedId).name shouldBe Some("Rob")
        testApp.service.person.getById(ann.persistedId).name shouldBe Some("Ann")
    }
  }

  test("An invalid name re-renders the rename dialog with its error") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob".
     *
     * Assertions:
     *
     * Renaming him "Unknown 42" through the dialog's route swaps the dialog's form back with the reserved-name error and the
     * typed name kept. Bob keeps his name.
     *
     * Edge cases:
     *
     * An empty name is refused the same way. A refused form from the Duplicate pane still returns focus to that pane's pencil.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val bob: Person = testApp.service.person.addPerson(Person(name = Some("Bob")))

        val reserved = renameInDialog(host, repoId, bob.persistedId, "Unknown 42")

        renameDialogRefused(reserved)
        reserved.text() should include(HtmlFormat.escape(Const.Msg.Err.RESERVED_PERSON_NAME).body)
        reserved.text() should include("""value="Unknown 42"""")

        renameDialogRefused(renameInDialog(host, repoId, bob.persistedId, ""))

        val fromDuplicate = renameInDialog(host, repoId, bob.persistedId, "", pane = Some("duplicate"))
        renameDialogRefused(fromDuplicate)
        fromDuplicate.text() should include(s"""data-app-dialog-return-focus="#personRenameCtrl-duplicate-${bob.persistedId}"""")

        testApp.service.person.getById(bob.persistedId).name shouldBe Some("Bob")
    }
  }

  test("A duplicate Person name offers to merge and indicates if the existing Person is Hidden") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Persons named "Tessa" and "Bob"; Tessa is then hidden.
     *
     * Assertions:
     *
     * Renaming Bob "tessa" through the dialog's route swaps the dialog's form back with the typed name, the error naming Tessa as
     * stored, and a button that asks to merge Bob into Tessa, the direction kept, with no pane when the form sends none. With
     * Tessa hidden, the error says so and the merge is still offered. Bob keeps his name.
     *
     * Edge cases:
     *
     * A form sent from the Duplicate pane offers the merge with that pane.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val tessa: Person = testApp.service.person.addPerson(Person(name = Some("Tessa")))
        val bob: Person = testApp.service.person.addPerson(Person(name = Some("Bob")))

        val taken = renameInDialog(host, repoId, bob.persistedId, "tessa")

        renameDialogRefused(taken)
        taken.text() should include("""value="tessa"""")
        taken.text() should include("Tessa already exists.")
        taken.text() should include("Merge into Tessa…")
        taken.text() should include(
          s"$$dispatch(window.Const.events.confirmPersonMerge, " +
            s"{ mergeSourceId: '${bob.persistedId}', mergeDestId: '${tessa.persistedId}', keepDirection: true })")

        val takenFromDuplicate = renameInDialog(host, repoId, bob.persistedId, "tessa", pane = Some("duplicate"))
        renameDialogRefused(takenFromDuplicate)
        takenFromDuplicate.text() should include("keepDirection: true, pane: 'duplicate' })")

        testApp.service.person.setVisibility(tessa, isHidden = true)

        val takenByHidden = renameInDialog(host, repoId, bob.persistedId, "TESSA")

        renameDialogRefused(takenByHidden)
        takenByHidden.text() should include("A hidden person named Tessa already exists.")
        takenByHidden.text() should include("Merge into Tessa…")

        testApp.service.person.getById(bob.persistedId).name shouldBe Some("Bob")
    }
  }

  test("The rename dialog saves changes to letter case alone") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Tessa".
     *
     * Assertions:
     *
     * Renaming her "TESSA" through the dialog's route is the empty success, with no offer to merge her into herself, and stores
     * "TESSA".
     *
     * Edge cases:
     *
     * Saving the exact name she already has is the empty success too.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val tessa: Person = testApp.service.person.addPerson(Person(name = Some("Tessa")))

        renameDialogSaved(renameInDialog(host, repoId, tessa.persistedId, "TESSA"))
        testApp.service.person.getById(tessa.persistedId).name shouldBe Some("TESSA")

        renameDialogSaved(renameInDialog(host, repoId, tessa.persistedId, "TESSA"))
        testApp.service.person.getById(tessa.persistedId).name shouldBe Some("TESSA")
    }
  }

  test("The rename dialog and save return 404 for unknown people and people in another Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second repository of theirs with a Person named "Eve".
     *
     * Assertions:
     *
     * The rename dialog and the rename answer 404 for an unknown Person ID and for Eve's, without her name, and Eve keeps it.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
        testApp.service.repository.switchContextToRepository(repo)
        val unknownId = java.util.UUID.randomUUID.toString

        renameDialog(host, repoId, unknownId).statusCode shouldBe 404
        renameInDialog(host, repoId, unknownId, "Robert").statusCode shouldBe 404

        val foreignDialog = renameDialog(host, repoId, eve.persistedId)
        foreignDialog.statusCode shouldBe 404
        (foreignDialog.text() should not).include("Eve")
        val foreignRename = renameInDialog(host, repoId, eve.persistedId, "Robert")
        foreignRename.statusCode shouldBe 404
        (foreignRename.text() should not).include("Eve")

        testApp.service.repository.switchContextToRepository(otherRepo)
        testApp.service.person.getById(eve.persistedId).name shouldBe Some("Eve")
    }
  }

  test("The rename dialog and save return 404 for merged people and bad matches") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" merged into a Person named "Tessa", and a Person named "Carl"
     * marked as a bad match.
     *
     * Assertions:
     *
     * The rename dialog and the rename through its route are 404s for Bob and for Carl, and each keeps the stored name.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val tessa: Person = testApp.service.person.addPerson(Person(name = Some("Tessa")))
        val bob: Person = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val carl: Person = testApp.service.person.addPerson(Person(name = Some("Carl")))
        testApp.service.person.merge(dest = tessa, source = bob)
        testApp.service.person.markAsBadMatch(carl)

        List(bob -> "Bob", carl -> "Carl").foreach {
          (person, storedName) =>
            val dialog = renameDialog(host, repoId, person.persistedId)
            dialog.statusCode shouldBe 404
            (dialog.text() should not).include("""id="renamePerson"""")

            renameInDialog(host, repoId, person.persistedId, "Robert").statusCode shouldBe 404
            testApp.service.person.getById(person.persistedId).name shouldBe Some(storedName)
        }
    }
  }

  test("The merge modal honors an explicit direction and otherwise merges the Person with fewer Faces") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person with two test Faces and one with one.
     *
     * Assertions:
     *
     * With the two-face person as the source and `keepDirection=true`, the merge modal merges that person into the other. Without
     * `keepDirection` it swaps them, merging the one-face person into the two-face one.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val larger: Person = testApp.service.person.addPerson(Person())
        testContext.addTestFacesAndAssets(larger, assetCount = 2)
        val smaller: Person = testApp.service.person.addPerson(Person())
        testContext.addTestFacesAndAssets(smaller)

        def modal(params: Map[String, String]): String = {
          val response = mergeModal(host, repoId, larger, smaller, params)
          response.statusCode shouldBe 200
          response.text()
        }

        modal(Map("keepDirection" -> "true")) should include(s"/src/${larger.persistedId}/dest/${smaller.persistedId}")
        modal(Map.empty) should include(s"/src/${smaller.persistedId}/dest/${larger.persistedId}")
    }
  }

  test("Dropping one named Person onto another offers a choice of name, and an unnamed Person takes the existing name") {

    /**
     * Setup:
     *
     * A logged-in user's repository with "Bob", who has one test Face, "Tessa", who has two, and "Sam", with one, and an Unknown
     * person with two.
     *
     * Assertions:
     *
     * The modal for Bob and Tessa offers a `keepNameOf` choice of each one's ID, Tessa's, the destination's, checked, and an info
     * notice under it that asks for the choice. The modal for Sam and the Unknown person offers no choice and says in a warning
     * notice that the merged person will be named Sam.
     *
     * Edge cases:
     *
     * With `keepDirection`, as the rename dialog's offer asks, the modal for Bob and Tessa offers no choice and no notice.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        def person(name: Option[String], faces: Int): Person =
          val added: Person = testApp.service.person.addPerson(Person(name = name))
          testContext.addTestFacesAndAssets(added, assetCount = faces)
          testApp.service.person.getById(added.persistedId)
        val bob = person(Some("Bob"), faces = 1)
        val tessa = person(Some("Tessa"), faces = 2)
        val sam = person(Some("Sam"), faces = 1)
        val unknown = person(None, faces = 2)

        def modal(source: Person, dest: Person, params: Map[String, String] = Map.empty): String = {
          val response = mergeModal(host, repoId, source, dest, params)
          response.statusCode shouldBe 200
          response.text()
        }

        val named = modal(bob, tessa)
        named should include(s"""name="${Api.Field.Person.KEEP_NAME_OF}" value="${bob.persistedId}">""")
        named should include(s"""name="${Api.Field.Person.KEEP_NAME_OF}" value="${tessa.persistedId}" checked>""")
        named should include(s"""<p class="notice">${Const.UI.MERGE_CHOOSE_NAME}</p>""")

        val kept = modal(bob, tessa, Map("keepDirection" -> "true"))
        (kept should not).include(Api.Field.Person.KEEP_NAME_OF)
        (kept should not).include("notice")

        val nameless = modal(unknown, sam)
        (nameless should not).include(Api.Field.Person.KEEP_NAME_OF)
        nameless should include(s"""<p class="notice warning">${Const.UI.MERGE_TAKES_NAME.format("Sam")}</p>""")
    }
  }

  test("The merge modal returns focus to the rename button in the requested pane") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Persons named "Bob" and "Tessa".
     *
     * Assertions:
     *
     * The merge modal for Bob with `pane=duplicate` returns focus to Bob's rename pencil in the Duplicate pane. With no `pane`,
     * it names no control.
     *
     * Edge cases:
     *
     * An unknown `pane` is a 400 for the value, not for an unknown parameter.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val bob: Person = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val tessa: Person = testApp.service.person.addPerson(Person(name = Some("Tessa")))

        def modal(params: Map[String, String]): requests.Response =
          mergeModal(host, repoId, bob, tessa, Map("keepDirection" -> "true") ++ params)

        val fromPencil = modal(Map("pane" -> "duplicate"))
        fromPencil.statusCode shouldBe 200
        fromPencil.text() should include(s"""data-app-dialog-return-focus="#personRenameCtrl-duplicate-${bob.persistedId}"""")

        val plain = modal(Map.empty)
        plain.statusCode shouldBe 200
        (plain.text() should not).include("data-app-dialog-return-focus")

        val refused = modal(Map("pane" -> "side"))
        refused.statusCode shouldBe 400
        // Cask also answers 400 for a parameter the route does not declare
        (refused.text() should not).include("Unknown argument")
    }
  }

  test("Merging people returns no content and does not redirect to search results") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two People, each with one test Face.
     *
     * Assertions:
     *
     * Merging one into the other answers 204 with no Location header: the client owns the search parameters and runs the search
     * for the destination person itself.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val sourcePerson: Person = testApp.service.person.addPerson(Person())
        val destPerson: Person = testApp.service.person.addPerson(Person())
        testContext.addTestFacesAndAssets(sourcePerson)
        testContext.addTestFacesAndAssets(destPerson)

        val response = requests.put(
          s"$host/htmx/people/r/$repoId/src/${sourcePerson.persistedId}/dest/${destPerson.persistedId}",
          cookies = testContext.cookies,
          maxRedirects = 0,
          // The global compress decorator still labels the empty body as gzipped, which the client cannot unwrap
          autoDecompress = false,
          check = false
        )

        response.statusCode shouldBe 204
        response.headers.keys should not contain "location"
    }
  }

  test("Merging two named people keeps the chosen name and rejects an ID belonging to neither Person") {

    /**
     * Setup:
     *
     * A logged-in user's repository with People named "Bob", "Tessa" and "Sam", each with one test Face.
     *
     * Assertions:
     *
     * A merge of Bob into Tessa whose `keepNameOf` is Bob's ID answers 204, and Tessa's row is named "Bob". A merge of Sam into
     * that Person whose `keepNameOf` is the destination's own ID answers 204 and keeps "Bob".
     *
     * Edge cases:
     *
     * A `keepNameOf` of Sam, who is neither person, or a non-text one is a 400, and both people stay unchanged.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val List(bob, tessa, sam) = List("Bob", "Tessa", "Sam").map {
          name =>
            val person: Person = testApp.service.person.addPerson(Person(name = Some(name)))
            testContext.addTestFacesAndAssets(person)
            person
        }

        def merge(source: Person, keepNameOf: ujson.Value): requests.Response =
          requests.put(
            s"$host/htmx/people/r/$repoId/src/${source.persistedId}/dest/${tessa.persistedId}",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.Person.KEEP_NAME_OF -> keepNameOf)),
            cookies = testContext.cookies,
            autoDecompress = false,
            check = false
          )

        List[ujson.Value](sam.persistedId, ujson.Num(1)).foreach {
          keepNameOf =>
            merge(source = bob, keepNameOf = keepNameOf).statusCode shouldBe 400
            testApp.service.person.getById(tessa.persistedId).name shouldBe Some("Tessa")
            testApp.service.person.getById(bob.persistedId).numOfFaces shouldBe 1
        }

        merge(source = bob, keepNameOf = bob.persistedId).statusCode shouldBe 204
        testApp.service.person.getById(tessa.persistedId).name shouldBe Some("Bob")

        merge(source = sam, keepNameOf = tessa.persistedId).statusCode shouldBe 204
        testApp.service.person.getById(tessa.persistedId).name shouldBe Some("Bob")
    }
  }

  test("The merge modal and submission return 404 for merged people and bad matches") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" merged into a Person named "Tessa", a Person named "Carl" with one
     * test Face marked as a bad match, and a live Person named "Sam" with one test Face.
     *
     * Assertions:
     *
     * With Bob or Carl as the source and Sam as the destination, and the other way round, the merge modal is a 404 with no merge
     * form, and the merge is a 404. Neither person changes: its row, its Faces and whether it is live.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val List(tessa, bob, carl, sam) =
          List("Tessa", "Bob", "Carl", "Sam").map(name => testApp.service.person.addPerson(Person(name = Some(name))))
        testContext.addTestFacesAndAssets(carl)
        testContext.addTestFacesAndAssets(sam)
        testApp.service.person.merge(dest = tessa, source = bob)
        testApp.service.person.markAsBadMatch(carl)

        def state(person: Person) =
          val id = person.persistedId
          (
            testApp.service.person.getById(id),
            testApp.service.person.getPersonFaces(id).map(_.persistedId).toSet,
            testApp.service.person.getLive(Set(id)).nonEmpty)

        for (stale <- List(bob, carl); (source, dest) <- List(stale -> sam, sam -> stale))
          withClue(s"[${source.name.get}] into [${dest.name.get}]: ") {
            val before = List(source, dest).map(state)

            val modal = mergeModal(host, repoId, source, dest)
            modal.statusCode shouldBe 404
            (modal.text() should not).include("""id="mergePeople"""")

            peopleRoute(requests.put, host, repoId, s"src/${source.persistedId}/dest/${dest.persistedId}").statusCode shouldBe 404
            List(source, dest).map(state) shouldBe before
          }
    }
  }

  /** The Merge people modal asked to merge `source` into `dest` */
  private def mergeModal(
      host: String,
      repoId: String,
      source: Person,
      dest: Person,
      params: Map[String, String] = Map.empty): requests.Response =
    requests.get(
      s"$host/htmx/people/r/$repoId/modals/merge",
      params = Map("mergeSourceId" -> source.persistedId, "mergeDestId" -> dest.persistedId) ++ params,
      cookies = testContext.cookies,
      check = false
    )

  /** A request of a People route through the repository, with no body */
  private def peopleRoute(
      method: requests.Requester,
      host: String,
      repoId: String,
      path: String,
      params: Map[String, String] = Map.empty): requests.Response =
    method(
      s"$host/htmx/people/r/$repoId/$path",
      params = params,
      headers = Map("Accept-Encoding" -> "identity"),
      cookies = testContext.cookies,
      check = false)

  test("Every People route that takes a Person ID returns 404 for unknown people and people in another Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" with a Face, and a second repository of theirs with a Person named
     * "Eve" with a Face.
     *
     * Assertions:
     *
     * For an unknown Person ID and for Eve's, the choose-cover modal, the cover image, the merge modal and the merge with Bob
     * either way round, hide, show, the bad-match discard, the merge suggestions and the answer that they and Bob are different,
     * either way round, are all 404s without Eve's name. Neither repository changes.
     *
     * Edge cases:
     *
     * Bob's cover image set to Eve's Face, or to a Face ID that does not exist, is a 404 too.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        testContext.addTestFace(
          bob,
          testContext.insertAsset(testContext.makeAsset(repository = Some(repo))),
          TestContext.unitVector(1))
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
        val evesFace = testContext.addTestFace(
          eve,
          testContext.insertAsset(testContext.makeAsset(repository = Some(otherRepo))),
          TestContext.unitVector(2))
        testApp.service.repository.switchContextToRepository(repo)
        val ownBefore = testContext.rowsOf(repo)
        val othersBefore = testContext.rowsOf(otherRepo)
        val unknownId = java.util.UUID.randomUUID.toString
        val bobId = bob.persistedId

        for ((id, faceId) <- List(unknownId -> unknownId, eve.persistedId -> evesFace.persistedId)) withClue(s"[$id]: ") {
          val answers = List(
            peopleRoute(requests.get, host, repoId, "modals/choose-person-cover-face", Map("personId" -> id)),
            peopleRoute(requests.put, host, repoId, s"p/$id/cover-image", Map(Api.Field.FACE_ID -> faceId)),
            peopleRoute(requests.get, host, repoId, "modals/merge", Map("mergeSourceId" -> id, "mergeDestId" -> bobId)),
            peopleRoute(requests.get, host, repoId, "modals/merge", Map("mergeSourceId" -> bobId, "mergeDestId" -> id)),
            peopleRoute(requests.put, host, repoId, s"src/$id/dest/$bobId"),
            peopleRoute(requests.put, host, repoId, s"src/$bobId/dest/$id"),
            peopleRoute(requests.put, host, repoId, s"p/$id/hide"),
            peopleRoute(requests.put, host, repoId, s"p/$id/show"),
            peopleRoute(requests.delete, host, repoId, s"p/$id"),
            peopleRoute(requests.get, host, repoId, s"p/$id/merge-suggestions"),
            peopleRoute(requests.put, host, repoId, s"p/$id/distinct/$bobId"),
            peopleRoute(requests.put, host, repoId, s"p/$bobId/distinct/$id"),
            peopleRoute(requests.put, host, repoId, s"p/$bobId/cover-image", Map(Api.Field.FACE_ID -> faceId))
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

  test("Using another Person's Face or a Face in Trash as a cover returns 400 and keeps the current cover") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" with two Faces, the first his cover and the second on an asset in
     * the Trash, and a Person named "Ann" with a Face.
     *
     * Assertions:
     *
     * Setting Bob's cover to Ann's Face, or to his Face in the Trash, is a plain-text 400 with its own message. His cover stays.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val cover = testContext.addTestFace(bob, testContext.insertAsset(), TestContext.unitVector(1))
        // Read again, so the second Face finds the cover the first set
        val recycled = testContext.addTestFace(
          testApp.service.person.getById(bob.persistedId),
          testContext.insertAsset(),
          TestContext.unitVector(2))
        testApp.service.library.recycleAssets(Set(recycled.assetId.get))
        val ann = testApp.service.person.addPerson(Person(name = Some("Ann")))
        val annsFace = testContext.addTestFace(ann, testContext.insertAsset(), TestContext.unitVector(3))

        for (
          (face, message) <- List(annsFace -> Const.Msg.Err.COVER_FACE_NOT_THEIRS, recycled -> Const.Msg.Err.COVER_FACE_IN_TRASH)
        )
          withClue(s"[$message]: ") {
            val response =
              peopleRoute(
                requests.put,
                host,
                repoId,
                s"p/${bob.persistedId}/cover-image",
                Map(Api.Field.FACE_ID -> face.persistedId))
            response.statusCode shouldBe 400
            response.headers("content-type") shouldBe Seq("text/plain")
            response.text() shouldBe message
          }

        testApp.service.person.getById(bob.persistedId).coverFaceId shouldBe Some(cover.persistedId)
    }
  }

  test("The cover picker offers the Person's Faces outside Trash") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" with Faces on three assets, the second's asset recycled.
     *
     * Assertions:
     *
     * The choose-cover modal for Bob renders its face selector and offers his Faces on the first and third assets, not the one in
     * the Trash.
     *
     * Edge cases:
     *
     * The modal is asked for with the Person's ID alone, no width.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val faces = (1 to 3).toList.map(n => testContext.addTestFace(bob, testContext.insertAsset(), TestContext.unitVector(n)))
        val recycled = faces(1)
        testApp.service.library.recycleAssets(Set(recycled.assetId.get))

        val modal = peopleRoute(requests.get, host, repoId, "modals/choose-person-cover-face", Map("personId" -> bob.persistedId))

        modal.statusCode shouldBe 200
        modal.text() should include("""id="faceSelector"""")
        modal.text() should include(s"""data-face-id="${faces.head.persistedId}"""")
        modal.text() should include(s"""data-face-id="${faces(2).persistedId}"""")
        (modal.text() should not).include(s"""data-face-id="${recycled.persistedId}"""")
    }
  }

  /** A Person with Faces of the vector, each on its own asset */
  private def personWithFaces(features: Array[Float], count: Int = 1, name: Option[String] = None): Person = {
    val added: Person = testApp.service.person.addPerson(Person(name = name))
    for (_ <- 1 to count) testContext.addTestFace(added, testContext.insertAsset(), features)
    testApp.service.person.getById(added.persistedId)
  }

  private def mergeSuggestions(host: String, repoId: String, personId: String): String = {
    val response = peopleRoute(requests.get, host, repoId, s"p/$personId/merge-suggestions")
    response.statusCode shouldBe 200
    response.text().stripPrefix("<!doctype html>").trim
  }

  test("The merge suggestions panel uses the known name, and is empty without suggestions") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two pairs of people with near average faces: "Anna Lee" and an unnamed Person, and two
     * unnamed people. One more Person is near nobody.
     *
     * Assertions:
     *
     * The question names Anna, by her whole name, from either side of her pair, and the viewed Person where neither has a name.
     * The suggested Person's name links to their results.
     *
     * Edge cases:
     *
     * The panel of the Person near nobody is empty.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val List(v1, v2, v3, v4) = List(41, 42, 43, 44).map(TestContext.unitVector): @unchecked
        val anna = personWithFaces(v1, name = Some("Anna Lee"))
        val near = personWithFaces(TestContext.between(v1, v2, 5))
        val viewed = personWithFaces(v3)
        val alsoNameless = personWithFaces(TestContext.between(v3, v2, 5))
        val alone = personWithFaces(v4)

        def question(person: Person): String =
          """(?s)<p class="question">(.*?)</p>""".r
            .findFirstMatchIn(mergeSuggestions(host, repoId, person.persistedId))
            .map(_.group(1).trim)
            .get
        question(anna) shouldBe "Is this also Anna Lee?"
        question(near) shouldBe "Is this Anna Lee?"
        question(viewed) shouldBe s"Is this also ${viewed.name.get}?"
        question(alsoNameless) shouldBe s"Is this also ${alsoNameless.name.get}?"

        mergeSuggestions(host, repoId, anna.persistedId) should include(s"${Api.Field.Search.PERSON_ID}=${near.persistedId}")
        mergeSuggestions(host, repoId, alone.persistedId) shouldBe ""
    }
  }

  test("The merge suggestions panel shows up to three Faces a side, the cover first") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person with four Faces, whose cover is the last of them, and a near Person with one
     * Face and no cover.
     *
     * Assertions:
     *
     * The first Person's side shows three Faces, their cover first. The near Person's shows the no-cover placeholder in the
     * cover's place, then their Face.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val vector = TestContext.unitVector(45)
        val viewed = personWithFaces(vector, count = 4)
        val cover = testApp.service.person.getPersonFaces(viewed.persistedId).last.persistedId
        testApp.service.person.setFaceAsCover(viewed.persistedId, cover): Unit
        val coverless = personWithFaces(TestContext.between(vector, TestContext.unitVector(46), 5))
        val onlyFace = coverless.coverFaceId.get
        testApp.service.person.updateById(coverless.persistedId, Map(FieldConst.Person.COVER_FACE_ID -> None))

        /** The Face IDs of each side in their order, "none" for the placeholder */
        val sides = mergeSuggestions(host, repoId, viewed.persistedId)
          .split("class=\"faces\"")
          .tail
          .map(
            side =>
              s"""/${Const.DataStore.FACE}/([^"]+)"|class="(no-cover)"""".r
                .findAllMatchIn(side)
                .map(found => Option(found.group(1)).getOrElse("none"))
                .toList)
          .toList

        val List(viewedSide, suggestedSide) = sides: @unchecked
        viewedSide.size shouldBe 3
        viewedSide.distinct.size shouldBe 3
        viewedSide.head shouldBe cover
        suggestedSide shouldBe List("none", onlyFace)
    }
  }

  test("Marking two people as different empties the panel until the undo") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two people with near average faces.
     *
     * Assertions:
     *
     * The answer and its undo each return no content. The panel is empty only between the two.
     *
     * Edge cases:
     *
     * An ID that is no UUID, in either place, is a 400 on each route.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val vector = TestContext.unitVector(47)
        val viewed = personWithFaces(vector).persistedId
        val near = personWithFaces(TestContext.between(vector, TestContext.unitVector(48), 5)).persistedId

        mergeSuggestions(host, repoId, viewed) should include(near)
        peopleRoute(requests.put, host, repoId, s"p/$viewed/distinct/$near").statusCode shouldBe 204
        mergeSuggestions(host, repoId, viewed) shouldBe ""
        peopleRoute(requests.delete, host, repoId, s"p/$viewed/distinct/$near").statusCode shouldBe 204
        mergeSuggestions(host, repoId, viewed) should include(near)

        val badId = "not-a-uuid"
        peopleRoute(requests.get, host, repoId, s"p/$badId/merge-suggestions").statusCode shouldBe 400
        for (
          method <- List(requests.put, requests.delete); path <- List(s"p/$badId/distinct/$near", s"p/$viewed/distinct/$badId")
        )
          peopleRoute(method, host, repoId, path).statusCode shouldBe 400
    }
  }

  test("Merge suggestions appear only on a Person's results in Browse or Triage") {

    /**
     * Setup:
     *
     * A User who holds Organize, in a Library with a Person with a Face.
     *
     * Assertions:
     *
     * The Person's results in Browse and in Triage hold the panel's host. Those in the Trash, on the map, of a map area and of a
     * filtered search do not, nor do results that name no Person.
     *
     * Edge cases:
     *
     * A User who holds every Permission but Organize gets no host.
     */
    val ofPerson = List(Map.empty, Map("view" -> "triage"))
    val withoutHost =
      List(Map("view" -> "trashbin"), Map("layout" -> "map"), Map("bbox" -> "0,0,10,10"), Map("takenFrom" -> "2020-01-01"))

    for (permissions <- List(Permissions.of(Permission.Organize), Permissions(Permissions.all.mask & ~Permission.Organize.mask)))
      withClue(s"[$permissions]: ") {
        testContext = new TestContext(testApp)
        val repoId = loginAs(AccountType.User, permissions)

        withServer(App) {
          host =>
            val person = personWithFaces(TestContext.unitVector(49)).persistedId
            def hasHost(params: Map[String, String]): Boolean = {
              val response =
                requests.get(s"$host/htmx/search/r/$repoId", params = params, cookies = testContext.cookies, check = false)
              response.statusCode shouldBe 200
              response.text().contains(s"mergeSuggestions-$person")
            }
            def ofThePerson(params: Map[String, String]): Boolean = hasHost(params + ("personId" -> person))

            ofPerson.map(ofThePerson).distinct shouldBe List(permissions.has(Permission.Organize))
            withoutHost.filter(ofThePerson) shouldBe Nil
            hasHost(Map.empty) shouldBe false
        }
      }
  }
}
