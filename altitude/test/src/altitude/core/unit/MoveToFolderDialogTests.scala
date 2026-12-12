package altitude.core.unit

import altitude.test.Markup.divIn
import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.plain
import altitude.test.Markup.searchesAgain
import altitude.test.Markup.strongIn
import altitude.test.Markup.successDetailOf
import altitude.test.Markup.valuesOf
import altitude.test.TestFocus
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.models.Folder
import altitude.core.models.Repository
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.CountedSearch
import altitude.core.util.BatchOp

/**
 * The dialog a move's folder is chosen in, as `htmx/move_to_folder_dialog` renders its two forms, of picked assets and over
 * everything a search matches: its tree, the chosen folder in words, its action, what the form over a search says of the assets,
 * and what each form submits and where
 */
@DoNotDiscover class MoveToFolderDialogTests extends funsuite.AnyFunSuite with TestFocus {

  private val library = Repository(id = Some("library-1"), name = "Library", rootFolderId = "root", fileStoreType = "")

  /** A folder as the tree lists it, over those in it */
  private def folder(id: String, name: String, isTriaged: Boolean = false)(inIt: Folder*): Folder =
    Folder(id = Some(id), parentId = "", name = name, children = inIt.toList, isTriaged = isTriaged)

  /** The folders Summer and Trips, 2024 in Trips and Lisbon in 2024, and the Triaged folders Drafts and, in it, Scans */
  private val tree: Folder =
    folder("root", "stored root")(
      folder("drafts", "Drafts", isTriaged = true)(folder("scans", "Scans", isTriaged = true)()),
      folder("summer", "Summer")(),
      folder("trips", "Trips")(folder("2024", "2024")(folder("lisbon", "Lisbon")()))
    )

  /** The words of the tree, from its first row to its last */
  private val treeInWords = "/ Drafts, Triaged folder Scans, Triaged folder Summer Trips 2024 Lisbon"

  private val ofBrowse = List(Api.Field.Search.VIEW -> Const.Search.View.DEFAULT)

  /** The form of picked assets; `submitted` is what was sent where it is answered again */
  private def ofPicked(root: Folder = tree, submitted: Map[String, String] = Map.empty, offersTriaged: Boolean = false): String =
    RequestContext.repository.withValue(Some(library)) {
      htmx.html.move_to_folder_dialog(root, formOf(submitted), offersTriaged).body
    }

  /** The form over the search `filters` name, which matches `count` assets without the Exclusions */
  private def overSearch(
      count: Int = 12,
      filters: List[(String, String)] = ofBrowse,
      exceptIds: Set[String] = Set.empty,
      submitted: Map[String, String] = Map.empty): String = {
    val search = BatchOpForm.wholeSearch(formOf(filters.toMap), BatchOp.Move).copy(exceptIds = exceptIds)
    RequestContext.repository.withValue(Some(library)) {
      htmx.html.move_to_folder_dialog(tree, formOf(submitted), over = Some(CountedSearch(search, count))).body
    }
  }

  private def formOf(fields: Map[String, String]): ujson.Obj = ujson.Obj.from(fields.view.mapValues(ujson.Str(_)))

  private def ids(count: Int): Set[String] = Set.fill(count)(UUID.randomUUID.toString)

  /** What is submitted with the folder chosen, as a form answered again has it */
  private def choosing(folderId: String): Map[String, String] = Map(Api.Field.TARGET_ID -> folderId)

  /** A folder's row: its ID, its title, the words of its name's label and whether it is chosen */
  private case class Row(id: String, title: String, words: String, isChosen: Boolean)

  /** The row of each folder that can be chosen: one whose name is the label of a radio of the `targetId` group */
  private def rowsOf(html: String): List[Row] =
    """<label title="([^"]*)"><input type="radio" name="targetId" value="([^"]*)"([^>]*)>(.*?)</label>""".r
      .findAllMatchIn(html)
      .map(row => Row(row.group(2), plain(row.group(1)), plain(row.group(4)), isChosen = row.group(3).trim == "checked"))
      .toList

  /** The chosen folder as the dialog states it */
  private def destinationOf(html: String): String =
    """<output id="moveToFolder-destination">(.*?)</output>""".r.findFirstMatchIn(html).map(found => plain(found.group(1))).get

  /** Whether the dialog's action can be pressed */
  private def canMove(html: String): Boolean =
    !"""<button type="submit"[^>]*>""".r.findFirstIn(html).get.contains(" disabled")

