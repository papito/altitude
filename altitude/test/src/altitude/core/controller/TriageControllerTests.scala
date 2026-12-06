package altitude.core.controller

import altitude.test.TestContext
import java.time.OffsetDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.models.Folder
import altitude.core.models.Person
import altitude.core.util.TriageSubset

/** The Triage routes: the Triage summary, the scope dialog of an explorer click in Triage, and Quick view */
@DoNotDiscover class TriageControllerTests extends ControllerTestCore {

  // Identity encoding, since the client cannot read a compressed empty body (the 204)
  private def get(host: String, path: String, params: Map[String, String] = Map.empty) =
    requests.get(
      s"$host/htmx/triage/r/${testContext.repositories.head.persistedId}/$path",
      params = params,
      headers = Map("Accept-Encoding" -> "identity"),
      cookies = testContext.cookies,
      check = false
    )

  private def summary(host: String) = get(host, "summary")
  private def scope(host: String, params: (String, String)*) = get(host, "dialogs/scope", params.toMap)
  private def quickView(host: String, folderId: String) = get(host, "modals/quick-view", Map("folderId" -> folderId))

  /** The text a reader sees: the markup dropped and the white space collapsed */
  private def plain(html: String): String =
    html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").replaceAll(" ([.,])", "$1").trim

  /** The text of the link carrying `attribute`, when there is one */
  private def linkText(html: String, attribute: String): Option[String] =
    s"""<a\\b[^>]*${java.util.regex.Pattern.quote(attribute)}[^>]*>([^<]*)</a>""".r
      .findFirstMatchIn(html)
      .map(_.group(1).trim)

  /** The assets whose Previews a page shows, in its order */
  private def previewsOf(html: String): List[String] =
    s"""<img\\b[^>]*src="/content/r/[^/"]+/${Const.DataStore.PREVIEW}/([^"]+)"""".r
      .findAllMatchIn(html)
      .map(_.group(1))
      .toList

  private def triagedWithFaceOf(person: Person): Asset = {
    val asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testContext.addTestFace(person, asset, TestContext.unitVector(1))
    asset
  }

