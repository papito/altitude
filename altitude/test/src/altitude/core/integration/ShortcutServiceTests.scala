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

  test("Default shortcuts are valid and never conflict") {

    /**
     * Setup:
     *
     * The context's account, which has changed no shortcut.
     *
     * Assertions:
     *
     * Its keys are the defaults, including D for the Detail panel. Every default is in the registry's form, the defaults leave no
     * two live shortcuts on one key, and the IDs are unique.
     */
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys()
    keysNow(Id.DETAIL_PANEL) shouldBe "d"
    Shortcuts.all.forall(shortcut => Shortcuts.isValid(shortcut.keys)) shouldBe true
    ShortcutKeys().isConsistent shouldBe true
    Shortcuts.all.map(_.id).distinct.size shouldBe Shortcuts.all.size
  }

  test("A shortcut change affects only its account") {

    /**
     * Setup:
     *
     * The context's account changes the Detail panel to M; a second account changes nothing.
     *
     * Assertions:
     *
     * The change says "Shortcut changed to M.", the account reads M back, and the column holds that change alone. The second
     * account keeps D.
     */
    val other = testContext.persistUser()

    val outcome = shortcuts.change(accountId, Id.DETAIL_PANEL, "m")

    outcome shouldBe ShortcutChange.Changed("m")
    outcome.message shouldBe "Shortcut changed to M."
    keysNow(Id.DETAIL_PANEL) shouldBe "m"
    ujson.read(testApp.txManager.asReadOnly {
      query("SELECT shortcuts FROM account WHERE id = ?", accountId).head("shortcuts").toString
    }) shouldBe ujson.Obj("detail-panel" -> "m")
    shortcuts.keysOf(other.persistedId).keysOf(Shortcuts.get(Id.DETAIL_PANEL).get) shouldBe "d"
  }

  test("A shortcut change is refused if its keys conflict with a fixed shortcut in the same context") {

    /**
     * Setup:
     *
     * The context's account gives the Crop tool Enter, which is Done in the Edit panel, Curation's Pin the left arrow, which
     * focuses a frame there, and its Histogram Home, which moves through the Sequence rail.
     *
     * Assertions:
     *
     * All three are refused and keep their defaults. The Crop tool's refusal names the screen and what the fixed shortcut does.
     */
    val crop = intercept[ValidationException](shortcuts.change(accountId, Id.CROP_TOOL, "enter"))
    crop.message shouldBe "“Saves edits when no button or link has focus” already uses Enter in Edit panel."

    intercept[ValidationException](shortcuts.change(accountId, Id.PIN, "arrowleft"))
    intercept[ValidationException](shortcuts.change(accountId, Id.HISTOGRAM, "home"))

    keysNow(Id.CROP_TOOL) shouldBe "c"
    keysNow(Id.PIN) shouldBe "space"
    keysNow(Id.HISTOGRAM) shouldBe "h"
  }

  test("Assigning conflicting keys swaps shortcuts in the same context and allows reuse elsewhere") {

    /**
     * Setup:
     *
     * The context's account gives the Detail panel P, which the Face highlights have in Asset detail, then gives Curation's Trash
     * Bundle P, which Curation's Previous Sequence has, then the Crop tool's guide D, which the Face highlights have now, in
     * Asset detail around the Edit panel.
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
    keysNow(Id.FACE_HIGHLIGHTS) shouldBe "d"
    keysNow(Id.PREVIOUS_SEQUENCE) shouldBe "p"

    shortcuts.change(accountId, Id.RECYCLE_BUNDLE, "p") shouldBe ShortcutChange.Swapped(Shortcuts.get(Id.PREVIOUS_SEQUENCE).get)
    keysNow(Id.RECYCLE_BUNDLE) shouldBe "p"
    keysNow(Id.PREVIOUS_SEQUENCE) shouldBe "r"

    shortcuts.change(accountId, Id.CROP_GUIDE, "d") shouldBe ShortcutChange.Swapped(Shortcuts.get(Id.FACE_HIGHLIGHTS).get)
    keysNow(Id.CROP_GUIDE) shouldBe "d"
    keysNow(Id.FACE_HIGHLIGHTS) shouldBe "o"
  }

  test("An alias is active only with its default shortcut, and shortcut keys must use the registry's format") {

    /**
     * Setup:
     *
     * The context's account gives Undo Ctrl/Cmd+Y, Redo's alias, then changes Redo itself; then tries keys that are no shortcut,
     * and Undo's own keys again.
     *
     * Assertions:
     *
     * Undo takes the alias by a swap, which gives Redo Undo's keys and drops the alias: the page's keys list both of Redo's keys
     * before and one after. Keys not in the registry's format, Esc among them, are refused, as are a shortcut's own keys.
     */
    shortcuts.keysOf(accountId).toBrowserJson(Id.REDO).arr.map(_.str).toSet shouldBe Set("mod shift z", "mod y")

    shortcuts.change(accountId, Id.UNDO, "mod y") shouldBe ShortcutChange.Swapped(Shortcuts.get(Id.REDO).get)
    keysNow(Id.REDO) shouldBe "mod z"
    shortcuts.keysOf(accountId).toBrowserJson(Id.REDO).arr.map(_.str).toList shouldBe List("mod z")

    for (keys <- List("escape", "tab", "shift", "shift mod z", "mod mod z", "M", "", "mod ", "f 5"))
      withClue(s"[$keys] ") {
        intercept[ValidationException](shortcuts.change(accountId, Id.DETAIL_PANEL, keys)).message shouldBe
          "Try a different key or combination."
      }
    intercept[ValidationException](shortcuts.change(accountId, Id.UNDO, "mod y")).message shouldBe
      "Shortcut unchanged."
    intercept[NotFoundException](shortcuts.change(accountId, "no-such-shortcut", "d"))
  }

  test("A guide figure's hint shows the keys of its reader's account") {

    /**
     * Setup:
     *
     * The context's account changes Select all to Ctrl/Cmd+E; a second account changes nothing.
     *
     * Assertions:
     *
     * A hint that names Select all gives the first account Ctrl/Cmd+E and the second Ctrl/Cmd+A, each key a `kbd`, in the element
     * that a guide figure's stage hides. Keys in backticks are written as they are, and the hint's words are escaped.
     *
     * Edge cases:
     *
     * A hint that names a shortcut the registry does not have is refused.
     */
    val other = testContext.persistUser()
    shortcuts.change(accountId, Id.SELECT_ALL, "mod e")

    def keys(letter: String) =
      s"""<span class="account-keys"><kbd>Ctrl/Cmd</kbd><span class="key-plus">+</span><kbd>$letter</kbd></span>"""

    shortcuts.keysOf(accountId).hintHtml("Or {select-all} to select every photo") shouldBe
      s"Or ${keys("E")} to select every photo"
    shortcuts.keysOf(other.persistedId).hintHtml("{select-all}") shouldBe keys("A")
    ShortcutKeys().hintHtml("`Shift`+`Click` to select <one> photo") shouldBe
      """<kbd>Shift</kbd><span class="key-plus">+</span><kbd>Click</kbd> to select &lt;one&gt; photo"""

    intercept[IllegalArgumentException](ShortcutKeys().hintHtml("{no-such-shortcut} to select"))
  }

  test("Reset restores a shortcut's default unless it is in use, and Reset all clears every change") {

    /**
     * Setup:
     *
     * The context's account changes the Detail panel to M and the Face highlights to K, resets the Face highlights, gives
     * fullscreen D, then resets the Detail panel, then resets all.
     *
     * Assertions:
     *
     * The first reset says "Shortcut reset to P." and takes the change away. The Detail panel's reset is refused while fullscreen
     * has D, in words that name it, and changes nothing. Reset all leaves the defaults. A change back to the default keys is a
     * reset too.
     */
    shortcuts.change(accountId, Id.DETAIL_PANEL, "m")
    shortcuts.change(accountId, Id.FACE_HIGHLIGHTS, "k")

    val reset = shortcuts.reset(accountId, Id.FACE_HIGHLIGHTS)
    reset shouldBe ShortcutChange.Reset("p")
    reset.message shouldBe "Shortcut reset to P."
    keysNow(Id.FACE_HIGHLIGHTS) shouldBe "p"

    shortcuts.change(accountId, Id.FULLSCREEN, "d")
    val refused = intercept[IllegalOperationException](shortcuts.reset(accountId, Id.DETAIL_PANEL))
    refused.getMessage shouldBe "“Enters or leaves fullscreen” already uses D in Asset detail."
    keysNow(Id.DETAIL_PANEL) shouldBe "m"

    shortcuts.resetAll(accountId)
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys()

    shortcuts.change(accountId, Id.RECYCLE_BUNDLE, "k")
    shortcuts.change(accountId, Id.RECYCLE_BUNDLE, "r") shouldBe ShortcutChange.Reset("r")
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys()
  }

  test("A shortcut cannot silently take its default back while another shortcut has the alias") {

    /**
     * Setup:
     *
     * The context's account changes the Loupe's zoom in to G, and zoom out to =, the alias of zoom in. It does the same with
     * Redo, the Crop tool and Ctrl/Cmd+Y. For each pair it resets the first shortcut, then changes it to its default.
     *
     * Assertions:
     *
     * The reset is refused in words that name the alias and the shortcut that has it, and changes nothing. The editor offers a
     * swap for the default, in the same words. The change to the default makes that swap: the shortcut that had the alias gets
     * the other's keys, and the default and its alias both work.
     *
     * Edge cases:
     *
     * Once the alias is free, a reset succeeds. A swap that would still leave the alias with two shortcuts is refused.
     */
    for (
      (id, takerId, default, alias, words) <- List(
        (Id.LOUPE_UP, Id.LOUPE_DOWN, "+", "=", "“Zooms the Loupe out” already uses = in Curation."),
        (Id.REDO, Id.CROP_TOOL, "mod shift z", "mod y", "“Opens or closes the Crop tool” already uses Ctrl/Cmd+Y in Edit panel.")
      )
    )
      withClue(s"[$id] ") {
        val taker = Shortcuts.of(takerId)
        shortcuts.change(accountId, id, "g")
        shortcuts.change(accountId, takerId, alias)
        val before = shortcuts.keysOf(accountId)

        intercept[IllegalOperationException](shortcuts.reset(accountId, id)).getMessage shouldBe words
        shortcuts.keysOf(accountId) shouldBe before

        val known = before.takenAround(Shortcuts.of(id)).find(_.keys == default).get
        known.swap shouldBe true
        known.text shouldBe words

        shortcuts.change(accountId, id, default) shouldBe ShortcutChange.Swapped(taker)
        keysNow(takerId) shouldBe "g"
        shortcuts.keysOf(accountId).toBrowserJson(id).arr.map(_.str).toList shouldBe List(default, alias)

        shortcuts.reset(accountId, takerId)
        shortcuts.change(accountId, id, "g")
        shortcuts.reset(accountId, id) shouldBe ShortcutChange.Reset(default)
        shortcuts.keysOf(accountId) shouldBe ShortcutKeys()
      }

    shortcuts.change(accountId, Id.LOUPE_UP, "g")
    shortcuts.change(accountId, Id.LOUPE_DOWN, "=")
    shortcuts.change(accountId, Id.HISTOGRAM, "+")
    intercept[ValidationException](shortcuts.change(accountId, Id.LOUPE_UP, "+")).message shouldBe
      "“Shows or hides the Histogram” already uses + in Curation."
    keysNow(Id.LOUPE_DOWN) shouldBe "="
  }

  test("Reading shortcuts drops stored keys that no longer fit the registry") {

    /**
     * Setup:
     *
     * The account's column holds an unknown shortcut, keys of another form, a default, two changes to one key on one screen, and
     * a non-text value; then text that is not JSON.
     *
     * Assertions:
     *
     * Of the two clashing changes, only that of the shortcut first in the registry is read; everything else is dropped. Text that
     * is not JSON reads as the defaults.
     */
    val isSqlite = testApp.dataSourceType == Const.DbEngineName.SQLITE
    def store(json: String): Unit =
      testApp.txManager.withTransaction {
        update(s"UPDATE account SET shortcuts = ${if (isSqlite) "?" else "CAST(? AS jsonb)"} WHERE id = ?", json, accountId)
      }: Unit

    store("""{"gone":"d","detail-panel":"m","fullscreen":"Shift F","undo":"mod z","sequence-rail":"x","histogram":"x","pin":7}""")
    shortcuts.keysOf(accountId) shouldBe ShortcutKeys(Map("detail-panel" -> "m", "histogram" -> "x"))

    // PostgreSQL's jsonb column refuses it
    if (isSqlite) {
      store("not json")
      shortcuts.keysOf(accountId) shouldBe ShortcutKeys()
    }
  }

  test("Two concurrent shortcut changes for the same account are both saved") {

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
      first = shortcuts.change(accountId, Id.DETAIL_PANEL, "m"): Unit,
      second = shortcuts.change(accountId, Id.HISTOGRAM, "x"): Unit)

    keysNow(Id.DETAIL_PANEL) shouldBe "m"
    keysNow(Id.HISTOGRAM) shouldBe "x"
  }
}
