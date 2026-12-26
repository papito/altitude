package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldLossException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.CustomFieldForm
import altitude.core.models.CustomFieldForm.Row
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldColor

/** The save of the whole dialog of a Custom field */
@DoNotDiscover class CustomFieldFormTests(override val testApp: Altitude) extends CustomFields {

  private val F = Api.Field.CustomField

  private def everyRow: Map[String, List[String]] = testContext.rowsOf(testContext.repository)

  private def give(asset: Asset, fieldId: String, texts: String*): Unit =
    values.add(Set(asset.persistedId), fieldId, texts): Unit

  /** A new keyword field that takes several values, with the Presets */
  private def mood(presets: String*): String =
    testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, presets*)

  /** The dialog as it opens over the field, with the state it was opened over */
  private def opened(fieldId: String): (CustomFieldForm, String) = {
    val edit = fields.openForEdit(fieldId)
    val rows = edit.presets.map((preset, _) => Row(preset.value.plain, presetId = preset.id))
    val field = edit.field
    (CustomFieldForm(field.name, field.color.map(_.dbValue), field.isMultiple, field.hasPresets, rows), edit.state)
  }

  private def errorsOf(save: => Any): Map[String, String] = intercept[ValidationException](save).errors.toMap

  test("One save of a Custom field's form makes every change in it") {

    /**
     * Setup:
     *
     * A field of several values with the Presets calm, wild, sad and bright. One asset has calm and sad, and another has wild.
     * The form gives it another name, a color and one value. It deletes sad, renames wild to sad and calm to wild, moves bright,
     * and adds joy as the first Preset.
     *
     * Assertions:
     *
     * The field and its Presets are as the form has them. Each asset has its renamed Preset, and the deleted one is gone. No row
     * of an asset is written.
     *
     * Edge cases:
     *
     * A save that turns Presets on makes Presets of the values that assets have, renamed and moved as the form has them. A value
     * that an asset got since the form showed them becomes a Preset after the others, or takes the place and the spelling of a
     * new row that equals it. One that turns Presets off leaves each asset its values. A new field is added with its Presets in
     * the order of the form.
     */
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val fieldId = mood("calm", "wild", "sad", "bright")
    give(one, fieldId, "calm", "sad")
    give(two, fieldId, "wild")
    age(one, two)
    val assetRows = everyRow("asset")
    val (form, state) = opened(fieldId)
    val List(calm, wild, sad, bright) = form.presets: @unchecked

    fields.saveForm(
      fieldId,
      state,
      CustomFieldForm(
        " Feeling ",
        Some("teal"),
        isMultiple = false,
        hasPresets = true,
        presets =
          List(Row("joy"), bright, calm.copy(text = "wild"), wild.copy(text = "sad"), sad.copy(isDeleted = true, confirmed = 1))
      )
    )

    val saved = fields.getAll.head
    (saved.name, saved.color, saved.isMultiple, saved.hasPresets) shouldBe ("Feeling", Some(FieldColor.Teal), false, true)
    presetsOf(fieldId) shouldBe List("joy", "bright", "wild", "sad")
    valuesOf(one) shouldBe List("Feeling" -> List("wild"))
    valuesOf(two) shouldBe List("Feeling" -> List("sad"))
    everyRow("asset") shouldBe assetRows

    val client = fields.add("Client", CustomFieldType.Keyword).persistedId
    give(one, client, "Acme", "Zenith")
    fields.getValuesInUse(client).map(_.plain) shouldBe List("Acme", "Zenith")
    val (plain, plainState) = opened(client)
    give(two, client, "Late", "Gamma")
    val withPresets = plain.copy(
      hasPresets = true,
      presets =
        List(Row("Zenith Ltd", valueInUse = Some("Zenith")), Row("gamma"), Row("Beta"), Row("Acme", valueInUse = Some("Acme"))))
    fields.saveForm(client, plainState, withPresets)
    presetsOf(client) shouldBe List("Zenith Ltd", "gamma", "Beta", "Acme", "Late")
    valuesOf(one).head shouldBe "Client" -> List("Zenith Ltd", "Acme")
    valuesOf(two).head shouldBe "Client" -> List("gamma", "Late")

    val (switched, switchedState) = opened(client)
    fields.saveForm(client, switchedState, switched.copy(hasPresets = false, confirmedUnused = 1))
    presetsOf(client) shouldBe empty
    valuesOf(one).head shouldBe "Client" -> List("Acme", "Zenith Ltd")

    val rating = fields.addForm(
      CustomFieldType.Number,
      CustomFieldForm("Rating", hasPresets = true, presets = List(Row("5"), Row("1.50"), Row("3"))))
    presetsOf(rating.persistedId) shouldBe List("5", "1.5", "3")
  }

  test("A Custom field's form with a refused part changes nothing and names that part") {

    /**
     * Setup:
     *
     * A field of several values with the Presets calm, wild and sad, two of which an asset has, and a second field named Client.
     * Each case is a form that renames the field and has one part that is refused.
     *
     * Assertions:
     *
     * A name that is blank or too long, a Preset that is blank, a Preset that equals an earlier one of the form in another
     * spelling, and one value while an asset has two are each refused at their own part, a Preset by its place. A name that
     * another field has is refused as a duplicate. Nothing changes, also where a Preset is added by the same form.
     *
     * Edge cases:
     *
     * Several refused parts are all named at once. A new field with a refused Preset is not added. A Preset of another field is
     * not found.
     */
    val asset = insert()
    val fieldId = mood("calm", "wild", "sad")
    give(asset, fieldId, "calm", "wild")
    fields.add("Client", CustomFieldType.Text)
    val other = testContext.addFieldWithPresets("Client type", CustomFieldType.Keyword, isMultiple = true, "agency")
    val foreign = Row("agency", presetId = fields.getPresets(other).head.id, isDeleted = true)
    val (stored, state) = opened(fieldId)
    val form = stored.copy(name = "Feeling", presets = stored.presets :+ Row("joy"))
    def withThird(text: String): CustomFieldForm =
      form.copy(presets = form.presets.updated(2, form.presets(2).copy(text = text)))
    val before = everyRow

    val cases = List(
      form.copy(name = " ") -> Map(F.NAME -> Const.Msg.Err.VALUE_REQUIRED),
      form.copy(name = "x" * 81) -> Map(F.NAME -> Const.Msg.Err.VALUE_TOO_LONG.format(80)),
      withThird(" ") -> Map(F.presetAt(2) -> Const.Msg.Err.VALUE_REQUIRED),
      withThird("Calm") -> Map(F.presetAt(2) -> Const.Msg.Err.PRESET_REPEATED),
      form.copy(isMultiple = false) ->
        Map(F.IS_MULTIPLE -> Const.Msg.Err.FIELD_HAS_SEVERAL_VALUES.format("1 asset has")),
      withThird("WILD").copy(name = "") ->
        Map(F.NAME -> Const.Msg.Err.VALUE_REQUIRED, F.presetAt(2) -> Const.Msg.Err.PRESET_REPEATED)
    )
    for ((refused, errors) <- cases) withClue(s"$errors: ") {
      errorsOf(fields.saveForm(fieldId, state, refused)) shouldBe errors
    }
    intercept[DuplicateException](fields.saveForm(fieldId, state, form.copy(name = "client")))
    errorsOf(
      fields.addForm(
        CustomFieldType.Number,
        CustomFieldForm("Rating", hasPresets = true, presets = List(Row("1"), Row("one"))))).keySet shouldBe Set(F.presetAt(1))

    intercept[NotFoundException](fields.saveForm(fieldId, state, form.copy(presets = form.presets :+ foreign)))

    everyRow shouldBe before
  }

  test("A Custom field's form that was opened before another change of the field is refused") {

    /**
     * Setup:
     *
     * A field with the Presets calm and wild, and its form opened before each of these changes: another name, another color,
     * several values to one, a new Preset, a renamed one, another order, a deleted one, and Presets turned off.
     *
     * Assertions:
     *
     * Each save is refused, and changes nothing.
     *
     * Edge cases:
     *
     * A value that is given to an asset is no change of the field: the form is saved.
     */
    val fieldId = mood("calm", "wild")
    def idOf(preset: String): String = fields.getPresets(fieldId).find(_.value.plain == preset).get.persistedId
    val changes = List[(String, () => Any)](
      "name" -> (() => fields.rename(fieldId, "Feeling")),
      "color" -> (() => fields.recolor(fieldId, Some("red"))),
      "one value" -> (() => fields.setMultiple(fieldId, isMultiple = false)),
      "new Preset" -> (() => fields.addPreset(fieldId, "sad")),
      "renamed Preset" -> (() => fields.changePreset(fieldId, idOf("sad"), "joy")),
      "order" -> (() => fields.reorderPresets(fieldId, fields.getPresets(fieldId).map(_.persistedId).reverse)),
      "deleted Preset" -> (() => fields.deletePreset(fieldId, idOf("joy"), confirmed = 0)),
      "no Presets" -> (() => fields.turnPresetsOff(fieldId, confirmed = 2))
    )
    for ((name, change) <- changes) withClue(s"$name: ") {
      val (form, state) = opened(fieldId)
      change()
      val before = everyRow
      errorsOf(fields.saveForm(fieldId, state, form.copy(name = "Atmosphere"))) shouldBe
        Map(F.OPENED_STATE -> Const.Msg.Err.FIELD_CHANGED)
      everyRow shouldBe before
    }

    val (form, state) = opened(fieldId)
    give(insert(), fieldId, "calm")
    fields.saveForm(fieldId, state, form.copy(name = "Atmosphere")).name shouldBe "Atmosphere"
  }

  test("A Custom field's form that would lose something unconfirmed is refused with the current numbers") {

    /**
     * Setup:
     *
     * A field with five Presets: two assets have calm, one has wild, and none has the others. One form deletes calm, wild and
     * sad. Another turns Presets off.
     *
     * Assertions:
     *
     * With nothing or a wrong number confirmed, each is refused with what would be lost: the number of assets for calm and for
     * wild, each by its place in the form, and three unused Presets. Nothing changes. With those numbers confirmed, both are
     * saved.
     *
     * Edge cases:
     *
     * Sad is not among what would be lost, as no asset has it. A form that deletes it alone is saved with nothing confirmed.
     */
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val fieldId = mood("calm", "wild", "sad", "joy", "bright")
    give(one, fieldId, "calm", "wild")
    give(two, fieldId, "calm")

    val (form, state) = opened(fieldId)
    def deleting(confirmed: Int*): CustomFieldForm =
      form.copy(presets = form.presets.zipWithIndex.map {
        (row, place) => if (place < 3) row.copy(isDeleted = true, confirmed = confirmed(place)) else row
      })
    def turningOff(confirmed: Int): CustomFieldForm = form.copy(hasPresets = false, confirmedUnused = confirmed)
    val before = everyRow

    for (confirmed <- List(List(0, 0, 0), List(2, 0, 0), List(1, 1, 0))) withClue(s"$confirmed: ") {
      val lost = intercept[FieldLossException](fields.saveForm(fieldId, state, deleting(confirmed*)))
      (lost.assetCounts, lost.unusedPresets) shouldBe (Map(0 -> 2, 1 -> 1), 0)
    }
    for (confirmed <- List(0, 2)) withClue(s"$confirmed: ") {
      val lost = intercept[FieldLossException](fields.saveForm(fieldId, state, turningOff(confirmed)))
      (lost.assetCounts, lost.unusedPresets) shouldBe (Map.empty, 3)
    }
    everyRow shouldBe before

    fields.saveForm(fieldId, state, deleting(2, 1, 0))
    presetsOf(fieldId) shouldBe List("joy", "bright")
    valuesOf(one) shouldBe empty

    val (rest, restState) = opened(fieldId)
    fields.saveForm(fieldId, restState, rest.copy(presets = List(rest.presets.head.copy(isDeleted = true), rest.presets(1))))
    val (last, lastState) = opened(fieldId)
    fields.saveForm(fieldId, lastState, last.copy(hasPresets = false, confirmedUnused = 1)).hasPresets shouldBe false
  }
}