  private def triaged(): Asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))

  private def inFolder(folder: Folder): Asset = testContext.insertAsset(testContext.makeAsset(folder = Some(folder)))

  private val unknownPeopleSubset = s"""data-app-search-subset="${TriageSubset.UnknownPeople.apiValue}""""
  private val noLocationSubset = s"""data-app-search-subset="${TriageSubset.NoLocation.apiValue}""""
  private val allOfTriage = """data-app-search-person-id="""""

  test("The Triage summary counts the items in triage, those with Unknown people and those in no Location") {

    /**
     * Setup:
     *
     * A logged-in user's repository with three triaged assets: one with a Face of an unnamed person, one with such a Face in a
     * Location, and one with neither. Also a sorted asset with such a Face, and a recycled triaged one.
     *
     * Assertions:
     *
     * The summary counts 3 items in triage, 2 with unknown people and 2 in no Location. The total is plain text; each subset
     * count is a search trigger for its Triage subset, with an accessible name saying what it shows.
     *
     * Edge cases:
     *
     * The sorted asset and the recycled triaged one are counted nowhere.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        triagedWithFaceOf(unknown)
        val inBeach = triagedWithFaceOf(unknown)
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        testApp.service.location.addAssets(beach.persistedId, Set(inBeach.persistedId))
        triaged()
        val sorted = testContext.insertAsset()
        testContext.addTestFace(unknown, sorted, TestContext.unitVector(1))
        testApp.service.library.recycleAssets(Set(triagedWithFaceOf(unknown).persistedId))

        val response = summary(host)
        response.statusCode shouldBe 200
        val page = response.text()
        plain(page) shouldBe "There are 3 items in triage. 2 have unknown people. 2 have no Locations."
        page should include("""class="notice triage-summary"""")
        (page should not).include(allOfTriage)
        page.split("<a ").length shouldBe 3
        linkText(page, unknownPeopleSubset) shouldBe Some("2")
        linkText(page, noLocationSubset) shouldBe Some("2")
        page.split("<a ").drop(1).foreach {
          link =>
            link should include("""data-app-search="click"""")
            link should include("aria-label=")
        }
        page should include("""aria-label="Show the 2 items in triage with unknown people"""")
        page should include("""aria-label="Show the 2 items in triage with no Location"""")
    }
  }

  test("The Triage summary of one item is in the singular") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one triaged asset, with a Face of an unnamed person and in no Location.
     *
     * Assertions:
     *
     * The summary is in the singular, the total plain text and each subset count a search trigger.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        triagedWithFaceOf(testApp.service.person.addPerson(Person()))

        val page = summary(host).text()
        plain(page) shouldBe "There is 1 item in triage. 1 has unknown people. 1 has no Location."
        (page should not).include(allOfTriage)
        linkText(page, unknownPeopleSubset) shouldBe Some("1")
        linkText(page, noLocationSubset) shouldBe Some("1")
        page should include("""aria-label="Show the 1 item in triage with unknown people"""")
        page should include("""aria-label="Show the 1 item in triage with no Location"""")
    }
  }

  test("A count of zero in the Triage summary is plain text") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two triaged assets, each with a Face of a named person, both in the Location "Beach".
     *
     * Assertions:
     *
     * The summary says none have unknown people and all have a Location, with no link.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val named = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        testApp.service.location
          .addAssets(beach.persistedId, Set(triagedWithFaceOf(named).persistedId, triagedWithFaceOf(named).persistedId))

        val page = summary(host).text()
        plain(page) shouldBe "There are 2 items in triage. None have unknown people. All have a Location."
        (page should not).include("<a ")
    }
  }

  test("An empty triage is one sentence with no link") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a sorted asset with a Face of an unnamed person, in no Location, and nothing in triage.
     *
     * Assertions:
     *
     * The summary is the one sentence that triage is empty, with no link.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val sorted = testContext.insertAsset()
        testContext.addTestFace(testApp.service.person.addPerson(Person()), sorted, TestContext.unitVector(1))

        val page = summary(host).text()
        plain(page) shouldBe "There are no items in triage."
        (page should not).include("<a ")
    }
  }

  test("Triage's row holds the Triage summary while the results are all of Triage, and the Triage-only notice otherwise") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one Person and one folder.
     *
     * Assertions:
     *
     * Triage's results hold the row with the summary's host and no Triage-only notice. Triage's results narrowed by Search text,
     * by the Person, by a folder, by a subset, by a date range or by a map area hold the row with the Triage-only notice and its
     * "Show all results (in new tab)" link opening in a new tab, and no summary's host, as they hold no Curate All.
     *
     * Edge cases:
     *
     * A sort, a grouping and the map layout narrow nothing: Triage's results under each still hold the summary's host. The
     * repository and trash views' results hold no row.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val person = testApp.service.person.addPerson(Person())
        val folder = testApp.service.folder.add("Trips")

        def results(params: Map[String, String]) =
          requests
            .get(
              s"$host/htmx/search/r/${testContext.repository.persistedId}",
              params = Map("view" -> "triage") ++ params,
              cookies = testContext.cookies
            )
            .text()

        val narrowed = List(
          Map("q" -> "beach"),
          Map("personId" -> person.persistedId),
          Map("folderId" -> folder.persistedId),
          Map("subset" -> TriageSubset.UnknownPeople.apiValue),
          Map("subset" -> TriageSubset.NoLocation.apiValue),
          Map("takenFrom" -> "2024-01-01"),
          Map("bbox" -> "0,0,10,10"),
          Map("bbox" -> "0,0,10,10", "layout" -> "map")
        )
        for (params <- narrowed)
          withClue(params) {
            val page = results(params)
            page should include("""id="triageRow"""")
            page should include("""id="triageOnlyNotice"""")
            page should include("Only showing Triage results.")
            page should include("Show all results (in new tab)")
            page should include("""target="_blank"""")
            (page should not).include("triageSummary")
          }

        for (params <- List(Map("view" -> "repository"), Map("view" -> "trashbin")))
          withClue(params) {
            val page = results(params)
            (page should not).include("triageRow")
            (page should not).include("triageOnlyNotice")
            (page should not).include("triageSummary")
          }

        val whole = List(Map.empty, Map("sort" -> "filename0"), Map("groupBy" -> "sequence"), Map("layout" -> "map"))
        for (params <- whole)
          withClue(params) {
            val page = results(params)
            page should include("""id="triageRow"""")
            page should include("""id="triageSummary"""")
            (page should not).include("triageOnlyNotice")
          }
    }
  }

  test("A Person's scope dialog is a 204 with triaged assets, and otherwise offers the Person in Browse") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Bob, who has a Face on a triaged asset, and Alice, who has a Face on a sorted asset
     * only.
     *
     * Assertions:
     *
     * Bob's scope dialog is an empty 204, so the click searches Triage. Alice's is a dialog titled with her name saying she has
     * nothing in Triage, with a link opening Browse scoped to her in a new tab, and Close.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val repoId = testContext.repository.persistedId
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        triagedWithFaceOf(bob)
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        testContext.addTestFace(alice, testContext.insertAsset(), TestContext.unitVector(2))

        val searches = scope(host, Api.Field.Search.PERSON_ID -> bob.persistedId)
        searches.statusCode shouldBe 204
        searches.text() shouldBe ""

        val response = scope(host, Api.Field.Search.PERSON_ID -> alice.persistedId)
        response.statusCode shouldBe 200
        val page = response.text()
        page should include("""data-app-fragment="modal"""")
        page should include("""data-app-modal-title="Alice"""")
        plain(page) should include("This person has no assets assigned in Triage")
        page should include(s"""href="/r/$repoId?personId=${alice.persistedId}" target="_blank" rel="noopener"""")
        linkText(page, "target=\"_blank\"") shouldBe Some("Show person in new tab")
        plain(page) should include("Close")
        (plain(page) should not).include("Quick view")
    }
  }

  test("A Location's scope dialog is a 204 with triaged assets, offers Browse with sorted ones, and Close alone without") {

    /**
     * Setup:
     *
     * A logged-in user's repository with three Locations: Beach holding a triaged asset, Park holding a sorted asset, and Lake
     * holding nothing.
     *
     * Assertions:
     *
     * Beach's scope dialog is an empty 204. Park's says it has nothing in Triage, with a link opening Browse scoped to it in a
     * new tab, and Close.
     *
     * Edge cases:
     *
     * Lake, empty everywhere, says it has no assets and offers Close alone. A Category, which holds no assets, is a 400.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val repoId = testContext.repository.persistedId
        val locations = testApp.service.location
        val beach = locations.addLocation("Beach", 1, 2)
        locations.addAssets(beach.persistedId, Set(triaged().persistedId))
        val park = locations.addLocation("Park", 3, 4)
        locations.addAssets(park.persistedId, Set(testContext.insertAsset().persistedId))
        val lake = locations.addLocation("Lake", 5, 6)

        val searches = scope(host, Api.Field.Search.LOCATION_ID -> beach.persistedId)
        searches.statusCode shouldBe 204
        searches.text() shouldBe ""

        val parkPage = scope(host, Api.Field.Search.LOCATION_ID -> park.persistedId).text()
        parkPage should include("""data-app-modal-title="Park"""")
        plain(parkPage) should include("This Location has no assets in Triage")
        parkPage should include(s"""href="/r/$repoId?locationId=${park.persistedId}" target="_blank" rel="noopener"""")
        linkText(parkPage, "target=\"_blank\"") shouldBe Some("Show Location in new tab")
        plain(parkPage) should include("Close")

        val lakeResponse = scope(host, Api.Field.Search.LOCATION_ID -> lake.persistedId)
        lakeResponse.statusCode shouldBe 200
        val lakePage = lakeResponse.text()
        plain(lakePage) should include("This Location has no assets")
        (plain(lakePage) should not).include("in Triage")
        (lakePage should not).include("<a ")
        plain(lakePage) should include("Close")

        val italy = locations.addCategory("Italy")
        scope(host, Api.Field.Search.LOCATION_ID -> italy.persistedId).statusCode shouldBe 400
    }
  }

  test("A folder's scope dialog is a 204 when the folder or a subfolder holds a triaged asset") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips and its subfolder Italy, a triaged asset moved into Italy, and a sorted
     * asset in Trips. The folder Old holds only a triaged asset recycled from it.
     *
     * Assertions:
     *
     * The scope dialogs of Trips and of Italy are both an empty 204, so the client searches Triage scoped to the folder.
     *
     * Edge cases:
     *
     * Old, whose only triaged asset is in the trash, is no 204 but its dialog, since Triage leaves the trash out.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val italy = testApp.service.folder.add("Italy", Some(trips.persistedId))
        val old = testApp.service.folder.add("Old")
        testContext.insertAsset(testContext.makeAsset(folder = Some(italy), isTriaged = true))
        inFolder(trips)
        val recycled = testContext.insertAsset(testContext.makeAsset(folder = Some(old), isTriaged = true))
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        for (folder <- List(trips, italy)) {
          val response = scope(host, Api.Field.Search.FOLDER_ID -> folder.persistedId)
          withClue(s"${folder.name}: ")(response.statusCode shouldBe 204)
          response.text() shouldBe ""
        }

        val oldResponse = scope(host, Api.Field.Search.FOLDER_ID -> old.persistedId)
        oldResponse.statusCode shouldBe 200
        plain(oldResponse.text()) should include("This folder has no assets")
    }
  }

  test(
    "A folder's scope dialog without triaged assets counts its sorted ones and those of its subfolders, with Browse and Quick view") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips and its subfolder Italy: two sorted assets in Trips and one in Italy,
     * and a recycled asset in Trips. An empty folder, Empty.
     *
     * Assertions:
     *
     * Trips' scope dialog, titled "Trips", says it has no assets in Triage and counts 3 in the library, with a link opening
     * Browse scoped to the folder in a new tab, a Quick view button loading into the general modal host, and Close.
     *
     * Edge cases:
     *
     * The recycled asset is not counted. Empty says it has no assets and offers Close alone. The root folder is a 400, and so is
     * a request naming no scope or two.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val repoId = testContext.repository.persistedId
        val trips = testApp.service.folder.add("Trips")
        val italy = testApp.service.folder.add("Italy", Some(trips.persistedId))
        val empty = testApp.service.folder.add("Empty")
        inFolder(trips)
        inFolder(trips)
        inFolder(italy)
        testApp.service.library.recycleAssets(Set(inFolder(trips).persistedId))

        val response = scope(host, Api.Field.Search.FOLDER_ID -> trips.persistedId)
        response.statusCode shouldBe 200
        val page = response.text()
        page should include("""data-app-fragment="modal"""")
        page should include("""data-app-modal-title="Trips"""")
        plain(page) should include("This folder has no assets in Triage, and 3 in the library")
        page should include(s"""href="/r/$repoId?folderId=${trips.persistedId}" target="_blank" rel="noopener"""")
        linkText(page, "target=\"_blank\"") shouldBe Some("Show in new tab")
        page should include(s"""hx-get="/htmx/triage/r/$repoId/modals/quick-view"""")
        page should include(s"""hx-vals='{"folderId": "${trips.persistedId}"}'""")
        page should include("""hx-target="#modalContent"""")
        plain(page) should include("Quick view")
        plain(page) should include("Close")

        val emptyPage = scope(host, Api.Field.Search.FOLDER_ID -> empty.persistedId).text()
        plain(emptyPage) should include("This folder has no assets")
        (plain(emptyPage) should not).include("in Triage")
        (emptyPage should not).include("<a ")
        (emptyPage should not).include("hx-get")
        plain(emptyPage) should include("Close")

        scope(host, Api.Field.Search.FOLDER_ID -> testContext.repository.rootFolderId).statusCode shouldBe 400
        scope(host).statusCode shouldBe 400
        scope(
          host,
          Api.Field.Search.FOLDER_ID -> trips.persistedId,
          Api.Field.Search.LOCATION_ID -> testApp.service.location.addLocation("Lake", 5, 6).persistedId).statusCode shouldBe 400
    }
  }

  test("Quick view shows an edited asset's edited Preview by revision") {

    /**
     * Setup:
     *
     * A folder holding two imported assets, one of them with a saved Edit, rendered as revision 1.
     *
     * Assertions:
     *
     * Quick view of the folder shows the edited asset's Preview by its URL with `?v=1`, and the other's by the plain URL.
     */
    testContext.persistRepository()
    login()
    val folder = testApp.service.folder.add("Edited")
    val edited = testContext.persistAsset(folder = Some(folder))
    val plain = testContext.persistAsset(folder = Some(folder))
    testApp.service.assetEdit.save(edited.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), testContext.user)
    testApp.service.editRender.render(edited.persistedId)

    withServer(App) {
      host =>
        previewsOf(quickView(host, folder.persistedId).text()).toSet shouldBe
          Set(s"${edited.persistedId}?v=1", plain.persistedId)
    }
  }

  test("Quick view shows a folder's first 100 assets by newest import under its path, read-only") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folders Trips › Italy › Rome: 100 sorted assets in Italy, the oldest imported in
     * 2020, and one in Rome imported last, in 2030, so Italy holds 101.
     *
     * Assertions:
     *
     * Italy's Quick view is a modal headed by the path Trips › Italy as plain crumbs, with 100 Previews, newest import first:
     * Rome's first, the 2020 one left out. Its footer shows 100 of 101 with a link opening Browse scoped to Italy in a new tab.
     *
     * Edge cases:
     *
     * Nothing in it is a search trigger, opens Asset detail, or carries the grid's selection and drag hooks. Rome's Quick view of
     * one asset has no footer. The root folder is a 400.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val repoId = testContext.repository.persistedId
        val trips = testApp.service.folder.add("Trips")
        val italy = testApp.service.folder.add("Italy", Some(trips.persistedId))
        val rome = testApp.service.folder.add("Rome", Some(italy.persistedId))
        val inItaly = (1 to 100).map(_ => inFolder(italy))
        val oldest = inItaly.head
        testContext.setAssetDates(oldest.persistedId, None, OffsetDateTime.parse("2020-01-01T00:00:00Z"))
        val newest = inFolder(rome)
        testContext.setAssetDates(newest.persistedId, None, OffsetDateTime.parse("2030-01-01T00:00:00Z"))

        val response = quickView(host, italy.persistedId)
        response.statusCode shouldBe 200
        val page = response.text()
        page should include("""data-app-fragment="modal"""")
        page should include("""data-app-modal-title="Quick view"""")
        page should include(
          """<span class="crumb">Trips</span><i class="fas fa-chevron-right sep" aria-hidden="true"></i><span class="leaf">Italy</span>""")
        val shown = previewsOf(page)
        shown.size shouldBe 100
        shown.head shouldBe newest.persistedId
        shown.toSet shouldBe (inItaly.tail.map(_.persistedId).toSet + newest.persistedId)
        (page should not).include(oldest.persistedId)
        plain(page) should include("Showing 100 of 101")
        page should include(s"""href="/r/$repoId?folderId=${italy.persistedId}" target="_blank" rel="noopener"""")
        linkText(page, "target=\"_blank\"") shouldBe Some("Show in new tab")
        for (hook <- List("data-app-search", "hx-get", "drag-drop", "data-asset-id", "checkmark", "class=\"cell"))
          withClue(s"$hook: ")((page should not).include(hook))

        val romePage = quickView(host, rome.persistedId).text()
        previewsOf(romePage) shouldBe List(newest.persistedId)
        (plain(romePage) should not).include("Showing")
        (romePage should not).include("<a ")

        quickView(host, testContext.repository.rootFolderId).statusCode shouldBe 400
    }
  }

  test("Every Triage route is a 404 for an unknown ID and for another repository's") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second repository of theirs with the folder "Eve's folder", the Person Eve and the
     * Location "Eve's place".
     *
     * Assertions:
     *
     * Through the first repository, the scope dialog of a folder, a Person or a Location, and Quick view, answer 404 for an
     * unknown ID and for the second repository's, and no answer carries its names.
     */
    val repo = testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val folder = testApp.service.folder.add("Eve's folder")
        val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
        val place = testApp.service.location.addLocation("Eve's place", 1, 2)
        testApp.service.repository.switchContextToRepository(repo)
        val unknownId = java.util.UUID.randomUUID.toString

        for (
          (param, foreignId) <- List(
            Api.Field.Search.FOLDER_ID -> folder.persistedId,
            Api.Field.Search.PERSON_ID -> eve.persistedId,
            Api.Field.Search.LOCATION_ID -> place.persistedId)
        ) withClue(s"$param: ") {
          scope(host, param -> unknownId).statusCode shouldBe 404
          val foreign = scope(host, param -> foreignId)
          foreign.statusCode shouldBe 404
          (foreign.text() should not).include("Eve")
        }

        quickView(host, unknownId).statusCode shouldBe 404
        val foreign = quickView(host, folder.persistedId)
        foreign.statusCode shouldBe 404
        (foreign.text() should not).include("Eve")
    }
  }

  test("A Person's scope dialog is a 404 for a Person merged away and for a bad match") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person named "Bob" merged into a Person named "Tessa", and a Person named "Carl"
     * marked as a bad match, each of the three with a Face on a sorted asset.
     *
     * Assertions:
     *
     * The scope dialog answers 404 for Bob and for Carl without naming them, while Tessa gets her dialog.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        val tessa = testApp.service.person.addPerson(Person(name = Some("Tessa")))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val carl = testApp.service.person.addPerson(Person(name = Some("Carl")))
        List(tessa, bob, carl).foreach {
          person => testContext.addTestFace(person, testContext.insertAsset(), TestContext.unitVector(1))
        }
        testApp.service.person.merge(dest = tessa, source = bob)
        testApp.service.person.markAsBadMatch(carl)

        for ((person, name) <- List(bob -> "Bob", carl -> "Carl")) withClue(s"$name: ") {
          val response = scope(host, Api.Field.Search.PERSON_ID -> person.persistedId)
          response.statusCode shouldBe 404
          (response.text() should not).include(name)
        }

        val live = scope(host, Api.Field.Search.PERSON_ID -> tessa.persistedId)
        live.statusCode shouldBe 200
        live.text() should include("Tessa")
    }
  }
}
