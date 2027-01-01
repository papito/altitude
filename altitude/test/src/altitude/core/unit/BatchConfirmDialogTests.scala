package altitude.core.unit

import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.plain
import altitude.test.Markup.searchesAgain
import altitude.test.Markup.strongIn
import altitude.test.Markup.successDetailOf
import altitude.test.TestFocus
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.models.Repository
import altitude.core.util.BatchOp

/**
 * The confirmation of a Batch op on everything a search matches, and of a purge and a restore of picked assets, as
 * `htmx/batch_confirm_dialog` renders it for each op it words: how its text varies with the count, the target and the Exclusions,
 * its action, and what its form submits and where
 */
@DoNotDiscover class BatchConfirmDialogTests extends funsuite.AnyFunSuite with TestFocus {

  private val library = new Repository(
    id = Some("library-1"),
    name = "Library",
    rootFolderId = "root",
    fileStoreConfig = Map(),
    fileStoreType = Const.StorageEngineName.FS)

  /** An op's dialog: its action's color, what it asks over one asset and over several, and what it says over none */
  private case class Words(color: String, one: String, several: String, none: String)

  /** Every op the dialog words, with its words over a search of Browse, where several are 12 */
  private val words: Map[BatchOp.Confirmed, Words] = Map(
    BatchOp.Move -> Words(
      "primary",
      one = """Move 1 asset to "Summer & Sun"?""",
      several = """Move 12 assets to "Summer & Sun"?""",
      none = "There is nothing to move."
    ),
    BatchOp.Recycle -> Words(
      "warning",
      one = "Move 1 asset to Trash?",
      several = "Move 12 assets to Trash?",
      none = "There is nothing to move to Trash."
    ),
    BatchOp.Restore -> Words(
      "primary",
      one = "Restore 1 asset?",
      several = "Restore 12 assets?",
      none = "There is nothing to restore."
    ),
    BatchOp.Purge -> Words(
      "error",
      one = "Delete 1 asset permanently?",
      several = "Delete 12 assets permanently?",
      none = "There is nothing to delete."
    ),
    BatchOp.RemoveFromAlbum -> Words(
      "warning",
      one = """Remove 1 asset from the album "Portfolio"? The asset will remain in the Library.""",
      several = """Remove 12 assets from the album "Portfolio"? The assets will remain in the Library.""",
      none = "There is nothing to remove."
    ),
    BatchOp.RemoveFromLocation -> Words(
      "warning",
      one = """Remove 1 asset from Location "Lisbon"? The asset will remain in the Library.""",
      several = """Remove 12 assets from Location "Lisbon"? The assets will remain in the Library.""",
      none = "There is nothing to remove."
    ),
    BatchOp.Sort -> Words(
      "primary",
      one = "Move 1 asset out of Triage?",
      several = "Move 12 assets out of Triage?",
      none = "There is nothing to move out of Triage."
    )
  )

  private val targets: Map[BatchOp.Confirmed, BatchOp.Target] = Map(
    BatchOp.Move -> BatchOp.Target("folder-1", "Summer & Sun"),
    BatchOp.RemoveFromAlbum -> BatchOp.Target("album-1", "Portfolio"),
    BatchOp.RemoveFromLocation -> BatchOp.Target("location-1", "Lisbon")
  )

  /** The ops confirmed on picked assets too */
  private val ofPicked: List[BatchOp.Confirmed] = List(BatchOp.Purge, BatchOp.Restore)

  private def searchOf(view: String): Seq[(String, String)] = Seq(Api.Field.Search.VIEW -> view)
  private val ofBrowse = searchOf(Const.Search.View.DEFAULT)
  private val ofTrash = searchOf(Const.Search.View.TRASHBIN)

  private def dialog(
      op: BatchOp.Confirmed,
      count: Int = 12,
      assets: Seq[(String, String)] = ofBrowse,
      exceptIds: Set[String] = Set.empty,
      picked: Option[Int] = None,
      external: Int = 0): String =
    RequestContext.repository.withValue(Some(library)) {
      htmx.html.batch_confirm_dialog(op, count, assets, exceptIds, targets.get(op), picked, external).body
    }

