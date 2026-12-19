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
 * `htmx/batch_confirm_dialog` renders it for each op it words: its title, what it says by the count, the target and the
 * Exclusions, its action, and what its form submits and where
 */
@DoNotDiscover class BatchConfirmDialogTests extends funsuite.AnyFunSuite with TestFocus {

  private val library = new Repository(
    id = Some("library-1"),
    name = "Library",
    rootFolderId = "root",
    fileStoreConfig = Map(),
    fileStoreType = Const.StorageEngineName.FS)

  /**
   * An op's dialog: its title, its action's color and label, what it asks over one asset and over several, and what it says over
   * none
   */
  private case class Words(title: String, color: String, one: String, several: String, does: String, none: String)

  /** Every op the dialog words, with its words over a search of Browse, where several are 12 */
  private val words: Map[BatchOp.Confirmed, Words] = Map(
    BatchOp.Move -> Words(
      "Move to folder",
      "primary",
      one = """Move 1 asset to "Summer & Sun"?""",
      several = """Move 12 assets to "Summer & Sun"?""",
      does = "Move",
      none = "There is nothing to move."
    ),
    BatchOp.Recycle -> Words(
      "Move to Trash",
      "warning",
      one = "Move 1 asset to the Trash?",
      several = "Move 12 assets to the Trash?",
      does = "Move to Trash",
      none = "There is nothing to move to Trash."
    ),
    BatchOp.Restore -> Words(
      "Restore assets",
      "primary",
      one = "Restore 1 asset?",
      several = "Restore 12 assets?",
      does = "Restore",
      none = "There is nothing to restore."
    ),
    BatchOp.Purge -> Words(
      "Purge assets",
      "error",
      one = "Delete 1 asset permanently?",
      several = "Delete 12 assets permanently?",
      does = "Delete",
      none = "There is nothing to delete."
    ),
    BatchOp.RemoveFromAlbum -> Words(
      "Remove from album",
      "warning",
      one = """Remove 1 asset reference from album "Portfolio"?""",
      several = """Remove 12 asset references from album "Portfolio"?""",
      does = "Remove",
      none = "There is nothing to remove."
    ),
    BatchOp.RemoveFromLocation -> Words(
      "Remove from location",
      "warning",
      one = """Remove 1 asset reference from Location "Lisbon"?""",
      several = """Remove 12 asset references from Location "Lisbon"?""",
      does = "Remove",
      none = "There is nothing to remove."
    ),
    BatchOp.Sort -> Words(
      "Move out of Triage",
      "primary",
      one = "Move 1 asset out of Triage into the main Library?",
      several = "Move 12 assets out of Triage into the main Library?",
      does = "Move out of Triage",
      none = "There is nothing to move out of Triage."
    )
  )

  /** The targets of the ops that name one */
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

