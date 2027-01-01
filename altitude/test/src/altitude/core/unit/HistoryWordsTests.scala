package altitude.core.unit

import altitude.test.Markup.plain
import altitude.test.TestFocus
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import play.twirl.api.Html

import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryAction.*
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryDetail
import altitude.core.models.HistoryListed
import altitude.core.models.HistoryNumbers
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValue
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.Settings
import altitude.core.routes.web.partial.HistoryWords

/** What `HistoryWords` makes of an entry of the Library history: its sentence, and what the opened entry adds */
@DoNotDiscover class HistoryWordsTests extends AnyFunSuite with TestFocus {

  private val ada = AccountSnapshot("ada", "Ada", "ada", "ada@example.com")
  private val bob = AccountSnapshot("bob", "Bob", "bob", "bob@example.com")
  private val day = LocalDateTime.of(2026, 12, 1, 10, 0)

  private def entryOf(
      action: HistoryAction,
      detail: HistoryDetail = HistoryDetail(),
      assets: Option[Int] = None): LibraryHistoryEntry =
    LibraryHistoryEntry(Some("entry"), action, Some(ada), assets, detail, createdAt = Some(day))

  private def read(html: Html): String = plain(html.body)

  private def sentence(entry: LibraryHistoryEntry, undone: LibraryHistoryEntry*): String =
    read(HistoryWords.sentenceOf(HistoryListed.OfLibrary(entry), undone.map(one => one.persistedId -> one).toMap))

  /** What the opened entry says, each line after its label */
  private def opened(entry: LibraryHistoryEntry): String =
    HistoryWords.linesOf(HistoryListed.OfLibrary(entry)).map(line => s"${line.label}: ${read(line.words)}").mkString("\n")

  private def change(property: HistoryProperty, from: Seq[String], to: Seq[String], name: Option[String] = None): HistoryChange =
    HistoryChange(property, name, HistoryValues.of(from*), HistoryValues.of(to*))

  test("Every action of the Library history has a sentence with its names and its number of assets") {

    /**
     * Setup:
     *
     * An entry of every action about 1 asset and about 1,234, with the names, the change and the numbers that it is recorded
     * with. The names look like markup. Then an entry of every action with nothing in it, and one of every kind of the External
     * folder history.
     *
     * Assertions:
     *
     * Each sentence has its names as they are typed, and an action whose sentence counts assets says "1 asset" or "1,234 assets".
     *
     * Edge cases:
     *
     * With no names, assets, changes or numbers each action still has a sentence, with no gap where they would be. Of 30 names a
     * sentence has the first ones and the number of the others. The sentence of a version made latest again has both its numbers,
     * and that of an Edit the version it became, if any.
     */
    val (one, two) = ("<b>One</b> & co", "Two")
    val pairs = Set(
      AssetsMoved -> 1,
      AlbumRenamed -> 2,
      LocationRenamed -> 2,
      CategoryRenamed -> 2,
      FolderRenamed -> 2,
      FolderMoved -> 2,
      FaceMoved -> 2,
      PersonNamed -> 2,
      PeopleMerged -> 2,
      PeopleKeptApart -> 2,
      PeopleNoLongerKeptApart -> 2,
      LibraryRenamed -> 2
    ).toMap
    val nameless = Set(
      AssetsTrashed,
      AssetsRestored,
      AssetsPurged,
      TrashEmptied,
      AssetsSorted,
      AssetsCurated,
      AssetsStacked,
      AssetsUnstacked,
      RemovedFromStack,
      PrimaryChosen,
      DuplicatesAccepted,
      DuplicatesDismissed,
      DatesShifted,
      DatesSet,
      LocationCleared,
      EditSaved,
      EditReverted,
      VersionUploaded,
      VersionMadeLatest,
      VersionDeleted,
      VersionCommentChanged,
      SettingsChanged,
      FilesTakenOver,
      ChangeUndone
    )
    val counted = Set(
      AssetsMoved,
      AssetsTrashed,
      AssetsRestored,
      AssetsPurged,
      TrashEmptied,
      AssetsSorted,
      AssetsStacked,
      AssetsUnstacked,
      DuplicatesDismissed,
      DatesShifted,
      DatesSet,
      FieldsEdited,
      AddedToAlbum,
      RemovedFromAlbum,
      LocationSet,
      LocationCleared,
      RemovedFromLocation,
      AlbumDeleted,
      LocationDeleted,
      FolderDeleted,
      CustomFieldDeleted,
      Uploaded,
      WatchFolderImported,
      ExternalFolderImported
    )
    for (action <- HistoryAction.values) withClue(s"$action: ") {
      val names = if (nameless(action)) Nil else List(one, two).take(pairs.getOrElse(action, 1))
      for ((assets, words) <- List(1 -> "1 asset", 1234 -> "1,234 assets")) {
        val said = sentence(entryOf(action, HistoryDetail(names), Some(assets)))
        for (name <- names) said should include(name)
        if (counted(action)) (said should include).regex(s"\\b$words\\b")
      }

      val bare = HistoryWords.sentenceOf(HistoryListed.OfLibrary(entryOf(action).copy(actor = None)), Map.empty).body
      (bare should not).include("<bdi></bdi>")
      (read(Html(bare)) should fullyMatch).regex("[A-Z].*[a-z]")
    }

    val many = sentence(entryOf(FolderAdded, HistoryDetail((1 to 30).map(n => s"Folder $n").toList)))
    many should include("Folder 1, Folder 2")
    (many should include).regex("""\b27\b""")

    val madeLatest = HistoryDetail(numbers = HistoryNumbers(version = Some(7), restoredFrom = Some(3)), files = List(one))
    val restored = sentence(entryOf(VersionMadeLatest, madeLatest, Some(1)))
    for (part <- List("version 3", "version 7", one)) restored should include(part)

    val saved = HistoryDetail(numbers = HistoryNumbers(version = Some(7)), files = List(one))
    for (part <- List("version 7", one)) sentence(entryOf(EditSaved, saved, Some(1))) should include(part)
    (sentence(entryOf(EditSaved, HistoryDetail(files = List(one)), Some(1))) should not).include("version")

    for (kind <- ExternalHistoryKind.values) withClue(s"$kind: ") {
      val entry = ExternalHistoryEntry(Some("entry"), "nas", one, "/nas", kind, createdAt = Some(day))
      read(HistoryWords.sentenceOf(HistoryListed.OfExternalFolder(entry), Map.empty)) should include(one)
    }
  }

