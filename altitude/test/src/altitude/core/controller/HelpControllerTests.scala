package altitude.core.controller

import altitude.test.Markup
import java.net.HttpCookie
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App
import altitude.core.RequestContext
import altitude.core.models.AccountType
import altitude.core.models.HelpPages
import altitude.core.models.Permissions
import altitude.core.models.Repository

@DoNotDiscover class HelpControllerTests extends ControllerTestCore {

  private def get(url: String, cookies: Map[String, HttpCookie]): requests.Response =
    requests.get(url, cookies = cookies, check = false, maxRedirects = 0)

  private def helpOf(library: Repository): String = s"/help/r/${library.persistedId}"

  /** Each link of a page to another Help page or to a heading of one, in their order */
  private def helpLinksIn(html: String, library: Repository): List[String] =
    Markup.valuesOf(html, "href").filter(_.startsWith(s"${helpOf(library)}/")).distinct

  private def pagesOf(links: List[String]): List[String] = links.map(_.takeWhile(_ != '#')).distinct

  /** A page with this text at the address `test`, the only one in Help, as an account of `accountType` sees it */
  private def rendered(library: Repository, accountType: AccountType, text: String): String = {
    val page = HelpPages.parse("test", s"---\ntitle: Test\ngroup: Test\nguests: true\n---\n\n$text")
    val account = testContext.persistUser(Some(testContext.makeUser().copy(accountType = accountType)))
    RequestContext.account.withValue(Some(account)) {
      RequestContext.repository.withValue(Some(library)) {
        html.help(App.altitude.service.stats.getStats, page, List(page), None, None).body
      }
    }
  }

