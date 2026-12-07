package altitude.core.controller

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe, startWith }

import altitude.core.App
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Person
import altitude.core.util.TriageSubset

/**
 * Triage's own route, the Triage summary, and what Triage's results show around the grid: the summary's host, the Triage-only
 * notice, and the empty state of narrowed results that find nothing
 */
@DoNotDiscover class TriageControllerTests extends ControllerTestCore {

  private def summary(host: String) =
    requests.get(
      s"$host/htmx/triage/r/${testContext.repositories.head.persistedId}/summary",
      cookies = testContext.cookies,
      check = false
    )

  /** A first page of Triage's results, unless `params` names another view */
  private def results(host: String, params: Map[String, String]): String =
    requests
      .get(
        s"$host/htmx/search/r/${testContext.repository.persistedId}",
        params = Map("view" -> "triage") ++ params,
        cookies = testContext.cookies
      )
      .text()

  /** The text a reader sees: the markup dropped and the white space collapsed */
  private def plain(html: String): String =
    html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").replaceAll(" ([.,])", "$1").trim

  /** The text of the link carrying `attribute`, when there is one */
  private def linkText(html: String, attribute: String): Option[String] =
    s"""<a\\b[^>]*${java.util.regex.Pattern.quote(attribute)}[^>]*>([^<]*)</a>""".r
      .findFirstMatchIn(html)
      .map(_.group(1).trim)

  private val emptyStateStart = """<div id="triageEmpty""""

  /**
   * The page from the empty state on. The results title comes before it, so an icon found here is the empty state's, not the
   * title's
   */
  private def emptyStateOf(page: String): String = {
    page should include(emptyStateStart)
    page.substring(page.indexOf(emptyStateStart))
  }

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
     * A logged-in user's repository with a triaged asset in the folder "Trips", in no Location, with a Face of an unnamed Person.
     *
     * Assertions:
     *
     * Triage's results hold the row with the summary's host and no Triage-only notice. Triage's results narrowed to the asset by
     * the Person, by the folder or by either subset, and on the map narrowed by Search text, by a date range or by a map area,
     * hold the row with the Triage-only notice and its "Show all results (in new tab)" link opening in a new tab, and no
     * summary's host, as they hold no Curate All. None of them shows the empty state.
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
        val asset = testContext.insertAsset(testContext.makeAsset(folder = Some(folder), isTriaged = true))
        testContext.addTestFace(person, asset, TestContext.unitVector(1))