  test("An Undo's sentence is that of the change it took back, and names whose change it was") {

    /**
     * Setup:
     *
     * Ada's Undo of a move of Bob's, of one of her own, and of a change that is not known.
     *
     * Assertions:
     *
     * The first two have the move's own sentence. Only the first names Bob.
     *
     * Edge cases:
     *
     * The third still has a sentence.
     */
    val move = entryOf(AssetsMoved, HistoryDetail(List("Trips")), Some(12)).copy(id = Some("move"))
    val undo = entryOf(ChangeUndone, HistoryDetail(List("Trips")), Some(12)).copy(undoesId = move.id)

    val ofBob = sentence(undo, move.copy(actor = Some(bob)))
    val ofAda = sentence(undo, move)
    for (said <- List(ofBob, ofAda)) said should include(sentence(move))
    ofBob should include("Bob")
    (ofAda should not).include("Ada")
    sentence(undo.copy(undoesId = None)) should not be empty
  }

  test("The opened entry says each stored code in the app's words, with former and new values") {

    /**
     * Setup:
     *
     * Entries whose changes hold a Custom field's type, color and switches, a Setting and a Feature by their keys, controls of an
     * Edit, folders and field values with their numbers of assets, and dates.
     *
     * Assertions:
     *
     * Each is worded, with no stored code left. Values over 20 and files over those kept are counted. The sentence about a Date
     * Taken that was set has the new date too.
     *
     * Edge cases:
     *
     * A Setting that the app no longer has is named by its key, a control of an Edit by its own, and a value that can't be read
     * is shown as stored. An empty former value says so. A Date Taken that was set has a time only if one was given, midnight
     * included.
     */
    val P = HistoryProperty
    val gone = "photos.shininess"
    val folders = HistoryValues(List(HistoryValue(Some("Inbox"), Some(40)), HistoryValue(None, Some(1))), omitted = 12)
    val cases = List[(LibraryHistoryEntry, List[String], List[String])](
      (
        entryOf(
          CustomFieldEdited,
          HistoryDetail(
            List("Client"),
            List(
              change(P.Color, Nil, List("teal")),
              change(P.IsMultiple, List("false"), List("true")),
              change(P.Presets, List("A", "B"), Nil)))
        ),
        List("no color", "Teal", "No", "Yes", "A and B"),
        List("teal", "true", "false", "is_multiple")),
      (
        entryOf(CustomFieldAdded, HistoryDetail(List("Client"), List(change(P.FieldType, Nil, List("url"))))),
        List("URL"),
        List("url", "not set")),
      (
        entryOf(
          SettingsChanged,
          HistoryDetail(changes = List(
            change(P.Setting, List("true"), List("false"), Some("feature.people.enabled")),
            HistoryChange(
              P.Setting,
              Some(Settings.FACE_DETECTION_MIN_FACE_SIZE),
              HistoryValues.of("40"),
              HistoryValues(List(HistoryValue(Some("20"), isDefault = true)))),
            change(P.Setting, List("1"), List("2"), Some(gone))
          ))
        ),
        List("People: from On to Off", "Smallest face: from 40 to 20 (the Default)", s"$gone: from 1 to 2"),
        List("true", "false")),
      (
        entryOf(
          EditSaved,
          HistoryDetail(
            changes = List(
              change(P.EditControl, List("0"), List("90"), Some("rotate")),
              change(P.EditControl, List("false"), List("true"), Some("flipH")),
              change(P.EditControl, Nil, List("""{"x":0,"y":0,"w":0.8,"h":0.605}"""), Some("crop")),
              change(P.EditControl, List("[[0,0],[1,1]]"), List("[[0,0],[0.5,0.6…"), Some("curve")),
              change(P.EditControl, List("0"), List("0.35"), Some("exposure")),
              change(P.EditControl, List("1"), List("2"), Some("shininess"))
            ),
            files = List("IMG_1.jpg")
          ),
          Some(1)
        ),
        List("90°", "80%", "60.5%", "Exposure: from 0 to 0.35", "shininess: from 1 to 2", "IMG_1.jpg"),
        List("flipH", "true", "[[", "{", "more")),
      (
        entryOf(
          AssetsMoved,
          HistoryDetail(
            List("Trips"),
            List(HistoryChange(P.Folder, from = folders, to = HistoryValues.of("Trips"))),
            files = (1 to 20).map(n => s"$n.jpg").toList),
          Some(1234)
        ),
        List("from Inbox: 40 assets", "1 asset", "12 more", "to Trips", "1,214 more"),
        Nil),
      (
        entryOf(
          DatesShifted,
          HistoryDetail(changes = List(change(P.CreatedDate, List("2026-12-20T10:14"), List("soon")))),
          Some(3)),
        List("Dec 20 2026", "soon"),
        List("T10")),
      (
        entryOf(DatesSet, HistoryDetail(changes = List(change(P.DateTaken, Nil, List("2026-12-20")))), Some(3)),
        List("Dec 20 2026"),
        List("AM", "2026-12", "not set")),
      (
        entryOf(DatesSet, HistoryDetail(changes = List(change(P.DateTaken, Nil, List("2026-12-20T00:00")))), Some(3)),
        List("Dec 20 2026, 12:00AM"),
        List("T00", "not set")),
      (
        entryOf(VersionCommentChanged, HistoryDetail(changes = List(change(P.Comment, Nil, List("Brighter")))), Some(1)),
        List("no comment", "Brighter"),
        List("not set")),
      (entryOf(AssetsRestored, HistoryDetail(numbers = HistoryNumbers(duplicate = Some(1))), Some(3)), List("1 asset"), Nil),
      (entryOf(ChangeUndone, HistoryDetail(numbers = HistoryNumbers(left = Some(2))), Some(3)), List("3 assets", "2 "), Nil),
      (
        entryOf(Uploaded, HistoryDetail(numbers = HistoryNumbers(duplicate = Some(4), failed = Some(5))), Some(3)),
        List("4 ", "5 "),
        Nil)
    )
    for ((entry, words, codes) <- cases) withClue(s"${entry.action}: ") {
      val said = opened(entry)
      for (word <- words) said should include(word)
      for (code <- codes) (said should not).include(code)
      if (entry.action == DatesSet) sentence(entry) should include(words.head)
    }

    HistoryWords.authorOf(HistoryListed.OfLibrary(entryOf(Uploaded).copy(actor = None))) should not be
      HistoryWords.authorOf(HistoryListed.OfLibrary(entryOf(WatchFolderImported).copy(actor = None)))
  }
}