  test("A User reads Help, and every link between its pages leads to a page and a heading that exist") {

    /**
     * Setup:
     *
     * A User with no Permission opens Help, then each page that it links to.
     *
     * Assertions:
     *
     * Help opens on a page with one title, text and section headings. Every page that it links to opens, with a title of its own.
     * A link to a heading leads to an element with that ID, and no link still names a Markdown file.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      host =>
        val cookies = sessionOf(host, library, AccountType.User, Permissions.none)
        val first = get(s"$host${helpOf(library)}", cookies)
        first.statusCode shouldBe 200
        first.text() should include("<p>")
        first.text() should include("<h2 id=")

        val pages = pagesOf(helpLinksIn(first.text(), library)).map {
          path =>
            val response = get(s"$host$path", cookies)
            withClue(s"[$path]: ")(response.statusCode shouldBe 200)
            path -> response.text()
        }.toMap
        pages.size should be > 1

        val titles = pages.values.toList.map(html => "(?s)<h1[^>]*>(.*?)</h1>".r.findAllMatchIn(html).map(_.group(1)).toList)
        titles.foreach(_ should have size 1)
        titles.distinct should have size pages.size

        val links = pages.values.toList.flatMap(Markup.valuesOf(_, "href"))
        links.filter(_.matches("(?!https?:).*\\.md(#.*)?")) shouldBe empty

        val toHeadings = pages.values.toList.flatMap(helpLinksIn(_, library)).filter(_.contains('#')).distinct
        toHeadings should not be empty
        for (link <- toHeadings) withClue(s"[$link]: ") {
          val Array(path, anchor) = link.split('#'): @unchecked
          Markup.valuesOf(pages(path), "id") should contain(anchor)
        }
    }
  }

  test("A Guest's Help lists only the pages for Guests, and hides the others as pages that do not exist") {

    /**
     * Setup:
     *
     * A User and a Guest of one Library open Help.
     *
     * Assertions:
     *
     * The Guest's list is a part of the User's, and each page on it opens for the Guest. Each page that only the User's list has
     * answers the Guest as an unknown page does: the same 404 with the same text.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      host =>
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        val user = sessionOf(host, library, AccountType.User, Permissions.none)

        def listed(cookies: Map[String, HttpCookie]): List[String] =
          pagesOf(helpLinksIn(get(s"$host${helpOf(library)}", cookies).text(), library))

        val forGuests = listed(guest)
        val hidden = listed(user).diff(forGuests)
        forGuests should not be empty
        hidden should not be empty
        listed(user) should contain allElementsOf forGuests

        for (path <- forGuests) withClue(s"[$path]: ")(get(s"$host$path", guest).statusCode shouldBe 200)

        val unknown = get(s"$host${helpOf(library)}/no-such-page", guest)
        unknown.statusCode shouldBe 404
        for (path <- hidden) withClue(s"[$path]: ") {
          val refused = get(s"$host$path", guest)
          refused.statusCode shouldBe 404
          refused.text() shouldBe unknown.text()
        }
    }
  }

  test("Help sends someone who is not logged in to the login page") {

    /**
     * Setup:
     *
     * A Library, and a client with no session that opens Help, one of its pages and a page that does not exist.
     *
     * Assertions:
     *
     * Each redirects to the login, which leads back to the address afterwards.
     *
     * Edge cases:
     *
     * The page that does not exist redirects too, so that the answer does not tell which pages exist.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      host =>
        for (path <- List("", "/tour", "/no-such-page").map(helpOf(library) + _)) withClue(s"[$path]: ") {
          val response = get(s"$host$path", Map.empty)
          response.statusCode shouldBe 302
          response.headers("location").head should startWith("/login?redirect=")
          response.headers("location").head should include(URLEncoder.encode(path, UTF_8))
        }
    }
  }

  test("Help shows a screenshot that exists as a picture, and one that is missing as a box with its sentence and size") {

    /**
     * Setup:
     *
     * A page with two screenshots. The test resources hold the light and the dark picture of the first, and nothing holds the
     * second.
     *
     * Assertions:
     *
     * The first is an image for each theme, with its sentence as the alternative text, and both files are served. The second has
     * no image: its sentence and its size are text on the page.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      host =>
        val page = rendered(
          library,
          AccountType.Guest,
          """![A picture that exists.](help-test-taken "620x480")
            |
            |![A picture that is missing.](help-test-missing "300x200")""".stripMargin
        )
        val images = "<img[^>]*>".r.findAllIn(page).toList

        for (theme <- List("light", "dark")) {
          val src = s"/static/images/screenshots/help-test-taken.$theme.png"
          val image = images.filter(Markup.valuesOf(_, "src") == List(src))
          image should have size 1
          Markup.valuesOf(image.head, "alt") shouldBe List("A picture that exists.")
          requests.get(s"$host$src", check = false).contentType shouldBe Some("image/png")
        }

        images.filter(_.contains("help-test-missing")) shouldBe empty
        val text = Markup.plain(page)
        text should include("A picture that is missing.")
        text should include("300 × 200")
        (text should not).include("A picture that exists.")
    }
  }

  test("A heading named like a part of the app keeps an ID of its own, which every link to it uses") {

    /**
     * Setup:
     *
     * A User reads a page with the heading Trash, whose plain anchor is the ID of the Trash in the nav. The page links to the
     * heading by that anchor, alone and after the page's file name.
     *
     * Assertions:
     *
     * No two elements share an ID. Both links and the page list lead to the heading's ID.
     */
    val library = testContext.persistRepository()

    withServer(App) {
      _ =>
        val page = rendered(library, AccountType.User, "[Here](#trash) and [there](01-test.md#trash)\n\n## Trash")
        val ids = Markup.valuesOf(page, "id")
        ids.diff(ids.distinct) shouldBe empty

        val anchor = "#" + Markup.valuesOf("<h2[^>]*>".r.findFirstIn(page).get, "id").head
        val path = s"${helpOf(library)}/test"
        Markup.valuesOf(page, "href").filter(_.contains('#')) should contain theSameElementsAs
          List(anchor, path + anchor, path + anchor)
    }
  }
}