  test("The confirmation dialog words every Batch op but the two adds, for one asset, for several and for none") {

    /**
     * Setup:
     *
     * The dialog of each Batch op it words, over a search of Browse matching one asset, 12 and none. The move is to the folder
     * "Summer & Sun", the removals from the album "Portfolio" and the Location "Lisbon".
     *
     * Assertions:
     *
     * Each op's dialog has its own title and asks whether to do its op to how many assets, naming its folder, album or Location,
     * in the singular for one. Its action names the op alone, whatever the count, in the op's color, after Cancel.
     *
     * Edge cases:
     *
     * Over no asset the dialog is one sentence that there is nothing to do, with no action, and it has the page search again once
     * it closes, since the results on show hold assets that are gone. The adds are the only ops it does not word: their own
     * dialogs confirm them.
     */
    BatchOp.values.toList.collect { case op: BatchOp.Confirmed => op }.toSet shouldBe words.keySet
    BatchOp.values.toSet.diff(words.keySet.toSet[BatchOp]) shouldBe Set(BatchOp.AddToAlbum, BatchOp.AddToLocation)

    for (op <- words.keys) withClue(s"$op: ") {
      val expected = words(op)
      val several = dialog(op)
      plain(several) shouldBe s"${expected.several} Cancel ${expected.does}"
      several should include(s"""data-app-modal-title="${expected.title}"""")
      several should include(s"""<button type="submit" class="action-button ${expected.color}">""")
      searchesAgain(several) shouldBe false

      plain(dialog(op, count = 1)) shouldBe s"${expected.one} Cancel ${expected.does}"

      val none = dialog(op, count = 0)
      plain(none) shouldBe expected.none
      none should include(s"""data-app-modal-title="${expected.title}"""")
      none shouldNot include("<button")
      searchesAgain(none) shouldBe true
    }
  }

  test("The confirmation sets off how many assets it takes and what its folder, album or Location is called") {

    /**
     * Setup:
     *
     * The dialog of each op it words, over 12 assets with three Exclusions, over one and over none; a move to the root folder;
     * and a purge of 12 of the 14 assets picked. Then the dialogs of the ops that name a target, with one whose name holds
     * quotation marks, angle brackets and an ampersand.
     *
     * Assertions:
     *
     * The number of assets, or of asset references for a removal, and the target's name in its quotation marks are strong. A move
     * and a recycle also set off the word that leads what they ignore, here the Exclusions; nothing else is strong.
     *
     * Edge cases:
     *
     * The root folder is named by no name, so only the number is strong there, and over no asset nothing is. A name that holds
     * markup is read as text.
     */
    def strongOf(op: BatchOp.Confirmed, count: Int, target: Option[BatchOp.Target]): List[String] =
      RequestContext.repository.withValue(Some(library)) {
        strongIn(htmx.html.batch_confirm_dialog(op, count, ofBrowse, Set("asset-1", "asset-2", "asset-3"), target).body)
      }

    def counted(op: BatchOp.Confirmed, n: Int): String =
      val isRemoval = op == BatchOp.RemoveFromAlbum || op == BatchOp.RemoveFromLocation
      if (isRemoval) (if (n == 1) "1 asset reference" else s"$n asset references") else if (n == 1) "1 asset" else s"$n assets"
    def ignored(op: BatchOp.Confirmed): List[String] = if (op.leavesExternal) List("Ignored") else Nil

    for (op <- words.keys) withClue(s"$op: ") {
      val name = targets.get(op).map(target => s""""${target.name}"""")
      strongOf(op, 12, targets.get(op)) shouldBe counted(op, 12) :: name.toList ++ ignored(op)
      strongOf(op, 1, targets.get(op)) shouldBe counted(op, 1) :: name.toList ++ ignored(op)
      strongOf(op, 0, targets.get(op)) shouldBe Nil
    }
    strongOf(BatchOp.Move, 12, Some(BatchOp.Target(library.rootFolderId, "root"))) shouldBe List("12 assets", "Ignored")
    strongIn(dialog(BatchOp.Purge, picked = Some(14))) shouldBe List("12 assets")

    val awkward = """Ana's "best" <b>Zürich</b> & more"""
    for (op <- targets.keys) withClue(s"$op: ") {
      strongOf(op, 12, targets.get(op).map(_.copy(name = awkward))) shouldBe
        counted(op, 12) :: s""""$awkward"""" :: ignored(op)
    }
  }

  test(
    "A move's or a recycle's confirmation names the Exclusions it ignores, and no other op's does, beside a count without them") {

    /**
     * Setup:
     *
     * The dialog of each op it words over 12 assets with one Exclusion and with three, over one asset with three, and over none
     * with one.
     *
     * Assertions:
     *
     * A move's and a recycle's dialog say after their question how many were excluded, as what they ignore, whatever the number
     * of assets. Every other op only asks its question. The count each states is the one it is given.
     *
     * Edge cases:
     *
     * Over no asset nothing is done to any, so the Exclusions are not mentioned.
     */
    val (one, three) = (Set("asset-1"), Set("asset-1", "asset-2", "asset-3"))
    for (op <- words.keys) withClue(s"$op: ") {
      val expected = words(op)
      val (oneStays, threeStay) =
        if (op.leavesExternal) (" Ignored: 1 excluded.", " Ignored: 3 excluded.")
        else ("", "")
      plain(dialog(op, exceptIds = one)) shouldBe s"${expected.several}$oneStays Cancel ${expected.does}"
      plain(dialog(op, exceptIds = three)) shouldBe s"${expected.several}$threeStay Cancel ${expected.does}"
      plain(dialog(op, count = 1, exceptIds = three)) shouldBe s"${expected.one}$threeStay Cancel ${expected.does}"
      plain(dialog(op, count = 0, exceptIds = one)) shouldBe expected.none
    }
  }

  test("The confirmation of a move or a recycle that leaves External assets says how many it ignores, or why it takes none") {

    /**
     * Setup:
     *
     * The dialogs of the two ops that leave External assets, over 12 assets with one External asset left and with three, also
     * with two Exclusions, over one with three, and over none with one and with three.
     *
     * Assertions:
     *
     * Each asks what it asks with none left, and then names how many it ignores in External folders, in the singular for one.
     *
     * Edge cases:
     *
     * The Exclusions are named first, as they are what the user left out, joined with the External assets in one sentence. Over
     * External assets alone there is nothing to do, said in the op's own words, and no action. The results still show what is
     * there, so the dialog does not have the page search for them again once it closes, which would clear what is selected.
     */
    val leaving = words.keys.filter(_.leavesExternal)
    leaving.toSet shouldBe Set(BatchOp.Move, BatchOp.Recycle)

    for (op <- leaving) withClue(s"$op: ") {
      val expected = words(op)
      val ignores = Map(1 -> "Ignored: 1 in an External folder.", 3 -> "Ignored: 3 in External folders.")
      val takesNone =
        if (op == BatchOp.Move)
          Map(
            1 -> "One asset is in an External folder and cannot be moved.",
            3 -> "3 assets are in External folders and cannot be moved.")
        else
          Map(
            1 -> "One asset is in an External folder and cannot be moved to Trash.",
            3 -> "3 assets are in External folders and cannot be moved to Trash.")
      for (external <- List(1, 3)) {
        plain(dialog(op, external = external)) shouldBe s"${expected.several} ${ignores(external)} Cancel ${expected.does}"

        val none = dialog(op, count = 0, external = external)
        plain(none) shouldBe s"${expected.none} ${takesNone(external)}"
        none shouldNot include("<button")
        searchesAgain(none) shouldBe false
      }
      plain(dialog(op, count = 1, external = 3)) shouldBe s"${expected.one} ${ignores(3)} Cancel ${expected.does}"
      plain(dialog(op, exceptIds = Set("a", "b"), external = 3)) shouldBe
        s"${expected.several} Ignored: 2 excluded and 3 in External folders. Cancel ${expected.does}"
    }
  }

  test("The confirmation's form carries its search, its Exclusions and a move's folder as hidden fields, to its op's route") {

    /**
     * Setup:
     *
     * The dialog of each op it words, over a search of the Trash narrowed by Search text that holds quotes, angle brackets and an
     * ampersand, with no Exclusion and with two.
     *
     * Assertions:
     *
     * Each dialog is a modal fragment whose form posts JSON to its op's submit route in the Library, with the search's filters as
     * given for its hidden fields, under their names and in their order, then the IDs of the Exclusions separated by commas when
     * there are any. The move's carries its folder's ID as `targetId` besides.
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

  test("The confirmation of a purge or a restore of picked assets is that of a search's, carrying their IDs in place of one") {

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
      plain(dialog(op, count = 1, assets = assets, picked = Some(1))) shouldBe s"${words(op).one} Cancel ${words(op).does}"
      hiddenFieldsOf(page) shouldBe assets
      page should include(s"""hx-post="${op.submitUrl("library-1")}"""")
      successDetailOf(page) shouldBe Some(ujson.Obj("op" -> op.apiValue))
    }
  }

  test("The confirmation of a purge or a restore of picked assets asks about those still in the Trash, or says none of them is") {

    /**
     * Setup:
     *
     * The dialog of a purge of picked assets that takes 12 of 14 picked, 12 of 13, one of 3 and one of 2; a restore's that takes
     * 12 of 14; then one of each that takes none, of 2 picked and of one.
     *
     * Assertions:
     *
     * It asks its question of the number it takes, and says nothing of the picked assets that left the Trash. Where it takes none
     * it says that the asset, or none of the assets, is there, has no field and no action, and has the page search again once it
     * closes, since the results still show them.
     *
     * Edge cases:
     *
     * One picked asset alone is not "none of the assets". Over a search, which nobody picked from, a purge of nothing says that
     * there is nothing to delete. A dialog that leaves some of the picked assets out does not have the page search again.
     */
    val expected = words(BatchOp.Purge)
    def leftOut(count: Int, picked: Int): String = plain(dialog(BatchOp.Purge, count = count, picked = Some(picked)))

    for (picked <- List(14, 13)) leftOut(12, picked) shouldBe s"${expected.several} Cancel ${expected.does}"
    for (picked <- List(3, 2)) leftOut(1, picked) shouldBe s"${expected.one} Cancel ${expected.does}"

    plain(dialog(BatchOp.Restore, count = 12, picked = Some(14))) shouldBe "Restore 12 assets? Cancel Restore"

    val ofNone = Map(2 -> "None of the assets is in the Trash anymore.", 1 -> "The asset is not in the Trash anymore.")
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

  test("The confirmation's submit runs once and announces one event that names its op, and opening it cannot press its action") {

    /**
     * Setup:
     *
     * The dialog of each op it words, over 12 assets.
     *
     * Assertions:
     *
     * Every op's dialog declares the same success event, with a detail that names the op by its API value, and drops a submit
     * made while one is out, its action and Cancel disabled meanwhile. It names no field to focus, so opening it leaves focus off
     * its action.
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

  test("The confirmation's success detail says what its folder, album or Location is called, and a move's which folder it is") {

    /**
     * Setup:
     *
     * The dialog of each op it words, over 12 assets, the move to the folder "Summer & Sun" and the removals from "Portfolio" and
     * "Lisbon". Then the dialogs of those three with a target whose name holds both kinds of quotation mark, angle brackets, a
     * backslash and letters outside Latin-1, and a move's to the root folder, stored as "root".
     *
     * Assertions:
     *
     * The detail is the op and its target's name as it is stored, so the page can name it once the dialog is gone, and of a move
     * its folder's ID, so the page knows where the assets went.
     *
     * Edge cases:
     *
     * An op with no target has no name there, and neither has the move to the root folder, whose stored name no page shows. The
     * move says the root folder's ID as any other's.
     */
    def detailOf(op: BatchOp.Confirmed, target: Option[BatchOp.Target]): Option[ujson.Value] =
      RequestContext.repository.withValue(Some(library)) {
        successDetailOf(htmx.html.batch_confirm_dialog(op, 12, ofBrowse, exceptIds = Set.empty, target).body)
      }

    /** What it says of `op` with a target called `name` */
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

  test("An op that names a target has no dialog without one") {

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
