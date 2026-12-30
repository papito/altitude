package altitude.core.controller

import altitude.test.TestContext
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.CustomFieldType
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Repository

/** The advanced search panel's routes: the options its comboboxes are offered, and its form filled in from a search */
@DoNotDiscover class SearchPanelControllerTests extends ControllerTestCore {

  private val fields = Api.Field.Search

  /** What a fragment says of an option, or of a chip in the panel's form */
  private case class Carried(id: String, label: String, coverUrl: Option[String], isOption: Boolean, text: String)

  /** Every element of `html` that carries an option's ID, in document order */
  private def carriedIn(html: String): List[Carried] =
    html.split("""(?=<\w+[^>]*\bdata-option-id=)""").toList.filter(_.contains("data-option-id=")).map {
      element =>
        val tag = element.takeWhile(_ != '>')
        def attribute(name: String): Option[String] = s"""\\b$name="([^"]*)"""".r.findFirstMatchIn(tag).map(_.group(1))
        Carried(
          id = attribute("data-option-id").get,
          label = attribute("data-option-label").get,
          coverUrl = """<img\b[^>]*\bclass="cover"[^>]*\bsrc="([^"]*)"""".r.findFirstMatchIn(element).map(_.group(1)),
          isOption = attribute("role").contains("option"),
          text = element.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim
        )
    }

  private def inputValue(html: String, name: String): String = {
    val input = s"""<input\\b[^>]*\\bname="$name"[^>]*>""".r.findFirstIn(html).get
    """\bvalue="([^"]*)"""".r.findFirstMatchIn(input).map(_.group(1)).getOrElse("")
  }

  /** The form's Describe field, a textarea: its opening tag, and the description it holds */
  private def describeField(html: String): (String, String) = {
    val field = s"""(?s)(<textarea\\b[^>]*\\bname="${fields.DESCRIBE}"[^>]*>)(.*?)</textarea>""".r.findFirstMatchIn(html).get
    (field.group(1), field.group(2))
  }

  private def get(host: String, repoId: String, path: String, params: Map[String, String] = Map.empty) =
    requests.get(
      s"$host/htmx/search/r/$repoId/$path",
      params = params,
      headers = Map("Accept-Encoding" -> "identity"),
      cookies = testContext.cookies,
      check = false)

  /** The options of `kind` (folders, people or locations) for the typed text, each a listbox option */
  private def options(host: String, repoId: String, kind: String, typed: Option[String] = None): List[Carried] = {
    val response = get(host, repoId, s"options/$kind", typed.map(fields.QUERY_TEXT -> _).toMap)
    response.statusCode shouldBe 200
    response.headers("content-type").head should include("text/html")
    val carried = carriedIn(response.text())
    carried.filterNot(_.isOption) shouldBe empty
    """role="option"""".r.findAllIn(response.text()).size shouldBe carried.size
    carried
  }

  test("Folder options match the typed text against folder names and list the full paths in order") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folders Archive, Trips with 2023 and 2024 below it and Lisbon below 2024, Work with
     * "Lisbon office" below it, and the folders "Élodie" and "beachSunset", an asset in each that has no folder below it.
     *
     * Assertions:
     *
     * With nothing typed, the options are every folder in path order, each labelled by its path. Typed text matches as the Search
     * text matches a name: by word prefix in any case ("lis"), all words ("office lis"), without accents ("elo") and at a
     * camelCase hump ("sun").
     *
     * Edge cases:
     *
     * The root folder is never an option. Text inside a word ("bon") offers nothing, text with no usable term offers every
     * folder, and text naming a folder ("trips") offers that folder alone, not the folders below it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val archive = folders.add("Archive")
        val trips = folders.add("Trips")
        val year2023 = folders.add("2023", parentId = trips.id)
        val year2024 = folders.add("2024", parentId = trips.id)
        val lisbon = folders.add("Lisbon", parentId = year2024.id)
        val work = folders.add("Work")
        val office = folders.add("Lisbon office", parentId = work.id)
        val elodie = folders.add("Élodie")
        val sunset = folders.add("beachSunset")
        List(archive, year2023, lisbon, office, elodie, sunset).foreach(testContext.insertAssetIn(_))
        def offered(typed: String): List[String] = options(host, repoId, "folders", Some(typed)).map(_.id)

        val all = options(host, repoId, "folders")
        // The folder tree's order, natural: case folded, an accented letter beside its base letter
        all.map(_.label) shouldBe List(
          "Archive",
          "beachSunset",
          "Élodie",
          "Trips",
          "Trips › 2023",
          "Trips › 2024",
          "Trips › 2024 › Lisbon",
          "Work",
          "Work › Lisbon office")
        all.map(_.id) shouldBe
          List(archive, sunset, elodie, trips, year2023, year2024, lisbon, work, office).map(_.persistedId)
        all.map(_.id) should not contain testContext.repository.rootFolderId
        all.find(_.id == lisbon.persistedId).get.text should include("Lisbon")

        offered("lis") shouldBe List(lisbon.persistedId, office.persistedId)
        offered("LIS") shouldBe List(lisbon.persistedId, office.persistedId)
        offered("office lis") shouldBe List(office.persistedId)
        offered("elo") shouldBe List(elodie.persistedId)
        offered("sun") shouldBe List(sunset.persistedId)