        // The map keeps its notice whatever it finds, so the narrowings that find nothing here are asked for on the map
        val onTheMap = Map("layout" -> "map")
        val narrowed = List(
          Map("personId" -> person.persistedId),
          Map("folderId" -> folder.persistedId),
          Map("subset" -> TriageSubset.UnknownPeople.apiValue),
          Map("subset" -> TriageSubset.NoLocation.apiValue),
          Map("q" -> "beach") ++ onTheMap,
          Map("takenFrom" -> "2999-01-01") ++ onTheMap,
          Map("bbox" -> "0,0,10,10") ++ onTheMap
        )
        for (params <- narrowed)
          withClue(params) {
            val page = results(host, params)
            page should include("""id="triageRow"""")
            page should include("""id="triageOnlyNotice"""")
            page should include("Only showing Triage results.")
            page should include("Show all results (in new tab)")
            page should include("""target="_blank"""")
            (page should not).include("triageSummary")
            (page should not).include("triageEmpty")
          }

        for (params <- List(Map("view" -> "repository"), Map("view" -> "trashbin")))
          withClue(params) {
            val page = results(host, params)
            (page should not).include("triageRow")
            (page should not).include("triageOnlyNotice")
            (page should not).include("triageSummary")
          }

        val whole = List(Map.empty, Map("sort" -> "filename0"), Map("groupBy" -> "sequence"), Map("layout" -> "map"))
        for (params <- whole)
          withClue(params) {
            val page = results(host, params)
            page should include("""id="triageRow"""")
            page should include("""id="triageSummary"""")
            (page should not).include("triageOnlyNotice")
          }
    }
  }

  test("Narrowed results in Triage that find nothing say so under the scope's icon, with the way to Browse when it finds some") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one triaged asset, in no folder and with no Face. The folder "Trips", the Person "Bob"
     * and the Location "Beach" each hold a sorted asset. The folder "Empty", the Person "Nobody" and the Location "Park" hold
     * none, and the folder "Old" holds only a recycled asset.
     *
     * Assertions:
     *
     * Triage's results for Trips, Bob and Beach, on the grid and grouped by Sequence, show the empty state as a status: "No
     * triaged assets" under the folder's, a person's and a Location's icon, then "Show all results (in new tab)", a link opening
     * in a new tab. Their page has no Triage row, so neither the Triage-only notice nor the summary's host. Search text, an
     * Unknown people subset and a date range that find nothing show it under the Search text's, the subset's and the filters'
     * icons.
     *
     * Edge cases:
     *
     * Empty, Nobody, Park and Old show the empty state with no link, since Browse finds nothing there either; Old's recycled
     * asset is not found. Trips on the map keeps the Triage-only notice and shows no empty state. Empty in the repository view
     * shows none, and neither does the whole of Triage.
     */
    testContext.persistRepository()
    login()
    withServer(App) {
      host =>
        triaged()
        val trips = testApp.service.folder.add("Trips")
        inFolder(trips)
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        testContext.addTestFace(bob, testContext.insertAsset(), TestContext.unitVector(1))
        val beach = testApp.service.location.addLocation("Beach", 1, 2)
        testApp.service.location.addAssets(beach.persistedId, Set(testContext.insertAsset().persistedId))

        val empty = testApp.service.folder.add("Empty")
        val nobody = testApp.service.person.addPerson(Person(name = Some("Nobody")))
        val park = testApp.service.location.addLocation("Park", 3, 4)
        val old = testApp.service.folder.add("Old")
        testApp.service.library.recycleAssets(Set(inFolder(old).persistedId))

        val inSequences = Map("groupBy" -> "sequence")
        val withBrowse = List(
          Map("folderId" -> trips.persistedId) -> "fa-folder",
          Map("personId" -> bob.persistedId) -> "fa-user",
          Map("locationId" -> beach.persistedId) -> "fa-map-marker-alt"
        )
        for ((params, icon) <- withBrowse; grouping <- List(Map.empty, inSequences))
          withClue(params ++ grouping) {
            val page = results(host, params ++ grouping)
            val emptyState = emptyStateOf(page)
            emptyState should include("""role="status"""")
            emptyState should include(s"""<i class="fas $icon" aria-hidden="true"></i>""")
            plain(emptyState) shouldBe "No triaged assets Show all results (in new tab)"
            linkText(emptyState, """target="_blank"""") shouldBe Some("Show all results (in new tab)")
            (page should not).include("triageRow")
            (page should not).include("triageOnlyNotice")
            (page should not).include("triageSummary")
          }

        val otherScopes = List(
          Map("q" -> "nothing like it") -> "fa-search",
          Map("subset" -> TriageSubset.UnknownPeople.apiValue) -> "fa-user-secret",
          Map("takenFrom" -> "2999-01-01") -> "fa-sliders-h"
        )
        for ((params, icon) <- otherScopes)
          withClue(params) {
            val emptyState = emptyStateOf(results(host, params))
            emptyState should include(s"""<i class="fas $icon" aria-hidden="true"></i>""")
            plain(emptyState) should startWith("No triaged assets")
          }

        val withoutBrowse = List(
          Map("folderId" -> empty.persistedId),
          Map("personId" -> nobody.persistedId),
          Map("locationId" -> park.persistedId),
          Map("folderId" -> old.persistedId)
        )
        for (params <- withoutBrowse)
          withClue(params) {
            val emptyState = emptyStateOf(results(host, params))
            plain(emptyState) shouldBe "No triaged assets"
            (emptyState should not).include("<a ")
          }

        val onTheMap = results(host, Map("folderId" -> trips.persistedId, "layout" -> "map"))
        onTheMap should include("""id="triageOnlyNotice"""")
        (onTheMap should not).include("triageEmpty")

        (results(host, Map("view" -> "repository", "folderId" -> empty.persistedId)) should not).include("triageEmpty")

        val whole = results(host, Map.empty)
        whole should include("""id="triageSummary"""")
        (whole should not).include("triageEmpty")
    }
  }
}
