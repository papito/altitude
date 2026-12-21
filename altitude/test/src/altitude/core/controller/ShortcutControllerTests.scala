package altitude.core.controller

import altitude.test.Markup
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe }

import altitude.core.App
import altitude.core.models.AccountType
import altitude.core.models.Permissions
import altitude.core.models.ShortcutKeys
import altitude.core.models.Shortcuts.Id

/** An account's keyboard shortcuts: their list on User Preferences, the editor, the changes and resets, and the pages' keys. */
@DoNotDiscover class ShortcutControllerTests extends ControllerTestCore {

  private val json = Map("Content-Type" -> "application/json")

  private def change(host: String, shortcut: String, keys: String): requests.Response =
    requests.put(
      s"$host/htmx/account/shortcuts/change",
      data = ujson.Obj("shortcut" -> shortcut, "keys" -> keys).toString,
      headers = json,
      cookies = testContext.cookies,
      check = false
    )

  private def reset(host: String, shortcut: String): requests.Response =
    requests.put(
      s"$host/htmx/account/shortcuts/reset",
      data = ujson.Obj("shortcut" -> shortcut).toString,
      headers = json,
      cookies = testContext.cookies,
      check = false)

  private def get(host: String, path: String): requests.Response =
    requests.get(s"$host/$path", cookies = testContext.cookies, check = false)

  private def successDetail(response: requests.Response): ujson.Value = ujson.read(response.headers("app-success-detail").head)

  private def resetAllDisabled(page: String): Boolean =
    """id="resetShortcutsBtn"\s+class="action-button small" disabled""".r.findFirstIn(page).isDefined

  private def keysOfAccount: ShortcutKeys = App.altitude.service.shortcuts.keysOf(testContext.users.head.persistedId)