  test("Confirmation wording handles zero, one, and many assets for each Batch op that requires confirmation") {

    /**
     * Setup:
     *
     * Each Batch op's confirmation dialog, over a search of Browse matching one asset, 12 and none. The move is to the folder
     * "Summer & Sun", the removals from the album "Portfolio" and the Location "Lisbon".
     *
     * Assertions:
     *
     * Each dialog asks whether to apply its op to that many assets, naming its folder, album or Location, in the singular for
     * one. Its action is in the op's color.
     *
     * Edge cases:
     *
     * Over no asset the dialog is one sentence saying that there is nothing to do, with no action, and it has the page search
     * again once it closes, since the results shown hold assets that are gone. Only the adds, the date shift, the set date, the
     * change of fields and the export have no such dialog: they have dialogs of their own.
     */
    BatchOp.values.toList.collect { case op: BatchOp.Confirmed => op }.toSet shouldBe words.keySet
    BatchOp.values.toSet.diff(words.keySet.toSet[BatchOp]) shouldBe
      Set(BatchOp.AddToAlbum, BatchOp.SetLocation, BatchOp.ShiftDate, BatchOp.SetDate, BatchOp.EditFields, BatchOp.Export)

    for (op <- words.keys) withClue(s"$op: ") {
      val expected = words(op)
      val several = dialog(op)
      plain(several) should startWith(expected.several)
      several should include(s"""<button type="submit" class="action-button ${expected.color}">""")
      searchesAgain(several) shouldBe false

      plain(dialog(op, count = 1)) should startWith(expected.one)

      val none = dialog(op, count = 0)
      plain(none) shouldBe expected.none
      none shouldNot include("<button")
      searchesAgain(none) shouldBe true
    }
  }

