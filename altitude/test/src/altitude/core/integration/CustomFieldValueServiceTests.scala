package altitude.core.integration

import java.sql.SQLException
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldAssetsChangedException
import altitude.core.FieldLossException
import altitude.core.ForbiddenException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldChange
import altitude.core.models.FieldValue
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.ValuesChanged
import altitude.core.util.SearchQuery

@DoNotDiscover class CustomFieldValueServiceTests(override val testApp: Altitude)
  extends Stacks
  with ExternalDirectories
  with SearchPlans
  with CustomFields {

  private def withoutManageMetadata[T](f: => T): T =
    RequestContext.permissions.withValue(Permissions.of(Permission.EditMetadata))(f)

  private def updated(asset: Asset): AnyRef =
    testApp.txManager.asReadOnly(query("SELECT updated_at FROM asset WHERE id = ?", asset.persistedId)).head("updated_at")

  test("A value of each type reads back as it was given, as a value of the asset's own and as a Preset") {

    /**
     * Setup:
     *
     * An asset, and a Custom field of each type. For each type that can have Presets there is also a field with one Preset. The
     * asset is given a value in each field, among them the first and the last day, a long number, a small fraction and a text
     * with line breaks. Another asset is given none.
     *
     * Assertions:
     *
     * Each value reads back as it was given. The one in a field with Presets names its Preset, and the others name none.
     *
     * Edge cases:
     *
     * The asset with no value has no entry.
     */
    import CustomFieldType.{ Boolean as Bool, Date, Keyword, Number, Text, Url }
    val cases = List(
      (Keyword, "Calm 😀", Some("wild")),
      (Text, "one\ttwo\nthree", None),
      (Date, "0001-01-01", Some("9999-12-31")),
      (Number, "0.00001", Some("-123456789012345")),
      (Bool, "false", None),
      (Url, "https://example.com/é", Some("http://example.com"))
    )
    val List(asset, bare) = List.fill(2)(insert()): @unchecked

    for ((fieldType, own, preset) <- cases) withClue(s"$fieldType: ") {
      def readBack(fieldId: String): List[(FieldValue, Option[String])] =
        readOf(asset).filter(_.field.persistedId == fieldId).flatMap(_.values).map(value => (value.value, value.presetId))

      val plain = fields.add(fieldType.dbValue, fieldType).persistedId
      values.add(ids(asset), plain, Seq(own)) shouldBe 1
      readBack(plain) shouldBe List((FieldValue.read(fieldType, own), None))

      for (text <- preset) {
        val withPresets = testContext.addFieldWithPresets(s"${fieldType.dbValue} Presets", fieldType, isMultiple = false, text)
        values.add(ids(asset), withPresets, Seq(text)) shouldBe 1
        readBack(withPresets) shouldBe
          List((FieldValue.read(fieldType, text), testContext.getPresets(withPresets).head.id))
      }
    }
    values.getValues(ids(asset, bare)).keySet shouldBe ids(asset)
  }

  test("A new value replaces the one in a field of one value and joins those in a field of several") {

    /**
     * Setup:
     *
     * An asset with a value in each of five fields: a text field, and a number and a keyword field of one value and of several,
     * the keyword fields with Presets. A second value is added to each.
     *
     * Assertions:
     *
     * Each add changes the asset. Afterwards it has the second value alone in the fields of one value, and both in the others.
     */
    import CustomFieldType.{ Keyword, Number, Text }
    val asset = insert()
    val cases = List(
      (fields.add("Notes", Text).persistedId, "first", "second", List("second")),
      (fields.add("Rating", Number).persistedId, "1", "2", List("2")),
      (fields.add("Ratings", Number, isMultiple = Some(true)).persistedId, "1", "2", List("1", "2")),
      (testContext.addFieldWithPresets("Mood", Keyword, isMultiple = false, "calm", "wild"), "calm", "wild", List("wild")),
      (testContext.addFieldWithPresets("Moods", Keyword, isMultiple = true, "calm", "wild"), "calm", "wild", List("calm", "wild"))
    )

    for ((fieldId, first, second, _) <- cases) {
      values.add(ids(asset), fieldId, Seq(first)) shouldBe 1
      values.add(ids(asset), fieldId, Seq(second)) shouldBe 1
    }

    readOf(asset).map(read => read.field.persistedId -> read.values.map(_.value.plain)).toMap shouldBe
      cases.map((fieldId, _, _, left) => fieldId -> left).toMap
  }

  test("A value that an asset already has, even in another spelling, is not added again") {

    /**
     * Setup:
     *
     * An asset with a value in a field of each type, in a field that takes several where the type allows it, and in a field with
     * Presets where the type allows those. The same value is added to each again, as it is and in another spelling.
     *
     * Assertions:
     *
     * Neither add changes the asset, and each field reads back the value alone, in its first spelling.
     */
    import CustomFieldType.{ Boolean as Bool, Date, Keyword, Number, Text, Url }
    val asset = insert()
    val spellings = List(
      (Keyword, "Calm", "CALM"),
      (Text, "one\ntwo", " one\r\ntwo "),
      (Date, "2024-06-01", " 2024-06-01 "),
      (Number, "4.5", "+04.50"),
      (Bool, "true", "TRUE"),
      (Url, "https://example.com/a", "HTTPS://Example.com/a")
    )

    for ((fieldType, first, again) <- spellings) {
      val name = fieldType.dbValue
      val one = Some(fields.add(name, fieldType, isMultiple = Some(false)).persistedId)
      val several =
        Option.when(fieldType.canBeMultiple)(fields.add(s"$name several", fieldType, isMultiple = Some(true)).persistedId)
      val presets = Option.when(fieldType.canHavePresets) {
        testContext.addFieldWithPresets(s"$name Presets", fieldType, isMultiple = true, first)
      }

      for (fieldId <- one ++ several ++ presets) withClue(s"$fieldType: ") {
        values.add(ids(asset), fieldId, Seq(first)) shouldBe 1
        values.add(ids(asset), fieldId, Seq(first)) shouldBe 0
        values.add(ids(asset), fieldId, Seq(again)) shouldBe 0
        readOf(asset).filter(_.field.persistedId == fieldId).flatMap(_.values).map(_.value.plain) shouldBe List(first)
      }
    }
  }

  test("Several values at once are refused in a field of one value") {

    /**
     * Setup:
     *
     * An asset with a value in a text field, in a number field, and in a keyword field that takes several.
     *
     * Assertions:
     *
     * Two values at once are refused in the text and the number field, which keep the value they have. The keyword field takes
     * both.
     *
     * Edge cases:
     *
     * Two spellings of one number are one value, which the number field takes.
     */
    val asset = insert()
    val notes = fields.add("Notes", CustomFieldType.Text).persistedId
    val rating = fields.add("Rating", CustomFieldType.Number).persistedId
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId
    for (fieldId <- List(notes, rating, mood)) values.add(ids(asset), fieldId, Seq("1"))

    for (fieldId <- List(notes, rating)) intercept[ValidationException](values.add(ids(asset), fieldId, Seq("2", "3")))
    values.add(ids(asset), mood, Seq("2", "3")) shouldBe 1
    valuesOf(asset) shouldBe List("Mood" -> List("1", "2", "3"), "Notes" -> List("1"), "Rating" -> List("1"))

    values.add(ids(asset), rating, Seq("2", "2.0")) shouldBe 1
    valuesOf(asset).last shouldBe ("Rating" -> List("2"))
  }

  test("A value is removed and a field is cleared without a change to the asset's other values") {

    /**
     * Setup:
     *
     * An asset with two values in a keyword field and in a field with Presets, a text, and False in a boolean field.
     *
     * Assertions:
     *
     * A value removed by another spelling of it goes alone, a Preset too, and the text goes by its own words. A field that is
     * cleared has no value left. All else stays as it was.
     *
     * Edge cases:
     *
     * A value that the asset does not have, one that is no Preset of the field, and a field with no value to clear change
     * nothing. False is a value until the field is cleared.
     */
    val asset = insert()
    val client = fields.add("Client", CustomFieldType.Keyword).persistedId
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm", "wild", "sad")
    val notes = fields.add("Notes", CustomFieldType.Text).persistedId
    val approved = fields.add("Approved", CustomFieldType.Boolean).persistedId
    values.add(ids(asset), client, Seq("Acme", "Zenith"))
    values.add(ids(asset), mood, Seq("calm", "wild"))
    values.add(ids(asset), notes, Seq("by the sea"))
    values.add(ids(asset), approved, Seq("false"))

    for ((fieldId, text) <- List(client -> "Other", mood -> "sad", mood -> "unknown", notes -> "by the", approved -> "true"))
      withClue(s"$text: ")(values.remove(ids(asset), fieldId, text) shouldBe 0)
    valuesOf(asset) shouldBe List(
      "Approved" -> List("false"),
      "Client" -> List("Acme", "Zenith"),
      "Mood" -> List("calm", "wild"),
      "Notes" -> List("by the sea"))

    values.remove(ids(asset), client, "ACME") shouldBe 1
    values.remove(ids(asset), mood, "Wild") shouldBe 1
    values.remove(ids(asset), notes, "by the sea") shouldBe 1
    valuesOf(asset) shouldBe List("Approved" -> List("false"), "Client" -> List("Zenith"), "Mood" -> List("calm"))

    values.clear(ids(asset), approved) shouldBe 1
    values.clear(ids(asset), mood) shouldBe 1
    values.clear(ids(asset), mood) shouldBe 0
    valuesOf(asset) shouldBe List("Client" -> List("Zenith"))
  }

  test("A change takes the live assets of a selection with those a Stack hides, and answers how many changed") {

    /**
     * Setup:
     *
     * A Stack of two assets, a triaged asset, an External asset, one in the Trash that has the value wild, and one that is not
     * selected. The selection names the Stack's primary alone.
     *
     * Assertions:
     *
     * An add of calm changes four assets: the primary, the asset it hides, the triaged one and the External one. The same add
     * over the selection and one more asset changes that asset alone. A removal and a clear take the same assets.
     *
     * Edge cases:
     *
     * The asset in the Trash keeps the one value it had throughout.
     */
    val List(primary, hidden, trashed, other) = List.fill(4)(insert()): @unchecked
    val triaged = insert(isTriaged = true)
    val archive = withImages(directory(), Seq("beach.png"))
    val ofFolder = assetAt(archive, "beach.png")
    stacked(primary, hidden)
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId
    values.add(ids(trashed), mood, Seq("wild"))
    testApp.service.library.recycleAssets(ids(trashed))
    val selection = ids(primary, triaged, ofFolder, trashed)
    val live = ids(primary, hidden, triaged, ofFolder)
    def having: Map[String, List[String]] =
      values.getValues(live ++ ids(trashed, other)).view.mapValues(_.flatMap(_.values).map(_.value.plain)).toMap
    val ofTrash = Map(trashed.persistedId -> List("wild"))

    values.add(selection, mood, Seq("calm")) shouldBe 4
    having shouldBe ofTrash ++ live.map(_ -> List("calm"))

    values.add(selection ++ ids(other), mood, Seq("calm")) shouldBe 1
    having shouldBe ofTrash ++ (live ++ ids(other)).map(_ -> List("calm"))

    values.remove(selection, mood, "calm") shouldBe 4
    having shouldBe ofTrash ++ ids(other).map(_ -> List("calm"))

    values.add(selection, mood, Seq("calm"))
    values.clear(selection, mood) shouldBe 4
    having shouldBe ofTrash ++ ids(other).map(_ -> List("calm"))
  }

  test("A write to one asset leaves the assets that its Stack hides as they were") {

    /**
     * Setup:
     *
     * A Stack of two assets. Both have the client Acme in a field of several values, the rating 3 in a field of one value, and a
     * note.
     *
     * Assertions:
     *
     * Through its own writes, the primary gets a second client and another rating, and loses its first client and its note. The
     * asset it hides keeps all its values.
     *
     * Edge cases:
     *
     * Adding a value that the primary already has, in another case, changes nothing.
     */
    val List(primary, hidden) = List.fill(2)(insert()): @unchecked
    stacked(primary, hidden)
    val client = fields.add("Client", CustomFieldType.Keyword).persistedId
    val notes = fields.add("Notes", CustomFieldType.Text).persistedId
    val rating = testContext.addFieldWithPresets("Rating", CustomFieldType.Number, isMultiple = false, "3", "5")
    for ((fieldId, text) <- List(client -> "Acme", notes -> "by the sea", rating -> "3"))
      values.add(ids(primary), fieldId, Seq(text)) shouldBe 2
    val before = valuesOf(hidden)

    values.addToOne(primary.persistedId, client, "Zenith") shouldBe 1
    values.addToOne(primary.persistedId, client, "ZENITH") shouldBe 0
    values.addToOne(primary.persistedId, rating, "5") shouldBe 1
    values.removeFromOne(primary.persistedId, client, "Acme") shouldBe 1
    values.clearOne(primary.persistedId, notes) shouldBe 1

    valuesOf(primary) shouldBe List("Client" -> List("Zenith"), "Rating" -> List("5"))
    valuesOf(hidden) shouldBe before
  }

  test("Several fields are changed at once, or none if one value is refused") {

    /**
     * Setup:
     *
     * Three assets, the first of them a Stack's primary, and three fields: one with Presets that takes several values, a number
     * of one value, and a text. The first asset has a value in each, and the last has a number. Their Date Updated is in the
     * past. A Preset, a number and a text are given at once, a new Preset with them: to the first two assets by their IDs, and to
     * all that a whole search matches, the last asset excluded.
     *
     * Assertions:
     *
     * Either way the first two assets and the one that the Stack hides have the values, and the last asset has its own still. The
     * answer counts the three, and one of them as having had another number. Each is found by the new text, and its Date Updated
     * has moved.
     *
     * Edge cases:
     *
     * With a text that is not a number and an empty text among them, the whole change is refused, with a reason for each of these
     * two fields and none for the third. With a value that is no Preset, it is refused for that field. No row of the Library
     * changes, and no Preset is made. The same change made again changes nothing, and has no Undo.
     */
    import FieldChange.Action.Add
    for (isWholeSearch <- List(false, true)) withClue(s"a whole search: $isWholeSearch: ") {
      val library = testContext.persistRepository()
      val all @ List(primary, hidden, plain, other) =
        List.fill(4)(
          testContext.insertAsset(
            testContext.makeAsset(repository = Some(library), user = RequestContext.account.value))): @unchecked
      stacked(primary, hidden)
      val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "Calm", "Wild")
      val rating = fields.add("Rating", CustomFieldType.Number).persistedId
      val notes = fields.add("Notes", CustomFieldType.Text).persistedId
      values.addToOne(primary.persistedId, mood, "Wild")
      values.addToOne(primary.persistedId, rating, "3")
      values.addToOne(primary.persistedId, notes, "sunrise")
      values.addToOne(other.persistedId, rating, "3")
      age(all*)
      val aged = updated(other)

      def change(changes: FieldChange*): ValuesChanged =
        if (isWholeSearch) values.changeMatching(new SearchQuery(exceptIds = ids(other)), None, changes)
        else values.change(ids(primary, plain), changes)
      val asked = List(
        FieldChange(mood, Add, Seq("Calm"), newPresets = Seq("Dark")),
        FieldChange(rating, Add, Seq("5")),
        FieldChange(notes, Add, Seq("sunset")))

      val before = testContext.rowsOf(library)
      def refusedAt(changes: FieldChange*): Set[String] = intercept[ValidationException](change(changes*)).errors.keySet.toSet
      refusedAt(asked.head, FieldChange(rating, Add, Seq("five")), FieldChange(notes, Add, Seq(" "))) shouldBe Set(rating, notes)
      refusedAt(FieldChange(mood, Add, Seq("Clam"), newPresets = Seq("Dark")), asked(1), asked(2)) shouldBe Set(mood)
      testContext.rowsOf(library) shouldBe before

      val done = change(asked*)
      (done.changed, done.replaced) shouldBe (3, 1)
      val received = List("Mood" -> List("Calm", "Dark"), "Notes" -> List("sunset"), "Rating" -> List("5"))
      valuesOf(primary) shouldBe ("Mood" -> List("Calm", "Wild", "Dark")) :: received.tail
      List(hidden, plain).map(valuesOf) shouldBe List(received, received)
      valuesOf(other) shouldBe List("Rating" -> List("3"))
      testApp.service.librarySearch.count(new SearchQuery(text = Some("sunset"))) shouldBe 3
      testApp.service.librarySearch.count(new SearchQuery(text = Some("sunrise"))) shouldBe 0
      all.map(updated(_) == aged) shouldBe List(false, false, false, true)

      val again = change(asked*)
      again.changed shouldBe 0
      again.undoable.forall(_.isNothing) shouldBe true
    }
  }

  test("Date Updated moves for the assets whose values changed and for no other") {

    /**
     * Setup:
     *
     * Four assets with the same values: the Presets calm and wild in one field, and 1 in a number field. Two are live and
     * selected, one is selected but in the Trash, and one is not selected. One of the selected two then gets the number 2, and
     * loses wild. Before each change the last update of all four is set back to a fixed past moment.
     *
     * Assertions:
     *
     * A value added, one that replaces another, one removed and a field cleared each move the Date Updated of the selected assets
     * that they change, and of no other asset.
     *
     * Edge cases:
     *
     * A change that finds everything as it should be moves nothing.
     */
    val List(one, two, trashed, other) = List.fill(4)(insert()): @unchecked
    val all = List(one, two, trashed, other)
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm", "wild", "sad")
    val rating = fields.add("Rating", CustomFieldType.Number).persistedId
    values.add(ids(all*), mood, Seq("calm", "wild"))
    values.add(ids(all*), rating, Seq("1"))
    testApp.service.library.recycleAssets(ids(trashed))
    values.add(ids(two), rating, Seq("2"))
    values.remove(ids(two), mood, "wild")

    val selection = ids(one, two, trashed)
    val changes = List[(String, () => Int, Set[String])](
      ("a value added to one", () => values.add(selection, mood, Seq("Wild")), ids(two)),
      ("a value that both have", () => values.add(selection, mood, Seq("calm", "wild")), Set.empty),
      ("a value replaced in one", () => values.add(selection, rating, Seq("2.0")), ids(one)),
      ("a value added to both", () => values.add(selection, mood, Seq("sad")), ids(one, two)),
      ("a value removed", () => values.remove(selection, mood, "sad"), ids(one, two)),
      ("a value that neither has", () => values.remove(selection, mood, "sad"), Set.empty),
      ("a field cleared", () => values.clear(selection, mood), ids(one, two)),
      ("a field with nothing to clear", () => values.clear(selection, mood), Set.empty)
    )
    for ((name, change, moved) <- changes) withClue(s"$name: ") {
      age(all*)
      val before = updated(other)
      change() shouldBe moved.size
      all.filter(updated(_) != before).map(_.persistedId).toSet shouldBe moved
    }
  }

  test("One invalid value or one unknown asset leaves every asset of the selection as it was") {

    /**
     * Setup:
     *
     * Two assets with the value calm in a keyword field.
     *
     * Assertions:
     *
     * An add of a valid value with one that holds a line break is refused, and so is a removal of the latter. An add, a removal
     * and a clear for the two assets and an unknown one find nothing, as does each for an unknown field. The assets keep their
     * one value.
     */
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId
    val both = ids(one, two)
    values.add(both, mood, Seq("calm")) shouldBe 2

    intercept[ValidationException](values.add(both, mood, Seq("wild", "two\nlines")))
    intercept[ValidationException](values.remove(both, mood, "two\nlines"))
    for ((assetIds, fieldId) <- List((both + "unknown", mood), (both, "unknown"))) withClue(s"$assetIds, $fieldId: ") {
      intercept[NotFoundException](values.add(assetIds, fieldId, Seq("wild")))
      intercept[NotFoundException](values.remove(assetIds, fieldId, "calm"))
      intercept[NotFoundException](values.clear(assetIds, fieldId))
    }
    for (asset <- List(one, two)) valuesOf(asset) shouldBe List("Mood" -> List("calm"))
  }

  test("A value that is no Preset is refused in a field that uses Presets") {

    /**
     * Setup:
     *
     * An asset with the Preset calm in a keyword field, and a number field that uses Presets and has none. The account has every
     * Permission.
     *
     * Assertions:
     *
     * An add of another value to either field is refused, also beside a Preset. The asset keeps calm alone, and no Preset is
     * added.
     */
    val asset = insert()
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm", "wild")
    val rating = testContext.addFieldWithPresets("Rating", CustomFieldType.Number, isMultiple = false)
    values.add(ids(asset), mood, Seq("calm"))

    intercept[ValidationException](values.add(ids(asset), mood, Seq("bright")))
    intercept[ValidationException](values.add(ids(asset), mood, Seq("wild", "bright")))
    intercept[ValidationException](values.add(ids(asset), rating, Seq("1")))

    valuesOf(asset) shouldBe List("Mood" -> List("calm"))
    presetsOf(mood) shouldBe List("calm", "wild")
    presetsOf(rating) shouldBe empty
  }

  test("A new value becomes the last Preset where that is asked for, and only with Manage metadata") {

    /**
     * Setup:
     *
     * A live asset and one in the Trash. A keyword field has the Presets wild and calm, a number field uses Presets and has none,
     * and another keyword field does not use Presets. Every add asks for new values to become Presets.
     *
     * Assertions:
     *
     * An account without Manage metadata is refused a new value, also beside a Preset, and nothing changes. With the Permission,
     * the new values become Presets after the others, in the order given, and the asset has them.
     *
     * Edge cases:
     *
     * A value that is a Preset already, in another spelling too, and any value in the field without Presets need no Manage
     * metadata. Two spellings of a new value become one Preset. An add that reaches only the asset in the Trash makes no Preset.
     */
    val List(asset, trashed) = List.fill(2)(insert()): @unchecked
    testApp.service.library.recycleAssets(ids(trashed))
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "wild", "calm")
    val rating = testContext.addFieldWithPresets("Rating", CustomFieldType.Number, isMultiple = false)
    val client = fields.add("Client", CustomFieldType.Keyword).persistedId
    def add(fieldId: String, texts: String*): Int = values.add(ids(asset), fieldId, texts, addsPresets = true)

    withoutManageMetadata {
      intercept[ForbiddenException](add(mood, "bright"))
      intercept[ForbiddenException](add(mood, "wild", "bright"))
      valuesOf(asset) shouldBe empty
      add(mood, "CALM") shouldBe 1
      add(client, "Acme") shouldBe 1
    }
    presetsOf(mood) shouldBe List("wild", "calm")

    values.add(ids(trashed), mood, Seq("bright"), addsPresets = true) shouldBe 0
    presetsOf(mood) shouldBe List("wild", "calm")

    add(mood, "sad", "wild", "bright", "Bright") shouldBe 1
    add(rating, "4.50") shouldBe 1
    presetsOf(mood) shouldBe List("wild", "calm", "sad", "bright")
    presetsOf(rating) shouldBe List("4.5")
    testContext.getPresets(client) shouldBe empty
    valuesOf(asset) shouldBe
      List("Client" -> List("Acme"), "Mood" -> List("wild", "calm", "sad", "bright"), "Rating" -> List("4.5"))
  }

  test("A refused value leaves no new Preset behind") {

    /**
     * Setup:
     *
     * An asset, and a keyword and a number field that use Presets and have none. The number field takes one value. Every add asks
     * for new values to become Presets.
     *
     * Assertions:
     *
     * No Preset is added by an add of a valid and an invalid value, by one that names an unknown asset, by two values for the
     * field that takes one, or by an add that the database refuses once the Preset is written.
     */
    val asset = insert()
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true)
    val rating = testContext.addFieldWithPresets("Rating", CustomFieldType.Number, isMultiple = false)
    def add(assetIds: Set[String], fieldId: String, texts: String*): Int =
      values.add(assetIds, fieldId, texts, addsPresets = true)

    intercept[ValidationException](add(ids(asset), mood, "calm", "two\nlines"))
    intercept[NotFoundException](add(ids(asset) + "unknown", mood, "calm"))
    intercept[ValidationException](add(ids(asset), rating, "1", "2"))
    val allowStamping = refuse("UPDATE", "asset", asset.persistedId)
    try intercept[SQLException](add(ids(asset), mood, "calm"))
    finally allowStamping()

    presetsOf(mood) shouldBe empty
    presetsOf(rating) shouldBe empty
    valuesOf(asset) shouldBe empty
  }

  test("Values are read by field name, then in the order of the Presets or in natural order") {

    /**
     * Setup:
     *
     * An asset with several values in a keyword, a number, a date and a URL field without Presets, and in a field with Presets,
     * whose order was changed. Both the fields and the values are added out of order.
     *
     * Assertions:
     *
     * The fields are in natural order of their names. The Presets are in the order set for them. Numbers are by their value, days
     * from the earliest, and keywords and URLs in natural order.
     */
    import CustomFieldType.{ Date, Keyword, Number, Url }
    val asset = insert()
    val unordered = List(
      ("Field 10", Keyword, List("img 10", "Émile", "IMG 2")),
      ("field 9", Number, List("10", "2", "-3", "2.5", "-20")),
      ("Field 2", Date, List("2024-06-01", "0987-12-31", "2023-12-31")),
      ("Field 1", Url, List("https://example.com/10", "https://example.com/9"))
    )
    for ((name, fieldType, texts) <- unordered)
      values.add(ids(asset), fields.add(name, fieldType, isMultiple = Some(true)).persistedId, texts)
    val mood = testContext.addFieldWithPresets("Field 3", Keyword, isMultiple = true, "calm", "sad", "wild")
    testContext.saveField(mood) {
      form =>
        val List(calm, sad, wild) = form.presets: @unchecked
        form.copy(presets = List(wild, calm, sad))
    }
    values.add(ids(asset), mood, Seq("sad", "calm", "wild"))

    valuesOf(asset) shouldBe List(
      "Field 1" -> List("https://example.com/9", "https://example.com/10"),
      "Field 2" -> List("0987-12-31", "2023-12-31", "2024-06-01"),
      "Field 3" -> List("wild", "calm", "sad"),
      "field 9" -> List("-20", "-3", "2", "2.5", "10"),
      "Field 10" -> List("Émile", "IMG 2", "img 10")
    )
  }

  test("A recycled asset keeps its values and has them after a restore, and a purge deletes them") {

    /**
     * Setup:
     *
     * Two assets, each with a value of its own and a Preset. Both are recycled. One is restored, and the other is purged.
     *
     * Assertions:
     *
     * Both have their values while they are in the Trash, and the restored one has them afterwards. No value is stored for the
     * purged one.
     */
    val List(restored, purged) = List.fill(2)(insert()): @unchecked
    val both = ids(restored, purged)
    values.add(both, fields.add("Client", CustomFieldType.Keyword).persistedId, Seq("Acme"))
    values.add(both, testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm"), Seq("calm"))
    val had = List("Client" -> List("Acme"), "Mood" -> List("calm"))

    testApp.service.library.recycleAssets(both)
    for (asset <- List(restored, purged)) valuesOf(asset) shouldBe had

    testApp.service.library.restoreRecycledAssets(ids(restored))
    testApp.service.purge.purgeSelectedAssets(ids(purged)) shouldBe 1
    eventually(isPurged(purged) shouldBe true)

    valuesOf(restored) shouldBe had
    testApp.txManager
      .asReadOnly {
        query("SELECT asset_id FROM custom_field_value WHERE repository_id = ?", testContext.repository.persistedId)
      }
      .map(_("asset_id")) shouldBe List.fill(2)(restored.persistedId)
  }

  test("Two values added to one asset at the same time are both kept") {

    /**
     * Setup:
     *
     * An asset, and a keyword field that takes several values, to which two transactions add calm and wild at the same time.
     *
     * Assertions:
     *
     * The second add waits for the first, and the asset has both values.
     */
    val asset = insert()
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId

    contend(
      first = values.add(ids(asset), mood, Seq("calm")) shouldBe 1,
      second = values.add(ids(asset), mood, Seq("wild")) shouldBe 1
    )

    valuesOf(asset) shouldBe List("Mood" -> List("calm", "wild"))
  }

  test("Of two values set at the same time in a field of one value, one is left") {

    /**
     * Setup:
     *
     * An asset, and three fields of one value: a number field, a text field and one with Presets. Two transactions set another
     * value in each at the same time.
     *
     * Assertions:
     *
     * The second waits for the first and replaces its value, so the asset has the second value alone.
     */
    val asset = insert()
    val single = List(
      fields.add("Rating", CustomFieldType.Number).persistedId,
      fields.add("Notes", CustomFieldType.Text).persistedId,
      testContext.addFieldWithPresets("Stars", CustomFieldType.Number, isMultiple = false, "1", "2")
    )

    for (fieldId <- single)
      contend(first = values.add(ids(asset), fieldId, Seq("1")): Unit, second = values.add(ids(asset), fieldId, Seq("2")): Unit)

    valuesOf(asset) shouldBe List("Notes" -> List("2"), "Rating" -> List("2"), "Stars" -> List("2"))
  }

  test("One new value given to two assets at the same time becomes one Preset") {

    /**
     * Setup:
     *
     * Two assets, and a keyword field with Presets. Two transactions give bright, which is no Preset, to one asset each at the
     * same time, and ask for it to become one.
     *
     * Assertions:
     *
     * The second add waits for the first and finds its Preset, so there is one, and both assets have it.
     */
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm")
    def add(asset: Asset, text: String): Unit = values.add(ids(asset), mood, Seq(text), addsPresets = true) shouldBe 1

    contend(first = add(one, "bright"), second = add(two, "Bright"))

    presetsOf(mood) shouldBe List("calm", "bright")
    for (asset <- List(one, two)) valuesOf(asset) shouldBe List("Mood" -> List("bright"))
  }

  test("When a value is added while its Preset or Custom field is deleted, the later of the two is refused") {

    /**
     * Setup:
     *
     * Four fields with the Preset calm and no value. While the transaction that deletes the Preset of one or the whole of another
     * is open, a second one adds calm to an asset. In the other two fields the add comes first, and the delete, of a Preset or a
     * field that no asset has a value in, second.
     *
     * Assertions:
     *
     * The second waits for the first. The add then finds no Preset, or no field, and leaves no value. The delete is refused with
     * the one asset that has the value by then, which keeps it.
     */
    def withCalm(name: String): String =
      testContext.addFieldWithPresets(name, CustomFieldType.Keyword, isMultiple = true, "calm")
    val asset = insert()
    def add(fieldId: String): Unit = values.add(ids(asset), fieldId, Seq("calm")): Unit
    def refusedWithOne(delete: => Unit): Unit = intercept[FieldAssetsChangedException](delete).assetCount shouldBe 1

    val losingPreset = withCalm("Preset first")
    contend(
      first = testContext.saveField(losingPreset)(deleting("calm")): Unit,
      second = intercept[ValidationException](add(losingPreset)): Unit)
    val lost = withCalm("Field first")
    contend(first = fields.delete(lost, confirmed = 0), second = intercept[NotFoundException](add(lost)): Unit)
    testContext.rowsOf(testContext.repository)("custom_field_value") shouldBe empty

    val keepingPreset = withCalm("Value before the Preset")
    contendOutside(add(keepingPreset)) {
      def save(): Unit = testContext.saveField(keepingPreset)(deleting("calm")): Unit
      // On SQLite the save begins once the add has ended, so it counts the asset rather than finding it unlocked
      if (testApp.dataSourceType == Const.DbEngineName.POSTGRES) refusedWithOne(save())
      else intercept[FieldLossException](save()).assetCounts shouldBe Map(0 -> 1)
    }
    val kept = withCalm("Value before the field")
    contend(first = add(kept), second = refusedWithOne(fields.delete(kept, confirmed = 0)))
    valuesOf(asset) shouldBe List("Value before the field" -> List("calm"), "Value before the Preset" -> List("calm"))
  }

  test("A value is added to more assets than a statement can have parameters", SkipCi) {

    /**
     * Setup:
     *
     * An asset and 66,000 copies of it, more than a PostgreSQL statement takes as parameters, all in one selection, and a field
     * of one value. All of it is in one transaction that is rolled back.
     *
     * Assertions:
     *
     * Each change of the selection changes every asset of it: a value added, another in its place, that one removed, and a field
     * cleared. A read finds the value of every asset, with as many statements as a read of one asset takes.
     */
    val asset = insert()
    val rating = fields.add("Rating", CustomFieldType.Number).persistedId

    atScale(seedCopies(asset.persistedId, copies = 66000, folders = 1)) {
      val all =
        query("SELECT id FROM asset WHERE repository_id = ?", testContext.repository.persistedId).map(_("id").toString).toSet
      all.size shouldBe 66001
      def statementsOf(assetIds: Set[String]): Int = {
        val before = RequestContext.readQueryCount.value
        values.getValues(assetIds).keySet shouldBe assetIds
        RequestContext.readQueryCount.value - before
      }

      values.add(all, rating, Seq("1")) shouldBe 66001
      values.add(all, rating, Seq("2")) shouldBe 66001
      statementsOf(all) shouldBe statementsOf(ids(asset))
      values.remove(all, rating, "2") shouldBe 66001
      values.add(all, rating, Seq("3")) shouldBe 66001
      values.clear(all, rating) shouldBe 66001
    }
  }
}