        offered("bon") shouldBe empty
        offered("- OR") shouldBe all.map(_.id)
        offered("trips") shouldBe List(trips.persistedId)
    }
  }

  test("Person options list searchable people by name with their covers and asset counts") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the named people Alice Anders, on two assets, and Alan Bo, Bob Alto and Carol, on one of
     * them; and five people not to offer: one with no name, a hidden one, a bad match, one merged into Carol, and one with no
     * Face on any asset.
     *
     * Assertions:
     *
     * With nothing typed, the options are the four named, visible, live people by name, each showing their cover Face and asset
     * count. "al" offers the three with a word of their name starting with it.
     *
     * Edge cases:
     *
     * The five others are never options, typed or not. No option carries its cover's URL as an attribute, since a new chip copies
     * the cover it shows.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val people = testApp.service.person
        val shared = testContext.persistAsset()
        def onShared(person: Person): Person = {
          testContext.addTestFace(person, shared, TestContext.unitVector(1))
          person
        }
        val alice = onShared(people.addPerson(Person(name = Some("Alice Anders"))))
        testContext.addTestFace(alice, testContext.persistAsset(), TestContext.unitVector(1))
        val alan = onShared(people.addPerson(Person(name = Some("Alan Bo"))))
        val bob = onShared(people.addPerson(Person(name = Some("Bob Alto"))))
        val carol = onShared(people.addPerson(Person(name = Some("Carol"))))
        val unnamed = onShared(people.addPerson(Person()))
        val hidden = people.setVisibility(onShared(people.addPerson(Person(name = Some("Alina Hidden")))), isHidden = true)
        val badMatch = people.markAsBadMatch(onShared(people.addPerson(Person(name = Some("Alba Bad")))))
        val merged = people.addPerson(Person(name = Some("Alma Merged")))
        people.merge(dest = carol, source = merged)
        val noFace = people.addPerson(Person(name = Some("Alto Noface")))
        val leftOut = List(unnamed, hidden, badMatch, merged, noFace).map(_.persistedId)

        val all = options(host, repoId, "people")
        all.map(_.label) shouldBe List("Alan Bo", "Alice Anders", "Bob Alto", "Carol")
        all.map(_.id) shouldBe List(alan, alice, bob, carol).map(_.persistedId)

        val aliceOption = all.find(_.id == alice.persistedId).get
        val cover = people.getById(alice.persistedId).coverFaceId.get
        aliceOption.coverUrl shouldBe Some(Urls.Content.item(Const.DataStore.FACE, cover))
        aliceOption.text should include("Alice Anders")
        aliceOption.text should include("2 assets")
        val alanOption = all.find(_.id == alan.persistedId).get
        alanOption.coverUrl shouldBe defined
        alanOption.text should include("1 asset")
        (alanOption.text should not).include("1 assets")
        (get(host, repoId, "options/people").text() should not).include("data-option-cover-url")

        val typed = options(host, repoId, "people", Some("al"))
        typed.map(_.id) shouldBe List(alan, alice, bob).map(_.persistedId)

        for (name <- List("unknown", "alina", "alba", "alma", "alto")) withClue(s"$name: ") {
          options(host, repoId, "people", Some(name)).map(_.id).intersect(leftOut) shouldBe empty
        }
    }
  }

  test("Each Person option shows the asset count for the selected search scope") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the named people Alice, on two sorted and three triaged assets, Bella, on two triaged
     * assets alone, and Cara, on one sorted asset with her count raised to 1,840.
     *
     * Assertions:
     *
     * By default Alice shows 2 assets and Bella, whose search finds nothing, is not an option. With `triaged=true` Alice shows 5
     * and Bella 2. With the Triage view Alice shows her 3 triaged assets and Bella her 2, and Cara is not an option. Cara's count
     * is grouped, "1,840". The panel's People field requests its options with the form's `view` and `triaged`.
     *
     * Edge cases:
     *
     * `triaged=false` reads as the default does. A non-boolean value is a 400, and so is `triaged=false` with the Triage view;
     * `triaged=true` with it changes nothing.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val people = testApp.service.person
        val alice = people.addPerson(Person(name = Some("Alice")))
        testContext.addTestFacesAndAssets(alice, assetCount = 2)
        testContext.addTestFacesAndAssets(alice, assetCount = 3, isTriaged = true)
        val bella = people.addPerson(Person(name = Some("Bella")))
        testContext.addTestFacesAndAssets(bella, assetCount = 2, isTriaged = true)
        val cara = people.addPerson(Person(name = Some("Cara")))
        testContext.addTestFacesAndAssets(cara)
        people.increment(cara.persistedId, FieldConst.Person.NUM_OF_FACES, 1839)

        def peopleOptions(params: Map[String, String]): Map[String, String] = {
          val response = get(host, repoId, "options/people", params)
          response.statusCode shouldBe 200
          carriedIn(response.text()).map(option => option.label -> option.text).toMap
        }

        for (params <- List(Map.empty[String, String], Map("triaged" -> "false"))) withClue(s"$params: ") {
          val hidden = peopleOptions(params)
          hidden.keySet shouldBe Set("Alice", "Cara")
          hidden("Alice") should include("2 assets")
          hidden("Cara") should include("1,840 assets")
        }

        val shown = peopleOptions(Map("triaged" -> "true"))
        shown.keySet shouldBe Set("Alice", "Bella", "Cara")
        shown("Alice") should include("5 assets")
        shown("Bella") should include("2 assets")
        peopleOptions(Map("triaged" -> "true", fields.QUERY_TEXT -> "bel")).keySet shouldBe Set("Bella")
        peopleOptions(Map(fields.QUERY_TEXT -> "bel")) shouldBe empty

        val triage = Map(fields.VIEW -> Const.Search.View.TRIAGE)
        for (params <- List(triage, triage + ("triaged" -> "true"))) withClue(s"$params: ") {
          val triaged = peopleOptions(params)
          triaged.keySet shouldBe Set("Alice", "Bella")
          triaged("Alice") should include("3 assets")
          triaged("Bella") should include("2 assets")
        }
        peopleOptions(triage + (fields.QUERY_TEXT -> "car")) shouldBe empty

        get(host, repoId, "options/people", Map("triaged" -> "maybe")).statusCode shouldBe 400
        get(host, repoId, "options/people", triage + ("triaged" -> "false")).statusCode shouldBe 400

        val route = s"""data-options-url="/htmx/search/r/$repoId/options/people" data-options-params="view triaged""""
        for (params <- List(Map.empty[String, String], Map("triaged" -> "true"), triage)) withClue(s"$params: ") {
          get(host, repoId, "panel", params).text() should include(route)
        }
    }
  }

  test("Location options are sorted by name and show their Categories as prefixes") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Category Portugal holding the Locations Lisbon and Porto, the Category "Lisboa
     * region" holding Cascais, and the Location Sintra in no Category, an asset in each Location.
     *
     * Assertions:
     *
     * With nothing typed, the options are the four Locations by their own names, each labelled by its Category, if any, and its
     * name. "po" offers Porto.
     *
     * Edge cases:
     *
     * A Category is never an option, and text naming one ("lis" matches "Lisboa region") offers only the Locations whose own name
     * has it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val locations = testApp.service.location
        val portugal = locations.addCategory("Portugal")
        val region = locations.addCategory("Lisboa region")
        val lisbon = locations.addLocation("Lisbon", 38.72, -9.14, Some(portugal.persistedId))
        val porto = locations.addLocation("Porto", 41.15, -8.61, Some(portugal.persistedId))
        val cascais = locations.addLocation("Cascais", 38.7, -9.42, Some(region.persistedId))
        val sintra = locations.addLocation("Sintra", 38.8, -9.39)
        List(lisbon, porto, cascais, sintra).foreach(testContext.insertAssetAt(_))

        val all = options(host, repoId, "locations")
        all.map(_.label) shouldBe List("Lisboa region › Cascais", "Portugal › Lisbon", "Portugal › Porto", "Sintra")
        all.map(_.id) shouldBe List(cascais, lisbon, porto, sintra).map(_.persistedId)
        all.find(_.id == lisbon.persistedId).get.text should (include("Portugal").and(include("Lisbon")))

        options(host, repoId, "locations", Some("po")).map(_.id) shouldBe List(porto.persistedId)
        options(host, repoId, "locations", Some("lis")).map(_.id) shouldBe List(lisbon.persistedId)
        options(host, repoId, "locations", Some("portugal")) shouldBe empty
    }
  }

  test("Folder and Location options contain assets in the selected search scope") {

    /**
     * Setup:
     *
     * A logged-in User's repository with Work, a folder of Browse, holding Plans, with a sorted asset, and Drafts, added in
     * Triage, with a triaged one; Notes, a folder of Browse with a triaged asset alone; Old, with an asset in the Trash; and
     * Empty, with none. The Category Italy holding Rome, with a sorted asset, Alba, added in Triage with a triaged one, and Pisa,
     * with none; and the Category Japan, added in Triage, holding Kyoto, added in Triage with a triaged asset.
     *
     * Assertions:
     *
     * Asked as the panel's fields ask under Library, with no `view` or `triaged` or with `triaged=false`, the options are Work,
     * for the asset in Plans, and Plans, and Rome. Under Triage, the Triage view, they are Work, for Drafts, Drafts and Notes,
     * and Alba and Kyoto. Under All, `triaged=true`, they are those of both. Each is labelled by its path. The panel's Folder and
     * Locations fields request their options with the form's `view` and `triaged`, as its People field does.
     *
     * Edge cases:
     *
     * Any other view (the Trash's) is treated like no view. A non-boolean `triaged` is a 400, and so is `triaged=false` with the
     * Triage view; `triaged=true` with it changes nothing. Text naming a folder or a Location offers it only in the scopes that
     * offer it without text, and an empty one nowhere. A folder and a Location that are not options keep their chips in the
     * panel's form.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val work = folders.add("Work")
        testContext.insertAssetIn(folders.add("Plans", work.id))
        testContext.insertAssetIn(folders.add("Drafts", work.id, fromTriage = true), isTriaged = true)
        testContext.insertAssetIn(folders.add("Notes"), isTriaged = true)
        testApp.service.library.recycleAssets(Set(testContext.insertAssetIn(folders.add("Old")).persistedId))
        val vacant = folders.add("Empty")
        val locations = testApp.service.location
        val italy = locations.addCategory("Italy")
        testContext.insertAssetAt(locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId)))
        testContext
          .insertAssetAt(locations.addLocation("Alba", 44.7, 8.0, Some(italy.persistedId), fromTriage = true), isTriaged = true)
        val pisa = locations.addLocation("Pisa", 43.7, 10.4, Some(italy.persistedId))
        val japan = locations.addCategory("Japan", fromTriage = true)
        testContext
          .insertAssetAt(
            locations.addLocation("Kyoto", 35.0, 135.8, Some(japan.persistedId), fromTriage = true),
            isTriaged = true)

        def offered(kind: String, params: Map[String, String]): List[String] = {
          val response = get(host, repoId, s"options/$kind", params)
          response.statusCode shouldBe 200
          carriedIn(response.text()).map(_.label)
        }
        val triage = Map(fields.VIEW -> Const.Search.View.TRIAGE)

        /** A Search in pick: the requests that express it, the options offered, and text that names something not offered */
        case class Pick(
            requests: List[Map[String, String]],
            folders: List[String],
            locations: List[String],
            otherFolder: String,
            otherLocation: String)

        val picks = Map(
          "Library" -> Pick(
            requests = List(
              Map.empty,
              Map("triaged" -> "false"),
              Map(fields.VIEW -> Const.Search.View.DEFAULT, "triaged" -> "false"),
              Map(fields.VIEW -> Const.Search.View.TRASHBIN)),
            folders = List("Work", "Work › Plans"),
            locations = List("Italy › Rome"),
            otherFolder = "drafts",
            otherLocation = "kyoto"
          ),
          "Triage" -> Pick(
            requests = List(triage, triage + ("triaged" -> "true")),
            folders = List("Notes", "Work", "Work › Drafts"),
            locations = List("Italy › Alba", "Japan › Kyoto"),
            otherFolder = "plans",
            otherLocation = "rome"
          ),
          "All" -> Pick(
            requests = List(Map("triaged" -> "true"), Map(fields.VIEW -> Const.Search.View.DEFAULT, "triaged" -> "true")),
            folders = List("Notes", "Work", "Work › Drafts", "Work › Plans"),
            locations = List("Italy › Alba", "Japan › Kyoto", "Italy › Rome"),
            otherFolder = "empty",
            otherLocation = "pisa"
          )
        )
        for ((name, pick) <- picks; params <- pick.requests) withClue(s"$name, $params: ") {
          offered("folders", params) shouldBe pick.folders
          offered("locations", params) shouldBe pick.locations
          offered("folders", params + (fields.QUERY_TEXT -> "work")) shouldBe List("Work")
          for (typed <- List(pick.otherFolder, "old"))
            offered("folders", params + (fields.QUERY_TEXT -> typed)) shouldBe empty
          offered("locations", params + (fields.QUERY_TEXT -> pick.otherLocation)) shouldBe empty
        }
        offered("folders", triage + (fields.QUERY_TEXT -> "dra")) shouldBe List("Work › Drafts")
        offered("locations", triage + (fields.QUERY_TEXT -> "kyo")) shouldBe List("Japan › Kyoto")

        for (kind <- List("folders", "locations")) withClue(s"[$kind]: ") {
          get(host, repoId, s"options/$kind", Map("triaged" -> "maybe")).statusCode shouldBe 400
          get(host, repoId, s"options/$kind", triage + ("triaged" -> "false")).statusCode shouldBe 400
        }

        val chosen = Map(fields.FOLDER_ID -> vacant.persistedId, fields.LOCATION_ID -> pisa.persistedId)
        val panel = get(host, repoId, "panel", chosen).text()
        carriedIn(panel).map(_.label) shouldBe List("Empty", "Italy › Pisa")
        for (kind <- List("folders", "people", "locations")) withClue(s"[$kind]: ") {
          panel should include(s"""data-options-url="/htmx/search/r/$repoId/options/$kind" data-options-params="view triaged"""")
        }
    }
  }

  test("Guest search options require a sorted asset, and a destination field offers eligible folders") {

    /**
     * Setup:
     *
     * A Guest logged in to a repository with the folders Work, with a sorted asset, Notes, with a triaged asset alone, and Empty,
     * and Drafts, added in Triage, with a triaged asset; the External folder Archive holding Summer, with an asset; and the
     * Locations Rome, with a sorted asset, Alba, with a triaged one, and Pisa, with none.
     *
     * Assertions:
     *
     * The Guest's panel asks for its options with no parameter of its form and nothing in the routes' URLs, and is offered Work,
     * Archive, Summer in it and Rome alone. Asked for a destination (`picksDestination=true`) the folder route offers every
     * folder but the Triaged one and the External folder's two.
     *
     * Edge cases:
     *
     * `picksDestination=false` is treated like no `picksDestination`, and a non-boolean value is a 400. A destination asked for
     * with triaged assets is a 403 for the Guest, as any such request is.
     */
    val repoId = loginAs(AccountType.Guest, Permissions.none)
    val folders = testApp.service.folder
    testContext.insertAssetIn(folders.add("Work"))
    testContext.insertAssetIn(folders.add("Notes"), isTriaged = true)
    folders.add("Empty")
    testContext.insertAssetIn(folders.add("Drafts", fromTriage = true), isTriaged = true)
    val archive = addExternalFolder("Archive")
    testContext.insertAssetIn(folders.ensurePath(archive.folderId, Seq("Summer"), archive.id))
    val locations = testApp.service.location
    testContext.insertAssetAt(locations.addLocation("Rome", 41.9, 12.5))
    testContext.insertAssetAt(locations.addLocation("Alba", 44.7, 8.0), isTriaged = true)
    locations.addLocation("Pisa", 43.7, 10.4)

    withServer(App) {
      host =>
        val panel = get(host, repoId, "panel").text()
        for (kind <- List("folders", "people", "locations"))
          panel should include(s"""data-options-url="/htmx/search/r/$repoId/options/$kind"""")
        (panel should not).include("data-options-params")

        options(host, repoId, "folders").map(_.label) shouldBe List("Archive", "Archive › Summer", "Work")
        options(host, repoId, "folders", Some("notes")) shouldBe empty
        options(host, repoId, "locations").map(_.label) shouldBe List("Rome")

        def destinations(value: String, params: (String, String)*) =
          get(host, repoId, "options/folders", Map(fields.PICKS_DESTINATION -> value) ++ params)
        carriedIn(destinations("true").text()).map(_.label) shouldBe List("Empty", "Notes", "Work")
        carriedIn(destinations("true", fields.QUERY_TEXT -> "emp").text()).map(_.label) shouldBe List("Empty")
        carriedIn(destinations("true", fields.QUERY_TEXT -> "summer").text()) shouldBe empty
        carriedIn(destinations("false").text()).map(_.label) shouldBe List("Archive", "Archive › Summer", "Work")
        destinations("maybe").statusCode shouldBe 400
        destinations("true", "triaged" -> "true").statusCode shouldBe 403
    }
  }

  test("Location options for a destination include empty Locations, in the order of the Set location dialog") {

    /**
     * Setup:
     *
     * A logged-in User's repository with the Category Italy holding Rome, with a sorted asset, and Pisa, with none; the Category
     * Austria holding Vienna, with none; the Location Garda in no Category, with none; and the Category Japan, added in Triage,
     * holding Kyoto, added in Triage, with none.
     *
     * Assertions:
     *
     * Asked for a destination (`picksDestination=true`), the route offers every Location but the Triaged one, by Category and
     * then by name, with one in no Category placed by its own name. With `triaged=true`, and in the Triage view, it offers Kyoto
     * too. Without `picksDestination`, or with `false`, it offers Rome alone.
     *
     * Edge cases:
     *
     * Text is matched against a Location's own name, so a Category's offers nothing, and text naming the Triaged Location offers
     * it only where it is listed. A non-boolean value is a 400.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val locations = testApp.service.location
        val italy = locations.addCategory("Italy")
        testContext.insertAssetAt(locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId)))
        locations.addLocation("Pisa", 43.7, 10.4, Some(italy.persistedId))
        locations.addLocation("Vienna", 48.2, 16.4, Some(locations.addCategory("Austria").persistedId))
        locations.addLocation("Garda", 45.6, 10.7)
        val japan = locations.addCategory("Japan", fromTriage = true)
        locations.addLocation("Kyoto", 35.0, 135.8, Some(japan.persistedId), fromTriage = true)

        def offered(params: (String, String)*): List[String] = {
          val response = get(host, repoId, "options/locations", params.toMap)
          response.statusCode shouldBe 200
          carriedIn(response.text()).map(_.label)
        }
        val destination = fields.PICKS_DESTINATION -> "true"
        val inBrowse = List("Austria › Vienna", "Garda", "Italy › Pisa", "Italy › Rome")

        offered(destination) shouldBe inBrowse
        offered(destination, fields.QUERY_TEXT -> "pis") shouldBe List("Italy › Pisa")
        for (typed <- List("italy", "kyoto")) withClue(s"[$typed]: ") {
          offered(destination, fields.QUERY_TEXT -> typed) shouldBe empty
        }

        for (listing <- List(fields.TRIAGED -> "true", fields.VIEW -> Const.Search.View.TRIAGE)) withClue(s"$listing: ") {
          offered(destination, listing) shouldBe inBrowse :+ "Japan › Kyoto"
          offered(destination, listing, fields.QUERY_TEXT -> "kyoto") shouldBe List("Japan › Kyoto")
        }

        offered() shouldBe List("Italy › Rome")
        offered(fields.PICKS_DESTINATION -> "false") shouldBe List("Italy › Rome")
        get(host, repoId, "options/locations", Map(fields.PICKS_DESTINATION -> "maybe")).statusCode shouldBe 400
    }
  }

  test("Options are limited to the first 50 by name or path") {

    /**
     * Setup:
     *
     * A logged-in user's repository with 55 folders, with an asset each, 55 named people, each with a Face on one asset, and 55
     * Locations with an asset each, each named with its number, 01 to 55.
     *
     * Assertions:
     *
     * Each options route answers the first 50 in order, with nothing typed and with text every name has.
     *
     * Edge cases:
     *
     * Text that only the last names have offers them: the cap is on what matches, not on what is read.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val numbers = (1 to 55).map(number => f"$number%02d").toList
        val asset = testContext.persistAsset()
        for (number <- numbers) {
          val inFolder = testContext.insertAssetIn(testApp.service.folder.add(s"Folder $number"))
          val person = testApp.service.person.addPerson(Person(name = Some(s"Person $number")))
          testContext.addTestFace(person, asset, TestContext.unitVector(1))
          val location = testApp.service.location.addLocation(s"Location $number", 1, 2)
          testApp.service.location.setLocation(location.persistedId, Set(inFolder.persistedId))
        }

        for ((kind, name) <- List("folders" -> "Folder", "people" -> "Person", "locations" -> "Location"))
          withClue(s"$kind: ") {
            val first50 = numbers.take(Const.Search.MAX_FILTER_OPTIONS).map(number => s"$name $number")
            options(host, repoId, kind).map(_.label) shouldBe first50
            options(host, repoId, kind, Some(name.toLowerCase)).map(_.label) shouldBe first50
            options(host, repoId, kind, Some("5")).map(_.label) shouldBe (50 to 55).map(number => s"$name $number").toList
          }
    }
  }

  test("Options are limited to the current Library and display names as text") {

    /**
     * Setup:
     *
     * A logged-in user with two repositories. The first has the folder "Mine", the person "Mine Too" and the Location "Mine
     * Also"; the second a folder, a person and a Location each named "Theirs", and a folder whose name is HTML markup. Each
     * folder and Location holds an asset, and each person has a Face on one, of their repository.
     *
     * Assertions:
     *
     * Each options route offers only the asked repository's names, typed or not.
     *
     * Edge cases:
     *
     * The folder named with markup is offered with its name escaped, in its label and in its text.
     */
    val mine = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        def addPersonWithFace(name: String, library: Repository): Unit = {
          val person = testApp.service.person.addPerson(Person(name = Some(name)))
          testContext.addTestFace(person, testContext.persistAsset(repository = Some(library)), TestContext.unitVector(1))
        }
        testContext.insertAssetIn(testApp.service.folder.add("Mine"), repository = Some(mine))
        addPersonWithFace("Mine Too", mine)
        testContext.insertAssetAt(testApp.service.location.addLocation("Mine Also", 1, 2), repository = Some(mine))

        val theirs = addLibrary("Second library", testContext.user)
        testContext.cookies = cookiesOf(host, testContext.user)
        testApp.service.repository.switchContextToRepository(theirs)
        for (name <- List("Theirs", "<b>Theirs & co</b>"))
          testContext.insertAssetIn(testApp.service.folder.add(name), repository = Some(theirs))
        addPersonWithFace("Theirs", theirs)
        testContext.insertAssetAt(testApp.service.location.addLocation("Theirs", 1, 2), repository = Some(theirs))
        testApp.service.repository.switchContextToRepository(mine)

        for (kind <- List("folders", "people", "locations"); typed <- List(None, Some("theirs"), Some("mine")))
          withClue(s"$kind $typed: ") {
            val offered = options(host, mine.persistedId, kind, typed).map(_.label)
            offered.filter(_.contains("Theirs")) shouldBe empty
            if (!typed.contains("theirs")) offered should have size 1
          }

        for (kind <- List("folders", "people", "locations")) withClue(s"$kind in the second: ") {
          val offered = options(host, theirs.persistedId, kind).map(_.label)
          offered should not be empty
          offered.filter(_.contains("Mine")) shouldBe empty
        }

        val markup = get(host, theirs.persistedId, "options/folders", Map(fields.QUERY_TEXT -> "co")).text()
        (markup should not).include("<b>")
        carriedIn(markup).map(_.label) shouldBe List("&lt;b&gt;Theirs &amp; co&lt;/b&gt;")
    }
  }

  test("The panel fills the form from the search parameters and resolves IDs to names") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Lisbon under 2024 under Trips, the people Alice, with a Face, and Bob, the
     * Location Lisbon in the Category Portugal and the Location Sintra.
     *
     * Assertions:
     *
     * The panel asked for with a search's parameters is a form whose fields hold them under their parameter names, the
     * description trimmed. The Describe field, a textarea of at most 300 characters, comes before the Search text's field. The
     * folder, people and Locations are chips with their labels in the order given, Alice's with her cover Face.
     *
     * Edge cases:
     *
     * With no parameter the panel holds no description, text, chip or date, and matches all people. The sort and the layout are
     * ignored.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val year = testApp.service.folder.add("2024", parentId = trips.id)
        val folder = testApp.service.folder.add("Lisbon", parentId = year.id)
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        testContext.addTestFace(alice, testContext.persistAsset(), TestContext.unitVector(1))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val portugal = testApp.service.location.addCategory("Portugal")
        val lisbon = testApp.service.location.addLocation("Lisbon", 38.72, -9.14, Some(portugal.persistedId))
        val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.39)
        val personIds = s"${bob.persistedId},${alice.persistedId}"
        val locationIds = s"${sintra.persistedId},${lisbon.persistedId}"

        val response = get(
          host,
          repoId,
          "panel",
          Map(
            fields.DESCRIBE -> "  woman in a park ",
            fields.QUERY_TEXT -> "beach -sunset",
            fields.FOLDER_ID -> folder.persistedId,
            fields.PERSON_ID -> personIds,
            fields.LOCATION_ID -> locationIds,
            fields.PEOPLE_MATCH -> "any",
            fields.TAKEN_FROM -> "2024-06-01",
            fields.TAKEN_TO -> "2024-06-30",
            fields.IMPORTED_FROM -> "2025-01-02",
            fields.IMPORTED_TO -> "2025-01-03",
            fields.SORT -> "filename0",
            fields.LAYOUT -> Const.Search.Layout.MAP
          )
        )
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("text/html")
        val form = response.text()
        form should include("<form")

        val (describe, description) = describeField(form)
        description shouldBe "woman in a park"
        describe should include("""id="searchPanelDescribe"""")
        describe should include(s"""maxlength="${Const.Search.MAX_DESCRIPTION_LENGTH}"""")
        (form.indexOf("""id="searchPanelDescribe"""") < form.indexOf("""id="searchPanelText"""")) shouldBe true
        """<input\b[^>]*\bid="searchPanelText"[^>]*>""".r.findFirstIn(form).get should include(s"""name="${fields.QUERY_TEXT}"""")

        inputValue(form, fields.QUERY_TEXT) shouldBe "beach -sunset"
        inputValue(form, fields.FOLDER_ID) shouldBe folder.persistedId
        inputValue(form, fields.PERSON_ID) shouldBe personIds
        inputValue(form, fields.LOCATION_ID) shouldBe locationIds
        inputValue(form, fields.PEOPLE_MATCH) shouldBe "any"
        inputValue(form, fields.TAKEN_FROM) shouldBe "2024-06-01"
        inputValue(form, fields.TAKEN_TO) shouldBe "2024-06-30"
        inputValue(form, fields.IMPORTED_FROM) shouldBe "2025-01-02"
        inputValue(form, fields.IMPORTED_TO) shouldBe "2025-01-03"

        val chips = carriedIn(form)
        chips.filter(_.isOption) shouldBe empty
        chips.map(chip => chip.id -> chip.label) shouldBe List(
          folder.persistedId -> "Trips › 2024 › Lisbon",
          bob.persistedId -> "Bob",
          alice.persistedId -> "Alice",
          sintra.persistedId -> "Sintra",
          lisbon.persistedId -> "Portugal › Lisbon"
        )
        val cover = testApp.service.person.getById(alice.persistedId).coverFaceId.get
        chips.find(_.id == alice.persistedId).get.coverUrl shouldBe Some(Urls.Content.item(Const.DataStore.FACE, cover))
        chips.find(_.id == bob.persistedId).get.coverUrl shouldBe None

        val blank = get(host, repoId, "panel").text()
        carriedIn(blank) shouldBe empty
        describeField(blank)._2 shouldBe ""
        inputValue(blank, fields.PEOPLE_MATCH) shouldBe "all"
        for (
          name <- List(
            fields.QUERY_TEXT,
            fields.FOLDER_ID,
            fields.PERSON_ID,
            fields.LOCATION_ID,
            fields.TAKEN_FROM,
            fields.TAKEN_TO,
            fields.IMPORTED_FROM,
            fields.IMPORTED_TO)
        ) withClue(s"$name: ")(inputValue(blank, name) shouldBe "")
    }
  }

  test("The panel uses the view and triage filter to set Search in to Library, Triage or All") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips, and the panel asked for with no parameter, with `triaged=false`, with
     * `triaged=true`, with the Triage view, and with the Triage view beside the folder.
     *
     * Assertions:
     *
     * The form opens with a "Search in" toggle group before the Describe field, its segments Library, Triage and All, the pick
     * pressed and held in hidden `view` and `triaged` inputs. Library (`triaged` false) is the default, All is `triaged=true`,
     * and Triage is the Triage view with no `triaged`. The Folder field is shown under every pick, the Triage view's beside the
     * folder holding its chip and ID.
     *
     * Edge cases:
     *
     * `triaged=false` with the Triage view is a 400, as a search of it is. Any other view is the repository view: the panel
     * searches no trash.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val triage = Map(fields.VIEW -> Const.Search.View.TRIAGE)

        /** The view and `triaged` each of the row's segments picks, in order, and those of the one pressed */
        def segments(form: String): (List[(String, String)], List[(String, String)]) = {
          val row = """(?s)<div class="toggle-group search-in" role="group" aria-label="Search in">(.*?)</div>""".r
            .findFirstMatchIn(form)
            .get
          (form.indexOf(row.matched) < form.indexOf("searchPanelDescribe")) shouldBe true
          val buttons = """<button\b[^>]*\baria-pressed="(true|false)"[^>]*\bx-on:click="searchIn\('([^']*)', '([^']*)'\)"""".r
            .findAllMatchIn(row.group(1))
            .map(button => (button.group(2) -> button.group(3)) -> button.group(1).toBoolean)
            .toList
          (buttons.map(_._1), buttons.filter(_._2).map(_._1))
        }

        def folderField(form: String): String =
          """(?s)<div class="field"[^>]*>(?=\s*<label for="searchPanelFolder">)""".r.findFirstIn(form).get

        val library = Const.Search.View.DEFAULT -> "false"
        val triageOnly = Const.Search.View.TRIAGE -> ""
        val all = Const.Search.View.DEFAULT -> "true"
        val picks = List(
          Map.empty[String, String] -> library,
          Map("triaged" -> "false") -> library,
          Map("triaged" -> "true") -> all,
          triage -> triageOnly,
          (triage + ("triaged" -> "true")) -> triageOnly,
          Map(fields.VIEW -> Const.Search.View.TRASHBIN) -> library
        )
        for ((params, pressed @ (view, triaged)) <- picks) withClue(s"$params: ") {
          val response = get(host, repoId, "panel", params)
          response.statusCode shouldBe 200
          val form = response.text()
          segments(form) shouldBe (List(library, triageOnly, all), List(pressed))
          inputValue(form, fields.VIEW) shouldBe view
          inputValue(form, fields.TRIAGED) shouldBe triaged
          (folderField(form) should not).include("x-show")
          (folderField(form) should not).include("display: none")
        }

        val withFolder = get(host, repoId, "panel", triage + (fields.FOLDER_ID -> trips.persistedId)).text()
        (folderField(withFolder) should not).include("display: none")
        inputValue(withFolder, fields.FOLDER_ID) shouldBe trips.persistedId
        carriedIn(withFolder).map(_.label) shouldBe List("Trips")

        get(host, repoId, "panel", triage + ("triaged" -> "false")).statusCode shouldBe 400
    }
  }

  test("The panel drops unknown IDs and keeps a Person the search can use") {

    /**
     * Setup:
     *
     * A logged-in user with two repositories. The first has the folder Trips, the person Alice, a hidden person Zed, a person
     * with no name, the person "Gone" merged into Alice, the Category Portugal and the Location Sintra; the second a folder, a
     * person and a Location of its own.
     *
     * Assertions:
     *
     * Asked with Alice, Zed, the person with no name, Sintra and Trips beside IDs that name nothing, the panel shows a chip for
     * each of the five and holds only their IDs. A hidden or unnamed person can scope a search, so they stay.
     *
     * Edge cases:
     *
     * Dropped from chips and inputs alike: an unknown ID, the second repository's rows, the person merged away, a Category given
     * as a Location, and the root folder, which is the whole Library. The form names nothing of the second repository.
     */
    val mine = testContext.persistRepository()
    val repoId = mine.persistedId
    login()

    withServer(App) {
      host =>
        val people = testApp.service.person
        val trips = testApp.service.folder.add("Trips")
        val alice = people.addPerson(Person(name = Some("Alice")))
        val zed = people.setVisibility(people.addPerson(Person(name = Some("Zed"))), isHidden = true)
        val unnamed = people.addPerson(Person())
        val gone = people.addPerson(Person(name = Some("Gone")))
        people.merge(dest = alice, source = gone)
        val portugal = testApp.service.location.addCategory("Portugal")
        val sintra = testApp.service.location.addLocation("Sintra", 38.8, -9.39)

        val theirs = addLibrary("Second library", testContext.user)
        testApp.service.repository.switchContextToRepository(theirs)
        val theirFolder = testApp.service.folder.add("Quxtheirs folder")
        val theirPerson = people.addPerson(Person(name = Some("Quxtheirs Eve")))
        val theirLocation = testApp.service.location.addLocation("Quxtheirs place", 1, 2)
        testApp.service.repository.switchContextToRepository(mine)
        def unknown = UUID.randomUUID.toString

        val kept = List(alice, zed, unnamed).map(_.persistedId)
        val form = get(
          host,
          repoId,
          "panel",
          Map(
            fields.FOLDER_ID -> trips.persistedId,
            fields.PERSON_ID -> (List(unknown, kept(0), theirPerson.persistedId, kept(1), gone.persistedId) :+ kept(2))
              .mkString(","),
            fields.LOCATION_ID -> List(theirLocation.persistedId, portugal.persistedId, sintra.persistedId, unknown).mkString(",")
          )
        ).text()

        inputValue(form, fields.FOLDER_ID) shouldBe trips.persistedId
        inputValue(form, fields.PERSON_ID) shouldBe kept.mkString(",")
        inputValue(form, fields.LOCATION_ID) shouldBe sintra.persistedId
        carriedIn(form).map(_.id) shouldBe trips.persistedId :: kept ::: List(sintra.persistedId)
        carriedIn(form).find(_.id == zed.persistedId).get.label shouldBe "Zed"
        (form should not).include("Quxtheirs")

        for (folderId <- List(unknown, theirFolder.persistedId, mine.rootFolderId)) withClue(s"folder $folderId: ") {
          val dropped = get(host, repoId, "panel", Map(fields.FOLDER_ID -> folderId))
          dropped.statusCode shouldBe 200
          inputValue(dropped.text(), fields.FOLDER_ID) shouldBe ""
          carriedIn(dropped.text()) shouldBe empty
          (dropped.text() should not).include("Quxtheirs")
        }
    }
  }

  test("The panel shows the picked Field values as chips and drops those that no longer exist") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the boolean field Printed and the field Colour with the Presets red and blue. A third
     * value names no Preset, as after a deletion.
     *
     * Assertions:
     *
     * Asked with a value of Printed, both of Colour and a text, the panel has a chip for each value with its field, in the order
     * of the fields and their Presets. The hidden input holds the same values, and the text's field keeps the text.
     *
     * Edge cases:
     *
     * The value without a Preset has no chip and is not in the input. With no value, or with none that still exists, the form has
     * neither chip nor input.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val customFields = testApp.service.customField
        val printed = s"${customFields.add("Printed", CustomFieldType.Boolean).persistedId}:true"
        val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = true, "red", "blue")
        val List(red, blue) = testContext.getPresets(colour).map(preset => s"$colour:${preset.persistedId}"): @unchecked
        val gone = s"$colour:${UUID.randomUUID}"

        def panel(picks: String*): String = {
          val response =
            get(host, repoId, "panel", Map(fields.FIELD_VALUES -> picks.mkString(","), fields.QUERY_TEXT -> "beach"))
          response.statusCode shouldBe 200
          response.text()
        }

        val form = panel(printed, gone, blue, red)
        carriedIn(form).map(chip => chip.id -> chip.label) shouldBe
          List(red -> "Colour: red", blue -> "Colour: blue", printed -> "Printed: Yes")
        inputValue(form, fields.FIELD_VALUES) shouldBe List(red, blue, printed).mkString(",")
        inputValue(form, fields.QUERY_TEXT) shouldBe "beach"

        for (picks <- List(Nil, List(gone))) withClue(s"$picks: ") {
          val without = panel(picks*)
          carriedIn(without) shouldBe empty
          (without should not).include(s"""name="${fields.FIELD_VALUES}"""")
        }
    }
  }

  test("The panel rejects the same invalid parameters as search") {

    /**
     * Setup:
     *
     * A logged-in user's empty repository.
     *
     * Assertions:
     *
     * A malformed date, a reversed range, an unknown people match, eleven people, and a blank or 301-character description are
     * each a plain-text 400, as in a search.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val refused = List(
          Map(fields.TAKEN_FROM -> "june"),
          Map(fields.IMPORTED_FROM -> "2024-06-02", fields.IMPORTED_TO -> "2024-06-01"),
          Map(fields.PEOPLE_MATCH -> "some"),
          Map(fields.PERSON_ID -> List.fill(11)(UUID.randomUUID.toString).mkString(",")),
          Map(fields.DESCRIBE -> "  "),
          Map(fields.DESCRIBE -> "a" * 301, fields.QUERY_TEXT -> "beach")
        )
        for (params <- refused) withClue(s"$params: ") {
          val response = get(host, repoId, "panel", params)
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("text/plain")
        }
    }
  }

  test("The panel accepts a description alongside filters and ignores filters that Describe does not support") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder Trips, and the panel asked for with a description alone, beside the Search
     * text and the folder, and beside a sort, a grouping and the map layout as well.
     *
     * Assertions:
     *
     * Each answers the form filled in from the description and the filters beside it.
     *
     * Edge cases:
     *
     * The sort, the grouping and the layout are not filters of the panel, so beside a description they are ignored.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val filters = Map(fields.QUERY_TEXT -> "beach", fields.FOLDER_ID -> trips.persistedId)
        val described = List(
          Map(fields.DESCRIBE -> "woman in a park"),
          Map(fields.DESCRIBE -> "woman in a park") ++ filters,
          Map(
            fields.DESCRIBE -> "woman in a park",
            fields.SORT -> "created_at1",
            fields.GROUP_BY -> "dateTaken",
            fields.LAYOUT -> Const.Search.Layout.MAP) ++ filters
        )
        for (params <- described) withClue(s"$params: ") {
          val response = get(host, repoId, "panel", params)
          response.statusCode shouldBe 200
          describeField(response.text())._2 shouldBe "woman in a park"
          inputValue(response.text(), fields.QUERY_TEXT) shouldBe params.getOrElse(fields.QUERY_TEXT, "")
          carriedIn(response.text()).map(_.id) shouldBe params.get(fields.FOLDER_ID).toList
        }
    }
  }
}
