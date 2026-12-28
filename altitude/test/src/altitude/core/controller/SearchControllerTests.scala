package altitude.core.controller

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App
import altitude.core.models.AccountType
import altitude.core.models.Permissions
import altitude.core.models.Settings

@DoNotDiscover class SearchControllerTests extends ControllerTestCore {

  private def matches(host: String, repoId: String, params: Map[String, String]): (Int, ujson.Value) = {
    val response =
      requests.get(s"$host/api/search/r/$repoId/strong-matches", params = params, cookies = testContext.cookies, check = false)
    withClue(s"$params: ")(response.headers("content-type").head should include("application/json"))
    response.statusCode -> ujson.read(response.text())
  }

  test("A Guest can list the strong matches of a Describe search, with the number of assets each Stack hides") {

    /**
     * Setup:
     *
     * A Guest's Library with three sorted assets at cosines of 0.9, 0.8 and 0.3 to "a cactus", the nearest hidden in the Stack of
     * the second, and a triaged asset at 0.7. The weaker matches ratio is 0.75, so the third is weaker.
     *
     * Assertions:
     *
     * The list is the Stack's primary alone, which hides one asset.
     *
     * Edge cases:
     *
     * The page size, sort and grouping of the results change nothing. The Guest does not get the triaged asset.
     */
    val repoId = loginAs(AccountType.Guest, Permissions.none)

    withServer(App) {
      host =>
        val description = "a cactus"
        val List(hidden, primary, _) =
          List(0.9, 0.8, 0.3).zipWithIndex.map((cosine, seed) => lookingLike(description, cosine, seed).persistedId): @unchecked
        lookingLike(description, 0.7, seed = 10, isTriaged = true)
        testApp.service.stack.stack(List(primary, hidden))
        App.altitude.settings.save(Map(Settings.SEARCH_DESCRIBE_WEAKER_MATCH_RATIO -> "0.75"))

        val shown = Map("describe" -> description, "rpp" -> "1", "sort" -> "filename0", "groupBy" -> "dateTaken")
        val (status, answer) = matches(host, repoId, shown)
        status shouldBe 200
        answer("matches").arr.toList shouldBe List(ujson.Obj("id" -> primary, "hidden" -> 1))
    }
  }

  test("Listing strong matches is refused without a description or in a view the account cannot see") {

    /**
     * Setup:
     *
     * A Guest's empty Library, and requests with no description, and with one in Triage, in the Trash or with the triaged assets.
     *
     * Assertions:
     *
     * Each is refused in JSON: a 403 for what a Guest does not see, and a 400 that names the missing parameter.
     */
    val repoId = loginAs(AccountType.Guest, Permissions.none)
    val described = Map("describe" -> "a cactus")

    withServer(App) {
      host =>
        for (hidden <- List("view" -> "triage", "view" -> "trashbin", "triaged" -> "true"))
          withClue(s"$hidden: ")(matches(host, repoId, described + hidden)._1 shouldBe 403)

        val (status, answer) = matches(host, repoId, Map("q" -> "cactus"))
        status shouldBe 400
        answer("error").str should include("describe")
    }
  }
}
