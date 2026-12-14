package altitude.core.unit

import altitude.test.Markup.checkedIn
import altitude.test.Markup.divIn
import altitude.test.Markup.errorsIn
import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.plain
import altitude.test.Markup.radiosIn
import altitude.test.Markup.searchesAgain
import altitude.test.Markup.shown
import altitude.test.Markup.strongIn
import altitude.test.Markup.successDetailOf
import altitude.test.Markup.textFieldIn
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
 * everything a search matches: its filter box, its tree, the Destination, its action, what the form over a search says of the
 * assets, what each form submits and where, and what a form answered again shows of the new folder it was sent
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

  /**
   * The form of picked assets. Where it is answered again `submitted` is what was sent, and `errors` what its fields are refused
   * for.
   */
  private def ofPicked(
      root: Folder = tree,
      submitted: Map[String, String] = Map.empty,
      errors: Map[String, String] = Map.empty,
      offersTriaged: Boolean = false,
      fromTriage: Boolean = false): String =
    RequestContext.repository.withValue(Some(library)) {
      htmx.html.move_to_folder_dialog(root, errors, formOf(submitted), offersTriaged, fromTriage).body
    }

  /** The form over the search `filters` name, of which a move takes `count` assets and leaves `external` ones */
  private def overSearch(
      count: Int = 12,
      external: Int = 0,
      filters: List[(String, String)] = ofBrowse,
      exceptIds: Set[String] = Set.empty,
      submitted: Map[String, String] = Map.empty,
      errors: Map[String, String] = Map.empty): String = {
    val search = BatchOpForm.wholeSearch(formOf(filters.toMap), BatchOp.Move).copy(exceptIds = exceptIds)
    RequestContext.repository.withValue(Some(library)) {
      htmx.html.move_to_folder_dialog(tree, errors, formOf(submitted), over = Some(CountedSearch(search, count, external))).body
    }
  }

  /** Both forms answered again: a new folder `name` in the folder `parentId` was sent, and is refused for `errors` */
  private def answeredAgain(name: String, parentId: String, errors: (String, String)*): List[String] = {
    val submitted = Map(Api.Field.TARGET_ID -> parentId, Api.Field.Folder.NAME -> name)
    List(ofPicked(submitted = submitted, errors = errors.toMap), overSearch(submitted = submitted, errors = errors.toMap))
  }

  private def formOf(fields: Map[String, String]): ujson.Obj = ujson.Obj.from(fields.view.mapValues(ujson.Str(_)))

  private def ids(count: Int): Set[String] = Set.fill(count)(UUID.randomUUID.toString)

  /** The node of a folder's: its row and, below it, those in it */
  private def nodeOf(html: String, folderId: String): String =
    divIn(html, s"""<div class="folder${if (folderId == "root") " root" else ""}" data-folder-id="$folderId"""")

  /** The row of a new folder in the tree, if it has one, its error below it; not the one the dialog holds for its script */
  private def newRowIn(html: String): Option[String] =
    Option.when(shown(html).contains(newRow))(divIn(shown(html), newRow))

  private val newRow = """<div class="folder pending""""

  /** The branches whose subfolders are on show, by the folder's ID, after the root folder, which is always open */
  private def openIn(html: String): List[String] =
    """<div id="moveToFolder-children-([^"]*)" class="children"([^>]*)>""".r
      .findAllMatchIn(html)
      .collect { case branch if !branch.group(2).contains("hidden") => branch.group(1) }
      .toList
      .tail

  /** A folder's row: its ID, its title and the words of its name's label */
  private case class Row(id: String, title: String, words: String)

  /** The row of each folder that can be chosen: one whose name is the label of a radio of the `targetId` group */
  private def rowsOf(html: String): List[Row] =
    """<label title="([^"]*)"><input type="radio" name="targetId" value="([^"]*)">(.*?)</label>""".r
      .findAllMatchIn(html)
      .map(row => Row(row.group(2), plain(row.group(1)), plain(row.group(3))))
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
     * Every folder has one row, the root folder's first and those in a folder below it, inside its own node, which is what
     * indents them. Its name, also its title, is the label of a radio that submits its ID as `targetId`. The subfolders of
     * Drafts, of Trips and of 2024 are hidden, and a button named after the folder, which tells that they are, points at them.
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

  test("The Move to folder dialog has one filter box, above its tree, which is empty and no part of what it submits") {

    /**
     * Setup:
     *
     * Both forms of the dialog, as they open and answered again with a new folder refused, and the form over a search that
     * matches nothing.
     *
     * Assertions:
     *
     * Each has one search field, before the tree and after what the form over a search says of the assets. It is labelled, since
     * its placeholder goes as the user types, and the browser offers nothing typed into it before. The box drawn around it and
     * its icon is a label, so a click anywhere in that goes to the field. The New folder button is beside the box and not in it.
     *
     * Edge cases:
     *
     * It has no name, so the form leaves it out, and no value, also where what was sent is answered again. Over nothing to move
     * there is none.
     */
    def boxesIn(page: String): List[String] = """<input type="search"[^>]*>""".r.findAllIn(page).toList

    for (page <- List(ofPicked(), overSearch()) ++ answeredAgain("New", "trips", Api.Field.Folder.NAME -> "Taken")) {
      val List(box) = boxesIn(page): @unchecked
      for (
        (attribute, values) <- List(
          "aria-label" -> List("Filter folders"),
          "placeholder" -> List("Filter folders"),
          "autocomplete" -> List("off"),
          "name" -> Nil,
          "value" -> Nil)
      ) withClue(s"$attribute: ")(valuesOf(box, attribute) shouldBe values)
      (page should include).regex(
        s"""<div class="filter-row">\\s*<label class="box">\\s*<i class="fas fa-search" aria-hidden="true"></i>\\s*\\Q$box\\E\\s*""" +
          """</label>\s*<button type="button" class="action-button small new-folder">""")
      page.indexOf(box) should be < page.indexOf("""<div class="tree"""")
    }
    val whole = overSearch()
    whole.indexOf("<strong>12 assets</strong>") should be < whole.indexOf(boxesIn(whole).head)
    boxesIn(overSearch(count = 0)) shouldBe Nil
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
     * ampersand and letters outside Latin-1, answered again with a new folder of such a name in the lower one.
     *
     * Assertions:
     *
     * Each name reads as it is stored in its row and its title, the upper one's in the name of its button, both in the path of
     * the new folder, and the new one's in its text field and at the end of the path. No name adds an element to the page.
     */
    val (above, below) = ("""Ana's "best" <b>Zürich</b> & more""", """<s>東京</s> "'&amp;'"""")
    val typed = """"><i>Été</i> & 'co'"""
    val page = ofPicked(
      folder("root", "root")(folder("ana", above)(folder("tokyo", below)())),
      submitted = Map(Api.Field.TARGET_ID -> "tokyo", Api.Field.Folder.NAME -> typed),
      errors = Map(Api.Field.Folder.NAME -> "Taken")
    )

    rowsOf(page).tail shouldBe List(Row("ana", above, above), Row("tokyo", below, below))
    valuesOf(page, "aria-label") should contain(s"Subfolders of $above")
    valuesOf(textFieldIn(newRowIn(page).get), "value") shouldBe List(typed)
    destinationOf(page) shouldBe s"$above › $below › $typed"
    strongIn(page) shouldBe List(typed)
    List("<b>", "<s>", "<i>").foreach(page shouldNot include(_))
  }

  test("No ID in the Move to folder dialog repeats, or is one the explorer gives the same folder") {

    /**
     * Setup:
     *
     * Both forms of the dialog, over a tree the explorer can list on the same page, as they open and answered again with a new
     * folder refused.
     *
     * Assertions:
     *
     * Every ID is there once, and none is an ID the explorer's tree builds from that of a folder: its row's, its icon's, its
     * count's, its button's or its subfolders'.
     *
     * Edge cases:
     *
     * What names another element by its ID, each branch's button and the Destination's label, names one of the dialog's own. The
     * row the dialog holds for its script to copy counts too, beside the one in the tree.
     */
    val explorers = List("folder-", "folder-icon-", "folder-count-", "expand-folder-children-", "children-")

    for (page <- List(ofPicked(), overSearch()) ++ answeredAgain("New", "2024", Api.Field.Folder.NAME -> "Taken")) {
      val ids = valuesOf(page, "id")
      ids.distinct shouldBe ids
      ids.intersect(for (row <- rowsOf(page); prefix <- explorers) yield s"$prefix${row.id}") shouldBe Nil
      for (named <- valuesOf(page, "aria-controls") ++ valuesOf(page, "for")) ids should contain(named)
    }
  }

  test("The Move to folder dialog opens with no folder chosen, no new one and no error, and cannot move yet") {

    /**
     * Setup:
     *
     * Both forms of the dialog, as they open.
     *
     * Assertions:
     *
     * No radio is checked, the Destination says to choose a folder and the action is disabled. The tree has no row for a new
     * folder, and no error shows.
     */
    for (page <- List(ofPicked(), overSearch())) {
      checkedIn(shown(page)) shouldBe Nil
      destinationOf(page) shouldBe "Choose a folder"
      canMove(page) shouldBe false
      newRowIn(page) shouldBe None
      errorsIn(shown(page)) shouldBe Nil
    }
  }

  test("The Move to folder dialog answered again has the refused new folder first in its parent, chosen, with its name and why") {

    /**
     * Setup:
     *
     * Both forms of the dialog answered again with a new folder Summer, refused for its name, in the root folder, in Trips, in
     * 2024, which is in Trips, and in Lisbon, which has no folder in it.
     *
     * Assertions:
     *
     * The tree has one row for it, in its parent's node, right below the parent's row and before the folders in that. Its radio
     * is the one checked and has the parent's ID, as `targetId` is the folder a new one is made in. Its text field is named as a
     * folder's name is sent, holds the name as it was sent, has the bounds of one and is marked as refused; the error is under
     * it, in the row. A button beside it takes the new folder away.
     *
     * Edge cases:
     *
     * No folder of the tree is checked, the parent neither, and each has the row it has in a form as it opens.
     */
    for (
      parentId <- List("root", "trips", "2024", "lisbon");
      page <- answeredAgain("Summer", parentId, Api.Field.Folder.NAME -> "Taken")
    ) withClue(s"$parentId: ") {
      val row = newRowIn(page).get
      shown(page).split(newRow, -1) should have size 2
      val parent = nodeOf(page, parentId)
      radiosIn(parent).take(2) shouldBe List(parentId, parentId)
      val controls = divIn(parent, """<div class="controls">""")
      parent.substring(parent.indexOf(controls) + controls.length).trim should startWith(newRow)

      radiosIn(row) shouldBe List(parentId)
      checkedIn(shown(page)) shouldBe List(parentId)
      checkedIn(row) shouldBe List(parentId)
      rowsOf(page) shouldBe rowsOf(ofPicked())

      val field = textFieldIn(row)
      for (
        (attribute, value) <- List(
          "name" -> "name",
          "value" -> "Summer",
          "class" -> "error",
          "aria-label" -> "New folder name",
          "autocomplete" -> "off",
          "maxlength" -> "250",
          "minlength" -> "1")
      ) withClue(s"$attribute: ")(valuesOf(field, attribute) shouldBe List(value))
      errorsIn(row) shouldBe List("Taken")
      errorsIn(shown(page)) shouldBe List("Taken")
      """<button type="button" class="remove" aria-label="Take the new folder away"""".r.findAllIn(row) should have size 1
    }
  }

  test("The Move to folder dialog answered again opens the branches down to the new folder, and no other") {

    /**
     * Setup:
     *
     * Both forms of the dialog answered again with a refused new folder in each folder of the tree.
     *
     * Assertions:
     *
     * The branch of its parent and every branch above that are open: their subfolders are on show, and their buttons say so and
     * wear a minus. Every other branch is closed and wears a plus.
     *
     * Edge cases:
     *
     * A parent that has no folder in it has no branch to open, and no button. In the root folder a new folder opens none.
     */
    val opened = List(
      "root" -> Nil,
      "summer" -> Nil,
      "scans" -> List("drafts"),
      "trips" -> List("trips"),
      "2024" -> List("trips", "2024"),
      "lisbon" -> List("trips", "2024"))

    for ((parentId, open) <- opened; page <- answeredAgain("New", parentId, Api.Field.Folder.NAME -> "Taken"))
      withClue(s"$parentId: ") {
        openIn(page) shouldBe open
        val buttons = """aria-controls="moveToFolder-children-([^"]*)" aria-expanded="([^"]*)"><i class="fas ([^ ]*)""".r
          .findAllMatchIn(page)
          .map(button => (button.group(1), button.group(2), button.group(3)))
          .toList
        buttons shouldBe List("drafts", "trips", "2024").map {
          id => if (open.contains(id)) (id, "true", "fa-folder-minus") else (id, "false", "fa-folder-plus")
        }
      }
  }

  test("The Move to folder dialog answered again states the new folder by its path, and can move once it has a name") {

    /**
     * Setup:
     *
     * Both forms of the dialog answered again with a refused new folder in Lisbon, in Summer and in the root folder.
     *
     * Assertions:
     *
     * The Destination says the new folder's name after those of its parent and the folders above it, itself alone set off, and
     * the action is enabled.
     *
     * Edge cases:
     *
     * In the root folder it is said by its name alone. With no name the Destination says to name it, and the action is disabled.
     */
    for ((parentId, above) <- List("lisbon" -> List("Trips", "2024", "Lisbon"), "summer" -> List("Summer"), "root" -> Nil))
      withClue(s"$parentId: ") {
        for (page <- answeredAgain("New", parentId, Api.Field.Folder.NAME -> "Taken")) {
          destinationOf(page) shouldBe (above :+ "New").mkString(" › ")
          strongIn(page).last shouldBe "New"
          canMove(page) shouldBe true
        }
        for (page <- answeredAgain("", parentId, Api.Field.Folder.NAME -> "Required")) {
          destinationOf(page) shouldBe "Name the new folder"
          canMove(page) shouldBe false
        }
      }
  }

  test("The Move to folder dialog says that the folder a new one was to go in is gone, and has none chosen") {

    /**
     * Setup:
     *
     * Both forms of the dialog answered again with a new folder whose parent is refused and is no folder of the tree, as one
     * deleted since the dialog opened is not.
     *
     * Assertions:
     *
     * The error shows once, under the Destination, which says to choose a folder. The tree has no row for the new folder, every
     * branch of it is closed, no radio is checked and the action is disabled.
     *
     * Edge cases:
     *
     * Where it is the name that was refused, and the parent is not in the tree either, there is no field to show that error at:
     * the dialog says that the parent does not exist.
     */
    val gone = Const.Msg.Err.PARENT_FOLDER_IN_TRASH
    for (
      (name, error, says) <- List(
        ("New", Api.Field.TARGET_ID -> gone, gone),
        ("", Api.Field.Folder.NAME -> "Required", Const.Msg.Err.PARENT_FOLDER_NOT_FOUND));
      page <- answeredAgain(name, "gone", error)
    ) withClue(s"$error: ") {
      errorsIn(shown(page)) shouldBe List(says)
      shown(page).replaceAll("\\s*\\n\\s*", "") should include(s"""Choose a folder</output><div class="error">$says</div>""")
      newRowIn(page) shouldBe None
      openIn(page) shouldBe Nil
      checkedIn(shown(page)) shouldBe Nil
      destinationOf(page) shouldBe "Choose a folder"
      canMove(page) shouldBe false
    }
  }

  test("The Move to folder dialog holds the row of a new folder for its script to copy, the same one it answers again with") {

    /**
     * Setup:
     *
     * Both forms of the dialog as they open, and answered again with a new folder in Trips that has no name and no error.
     *
     * Assertions:
     *
     * Each has one template, which holds one row: that of the form answered again, but for the parent's ID, which the script
     * sets. A browser keeps it out of the form, so nothing of it is submitted before it is copied.
     *
     * Edge cases:
     *
     * The template outlives an answer: a form answered again has it too, empty, beside the row in its tree. Over nothing to move
     * there is none.
     */
    val templates = "(?s)<template>(.*?)</template>".r
    def heldBy(page: String): String = {
      val List(held) = templates.findAllMatchIn(page).map(_.group(1).trim).toList: @unchecked
      held
    }
    for (page <- List(ofPicked(), overSearch())) {
      val held = heldBy(page)
      divIn(held, newRow) shouldBe held
      for (again <- answeredAgain("", "trips")) {
        held.replace("""value="" checked""", """value="trips" checked""") shouldBe newRowIn(again).get
        heldBy(again) shouldBe held
      }
    }
    overSearch(count = 0) shouldNot include("<template")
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
     * off, and its action says how many it moves, in the singular for one. Both forms have the title of a move, the New folder
     * button over the tree, which submits nothing, and under it the Destination, then Cancel and, after it, an action in the
     * color of a move.
     *
     * Edge cases:
     *
     * The form of picked assets states no number, since the page fills in which they are: its action is "Move". Where the move
     * leaves an External asset, neither the sentence nor the action calls those it takes all of the results, and the dialog says
     * how many stay, in the singular for one.
     */
    def says(page: String): String = {
      page should include("""data-app-modal-title="Move to folder"""")
      page should include("""<button type="button" class="action-button small new-folder"""")
      page should include("""<button type="submit" class="action-button primary"""")
      plain(page)
    }
    val choice = s"New folder $treeInWords Destination Choose a folder Cancel"

    says(ofPicked()) shouldBe s"$choice Move"
    says(overSearch(count = 1)) shouldBe s"1 asset of these results moves to the folder you choose. $choice Move 1"
    says(overSearch()) shouldBe s"All 12 assets of these results move to the folder you choose. $choice Move all 12"
    val stay = Map(1 -> "The 1 in an External folder stays as it is.", 3 -> "The 3 in External folders stay as they are.")
    for ((external, saysSo) <- stay)
      says(overSearch(external = external)) shouldBe
        s"12 assets of these results move to the folder you choose. $saysSo $choice Move 12"
    says(overSearch(count = 1, external = 3)) shouldBe
      s"1 asset of these results moves to the folder you choose. ${stay(3)} $choice Move 1"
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

    plain(overSearch(exceptIds = ids(1))) should startWith(s"$all The 1 you excluded stays as it is. New folder $treeInWords")
    plain(overSearch(exceptIds = ids(3))) should startWith(s"$all The 3 you excluded stay as they are. New folder $treeInWords")
    plain(overSearch(count = 1, exceptIds = ids(3))) should startWith(
      s"1 asset of these results moves to the folder you choose. The 3 you excluded stay as they are. New folder $treeInWords")
  }

  test("The Move to folder dialog over a search with nothing to move says so, and offers no folder and no action") {

    /**
     * Setup:
     *
     * The form over a search that matches nothing, and over one whose every match is excluded, answered again with a new folder
     * refused.
     *
     * Assertions:
     *
     * The dialog is one sentence under its title, with no field, no tree and no button, and it has the page search again once it
     * closes, since the results on show hold assets that are gone.
     *
     * Edge cases:
     *
     * A dialog that has something to move, one asset or those picked, does not have the page search again. Neither has one of
     * nothing to move where the results hold External assets, which the move leaves: they are there still, and it says so.
     */
    val refused = Map(Api.Field.TARGET_ID -> "trips", Api.Field.Folder.NAME -> "New")
    val again = overSearch(count = 0, exceptIds = ids(2), submitted = refused, errors = Map(Api.Field.Folder.NAME -> "Taken"))
    for (page <- List(overSearch(count = 0), again)) {
      plain(page) shouldBe "There is nothing to move."
      page should include("""data-app-modal-title="Move to folder"""")
      List("<input", "<button", "<output", "radiogroup").foreach(control => page shouldNot include(control))
      searchesAgain(page) shouldBe true
    }
    List(overSearch(count = 1), ofPicked()).foreach(page => searchesAgain(page) shouldBe false)

    val ofExternal = overSearch(count = 0, external = 3)
    plain(ofExternal) shouldBe "There is nothing to move. The 3 in External folders stay as they are."
    ofExternal shouldNot include("<button")
    searchesAgain(ofExternal) shouldBe false
  }

  test("Each form of the Move to folder dialog carries what it moves as hidden fields, to the one route of a move") {

    /**
     * Setup:
     *
     * The form of picked assets, opened in Browse with the triaged items hidden and shown and in Triage, and answered again with
     * the IDs it was sent; and the form over a search of Browse with the triaged items shown, narrowed by Search text that holds
     * quotes, angle brackets and an ampersand, with no Exclusion and with two, and answered again.
     *
     * Assertions:
     *
     * Both post JSON to the move's route in the Library. The form of picked assets carries `assetIds`, which the page fills, or
     * the IDs it was sent, the view it was opened in, and `triaged` where it lists the Triaged folders. The other carries the
     * search's filters as given, under their names and in their order, then the IDs of the Exclusions separated by commas when
     * there are any.
     *
     * Edge cases:
     *
     * Neither carries a field of the other: `view` and `triaged` are there once over a search, as its filters. None is a folder,
     * which the chosen radio alone submits, or a new one's name, which its text field does.
     */
    val filters =
      ofBrowse ++ List(Api.Field.Search.QUERY_TEXT -> """"harbor <dawn>" & 'dusk'""", Api.Field.Search.TRIAGED -> "true")

    for (page <- List(ofPicked(), overSearch())) {
      page should include("""data-app-fragment="modal"""")
      page should include("""hx-post="/htmx/batch/r/library-1/move"""")
      page should include("hx-json-enc")
    }
    val (browse, triage) = ("view" -> Const.Search.View.DEFAULT, "view" -> Const.Search.View.TRIAGE)
    val refused = Map(Api.Field.TARGET_ID -> "trips", Api.Field.Folder.NAME -> "New")
    hiddenFieldsOf(ofPicked()) shouldBe List("assetIds" -> "", browse)
    hiddenFieldsOf(ofPicked(offersTriaged = true)) shouldBe List("assetIds" -> "", browse, "triaged" -> "true")
    hiddenFieldsOf(ofPicked(offersTriaged = true, fromTriage = true)) shouldBe
      List("assetIds" -> "", triage, "triaged" -> "true")
    hiddenFieldsOf(ofPicked(submitted = refused + ("assetIds" -> "asset-1,asset-2"))) shouldBe
      List("assetIds" -> "asset-1,asset-2", browse)

    hiddenFieldsOf(overSearch(filters = filters, submitted = refused)) shouldBe filters
    val excluded = ids(2)
    val excluding = hiddenFieldsOf(overSearch(filters = filters, exceptIds = excluded))
    excluding.init shouldBe filters
    excluding.last._1 shouldBe "exceptIds"
    excluding.last._2.split(",").toSet shouldBe excluded
  }

  test("The Move to folder dialog's submit runs once and announces its own event, and it opens on its filter box or an error") {

    /**
     * Setup:
     *
     * Both forms of the dialog, as they open and answered again with a new folder refused for its name and for its parent.
     *
     * Assertions:
     *
     * Each names the kind its script is bound by and the one success event both share, and drops a submit made while one is out,
     * its action and Cancel disabled meanwhile. As it opens it names its filter box as the field to focus, so opening the dialog
     * chooses no folder. Answered again it names the new folder's text field, and with its parent gone, the tree's first name,
     * which is not the dialog's first once its script lists the Recent destinations above.
     *
     * Edge cases:
     *
     * The dialog declares no success detail: its script writes it, off the folder chosen. Over nothing to move there is no field
     * to name.
     */
    def focused(page: String): List[String] = valuesOf(page, "data-app-dialog-autofocus-selector")

    for (page <- List(ofPicked(), overSearch())) {
      page should include("""data-app-dialog-kind="move-to-folder"""")
      page should include("""data-app-success-event="ASSETS_MOVED_TO_FOLDER_EVENT"""")
      successDetailOf(page) shouldBe None
      // htmx would otherwise queue a second submit behind the first and send it once that one was refused
      page should include("""hx-sync="drop"""")
      page should include("""hx-disable="findAll button"""")
      focused(page) shouldBe List("[type=search]")
    }

    val byName = answeredAgain("New", "trips", Api.Field.Folder.NAME -> "Taken")
    byName.foreach(focused(_) shouldBe List(".pending [type=text]"))
    val byParent = answeredAgain("New", "gone", Api.Field.TARGET_ID -> "Gone")
    byParent.foreach(focused(_) shouldBe List(".tree [name=targetId]"))
    val refused = Map(Api.Field.TARGET_ID -> "trips", Api.Field.Folder.NAME -> "New")
    List(overSearch(count = 0), overSearch(count = 0, submitted = refused)).foreach(focused(_) shouldBe Nil)
  }
}