  test("The Move to folder dialog lists the whole tree from the root folder, which is open, and each of its branches closed") {

    /**
     * Setup:
     *
     * Both forms of the dialog over a tree of the folders Summer and Trips, 2024 in Trips and Lisbon in 2024, and the Triaged
     * folder Drafts with Scans in it. The root folder is stored as "stored root".
     *
     * Assertions:
     *
     * Every folder has one row, the root folder's first and those in a folder below it, a level deeper, inside its own node. Its
     * name, also its title, is the label of a radio that submits its ID as `targetId`. The subfolders of Drafts, of Trips and of
     * 2024 are hidden, and a button named after the folder, which tells that they are, points at them.
     *
     * Edge cases:
     *
     * The root folder is "/" in the tree and "The root folder" in its title, never the name it is stored under. Its subfolders
     * are on show and it has no button, nor has a folder with none in it.
     */
    val inIt = Map(
      "root" -> List("drafts", "scans", "summer", "trips", "2024", "lisbon"),
      "drafts" -> List("scans"),
      "trips" -> List("2024", "lisbon"),
      "2024" -> List("lisbon")
    )
    val branches = List("drafts" -> "Drafts", "trips" -> "Trips", "2024" -> "2024")

    for (page <- List(ofPicked(), overSearch())) {
      rowsOf(page).map(row => (row.id, row.title)) shouldBe List(
        "root" -> "The root folder",
        "drafts" -> "Drafts",
        "scans" -> "Scans",
        "summer" -> "Summer",
        "trips" -> "Trips",
        "2024" -> "2024",
        "lisbon" -> "Lisbon")
      rowsOf(page).map(_.words).mkString(" ") shouldBe treeInWords
      page shouldNot include("stored root")
      valuesOf(page, "style") shouldBe List(1, 2, 1, 1, 2, 3).map(depth => s"--depth: $depth")

      for ((id, below) <- inIt) withClue(s"$id: ") {
        val subfolders = divIn(page, s"""<div id="moveToFolder-children-$id"""")
        rowsOf(subfolders).map(_.id) shouldBe below
        subfolders.takeWhile(_ != '>').endsWith(" hidden") shouldBe id != "root"
      }
      valuesOf(page, "aria-controls") shouldBe branches.map((id, _) => s"moveToFolder-children-$id")
      valuesOf(page, "aria-label").filter(_.startsWith("Subfolders")) shouldBe branches.map((_, name) => s"Subfolders of $name")
      valuesOf(page, "aria-expanded") shouldBe List("false", "false", "false")
    }
  }

  test("The Move to folder dialog marks a Triaged folder as one, in what shows and in words, and no other") {

    /**
     * Setup:
     *
     * Both forms of the dialog over a tree with the Triaged folders Drafts and Scans among sorted ones.
     *
     * Assertions:
     *
     * The nodes of Drafts and of Scans alone have the attribute the explorer marks a Triaged folder by, and their names alone are
     * followed by hidden text that says so.
     */
    for (page <- List(ofPicked(), overSearch())) {
      val nodes = """<div class="folder[^"]*" data-folder-id="([^"]*)"([^>]*)>""".r.findAllMatchIn(page).toList
      nodes.map(_.group(1)) shouldBe rowsOf(page).map(_.id)
      nodes.filter(_.group(2).contains("""data-is-triaged="true"""")).map(_.group(1)) shouldBe List("drafts", "scans")
      rowsOf(page).filter(_.words.endsWith(", Triaged folder")).map(_.id) shouldBe List("drafts", "scans")
      """<span class="visually-hidden">, Triaged folder</span>""".r.findAllIn(page) should have size 2
    }
  }

  test("The Move to folder dialog shows a name that holds markup as text wherever the name appears") {

    /**
     * Setup:
     *
     * The dialog over a tree of two folders, one in the other, whose names hold both kinds of quotation mark, angle brackets, an
     * ampersand and letters outside Latin-1, with the one below chosen.
     *
     * Assertions:
     *
     * Each name reads as it is stored in its row and its title, the upper one's in the name of its button, and both in the path
     * of the chosen folder. No name adds an element to the page.
     */
    val (above, below) = ("""Ana's "best" <b>Zürich</b> & more""", """<s>東京</s> "'&amp;'"""")
    val page = ofPicked(folder("root", "root")(folder("ana", above)(folder("tokyo", below)())), choosing("tokyo"))

    rowsOf(page).tail shouldBe List(Row("ana", above, above, isChosen = false), Row("tokyo", below, below, isChosen = true))
    valuesOf(page, "aria-label") should contain(s"Subfolders of $above")
    destinationOf(page) shouldBe s"$above / $below"
    strongIn(page) shouldBe List(below)
    List("<b>", "<s>").foreach(page shouldNot include(_))
  }

  test("No ID in the Move to folder dialog repeats, or is one the explorer gives the same folder") {

    /**
     * Setup:
     *
     * Both forms of the dialog, over a tree the explorer can list on the same page.
     *
     * Assertions:
     *
     * Every ID is there once, and none is an ID the explorer's tree builds from that of a folder: its row's, its icon's, its
     * count's, its button's or its subfolders'.
     *
     * Edge cases:
     *
     * What names another element by its ID, each branch's button and the Destination's label, names one of the dialog's own.
     */
    val explorers = List("folder-", "folder-icon-", "folder-count-", "expand-folder-children-", "children-")

    for (page <- List(ofPicked(), overSearch())) {
      val ids = valuesOf(page, "id")
      ids.distinct shouldBe ids
      ids.intersect(for (row <- rowsOf(page); prefix <- explorers) yield s"$prefix${row.id}") shouldBe Nil
      for (named <- valuesOf(page, "aria-controls") ++ valuesOf(page, "for")) ids should contain(named)
    }
  }

  test("The Move to folder dialog states the chosen folder by its path, and can move only once one of its tree is chosen") {

    /**
     * Setup:
     *
     * Both forms of the dialog, with no folder chosen, and answered again with Lisbon, Summer and the root folder chosen, and
     * with a folder that the tree does not list and an empty ID.
     *
     * Assertions:
     *
     * With none chosen no radio is checked, the Destination says to choose a folder and the action is disabled. A chosen folder
     * is the one checked radio, the Destination says its name after those of the folders above it, itself alone set off, and the
     * action is enabled.
     *
     * Edge cases:
     *
     * A folder in the root folder is said by its name alone, and the root folder as "The root folder". An ID the tree does not
     * list, as that of a folder deleted since, counts as none chosen.
     */
    val forms = List[Map[String, String] => String](
      submitted => ofPicked(submitted = submitted),
      submitted => overSearch(submitted = submitted))

    for (form <- forms) {
      for (none <- List(Map.empty, choosing("gone"), choosing(""))) withClue(s"$none: ") {
        val page = form(none)
        rowsOf(page).filter(_.isChosen) shouldBe Nil
        destinationOf(page) shouldBe "Choose a folder"
        canMove(page) shouldBe false
      }

      for (
        (id, path) <- List(
          "lisbon" -> List("Trips", "2024", "Lisbon"),
          "summer" -> List("Summer"),
          "root" -> List("The root folder"))
      ) withClue(s"$id: ") {
        val page = form(choosing(id))
        rowsOf(page).filter(_.isChosen).map(_.id) shouldBe List(id)
        destinationOf(page) shouldBe path.mkString(" / ")
        strongIn(page).last shouldBe path.last
        canMove(page) shouldBe true
      }
    }
  }

  test("The Move to folder dialog says over a search how many assets move, for one and for several, and nothing of picked ones") {

    /**
     * Setup:
     *
     * The form of picked assets, and the one over a search of Browse matching one asset and 12.
     *
     * Assertions:
     *
     * Over a search the dialog says above the tree how many assets of the results move to the folder chosen, the number alone set
     * off, and its action says how many it moves, in the singular for one. Both forms have the title of a move, Cancel and, after
     * it, an action in the color of a move.
     *
     * Edge cases:
     *
     * The form of picked assets states no number, since the page fills in which they are: it opens with the tree and its action
     * is "Move".
     */
    def says(page: String): String = {
      page should include("""data-app-modal-title="Move to folder"""")
      page should include("""<button type="submit" class="action-button primary"""")
      plain(page)
    }
    val choice = s"$treeInWords Destination Choose a folder Cancel"

    says(ofPicked()) shouldBe s"$choice Move"
    says(overSearch(count = 1)) shouldBe s"1 asset of these results moves to the folder you choose. $choice Move 1"
    says(overSearch()) shouldBe s"All 12 assets of these results move to the folder you choose. $choice Move all 12"
    strongIn(overSearch(count = 1)) shouldBe List("1 asset")
    strongIn(overSearch()) shouldBe List("12 assets")
  }

  test("The Move to folder dialog says the Exclusions stay as they are, beside a count that is without them") {

    /**
     * Setup:
     *
     * The form over a search matching 12 assets without one Exclusion and without three, and matching one without three.
     *
     * Assertions:
     *
     * After its sentence the dialog says how many were excluded and that they stay as they are, in the singular for one, whatever
     * the number of assets. The count it states is the one it is given.
     */
    val all = "All 12 assets of these results move to the folder you choose."

    plain(overSearch(exceptIds = ids(1))) should startWith(s"$all The 1 you excluded stays as it is. $treeInWords")
    plain(overSearch(exceptIds = ids(3))) should startWith(s"$all The 3 you excluded stay as they are. $treeInWords")
    plain(overSearch(count = 1, exceptIds = ids(3))) should startWith(
      s"1 asset of these results moves to the folder you choose. The 3 you excluded stay as they are. $treeInWords")
  }

  test("The Move to folder dialog over a search with nothing to move says so, and offers no folder and no action") {

    /**
     * Setup:
     *
     * The form over a search that matches nothing, and over one whose every match is excluded, with a folder chosen.
     *
     * Assertions:
     *
     * The dialog is one sentence under its title, with no field, no tree and no button, and it has the page search again once it
     * closes, since the results on show hold assets that are gone.
     *
     * Edge cases:
     *
     * A dialog that has something to move, one asset or those picked, does not have the page search again.
     */
    for (page <- List(overSearch(count = 0), overSearch(count = 0, exceptIds = ids(2), submitted = choosing("trips")))) {
      plain(page) shouldBe "There is nothing to move."
      page should include("""data-app-modal-title="Move to folder"""")
      List("<input", "<button", "<output", "radiogroup").foreach(control => page shouldNot include(control))
      searchesAgain(page) shouldBe true
    }
    List(overSearch(count = 1), ofPicked()).foreach(page => searchesAgain(page) shouldBe false)
  }

  test("Each form of the Move to folder dialog carries what it moves as hidden fields, to the one route of a move") {

    /**
     * Setup:
     *
     * The form of picked assets, opened where triaged assets are in scope and where they are not, and answered again with the IDs
     * it was sent; and the form over a search of Browse with the triaged items shown, narrowed by Search text that holds quotes,
     * angle brackets and an ampersand, with no Exclusion and with two.
     *
     * Assertions:
     *
     * Both post JSON to the move's route in the Library. The form of picked assets carries `assetIds`, which the page fills, or
     * the IDs it was sent, and `triaged` where it lists the Triaged folders. The other carries the search's filters as given,
     * under their names and in their order, then the IDs of the Exclusions separated by commas when there are any.
     *
     * Edge cases:
     *
     * Neither carries a field of the other: `triaged` is there once over a search, as its filter. None is a folder, which the
     * chosen radio alone submits.
     */
    val filters =
      ofBrowse ++ List(Api.Field.Search.QUERY_TEXT -> """"harbor <dawn>" & 'dusk'""", Api.Field.Search.TRIAGED -> "true")

    for (page <- List(ofPicked(), overSearch())) {
      page should include("""data-app-fragment="modal"""")
      page should include("""hx-post="/htmx/batch/r/library-1/move"""")
      page should include("hx-json-enc")
    }
    hiddenFieldsOf(ofPicked()) shouldBe List("assetIds" -> "")
    hiddenFieldsOf(ofPicked(offersTriaged = true)) shouldBe List("assetIds" -> "", "triaged" -> "true")
    hiddenFieldsOf(ofPicked(submitted = choosing("trips") + ("assetIds" -> "asset-1,asset-2"))) shouldBe
      List("assetIds" -> "asset-1,asset-2")

    hiddenFieldsOf(overSearch(filters = filters, submitted = choosing("trips"))) shouldBe filters
    val excluded = ids(2)
    val excluding = hiddenFieldsOf(overSearch(filters = filters, exceptIds = excluded))
    excluding.init shouldBe filters
    excluding.last._1 shouldBe "exceptIds"
    excluding.last._2.split(",").toSet shouldBe excluded
  }

  test("The Move to folder dialog's submit runs once and announces the move's own event, and opening it focuses no field") {

    /**
     * Setup:
     *
     * Both forms of the dialog.
     *
     * Assertions:
     *
     * Each names the kind its script is bound by and the one success event both share, and drops a submit made while one is out,
     * its action and Cancel disabled meanwhile. Neither names a field to focus, so opening the dialog chooses no folder.
     *
     * Edge cases:
     *
     * The dialog declares no success detail: its script writes it, off the folder chosen.
     */
    for (page <- List(ofPicked(), overSearch())) {
      page should include("""data-app-dialog-kind="move-to-folder"""")
      page should include("""data-app-success-event="ASSETS_MOVED_TO_FOLDER_EVENT"""")
      successDetailOf(page) shouldBe None
      // htmx would otherwise queue a second submit behind the first and send it once that one was refused
      page should include("""hx-sync="drop"""")
      page should include("""hx-disable="findAll button"""")
      page shouldNot include("data-app-dialog-autofocus-selector")
    }
  }
}
