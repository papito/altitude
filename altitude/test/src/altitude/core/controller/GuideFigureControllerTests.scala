package altitude.core.controller

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, should, shouldBe }

import altitude.core.models.AccountType
import altitude.core.models.GuideFigures
import altitude.core.models.Permissions
import altitude.core.models.ShortcutKeys

/** The user guide's figures, as a page shows them */
@DoNotDiscover class GuideFigureControllerTests extends ControllerTestCore {

  test("The style guide shows every guide figure in both themes with its hint") {

    /**
     * Setup:
     *
     * The app runs as in dev, with a Guest logged in who has changed no shortcuts.
     *
     * Assertions:
     *
     * On the style guide, each figure has an image per theme, in its size, and both files are served. Its hint, if any, is the
     * caption, in the default keys.
     */
    val repoId = loginAs(AccountType.Guest, Permissions.none)

    withServer(DevApp) {
      host =>
        val response = requests.get(s"$host/style-guide/r/$repoId", cookies = testContext.cookies, check = false)
        response.statusCode shouldBe 200
        val page = response.text()

        GuideFigures.all.isEmpty shouldBe false
        for (figure <- GuideFigures.all)
          withClue(s"[${figure.name}]: ") {
            for (theme <- Seq("light", "dark")) {
              val file = s"/static/images/guide/${figure.name}.$theme.svg"
              page should include(s"""src="$file" width="${figure.width}" height="${figure.height}"""")
              requests.get(s"$host$file", cookies = testContext.cookies, check = false).statusCode shouldBe 200
            }

            for (hint <- figure.hint) {
              val markup = page.substring(page.indexOf(s"/static/images/guide/${figure.name}."))
              val caption =
                markup.substring(markup.indexOf("<figcaption>") + "<figcaption>".length, markup.indexOf("</figcaption>"))
              caption shouldBe ShortcutKeys().hintHtml(hint)
            }
          }
    }
  }
}