  test("A Guest changes its own shortcut, and its pages write the new keys where they wrote the old") {

    /**
     * Setup:
     *
     * A Guest, logged in to a repository, changes the Detail panel to D.
     *
     * Assertions:
     *
     * The change answers the message for the snackbar and the shortcut. The main page gives its key handlers D for the Detail
     * panel and titles Asset detail's toolbar button with it. User Preferences lists D in the Detail panel's row, with a Reset to
     * M beside it and Reset all on, and never shows M there.
     */
    val repoId = loginAs(AccountType.Guest, Permissions.none)

    withServer(App) {
      host =>
        val response = change(host, Id.DETAIL_PANEL, "d")
        response.statusCode shouldBe 200
        successDetail(response) shouldBe ujson.Obj("message" -> "Shortcut changed to D.", "shortcut" -> Id.DETAIL_PANEL)

        val main = get(host, s"r/$repoId").text()
        main should include(""""detail-panel":["d"]""")
        main should include("""title="Detail panel (D)"""")

        val page = get(host, s"settings/preferences/r/$repoId").text()
        val row = page.substring(page.indexOf("""id="shortcut-detail-panel""""))
        val keys = row.substring(row.indexOf(">") + 1, row.indexOf("</button>"))
        Markup.plain(keys) shouldBe "D"
        page should include("""title="Reset to M"""")
        resetAllDisabled(page) shouldBe false
        keysOfAccount.changes shouldBe Map(Id.DETAIL_PANEL -> "d")
    }
  }

  test("User Preferences lists a section to a screen, with locks on the fixed shortcuts and the focused controls' table") {

    /**
     * Setup:
     *
     * A User with no change, on User Preferences.
     *
     * Assertions:
     *
     * Each screen is a section under its name; a shortcut that can change is a button that opens its editor, labelled by what it
     * does up to its first full stop; the paired rows are split; a fixed one has a lock; the focused controls' table follows,
     * with no lock. Reset all is disabled, and no row has a Reset.
     */
    val repoId = loginAs(AccountType.User, Permissions.none)

    withServer(App) {
      host =>
        val page = get(host, s"settings/preferences/r/$repoId").text()
        for (screen <- List("Everywhere", "Results grid", "Asset detail", "Edit panel", "Crop tool", "Curation"))
          page should include(s"<h2>$screen</h2>")
        Markup.plain(page) should include("Click a shortcut's keys to change it. One with a lock cannot change.")
        page should include("""hx-get="/htmx/account/dialogs/shortcut?shortcut=keep-left"""")
        page should include("Keeps the left frame, or takes that back")
        page should include("Keeps the right frame, or takes that back")
        page should include(">Opens or closes the Edit panel<")
        (page should not).include("Needs the Edit images permission")
        page should include("""title="This shortcut cannot change"""")
        page should include("<h2>On a focused control</h2>")
        Markup.plain(page) should include("These are the control's own and cannot change.")
        resetAllDisabled(page) shouldBe true
        (page should not).include("Reset to ")
    }
  }

  test("The editor says what the shortcut does, where and its keys now, and what each taken key would come to") {

    /**
     * Setup:
     *
     * A User opens the editor of the Detail panel, then that of the Detail panel on P as pressed, then that of a shortcut that
     * does not exist.
     *
     * Assertions:
     *
     * The editor is the Change shortcut dialog with what the shortcut does, its screen and M. Its keys taken around Asset detail
     * carry their words: the Face highlights' P is a swap, the Edit panel's Enter cannot change. Opened on P, it carries P as
     * pressed. A changed shortcut's editor offers its reset by its default. An unknown shortcut is a 404.
     */
    loginAs(AccountType.User, Permissions.none)

    withServer(App) {
      host =>
        val dialog = get(host, s"htmx/account/dialogs/shortcut?shortcut=${Id.DETAIL_PANEL}").text()
        dialog should include("""data-app-modal-title="Change shortcut"""")
        dialog should include("Opens or closes the Detail panel")
        Markup.plain(dialog) should include("Asset detail. Now M.")
        Markup.plain(dialog) should include(
          "P is taken in Asset detail: “Shows or hides the Face highlights”. Swap gives that one M.")
        Markup.plain(dialog) should include(
          "Enter is taken in Edit panel: “Done: saves them, unless focus is on a button or a link”. That shortcut cannot change.")
        (dialog should not).include("Reset to")

        get(host, s"htmx/account/dialogs/shortcut?shortcut=${Id.DETAIL_PANEL}&keys=p").text() should include(
          """data-app-shortcut-pressed="p"""")

        change(host, Id.DETAIL_PANEL, "d").statusCode shouldBe 200
        Markup.plain(get(host, s"htmx/account/dialogs/shortcut?shortcut=${Id.DETAIL_PANEL}").text()) should include("Reset to M")

        get(host, "htmx/account/dialogs/shortcut?shortcut=no-such").statusCode shouldBe 404
    }
  }

  test("A refused change answers the editor again on the keys pressed, and writes nothing") {

    /**
     * Setup:
     *
     * A User gives the Crop tool Enter, which the Edit panel's Done has, then keys that can be no shortcut.
     *
     * Assertions:
     *
     * The answer replaces the dialog in place, opened on Enter as pressed, and the Crop tool keeps C. Keys that can be no
     * shortcut, which the dialog cannot tell before it sends them, come back with the refusal's words for those keys.
     */
    loginAs(AccountType.User, Permissions.none)

    withServer(App) {
      host =>
        val response = change(host, Id.CROP_TOOL, "enter")
        response.statusCode shouldBe 200
        response.headers("hx-retarget") shouldBe Seq("this")
        response.text() should include("""data-app-shortcut-pressed="enter"""")

        val invalid = change(host, Id.CROP_TOOL, "mod mod c")
        invalid.headers("hx-retarget") shouldBe Seq("this")
        invalid.text() should include(
          """<template data-app-shortcut-taken="mod mod c">These keys cannot be a shortcut.</template>""")
        keysOfAccount shouldBe ShortcutKeys()
    }
  }

  test("A swap, a reset, a reset of a default taken meanwhile, and Reset all say what they did") {

    /**
     * Setup:
     *
     * A User gives the Detail panel P, which the Face highlights have, resets the Face highlights while the Detail panel holds
     * their default, gives the Face highlights K, resets the Detail panel, then resets all.
     *
     * Assertions:
     *
     * The swap says "Shortcuts swapped.". The Face highlights' reset is refused with a plain 409 naming what has P. Once M is
     * free, the Detail panel's reset says "Shortcut reset to M.". Reset all, confirmed in its dialog, says "All shortcuts reset."
     * and leaves the defaults.
     */
    loginAs(AccountType.User, Permissions.none)

    withServer(App) {
      host =>
        successDetail(change(host, Id.DETAIL_PANEL, "p"))("message").str shouldBe "Shortcuts swapped."

        val refused = reset(host, Id.FACE_HIGHLIGHTS)
        refused.statusCode shouldBe 409
        refused.text() shouldBe "P is taken in Asset detail: “Opens or closes the Detail panel”."

        change(host, Id.FACE_HIGHLIGHTS, "k").statusCode shouldBe 200
        val reverted = reset(host, Id.DETAIL_PANEL)
        reverted.statusCode shouldBe 200
        successDetail(reverted)("message").str shouldBe "Shortcut reset to M."
        keysOfAccount.changes shouldBe Map(Id.FACE_HIGHLIGHTS -> "k")

        val confirm = get(host, "htmx/account/dialogs/reset-shortcuts").text()
        confirm should include("""data-app-modal-title="Reset all shortcuts?"""")
        confirm should include("Every shortcut will go back to its default.")

        val all = requests.delete(s"$host/htmx/account/shortcuts", cookies = testContext.cookies, check = false)
        all.statusCode shouldBe 200
        successDetail(all)("message").str shouldBe "All shortcuts reset."
        keysOfAccount shouldBe ShortcutKeys()
    }
  }

  test("The list alone, which the page reads again after a change") {

    /**
     * Setup:
     *
     * A User changes Keep all to K and reads the list.
     *
     * Assertions:
     *
     * The answer is the tab's panel with K in Keep all's row; Keep all's Reset puts the default back with no dialog, as A is
     * free. A Reset whose default another shortcut has by then opens the editor on that default instead.
     */
    loginAs(AccountType.User, Permissions.none)

    withServer(App) {
      host =>
        change(host, Id.KEEP_ALL, "k").statusCode shouldBe 200
        val list = get(host, "htmx/account/shortcuts").text()
        list should include("""<section id="shortcuts" role="tabpanel"""")
        list should include("""hx-put="/htmx/account/shortcuts/reset"""")

        change(host, Id.PREVIOUS_SEQUENCE, "a").statusCode shouldBe 200
        get(host, "htmx/account/shortcuts").text() should include(
          """hx-get="/htmx/account/dialogs/shortcut?shortcut=keep-all&amp;keys=a"""")
    }
  }
}