  test("The confirmation emphasizes the asset count and target folder, album, or Location name") {

    /**
     * Setup:
     *
     * Each op's confirmation dialog, over 12 assets with three Exclusions, over one and over none; a move to the root folder; and
     * a purge of 12 of the 14 assets picked. Then the dialogs of the ops that name a target, with one whose name holds quotation
     * marks, angle brackets and an ampersand.
     *
     * Assertions:
     *
     * The number of assets and the target's name in its quotation marks are strong; nothing else is, not even what a move or a
     * recycle ignores, here the Exclusions.
     *
     * Edge cases:
     *
     * The root folder has no name to emphasize, so only the number is strong there, and over no asset nothing is. A name that
     * holds markup is read as text.
     */
    def strongOf(op: BatchOp.Confirmed, count: Int, target: Option[BatchOp.Target]): List[String] =
      RequestContext.repository.withValue(Some(library)) {
        strongIn(htmx.html.batch_confirm_dialog(op, count, ofBrowse, Set("asset-1", "asset-2", "asset-3"), target).body)
      }

    def counted(n: Int): String = if (n == 1) "1 asset" else s"$n assets"

    for (op <- words.keys) withClue(s"$op: ") {
      val name = targets.get(op).map(target => s""""${target.name}"""")
      strongOf(op, 12, targets.get(op)) shouldBe counted(12) :: name.toList
      strongOf(op, 1, targets.get(op)) shouldBe counted(1) :: name.toList
      strongOf(op, 0, targets.get(op)) shouldBe Nil
    }
    strongOf(BatchOp.Move, 12, Some(BatchOp.Target(library.rootFolderId, "root"))) shouldBe List("12 assets")
    strongIn(dialog(BatchOp.Purge, picked = Some(14))) shouldBe List("12 assets")

    val awkward = """Ana's "best" <b>Zürich</b> & more"""
    for (op <- targets.keys) withClue(s"$op: ") {
      strongOf(op, 12, targets.get(op).map(_.copy(name = awkward))) shouldBe
        counted(12) :: s""""$awkward"""" :: Nil
    }
  }

  test("Only Move and Move to Trash confirmations mention Exclusions") {

    /**
     * Setup:
     *
     * Each op's confirmation dialog over 12 assets and over one, with three Exclusions and with none, and over none with one
     * Exclusion and with none.
     *
     * Assertions:
     *
     * A move's and a recycle's dialog say more with Exclusions than without, whatever the number of assets. Every other op's
     * dialog is the same with them as without.
     *
     * Edge cases:
     *
     * Over no asset there is nothing to do, so the Exclusions are not mentioned.
     */
    val three = Set("asset-1", "asset-2", "asset-3")
    for (op <- words.keys) withClue(s"$op: ") {
      for (count <- List(12, 1)) {
        val excluding = plain(dialog(op, count = count, exceptIds = three))
        if (op.leavesExternal) excluding shouldNot be(plain(dialog(op, count = count)))
        else excluding shouldBe plain(dialog(op, count = count))
      }
      plain(dialog(op, count = 0, exceptIds = Set("asset-1"))) shouldBe plain(dialog(op, count = 0))
    }
  }

  test("Move and Move to Trash confirmations explain how many External assets are skipped or why none can be affected") {

    /**
     * Setup:
     *
     * The dialogs of the two ops that skip External assets: over 12 assets with one and with three skipped, also with two
     * Exclusions; over one with three skipped; and over none with one and with three skipped.
     *
     * Assertions:
     *
     * Each asks its usual question, then says how many it ignores in External folders, in the singular for one.
     *
     * Edge cases:
     *
     * The Exclusions are named first, as they are what the user left out, joined with the External assets in one sentence. Over
     * External assets alone the dialog says only why they cannot be taken, in the op's own words, and has no action. The results
     * still show what is there, so the dialog does not have the page search for them again once it closes, which would clear what
     * is selected.
     */
    val leaving = words.keys.filter(_.leavesExternal)
    leaving.toSet shouldBe Set(BatchOp.Move, BatchOp.Recycle)

    for (op <- leaving) withClue(s"$op: ") {
      val expected = words(op)
      val ignores =
        Map(1 -> "Altitude will skip 1 asset in an External folder.", 3 -> "Altitude will skip 3 assets in External folders.")
      val takesNone =
        if (op == BatchOp.Move)
          Map(
            1 -> "This asset cannot be moved because it belongs to an External folder.",
            3 -> "These 3 assets cannot be moved because they belong to External folders."
          )
        else
          Map(
            1 -> "This asset cannot be moved to Trash because it belongs to an External folder.",
            3 -> "These 3 assets cannot be moved to Trash because they belong to External folders."
          )
      for (external <- List(1, 3)) {
        plain(dialog(op, external = external)) should startWith(s"${expected.several} ${ignores(external)}")

        val none = dialog(op, count = 0, external = external)
        plain(none) shouldBe takesNone(external)
        none shouldNot include("<button")
        searchesAgain(none) shouldBe false
      }
      plain(dialog(op, count = 1, external = 3)) should startWith(s"${expected.one} ${ignores(3)}")
      plain(dialog(op, exceptIds = Set("a", "b"), external = 3)) should
        startWith(s"${expected.several} Altitude will skip 2 excluded assets and 3 assets in External folders.")
    }
  }

  test("The confirmation submits the search, Exclusions, and move destination as hidden fields") {

    /**
     * Setup:
     *
     * Each op's confirmation dialog, over a search of the Trash narrowed by Search text that holds quotes, angle brackets and an
     * ampersand, with no Exclusion and with two.
     *
     * Assertions:
     *
     * Each dialog is a modal fragment whose form posts JSON to its op's submit route in the Library, with the search's filters,
     * as given, as its hidden fields, under their names and in their order, then the IDs of the Exclusions separated by commas
     * when there are any. The move's also carries its folder's ID as `targetId`.
     *
     * Edge cases:
     *
     * The removals carry no target, since the album or the Location is one of the search's filters. Over no asset there is no
     * field, as there is nothing to submit.
     */
    val filters = ofTrash :+ (Api.Field.Search.QUERY_TEXT -> """"harbor <dawn>" & 'dusk'""")

    for (op <- words.keys) withClue(s"$op: ") {
      val target = if (op == BatchOp.Move) List(Api.Field.TARGET_ID -> "folder-1") else Nil
      val page = dialog(op, assets = filters)
      page should include("""data-app-fragment="modal"""")
      page should include(s"""hx-post="${op.submitUrl("library-1")}"""")
      page should include("hx-json-enc")
      hiddenFieldsOf(page) shouldBe filters ++ target

      val excluding = hiddenFieldsOf(dialog(op, assets = filters, exceptIds = Set("asset-1", "asset-2")))
      excluding.filterNot(_._1 == Api.Field.EXCEPT_IDS) shouldBe filters ++ target
      excluding.toMap.apply(Api.Field.EXCEPT_IDS).split(",").toSet shouldBe Set("asset-1", "asset-2")

      hiddenFieldsOf(dialog(op, count = 0, assets = filters, exceptIds = Set("asset-1"))) shouldBe Nil
    }
    BatchOp.Move.submitUrl("library-1") shouldBe "/htmx/batch/r/library-1/move"
  }

  test("Purge and Restore confirmations use the same wording for picked assets and submit their IDs in place of a search") {

    /**
     * Setup:
     *
     * The dialog of a purge and of a restore with the IDs of picked assets in place of a search, given a count of 12 and of one,
     * with as many picked.
     *
     * Assertions:
     *
     * Each has the words, the action, the route and the success detail of its op on everything a search matches. Its one hidden
     * field is `assetIds`, with the IDs separated by commas, so its submit names those assets and nothing of a search.
     */
    val assets = Seq(Api.Field.ASSET_IDS -> "asset-1,asset-2")
    for (op <- ofPicked) withClue(s"$op: ") {
      val page = dialog(op, assets = assets, picked = Some(12))
      plain(page) shouldBe plain(dialog(op, assets = ofTrash))
      plain(dialog(op, count = 1, assets = assets, picked = Some(1))) shouldBe plain(dialog(op, count = 1, assets = ofTrash))
      hiddenFieldsOf(page) shouldBe assets
      page should include(s"""hx-post="${op.submitUrl("library-1")}"""")
      successDetailOf(page) shouldBe Some(ujson.Obj("op" -> op.apiValue))
    }
  }

  test("Purge and Restore confirmations count only picked assets still in the Trash") {

    /**
     * Setup:
     *
     * The dialog of a purge of picked assets that takes 12 of 14 picked, 12 of 13, one of 3 and one of 2; a restore's that takes
     * 12 of 14; then one of each that takes none, of 2 picked and of one.
     *
     * Assertions:
     *
     * It asks about the number it takes, and says nothing of the picked assets that left the Trash. Where it takes none it says
     * that the asset is not there, or that none of the assets are. It then has no field and no action, and has the page search
     * again once it closes, since the results still show them.
     *
     * Edge cases:
     *
     * One picked asset alone is not "none of the selected assets". Over a search, which nobody picked from, a purge of nothing
     * says that there is nothing to delete. A dialog that leaves some of the picked assets out does not have the page search
     * again.
     */
    val expected = words(BatchOp.Purge)
    def leftOut(count: Int, picked: Int): String = plain(dialog(BatchOp.Purge, count = count, picked = Some(picked)))

    for (picked <- List(14, 13)) withClue(s"$picked picked: ") {
      leftOut(12, picked) should startWith(expected.several)
      leftOut(12, picked) shouldNot include(picked.toString)
    }
    for (picked <- List(3, 2)) withClue(s"$picked picked: ") {
      leftOut(1, picked) should startWith(expected.one)
      leftOut(1, picked) shouldNot include(picked.toString)
    }

    val restore = plain(dialog(BatchOp.Restore, count = 12, picked = Some(14)))
    restore should startWith(words(BatchOp.Restore).several)
    restore shouldNot include("14")

    val ofNone = Map(2 -> "None of the selected assets are still in the Trash.", 1 -> "This asset is no longer in the Trash.")
    for (op <- ofPicked; (picked, sentence) <- ofNone) withClue(s"$op, $picked picked: ") {
      val none = dialog(op, count = 0, picked = Some(picked))
      plain(none) shouldBe sentence
      hiddenFieldsOf(none) shouldBe Nil
      none shouldNot include("<button")
      searchesAgain(none) shouldBe true
    }

    plain(dialog(BatchOp.Purge, count = 0, assets = ofTrash)) shouldBe expected.none
    searchesAgain(dialog(BatchOp.Purge, count = 12, picked = Some(14))) shouldBe false
  }

  test("The confirmation blocks duplicate submissions, emits the Batch op on success, and opens without focusing its action") {

    /**
     * Setup:
     *
     * Each op's confirmation dialog, over 12 assets.
     *
     * Assertions:
     *
     * Every op's dialog declares the same success event, with a detail that names the op by its API value, and drops a submit
     * made while another is in progress, with its action and Cancel disabled meanwhile. It names no field to focus, so opening it
     * leaves focus off its action.
     */
    for (op <- words.keys) withClue(s"$op: ") {
      val page = dialog(op)
      page should include("""data-app-success-event="BATCH_OP_DONE_EVENT"""")
      successDetailOf(page).map(_("op")) shouldBe Some(ujson.Str(op.apiValue))
      // htmx would otherwise queue a second submit behind the first and send it once that one was refused
      page should include("""hx-sync="drop"""")
      page should include("""hx-disable="findAll button"""")
      page shouldNot include("data-app-dialog-autofocus-selector")
    }
  }

  test("Success details include the target name and, for a move, the destination folder ID") {

    /**
     * Setup:
     *
     * Each op's confirmation dialog, over 12 assets, the move to the folder "Summer & Sun" and the removals from "Portfolio" and
     * "Lisbon". Then the dialogs of those three with a target whose name holds both kinds of quotation mark, angle brackets, a
     * backslash and letters outside Latin-1, and a move's to the root folder, stored as "root".
     *
     * Assertions:
     *
     * The detail is the op and its target's name as it is stored, so the page can name it once the dialog is gone, and, for a
     * move, its folder's ID, so the page knows where the assets went.
     *
     * Edge cases:
     *
     * An op with no target has no name there, and neither has the move to the root folder, whose stored name no page shows. The
     * move gives the root folder's ID like any other's.
     */
    def detailOf(op: BatchOp.Confirmed, target: Option[BatchOp.Target]): Option[ujson.Value] =
      RequestContext.repository.withValue(Some(library)) {
        successDetailOf(htmx.html.batch_confirm_dialog(op, 12, ofBrowse, exceptIds = Set.empty, target).body)
      }

    /** The success detail of `op` with a target called `name` */
    def saying(op: BatchOp.Confirmed, name: Option[String]): Option[ujson.Value] = {
      val folderId = Option.when(op == BatchOp.Move)("targetId" -> "folder-1")
      val detail = Map("op" -> op.apiValue) ++ name.map("name" -> _) ++ folderId
      Some(ujson.Obj.from(detail.view.mapValues(ujson.Str(_))))
    }

    for (op <- words.keys) withClue(s"$op: ") {
      detailOf(op, targets.get(op)) shouldBe saying(op, targets.get(op).map(_.name))
    }

    val awkward = """Ana's "best" <Zürich 東京> \ & more"""
    for (op <- targets.keys) withClue(s"$op: ") {
      detailOf(op, targets.get(op).map(_.copy(name = awkward))) shouldBe saying(op, Some(awkward))
    }

    detailOf(BatchOp.Move, Some(BatchOp.Target(library.rootFolderId, "root"))) shouldBe
      Some(ujson.Obj("op" -> "move", "targetId" -> library.rootFolderId))
  }

  test("A Batch op that requires a target has no confirmation dialog when the target is missing") {

    /**
     * Setup:
     *
     * The dialogs of the move and of the two removals, asked for with no target.
     *
     * Assertions:
     *
     * Each fails, naming the op, rather than render a sentence with no name in it.
     */
    for (op <- targets.keys) withClue(s"$op: ") {
      val refusal = intercept[IllegalArgumentException] {
        RequestContext.repository.withValue(Some(library)) {
          htmx.html.batch_confirm_dialog(op, count = 2, assets = ofBrowse, exceptIds = Set.empty)
        }
      }
      refusal.getMessage should include(op.toString)
    }
  }
}
