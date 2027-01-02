package altitude.core.controller

import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Feature
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.util.BatchOp
import altitude.core.util.TriageSubset

/** What the server refuses and the pages leave out of a Library with a Feature turned off, one Feature at a time */
@DoNotDiscover class FeatureControllerTests extends ControllerTestCore {

  /**
   * What there is of a Feature beyond the routes under its own path: the search parameters that name something of it, its Batch
   * ops, what the pages show of it over a Library that has some, alone (`shown`) or only with another Feature on too
   * (`shownWith`), and its routes under other paths
   */
  private case class Traces(
      searches: Seq[(String, String)],
      batchOps: Seq[BatchOp],
      shown: Seq[String],
      shownWith: Seq[(String, Feature)] = Nil,
      otherRoutes: Seq[(String, String)] = Nil)

  private def tracesOf(feature: Feature): Traces = feature match {
    case Feature.Folders =>
      Traces(
        searches = Seq(Api.Field.Search.FOLDER_ID -> randomId, Api.Field.Search.SUBSET -> TriageSubset.NoFolder.apiValue),
        batchOps = Seq(BatchOp.Move),
        shown = Seq(
          """id="foldersTab"""",
          "batchMoveToFolderRequested",
          """<dt title="Folder">""",
          "Trips",
          """name="folderId"""",
          "folderPathSwitch",
          "Where a file upload lands",
          "Keep folder structure",
          """name="destFolderId""""
        ),
        otherRoutes =
          Seq("get" -> Urls.Search.folderOptions.path, "put" -> "/api/asset/r/:repoId/move", "post" -> Urls.Batch.move.path)
      )
    case Feature.Albums =>
      Traces(
        searches = Seq(Api.Field.Search.ALBUM_ID -> randomId),
        batchOps = Seq(BatchOp.AddToAlbum, BatchOp.RemoveFromAlbum),
        shown = Seq("""id="albumsTab"""", "batchAddToAlbumRequested", "batchAssetsRemovedFromAlbum", """<dt title="Albums">"""),
        // Cask routes a path with an empty segment as one without
        otherRoutes = Seq("get" -> "/htmx//album/r/:repoId/tab")
      )
    case Feature.Locations =>
      Traces(
        searches = Seq(Api.Field.Search.LOCATION_ID -> randomId, Api.Field.Search.SUBSET -> TriageSubset.NoLocation.apiValue),
        batchOps = Seq(BatchOp.SetLocation, BatchOp.RemoveFromLocation),
        shown = Seq(
          """id="locationsTab"""",
          "batchSetLocationRequested",
          "batchAssetsRemovedFromLocation",
          """<dt title="Location">""",
          "Harbor",
          """data-app-search-group-by="location"""",
          """data-results-group-by="location"""",
          """name="locationId"""",
          "locationSwitch"
        ),
        otherRoutes = Seq("get" -> Urls.Search.locationOptions.path)
      )
    case Feature.People =>
      Traces(
        searches = Seq(Api.Field.Search.PERSON_ID -> randomId, Api.Field.Search.SUBSET -> TriageSubset.UnknownPeople.apiValue),
        batchOps = Nil,
        shown = Seq("""id="peopleTab"""", "<h3>People</h3>", """name="personId"""", "data-app-face-highlights-toggle"),
        otherRoutes = ("get" -> Urls.Search.peopleOptions.path) :: ("get" -> "/content/r/:repoId/face/:faceId") :: List(
          "put" -> "person",
          "put" -> "person/name",
          "put" -> "person/merge",
          "delete" -> "person").map((method, below) => method -> s"/htmx/asset/r/:repoId/face/:faceId/$below")
      )
    case Feature.Triage =>
      Traces(
        searches =
          Seq(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE, Api.Field.Search.SUBSET -> TriageSubset.NoFolder.apiValue),
        batchOps = Seq(BatchOp.Sort),
        shown = Seq(
          "<div class=\"menu triage",
          "data-app-sees-triaged",
          "Show triaged items",
          "Triage To-dos",
          """aria-label="Search in"""",
          "will appear in Triage",
          "batchCurateRequested",
          "<dt>Triage</dt>"
        ),
        shownWith = Seq("To Triage" -> Feature.Folders, "Skip Triage" -> Feature.Folders),
        otherRoutes = Seq("put" -> "/api/asset/r/:repoId/sort")
      )
  }

  private def randomId: String = UUID.randomUUID.toString

  private def refusal(feature: Feature): String = Const.Msg.Err.FEATURE_OFF.format(feature.label)

  /** Has the server, and the suite's instance, turn a Feature on or off in a Library */
  private def turn(feature: Feature, library: Repository, isOn: Boolean): Unit =
    RequestContext.repository.withValue(Some(library)) {
      App.altitude.settings.saveOverrides(Map(feature.setting -> Some(isOn.toString)))
      testApp.settings.load()
    }

  /** A request to a route, its parameters other than the Library filled with IDs of nothing */
  private def requestTo(host: String, library: Repository, method: String, path: String): requests.Response = {
    val filled = path.replace(":repoId", library.persistedId).replaceAll(":[A-Za-z]+", randomId)
    requests.send(method)(
      s"$host$filled",
      // The client cannot read a compressed empty body (a 204)
      headers = Map("Content-Type" -> "application/json", "Accept-Encoding" -> "identity"),
      data = if (method == "get") "" else "{}",
      cookies = testContext.cookies,
      check = false
    )
  }

  test("A Feature that is off refuses each of its routes, in its Library alone") {

    /**
     * Setup:
     *
     * Two Libraries of one account, and a third that it has no access to. Each Feature in turn is off in the first and the third.
     *
     * Assertions:
     *
     * Every route the Feature owns answers 409 in the first Library, saying which Feature is off. In the second none does.
     *
     * Edge cases:
     *
     * In the Library the account has no access to, the answer is the 404 of a Library that does not exist.
     */
    val library = testContext.persistRepository()
    val other = testContext.persistRepository()
    val foreign = testContext.persistRepository()
    login()
    testContext.grant(testContext.user, other, Permissions.all)
    login()

    withServer(App) {
      host =>
        for (feature <- Feature.values) {
          List(library, foreign).foreach(turn(feature, _, isOn = false))
          val routes = for {
            controller <- App.allRoutes
            metadata <- controller.caskMetadata.value
            if Feature.ofPath(metadata.endpoint.path.replace(":repoId", library.persistedId)).contains(feature)
            method <- metadata.endpoint.methods
          } yield (method, metadata.endpoint.path)
          routes should not be empty

          for ((method, path) <- routes ++ tracesOf(feature).otherRoutes) withClue(s"$method $path: ") {
            val refused = requestTo(host, library, method, path)
            refused.statusCode shouldBe 409
            refused.text() should include(refusal(feature))
            (requestTo(host, other, method, path).text() should not).include(refusal(feature))
            requestTo(host, foreign, method, path).statusCode shouldBe 404
          }
          List(library, foreign).foreach(turn(feature, _, isOn = true))
        }
    }
  }

  test("A search and a Batch op that name something of a Feature that is off are refused, not widened") {

    /**
     * Setup:
     *
     * A Library with each Feature turned off in turn.
     *
     * Assertions:
     *
     * The results, the map and the advanced search panel answer 409 to a search that names something of the Feature, and so does
     * the confirmation dialog of each of its Batch ops. With the Feature on, none says that it is off.
     */
    val library = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val id = library.persistedId
        def answers(feature: Feature): Seq[(String, requests.Response)] = {
          val traces = tracesOf(feature)
          val searched = for {
            parameter <- traces.searches
            path <- Seq(s"/htmx/search/r/$id", s"/api/map/r/$id/bounds", s"/htmx/search/r/$id/panel")
          } yield s"$path $parameter" ->
            requests.get(s"$host$path", params = Seq(parameter), cookies = testContext.cookies, check = false)
          val confirmed = traces.batchOps.map {
            op =>
              val body = ujson.Obj(Api.Field.OP -> op.apiValue, Api.Field.Search.VIEW -> Const.Search.View.DEFAULT)
              s"${op.apiValue}" -> postRows(s"$host/htmx/batch/r/$id/dialogs/confirm", ujson.write(body))
          }
          searched ++ confirmed
        }

        for (feature <- Feature.values) {
          turn(feature, library, isOn = false)
          for ((what, answer) <- answers(feature)) withClue(s"$what: ") {
            answer.statusCode shouldBe 409
            answer.text() should include(refusal(feature))
          }
          turn(feature, library, isOn = true)
          for ((what, answer) <- answers(feature)) withClue(s"$what: ")((answer.text() should not).include(refusal(feature)))
        }
    }
  }

  test("The pages show nothing of a Feature that is off") {

    /**
     * Setup:
     *
     * An Admin, and a Library whose one asset is in a folder, an album and a Location, with each Feature turned off in turn.
     *
     * Assertions:
     *
     * With every Feature on, the main page, the results, the panels, the Detail panel, the Import page, a Watch folder's form and
     * the statistics hold each Feature's tab, controls and rows. With one off they hold none of its own, and still those of the
     * others, but for what needs both.
     *
     * Edge cases:
     *
     * Results asked for grouped by Location, as a page or a link from before asks, are not grouped rather than refused. Triage's
     * own address leads to Browse while Triage is off.
     */
    loginAs(AccountType.Admin, Permissions.all): Unit
    val library = testContext.repository
    val asset = testContext.insertAssetIn(testApp.service.folder.add("Trips"))
    val album = testApp.service.album.add("Best")
    testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId))
    val harbor = testApp.service.location.addLocation("Harbor", 1, 2)
    testApp.service.location.setLocation(harbor.persistedId, Set(asset.persistedId))

    withServer(App) {
      host =>
        def pages(): String = Seq(
          Urls.Page.library(library.persistedId),
          s"/htmx/search/r/${library.persistedId}",
          s"/htmx/search/r/${library.persistedId}?groupBy=location",
          s"/htmx/search/r/${library.persistedId}/panel",
          s"/htmx/view-settings/r/${library.persistedId}/dialogs/view-settings",
          s"/htmx/asset/r/${library.persistedId}/detail-panel/${asset.persistedId}",
          Urls.Page.imports(library.persistedId),
          Urls.WatchFolder.addDialog.path.replace(":repoId", library.persistedId),
          Urls.Page.statistics(library.persistedId)
        ).map {
          path =>
            val answer = requests.get(s"$host$path", cookies = testContext.cookies, check = false)
            withClue(s"$path: ")(answer.statusCode shouldBe 200)
            answer.text()
        }.mkString

        def featuresIn(page: String): List[String] =
          """data-app-features="([^"]*)"""".r.findFirstMatchIn(page).get.group(1).split(" ").toList

        val whole = pages()
        featuresIn(whole) shouldBe Feature.values.toList.map(_.apiValue)
        for (feature <- Feature.values; trace <- tracesOf(feature).shown ++ tracesOf(feature).shownWith.map(_._1))
          withClue(s"$feature on: ")(whole should include(trace))

        for (feature <- Feature.values) {
          turn(feature, library, isOn = false)
          val without = pages()
          featuresIn(without) shouldBe Feature.values.toList.diff(List(feature)).map(_.apiValue)
          for (other <- Feature.values; trace <- tracesOf(other).shown)
            withClue(s"$trace with $feature off: ")(without.contains(trace) shouldBe (other != feature))
          for (other <- Feature.values; (trace, needed) <- tracesOf(other).shownWith)
            withClue(s"$trace with $feature off: ")(without.contains(trace) shouldBe !Set(other, needed)(feature))
          val triage = requests.get(
            s"$host${Urls.Page.library(library.persistedId)}?view=triage",
            cookies = testContext.cookies,
            check = false,
            maxRedirects = 0)
          triage.statusCode shouldBe (if (feature == Feature.Triage) 302 else 200)
          if (feature == Feature.Triage) triage.headers("location") shouldBe Seq(Urls.Page.library(library.persistedId))
          turn(feature, library, isOn = true)
        }
    }
  }

  test("The main page has no explorer once none of its tabs is left") {

    /**
     * Setup:
     *
     * A Library with Folders, People and Locations off, then Albums too.
     *
     * Assertions:
     *
     * With Albums alone Browse has the explorer with that tab and its divider. With all four off it has neither, and still has
     * the results.
     *
     * Edge cases:
     *
     * Triage has no Albums tab, so it has no explorer while Albums alone is on.
     */
    testContext.persistRepository()
    login()
    val library = testContext.repository

    withServer(App) {
      host =>
        def tabsIn(view: String): Option[List[String]] = {
          val page =
            requests.get(s"$host${Urls.Page.library(library.persistedId)}?view=$view", cookies = testContext.cookies).text()
          page should include("""<div id="content"""")
          val hasExplorer = page.contains("""<div id="explorer">""")
          page.contains("""id="explorerDivider"""") shouldBe hasExplorer
          Option.when(hasExplorer)("""id="([a-z]+)Tab"""".r.findAllMatchIn(page).map(_.group(1)).toList)
        }
        val (browse, triage) = (Const.Search.View.DEFAULT, Const.Search.View.TRIAGE)

        tabsIn(browse) shouldBe Some(List("folders", "albums", "people", "locations"))
        tabsIn(triage) shouldBe Some(List("folders", "people", "locations"))

        List(Feature.Folders, Feature.People, Feature.Locations).foreach(turn(_, library, isOn = false))
        tabsIn(browse) shouldBe Some(List("albums"))
        tabsIn(triage) shouldBe None

        turn(Feature.Albums, library, isOn = false)
        tabsIn(browse) shouldBe None
    }
  }
}
