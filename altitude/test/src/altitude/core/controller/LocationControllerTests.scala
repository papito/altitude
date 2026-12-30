package altitude.core.controller

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App

@DoNotDiscover class LocationControllerTests extends ControllerTestCore {
  test("Location list has camelCase fields, path order, category names and persisted counts") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the category "Italy", its Location "Alba" holding one imported asset, and the top-level
     * Location "Beach".
     *
     * Assertions:
     *
     * The Location list API answers flat camelCase JSON rows in path order, all with the same fields. A categorized Location
     * carries its category's ID and name, its pin and its asset count; a category has no pin; a top-level Location has no
     * category.
     *
     * Edge cases:
     *
     * "Alba" is listed after its category "Italy", although it sorts first by name.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val category = testApp.service.location.addCategory("Italy")
        val child = testApp.service.location.addLocation("Alba", 44.7, 8.0, Some(category.persistedId))
        val root = testApp.service.location.addLocation("Beach", 1, 2)
        val asset = testContext.persistAsset()
        testApp.service.location.setLocation(child.persistedId, Set(asset.persistedId))
        val response = requests.get(s"$host/api/location/r/$repoId/list", cookies = testContext.cookies, check = false)
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("application/json")
        val rows = ujson.read(response.text()).arr
        rows.map(_("id").str).toList shouldBe List(root.persistedId, category.persistedId, child.persistedId)
        rows.last.obj.keySet.toSet shouldBe Set(
          "id",
          "name",
          "kind",
          "categoryId",
          "categoryName",
          "latitude",
          "longitude",
          "numOfAssets",
          "isTriaged")
        rows.last("categoryName").str shouldBe "Italy"
        rows.last("categoryId").str shouldBe category.persistedId
        rows.last("latitude").num shouldBe 44.7
        rows.last("longitude").num shouldBe 8.0
        rows.last("numOfAssets").num shouldBe 1
        rows.last("kind").str shouldBe "location"
        rows(1)("kind").str shouldBe "category"
        rows(1)("latitude") shouldBe ujson.Null
        rows.head("categoryId") shouldBe ujson.Null
    }
  }

  test("The Location list includes triaged rows only with triaged=true and marks each row's triaged status") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Category Italy, of Browse, holding Rome, added in Browse, and Alba, added in Triage;
     * the Category Japan, added in Triage, holding Kyoto, added in Triage; and Pier, added in Triage, at the top level, holding
     * one triaged asset.
     *
     * Assertions:
     *
     * Asked with no `triaged`, the Location list API answers Italy and Rome, each with `isTriaged` false. Asked with
     * `triaged=true` it answers every row in path order: Alba, Japan, Kyoto and Pier with `isTriaged` true, and Pier with its one
     * asset.
     *
     * Edge cases:
     *
     * `triaged=false` is treated like no `triaged`. A non-boolean `triaged` is a 400.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val locations = testApp.service.location
        val italy = locations.addCategory("Italy")
        locations.addLocation("Rome", 41.9, 12.5, Some(italy.persistedId))
        locations.addLocation("Alba", 44.7, 8.0, Some(italy.persistedId), fromTriage = true)
        val japan = locations.addCategory("Japan", fromTriage = true)
        locations.addLocation("Kyoto", 35.0, 135.8, Some(japan.persistedId), fromTriage = true)
        val pier = locations.addLocation("Pier", 1, 2, fromTriage = true)
        val asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        locations.setLocation(pier.persistedId, Set(asset.persistedId))

        def list(params: Map[String, String]): requests.Response =
          requests.get(s"$host/api/location/r/$repoId/list", params = params, cookies = testContext.cookies, check = false)

        /** Each row's name with its triaged flag, in the order listed */
        def listed(response: requests.Response): List[(String, Boolean)] =
          ujson.read(response.text()).arr.map(row => row("name").str -> row("isTriaged").bool).toList

        for (params <- List(Map.empty[String, String], Map("triaged" -> "false"))) withClue(s"$params: ") {
          val response = list(params)
          response.statusCode shouldBe 200
          listed(response) shouldBe List("Italy" -> false, "Rome" -> false)
        }

        val all = list(Map("triaged" -> "true"))
        listed(all) shouldBe
          List("Italy" -> false, "Alba" -> true, "Rome" -> false, "Japan" -> true, "Kyoto" -> true, "Pier" -> true)
        ujson.read(all.text()).arr.last("numOfAssets").num shouldBe 1

        list(Map("triaged" -> "maybe")).statusCode shouldBe 400
    }
  }

  test("Location membership endpoints persist sets and removals") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Locations "Beach" and "Lake", and two imported assets, one of them in Lake.
     *
     * Assertions:
     *
     * The membership API sets both assets to Beach and says that one had another Location, then removes one, reporting the count
     * it applied each time, and the Location's membership follows.
     *
     * Edge cases:
     *
     * Setting the same assets again sets none.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val location = testApp.service.location.addLocation("Beach", 1, 2)
        val first = testContext.persistAsset()
        val second = testContext.persistAsset()
        val lake = testApp.service.location.addLocation("Lake", 3, 4)
        testApp.service.location.setLocation(lake.persistedId, Set(first.persistedId))
        val payload =
          ujson.Obj("locationId" -> location.persistedId, "assetIds" -> ujson.Arr(first.persistedId, second.persistedId))
        def set() = requests.put(
          s"$host/api/location/r/$repoId/assets",
          headers = Map("Content-Type" -> "application/json"),
          data = payload.toString,
          cookies = testContext.cookies,
          check = false
        )
        def countsOf(response: requests.Response): (Double, Double) = {
          response.statusCode shouldBe 200
          val answer = ujson.read(response.text())
          (answer("set").num, answer("replaced").num)
        }
        countsOf(set()) shouldBe (2, 1)
        countsOf(set()) shouldBe (0, 0)
        testApp.service.location.getAssetIds(lake.persistedId) shouldBe empty
        testApp.service.location.getAssetIds(location.persistedId) shouldBe Set(first.persistedId, second.persistedId)
        payload("assetIds") = ujson.Arr(first.persistedId)
        val removed = requests.delete(
          s"$host/api/location/r/$repoId/assets",
          headers = Map("Content-Type" -> "application/json"),
          data = payload.toString,
          cookies = testContext.cookies,
          check = false
        )
        removed.statusCode shouldBe 200
        ujson.read(removed.text())("removed").num shouldBe 1
        testApp.service.location.getAssetIds(location.persistedId) shouldBe Set(second.persistedId)
    }
  }

  test("The membership API sets a primary with its Stack, or alone when asked to") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Locations "Beach" and "Lake", and a Stack of two assets, both in Lake.
     *
     * Assertions:
     *
     * Setting the primary alone (`alone: true`) to Beach sets that asset and leaves the other in Lake. Setting it with
     * `alone: false`, or with no `alone`, sets the whole Stack. Each answer counts the assets that had another Location.
     *
     * Edge cases:
     *
     * An `alone` that is not a boolean is a JSON 400 that changes nothing.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val locations = testApp.service.location
        val beach = locations.addLocation("Beach", 1, 2)
        val lake = locations.addLocation("Lake", 3, 4)
        val (primary, hidden) = (testContext.insertAsset(), testContext.insertAsset())
        testApp.service.stack.stack(List(primary.persistedId, hidden.persistedId))
        val both = Set(primary.persistedId, hidden.persistedId)
        def set(alone: Option[ujson.Value]) = {
          locations.setLocation(lake.persistedId, both)
          val payload = ujson.Obj("locationId" -> beach.persistedId, "assetIds" -> ujson.Arr(primary.persistedId))
          alone.foreach(payload("alone") = _)
          requests.put(
            s"$host/api/location/r/$repoId/assets",
            headers = Map("Content-Type" -> "application/json"),
            data = payload.toString,
            cookies = testContext.cookies,
            check = false
          )
        }

        for ((alone, taken) <- List(Some(ujson.True) -> Set(primary.persistedId), Some(ujson.False) -> both, None -> both))
          withClue(s"alone: $alone: ") {
            val response = set(alone)
            response.statusCode shouldBe 200
            val answer = ujson.read(response.text())
            (answer("set").num, answer("replaced").num) shouldBe (taken.size, taken.size)
            locations.getAssetIds(beach.persistedId) shouldBe taken
            locations.getAssetIds(lake.persistedId) shouldBe both -- taken
          }

        for (alone <- List[ujson.Value]("true", 1, ujson.Null)) withClue(s"alone: $alone: ") {
          val response = set(Some(alone))
          response.statusCode shouldBe 400
          ujson.read(response.text())("error").str should not be empty
          locations.getAssetIds(lake.persistedId) shouldBe both
        }
    }
  }

  test("The membership API removes a primary with its Stack, or alone when asked to") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the Location "Beach", and a Stack of two assets in it.
     *
     * Assertions:
     *
     * Removing the primary alone (`alone: true`) leaves the other asset in Beach. With no `alone`, both leave.
     *
     * Edge cases:
     *
     * An `alone` that is not a boolean is a JSON 400 that changes nothing.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val locations = testApp.service.location
        val beach = locations.addLocation("Beach", 1, 2)
        val (primary, hidden) = (testContext.insertAsset(), testContext.insertAsset())
        testApp.service.stack.stack(List(primary.persistedId, hidden.persistedId))
        val both = Set(primary.persistedId, hidden.persistedId)
        def remove(alone: Option[ujson.Value]) = {
          locations.setLocation(beach.persistedId, both)
          val payload = ujson.Obj("locationId" -> beach.persistedId, "assetIds" -> ujson.Arr(primary.persistedId))
          alone.foreach(payload("alone") = _)
          requests.delete(
            s"$host/api/location/r/$repoId/assets",
            headers = Map("Content-Type" -> "application/json"),
            data = payload.toString,
            cookies = testContext.cookies,
            check = false
          )
        }

        for ((alone, removed) <- List(Some(ujson.True) -> Set(primary.persistedId), None -> both))
          withClue(s"alone: $alone: ") {
            val response = remove(alone)
            response.statusCode shouldBe 200
            ujson.read(response.text())("removed").num shouldBe removed.size
            locations.getAssetIds(beach.persistedId) shouldBe both -- removed
          }

        val refused = remove(Some("true"))
        refused.statusCode shouldBe 400
        ujson.read(refused.text())("error").str should not be empty
        locations.getAssetIds(beach.persistedId) shouldBe both
    }
  }

  test("Invalid membership payloads and Category targets return JSON 400, and Locations in another Library return 404") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the category "Category", the Location "Here" and one imported asset, and a second
     * repository holding the Location "Elsewhere".
     *
     * Assertions:
     *
     * An empty payload, asset IDs that are not an array and a category as the target are JSON 400s, the other repository's
     * Location is a JSON 404, and none of them adds anything.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()
    withServer(App) {
      host =>
        val category = testApp.service.location.addCategory("Category")
        val location = testApp.service.location.addLocation("Here", 1, 2)
        val asset = testContext.persistAsset()
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val foreign = testApp.service.location.addLocation("Elsewhere", 3, 4)
        testApp.service.repository.switchContextToRepository(repo)
        val invalid = List(
          ujson.Obj(),
          ujson.Obj("locationId" -> location.persistedId, "assetIds" -> "not-an-array"),
          ujson.Obj("locationId" -> category.persistedId, "assetIds" -> ujson.Arr(asset.persistedId))
        )
        for (payload <- invalid) {
          withClue(s"$payload: ") {
            val response = requests.put(
              s"$host/api/location/r/$repoId/assets",
              headers = Map("Content-Type" -> "application/json"),
              data = payload.toString,
              cookies = testContext.cookies,
              check = false
            )
            response.statusCode shouldBe 400
            ujson.read(response.text())("error").str should not be empty
          }
        }
        val response = requests.put(
          s"$host/api/location/r/$repoId/assets",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.Obj("locationId" -> foreign.persistedId, "assetIds" -> ujson.Arr(asset.persistedId)).toString,
          cookies = testContext.cookies,
          check = false
        )
        response.statusCode shouldBe 404
        ujson.read(response.text())("error").str should not be empty
        testApp.service.location.getAssetIds(location.persistedId) shouldBe Set.empty
    }
  }

  test("Every Location API route requires authentication") {

    /**
     * Setup:
     *
     * A repository, and a client that has not logged in.
     *
     * Assertions:
     *
     * The list route and both membership routes answer 401.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    withServer(App) {
      host =>
        requests.get(s"$host/api/location/r/$repoId/list", check = false).statusCode shouldBe 401
        requests.put(s"$host/api/location/r/$repoId/assets", check = false).statusCode shouldBe 401
        requests.delete(s"$host/api/location/r/$repoId/assets", check = false).statusCode shouldBe 401
    }
  }
}
