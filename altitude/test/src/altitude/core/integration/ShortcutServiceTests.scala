package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.be
import org.scalatest.matchers.should.Matchers.should
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.models.ShortcutChange
import altitude.core.models.ShortcutKeys
import altitude.core.models.Shortcuts
import altitude.core.models.Shortcuts.Id

@DoNotDiscover class ShortcutServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private def shortcuts = testApp.service.shortcuts
  private def accountId = testContext.users.head.persistedId
  private def keysNow(id: String) = shortcuts.keysOf(accountId).keysOf(Shortcuts.get(id).get)

  test("An account starts with every default, and no two defaults share a key where both are live") {

    /**
     * Setup:
     *
     * The context's account, which has changed no shortcut.
     *
     * Assertions:
     *
     * Its keys are the defaults. Every default is in the registry's form, the defaults leave no two live shortcuts on one key,
     * and the IDs are unique.
     */
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys()
    Shortcuts.all.forall(shortcut => Shortcuts.isValid(shortcut.keys)) shouldBe true
    ShortcutKeys().isConsistent shouldBe true
    Shortcuts.all.map(_.id).distinct.size shouldBe Shortcuts.all.size
  }

  test("A change to keys no live shortcut has is stored for that account alone") {

    /**
     * Setup:
     *
     * The context's account changes the Detail panel to D; a second account changes nothing.
     *
     * Assertions:
     *
     * The change says "Shortcut changed to D.", the account reads D back, and the column holds that change alone. The second
     * account keeps M.
     */
    val other = testContext.persistUser()

    val outcome = shortcuts.change(accountId, Id.DETAIL_PANEL, "d")

    outcome shouldBe ShortcutChange.Changed("d")
    outcome.message shouldBe "Shortcut changed to D."
    keysNow(Id.DETAIL_PANEL) shouldBe "d"
    ujson.read(testApp.txManager.asReadOnly {
      query("SELECT shortcuts FROM account WHERE id = ?", accountId).head("shortcuts").toString
    }) shouldBe ujson.Obj("detail-panel" -> "d")
    shortcuts.keysOf(other.persistedId).keysOf(Shortcuts.get(Id.DETAIL_PANEL).get) shouldBe "m"
  }

  test("Keys a fixed shortcut has where the shortcut is live are refused, and nothing is written") {

    /**
     * Setup:
     *
     * The context's account gives the Crop tool Enter, which is Done in the Edit panel, Curation's Pin the left arrow, which
     * focuses a frame there, and its Histogram Home, which moves through the Sequence rail.
     *
     * Assertions:
     *
     * Both are refused with the editor's words, which name the screen and what the fixed shortcut does; both keep their defaults.
     */
    val crop = intercept[ValidationException](shortcuts.change(accountId, Id.CROP_TOOL, "enter"))
    crop.message shouldBe "Enter is taken in Edit panel: “Done: saves them, unless focus is on a button or a link”."

    intercept[ValidationException](shortcuts.change(accountId, Id.PIN, "arrowleft"))
    intercept[ValidationException](shortcuts.change(accountId, Id.HISTOGRAM, "home"))

    keysNow(Id.CROP_TOOL) shouldBe "c"
    keysNow(Id.PIN) shouldBe "space"
    keysNow(Id.HISTOGRAM) shouldBe "h"
  }

  test("Keys another shortcut has where this one is live are swapped; the same keys on another screen are free") {

    /**
     * Setup:
     *
     * The context's account gives the Detail panel P, which the Face highlights have in Asset detail, then gives Curation's Keep
     * all P, which Curation's Previous Sequence has, then the Crop tool's guide M, which the Face highlights have now, in Asset
     * detail around the Edit panel.
     *
     * Assertions:
     *
     * Each is a swap that says "Shortcuts swapped.": the other shortcut takes this one's keys. Curation's P is unmoved by the
     * first swap.
     */
    val first = shortcuts.change(accountId, Id.DETAIL_PANEL, "p")
    first shouldBe ShortcutChange.Swapped(Shortcuts.get(Id.FACE_HIGHLIGHTS).get)
    first.message shouldBe "Shortcuts swapped."
    keysNow(Id.DETAIL_PANEL) shouldBe "p"
    keysNow(Id.FACE_HIGHLIGHTS) shouldBe "m"
    keysNow(Id.PREVIOUS_SEQUENCE) shouldBe "p"

    shortcuts.change(accountId, Id.KEEP_ALL, "p") shouldBe ShortcutChange.Swapped(Shortcuts.get(Id.PREVIOUS_SEQUENCE).get)
    keysNow(Id.KEEP_ALL) shouldBe "p"
    keysNow(Id.PREVIOUS_SEQUENCE) shouldBe "a"

    shortcuts.change(accountId, Id.CROP_GUIDE, "m") shouldBe ShortcutChange.Swapped(Shortcuts.get(Id.FACE_HIGHLIGHTS).get)
    keysNow(Id.CROP_GUIDE) shouldBe "m"
    keysNow(Id.FACE_HIGHLIGHTS) shouldBe "o"
  }

  test("An alias is live beside its default alone, and keys of the registry's form are required") {

    /**
     * Setup:
     *
     * The context's account gives Undo Ctrl/Cmd+Y, Redo's alias, then changes Redo itself; then tries keys that are no shortcut,
     * and Undo's own keys again.
     *
     * Assertions:
     *
     * Undo takes the alias by a swap, which gives Redo Undo's keys and drops the alias: the page's keys list both of Redo's keys
     * before and one after. Keys out of the form, Esc among them, are refused, as are a shortcut's own keys.
     */
    shortcuts.keysOf(accountId).toBrowserJson(Id.REDO).arr.map(_.str).toSet shouldBe Set("mod shift z", "mod y")

    shortcuts.change(accountId, Id.UNDO, "mod y") shouldBe ShortcutChange.Swapped(Shortcuts.get(Id.REDO).get)
    keysNow(Id.REDO) shouldBe "mod z"
    shortcuts.keysOf(accountId).toBrowserJson(Id.REDO).arr.map(_.str).toList shouldBe List("mod z")

    for (keys <- List("escape", "tab", "shift", "shift mod z", "mod mod z", "M", "", "mod ", "f 5"))
      withClue(s"[$keys] ") {
        intercept[ValidationException](shortcuts.change(accountId, Id.DETAIL_PANEL, keys)).message shouldBe
          "These keys cannot be a shortcut."
      }
    intercept[ValidationException](shortcuts.change(accountId, Id.UNDO, "mod y")).message shouldBe
      "That is its shortcut already."
    intercept[NotFoundException](shortcuts.change(accountId, "no-such-shortcut", "d"))
  }

  test("A reset gives a shortcut its default back, unless another shortcut has it by then; Reset all clears every change") {

    /**
     * Setup:
     *
     * The context's account changes the Detail panel to D and the Face highlights to K, resets the Face highlights, gives
     * fullscreen M, then resets the Detail panel, then resets all.
     *
     * Assertions:
     *
     * The first reset says "Shortcut reset to P." and takes the change away. The Detail panel's reset is refused while fullscreen
     * has M, in words that name it, and changes nothing. Reset all leaves the defaults. A change back to the default keys is a
     * reset too.
     */
    shortcuts.change(accountId, Id.DETAIL_PANEL, "d")
    shortcuts.change(accountId, Id.FACE_HIGHLIGHTS, "k")

    val reset = shortcuts.reset(accountId, Id.FACE_HIGHLIGHTS)
    reset shouldBe ShortcutChange.Reset("p")
    reset.message shouldBe "Shortcut reset to P."
    keysNow(Id.FACE_HIGHLIGHTS) shouldBe "p"

    shortcuts.change(accountId, Id.FULLSCREEN, "m")
    val refused = intercept[IllegalOperationException](shortcuts.reset(accountId, Id.DETAIL_PANEL))
    refused.getMessage shouldBe "M is taken in Asset detail: “Enters or leaves fullscreen”."
    keysNow(Id.DETAIL_PANEL) shouldBe "d"

    shortcuts.resetAll(accountId)
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys()

    shortcuts.change(accountId, Id.KEEP_ALL, "k")
    shortcuts.change(accountId, Id.KEEP_ALL, "a") shouldBe ShortcutChange.Reset("a")
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys()
  }

  test("Stored keys that no longer fit the registry are dropped as they are read") {

    /**
     * Setup:
     *
     * The account's column holds an unknown shortcut, keys of another form, a default, two changes to one key on one screen, and
     * a value that is no text; then text that is no JSON.
     *
     * Assertions:
     *
     * Of the two clashing changes, only that of the shortcut first in the registry is read; everything else is dropped. Text that
     * is no JSON reads as the defaults.
     */
    val isSqlite = testApp.dataSourceType == Const.DbEngineName.SQLITE
    def store(json: String): Unit =
      testApp.txManager.withTransaction {
        update(s"UPDATE account SET shortcuts = ${if (isSqlite) "?" else "CAST(? AS jsonb)"} WHERE id = ?", json, accountId)
      }: Unit

    store("""{"gone":"d","detail-panel":"d","fullscreen":"Shift F","undo":"mod z","loupe":"x","histogram":"x","pin":7}""")
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys(Map("detail-panel" -> "d", "histogram" -> "x"))

    // PostgreSQL's jsonb column refuses it
    if (isSqlite) {
      store("not json")
      shortcuts.keysOf(accountId) shouldBe ShortcutKeys()
    }
  }

  test("Two changes of one account at once are both kept") {

    /**
     * Setup:
     *
     * Two changes of the context's account, of two shortcuts, the first holding its transaction open until the second waits for
     * it.
     *
     * Assertions:
     *
     * Both changes are stored: the second read the account's keys after the first wrote them.
     */
    contend(
      first = shortcuts.change(accountId, Id.DETAIL_PANEL, "d"): Unit,
      second = shortcuts.change(accountId, Id.HISTOGRAM, "x"): Unit)

    keysNow(Id.DETAIL_PANEL) shouldBe "d"
    keysNow(Id.HISTOGRAM) shouldBe "x"
  }
}
