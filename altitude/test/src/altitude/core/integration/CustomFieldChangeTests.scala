package altitude.core.integration

import altitude.test.StatementCall
import java.nio.file.Files
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldAssetsChangedException
import altitude.core.FieldLossException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.models.Asset
import altitude.core.models.CustomFieldForm
import altitude.core.models.CustomFieldForm.Row
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldValue

/** What a change of a Custom field or of its Presets does to the values that assets have */
@DoNotDiscover class CustomFieldChangeTests(override val testApp: Altitude) extends ExternalDirectories with CustomFields {

  private def ids(assets: Asset*): Set[String] = assets.map(_.persistedId).toSet

  private def everyRow: Map[String, List[String]] = testContext.rowsOf(testContext.repository)

  /** All rows but those of the fields, whose own row every save writes */
  private def rowsBesideFields: Map[String, List[String]] = everyRow - "custom_field"

  private def rows(table: String): List[String] = everyRow(table)

  /** The rows of the assets and of the values that they have */
  private def stored: List[List[String]] = List("asset", "custom_field_value").map(rows)

  /** The ID of a new keyword field that takes several values, with the Presets calm and wild */
  private def mood(): String =
    testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm", "wild")

  private def turningOn(form: CustomFieldForm): CustomFieldForm = form.copy(hasPresets = true)

  private def turningOff(confirmed: Int)(form: CustomFieldForm): CustomFieldForm =
    form.copy(hasPresets = false, confirmedUnused = confirmed)

  /** How many values in the field name no Preset, on assets in any state */
  private def ownValues(fieldId: String): Int =
    testApp.txManager.asReadOnly {
      query("SELECT asset_id FROM custom_field_value WHERE field_id = ? AND preset_id IS NULL", fieldId).size
    }

  private def markForPurging(asset: Asset): Unit =
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_recycled = ?, is_purged = ? WHERE id = ?", true, true, asset.persistedId)
    }

  /**
   * Four new assets, which `give` gives values. Then they are, in this order, a live one, one in the Trash, a Recoverable one and
   * one that is marked for purging.
   */
  private def inEveryState(give: List[Asset] => Unit): List[Asset] = {
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val removed = assetAt(archive, "1.png")
    val List(live, trashed, purging) = List.fill(3)(insert()): @unchecked
    val all = List(live, trashed, removed, purging)
    give(all)
    testApp.service.library.recycleAssets(ids(trashed))
    markForPurging(purging)
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    keptOf(removed.persistedId).isRecoverable shouldBe true
    all
  }

  test("A renamed Preset reads back on every asset that has it, with no asset written") {

    /**
     * Setup:
     *
     * Two assets with the Preset calm, one of them with the Preset wild too. Calm is renamed to peaceful.
     *
     * Assertions:
     *
     * Both assets have peaceful in the place of calm, and wild stays. No row of an asset or of a value is written, so no Date
     * Updated moves.
     *
     * Edge cases:
     *
     * A rename to wild, in another spelling, is refused, and the values stay.
     */
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val fieldId = mood()
    values.add(ids(one, two), fieldId, Seq("calm"))
    values.add(ids(two), fieldId, Seq("wild"))
    age(one, two)
    val before = stored

    testContext.saveField(fieldId)(renaming("calm", "peaceful"))
    intercept[ValidationException](testContext.saveField(fieldId)(renaming("peaceful", "Wild")))

    valuesOf(one) shouldBe List("Mood" -> List("peaceful"))
    valuesOf(two) shouldBe List("Mood" -> List("peaceful", "wild"))
    stored shouldBe before
  }

  test("A deleted Preset is taken from its assets, and their other values stay") {

    /**
     * Setup:
     *
     * Three assets: one with the Presets calm and wild and a value in another field, one in the Trash with calm, and one with
     * wild. Calm is deleted.
     *
     * Assertions:
     *
     * Two assets are counted for each Preset. Afterwards no asset has calm, in the Trash or not, and all other values stay. Wild
     * is the one Preset left. No row of an asset is written.
     *
     * Edge cases:
     *
     * Calm can no longer be added to an asset.
     */
    val List(both, trashed, other) = List.fill(3)(insert()): @unchecked
    val fieldId = mood()
    values.add(ids(both, trashed), fieldId, Seq("calm"))
    values.add(ids(both, other), fieldId, Seq("wild"))
    values.add(ids(both), fields.add("Client", CustomFieldType.Keyword).persistedId, Seq("Acme"))
    testApp.service.library.recycleAssets(ids(trashed))
    age(both, trashed, other)
    val before = rows("asset")

    fields.openForEdit(fieldId).presets.map((_, count) => count) shouldBe List(2, 2)
    testContext.saveField(fieldId)(deleting("calm", confirmed = 2))

    valuesOf(both) shouldBe List("Client" -> List("Acme"), "Mood" -> List("wild"))
    valuesOf(trashed) shouldBe empty
    valuesOf(other) shouldBe List("Mood" -> List("wild"))
    presetsOf(fieldId) shouldBe List("wild")
    rows("asset") shouldBe before
    intercept[ValidationException](values.add(ids(other), fieldId, Seq("calm")))
  }

  test("A deleted Custom field takes its Presets and values with it, and its name is free again") {

    /**
     * Setup:
     *
     * Two assets, both with both Presets of a field, and one of them with a value in each of two other fields, one of which has a
     * Preset. The first field is deleted, and then the field with values of the assets' own.
     *
     * Assertions:
     *
     * Two assets are counted for the first field, and one for the second. Each delete takes the field, its Presets and its
     * values, and leaves the others. No row of an asset is written. A new field can have the name of the first, and no asset has
     * a value in it.
     */
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val fieldId = mood()
    val client = fields.add("Client", CustomFieldType.Keyword).persistedId
    val rating = testContext.addFieldWithPresets("Rating", CustomFieldType.Number, isMultiple = false, "5")
    values.add(ids(one, two), fieldId, Seq("calm", "wild"))
    values.add(ids(one), client, Seq("Acme", "Zenith"))
    values.add(ids(one), rating, Seq("5"))
    age(one, two)
    val before = rows("asset")

    fields.countAssets(fieldId) shouldBe 2
    fields.delete(fieldId, confirmed = 2)
    valuesOf(one) shouldBe List("Client" -> List("Acme", "Zenith"), "Rating" -> List("5"))
    valuesOf(two) shouldBe empty

    fields.countAssets(client) shouldBe 1
    fields.delete(client, confirmed = 1)
    valuesOf(one) shouldBe List("Rating" -> List("5"))

    fields.getAll.map(_.persistedId) shouldBe List(rating)
    rows("custom_field_preset") should have size 1
    rows("custom_field_value") should have size 1
    rows("asset") shouldBe before
    fields.add("Mood", CustomFieldType.Text)
    valuesOf(one) shouldBe List("Rating" -> List("5"))
  }

  test("A delete that confirms a wrong number of assets is refused with the right one") {

    /**
     * Setup:
     *
     * A field in which four assets have the Preset calm: a live one, one in the Trash, a Recoverable one, and one that is marked
     * for purging.
     *
     * Assertions:
     *
     * Three assets are counted for the field and for the Preset, all but the one that is being purged. A delete of either that
     * confirms fewer or more is refused with three, and changes no row. One that confirms three leaves no value.
     *
     * Edge cases:
     *
     * An unknown field is not found, by the count, by the delete or by a save of its form. An unknown Preset and one of another
     * field are not found by the save that deletes them.
     */
    val fieldId = mood()
    inEveryState(assets => values.add(ids(assets*), fieldId, Seq("calm")): Unit)

    fields.countAssets(fieldId) shouldBe 3
    fields.openForEdit(fieldId).presets.map((_, count) => count) shouldBe List(3, 0)
    val before = everyRow
    for (confirmed <- List(2, 4)) withClue(s"$confirmed: ") {
      intercept[FieldAssetsChangedException](fields.delete(fieldId, confirmed)).assetCount shouldBe 3
      intercept[FieldLossException](testContext.saveField(fieldId)(deleting("calm", confirmed))).assetCounts shouldBe Map(0 -> 3)
    }

    val other = fields.add("Client", CustomFieldType.Keyword, hasPresets = true).persistedId
    val calm = testContext.getPresets(fieldId).head.persistedId
    for ((ofField, preset) <- List((fieldId, "unknown"), (other, calm))) withClue(s"$ofField, $preset: ") {
      val deleted = Row("calm", presetId = Some(preset), isDeleted = true)
      intercept[NotFoundException](testContext.saveField(ofField)(form => form.copy(presets = form.presets :+ deleted)))
    }
    intercept[NotFoundException](fields.saveForm("unknown", openedState = "", CustomFieldForm("Mood")))
    intercept[NotFoundException](fields.countAssets("unknown"))
    intercept[NotFoundException](fields.delete("unknown", confirmed = 0))
    fields.delete(other, confirmed = 0)
    everyRow shouldBe before

    fields.delete(fieldId, confirmed = 3)
    rows("custom_field_value") shouldBe empty
  }

  test("A Custom field that loses its last Preset takes no value until it gets another or stops using them") {

    /**
     * Setup:
     *
     * An asset with calm, the one Preset of a field. The Preset is deleted.
     *
     * Assertions:
     *
     * The field still uses Presets. An add of calm or of another value is refused, and the asset has none.
     *
     * Edge cases:
     *
     * Once wild is added as a Preset, the asset can be given it, and still not calm. Once wild is deleted too and Presets are
     * turned off, the asset can be given calm.
     */
    val asset = insert()
    val fieldId = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm")
    values.add(ids(asset), fieldId, Seq("calm"))

    testContext.saveField(fieldId)(deleting("calm", confirmed = 1))

    fields.getAll.map(_.hasPresets) shouldBe List(true)
    for (text <- List("calm", "wild")) intercept[ValidationException](values.add(ids(asset), fieldId, Seq(text)))
    valuesOf(asset) shouldBe empty

    fields.addPreset(fieldId, "wild")
    values.add(ids(asset), fieldId, Seq("wild")) shouldBe 1
    intercept[ValidationException](values.add(ids(asset), fieldId, Seq("calm")))
    valuesOf(asset) shouldBe List("Mood" -> List("wild"))

    testContext.saveField(fieldId)(deleting("wild", confirmed = 1))
    testContext.saveField(fieldId)(turningOff(confirmed = 0))
    values.add(ids(asset), fieldId, Seq("calm")) shouldBe 1
    valuesOf(asset) shouldBe List("Mood" -> List("calm"))
  }

  test("The values of a Custom field become its Presets, in natural order, and no asset loses one") {

    /**
     * Setup:
     *
     * For each of the types keyword, date and number, a field of several values and four assets, one of them in the Trash and one
     * marked for purging. Some have the same value, in different spellings where the type has them. Another field has a value of
     * the first asset's own.
     *
     * Assertions:
     *
     * Once Presets are turned on, each value is one Preset, and they are in natural order. A keyword is spelled as most of its
     * assets had it. Each asset has the values that it had, all of them as Presets, those of the one marked for purging too. No
     * row of an asset is written, and the other field stays as it is.
     *
     * Edge cases:
     *
     * Of two spellings that equally many assets have, the first in natural order is kept. Saved once more, only the field's own
     * row is written.
     */
    val assets = List.fill(4)(insert())
    val List(first, _, trashed, purging) = assets: @unchecked
    values.add(ids(first), fields.add("Client", CustomFieldType.Keyword).persistedId, Seq("Acme"))
    val cases = List(
      (
        CustomFieldType.Keyword,
        List(List("Take 10", "Calm"), List("calm", "Wild"), List("wild", "take 9"), List("calm")),
        List("calm", "take 9", "Take 10", "wild")),
      (
        CustomFieldType.Date,
        List(List("2024-06-01", "0987-01-31"), List("2024-06-01"), List("1999-12-31"), List("2023-12-31")),
        List("0987-01-31", "1999-12-31", "2023-12-31", "2024-06-01")),
      (
        CustomFieldType.Number,
        List(List("10", "4.5"), List("+04.50"), List("-3", "9"), List("0.00001")),
        List("-3", "0.00001", "4.5", "9", "10"))
    )
    val filled = cases.map {
      (fieldType, ofAssets, expected) =>
        val fieldId = fields.add(fieldType.dbValue, fieldType, isMultiple = Some(true)).persistedId
        for ((asset, texts) <- assets.zip(ofAssets)) values.add(ids(asset), fieldId, texts)
        (fieldType, fieldId, ofAssets, expected)
    }
    testApp.service.library.recycleAssets(ids(trashed))
    markForPurging(purging)
    age(assets*)
    val before = rows("asset")

    for ((fieldType, fieldId, ofAssets, expected) <- filled) withClue(s"$fieldType: ") {
      testContext.saveField(fieldId)(turningOn).hasPresets shouldBe true

      presetsOf(fieldId) shouldBe expected
      for ((asset, texts) <- assets.zip(ofAssets) if asset != purging) {
        val had = texts.map(FieldValue.read(fieldType, _).key)
        val has = readOf(asset).filter(_.field.persistedId == fieldId).flatMap(_.values)
        has.map(_.value.key) shouldBe expected.map(FieldValue.read(fieldType, _).key).filter(had.contains)
        has.flatMap(_.presetId) should have size had.size
      }
      ownValues(fieldId) shouldBe 0
      val once = rowsBesideFields
      testContext.saveField(fieldId)(turningOn)
      rowsBesideFields shouldBe once
    }
    rows("asset") shouldBe before
    readOf(first).find(_.field.name == "Client").get.values.map(_.presetId) shouldBe List(None)
  }

  test("With Presets turned off, every asset keeps its values and the Custom field takes any value again") {

    /**
     * Setup:
     *
     * For each type that can have Presets, a field of several values that has three Presets, not in natural order. One asset has
     * two of them, and one in the Trash has one.
     *
     * Assertions:
     *
     * Once Presets are turned off, the field has none, and each asset has its values as its own, in natural order. No row of an
     * asset is written. The first asset can be given a new value.
     *
     * Edge cases:
     *
     * Another spelling of a value that the asset has is not added. Saved once more, only the field's own row is written. A text
     * and a boolean field refuse to use Presets.
     */
    val cases = List(
      (CustomFieldType.Keyword, List("Wild", "calm", "sad"), "wild", "bright"),
      (CustomFieldType.Date, List("2024-06-01", "0987-01-31", "2000-02-29"), " 2024-06-01", "2025-01-01"),
      (CustomFieldType.Number, List("10", "4.5", "-3"), "10.0", "123456789012345"),
      (CustomFieldType.Url, List("https://b.org/é", "http://a.org", "https://c.org"), "HTTPS://B.org/é", "https://d.org")
    )
    for ((fieldType, presets, again, another) <- cases) withClue(s"$fieldType: ") {
      val List(one, trashed) = List.fill(2)(insert()): @unchecked
      val name = fieldType.dbValue
      val fieldId = testContext.addFieldWithPresets(name, fieldType, isMultiple = true, presets*)
      values.add(ids(one), fieldId, presets.take(2))
      values.add(ids(trashed), fieldId, presets.take(1))
      testApp.service.library.recycleAssets(ids(trashed))
      age(one, trashed)
      val before = rows("asset")

      testContext.saveField(fieldId)(turningOff(confirmed = 1)).hasPresets shouldBe false

      presetsOf(fieldId) shouldBe empty
      valuesOf(one) shouldBe List(name -> presets.take(2).reverse)
      valuesOf(trashed) shouldBe List(name -> presets.take(1))
      ownValues(fieldId) shouldBe 3
      rows("asset") shouldBe before
      values.add(ids(one), fieldId, Seq(again)) shouldBe 0
      values.add(ids(one), fieldId, Seq(another)) shouldBe 1

      val once = rowsBesideFields
      testContext.saveField(fieldId)(turningOff(confirmed = 1))
      rowsBesideFields shouldBe once
    }

    for (fieldType <- List(CustomFieldType.Text, CustomFieldType.Boolean))
      intercept[ValidationException](testContext.saveField(fields.add(fieldType.dbValue, fieldType).persistedId)(turningOn))
  }

  test("Turning Presets off with a wrong number of unused ones confirmed is refused with the right number") {

    /**
     * Setup:
     *
     * A field with five Presets. A live asset, one in the Trash, a Recoverable one and one that is marked for purging have one
     * each, and no asset has the fifth.
     *
     * Assertions:
     *
     * Turning Presets off is refused where fewer or more than two are confirmed, and changes no row. The two unused ones are the
     * fifth and that of the asset that is being purged. Once two are confirmed, the field has no Presets.
     *
     * Edge cases:
     *
     * A field that does not use Presets stays as it is whatever number is confirmed.
     */
    val presets = List("calm", "wild", "sad", "bright", "dark")
    val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, presets*)
    inEveryState(assets => for ((asset, preset) <- assets.zip(presets)) values.add(ids(asset), mood, Seq(preset)))

    val before = everyRow
    for (confirmed <- List(1, 3)) withClue(s"$confirmed: ") {
      intercept[FieldLossException](testContext.saveField(mood)(turningOff(confirmed))).unusedPresets shouldBe 2
    }
    everyRow shouldBe before

    testContext.saveField(mood)(turningOff(confirmed = 2))
    presetsOf(mood) shouldBe empty
    ownValues(mood) shouldBe 4

    val off = rowsBesideFields
    testContext.saveField(mood)(turningOff(confirmed = 9)).hasPresets shouldBe false
    rowsBesideFields shouldBe off
  }

  test("Presets are not turned off over one that is added meanwhile") {

    /**
     * Setup:
     *
     * A field with the Presets calm and wild, which no asset has, and its open form. One transaction adds the Preset sad.
     * Meanwhile a second one saves the form with Presets turned off, and confirms the two that it showed.
     *
     * Assertions:
     *
     * The second waits, and is refused as the field has changed. The field keeps its three Presets.
     */
    val fieldId = mood()
    val (form, state) = testContext.openedForm(fieldId)

    contend(
      first = fields.addPreset(fieldId, "sad"): Unit,
      second = {
        val refused = intercept[ValidationException](fields.saveForm(fieldId, state, turningOff(confirmed = 2)(form)))
        refused.errors.keySet shouldBe Set(Api.Field.CustomField.OPENED_STATE)
      }
    )

    presetsOf(fieldId) shouldBe List("calm", "wild", "sad")
  }

  test("PostgreSQL gathers statistics of the Presets before it links the values to them, where there are many") {

    /**
     * Setup:
     *
     * An asset with 101 values in one field, and with three in another.
     *
     * Assertions:
     *
     * As Presets are turned on for the first field, PostgreSQL gathers the statistics after it has added the Presets and before
     * it links the values to them.
     *
     * Edge cases:
     *
     * It gathers none for the second field, which has few. SQLite gathers none for either.
     */
    val asset = insert()
    def statementsFor(name: String, count: Int): Seq[String] = {
      val fieldId = fields.add(name, CustomFieldType.Keyword).persistedId
      values.add(ids(asset), fieldId, (1 to count).map(number => s"value $number"))
      testApp.txManager.withTransaction {
        StatementCall.during(testContext.saveField(fieldId)(turningOn)).filter(_.isRun).map(_.sql.trim)
      }
    }
    val List(adds, gathers, links) =
      List("INSERT INTO custom_field_preset", "ANALYZE custom_field_preset", "UPDATE custom_field_value"): @unchecked
    def steps(statements: Seq[String]): Seq[String] =
      statements.flatMap(sql => List(adds, gathers, links).find(sql.startsWith))

    val isPostgres = testApp.dataSourceType == Const.DbEngineName.POSTGRES
    steps(statementsFor("Keywords", 101)) shouldBe (if (isPostgres) List(adds, gathers, links) else List(adds, links))
    steps(statementsFor("Mood", 3)) shouldBe List(adds, links)
  }

  test("A Custom field goes from several values to one only while no asset has two") {

    /**
     * Setup:
     *
     * A field of several values in which five assets have Presets: a live one, one in the Trash, a Recoverable one and one that
     * is marked for purging have two each, and another live one has one. A second field, of the assets' own values, in which the
     * first asset has one value and the one marked for purging has two.
     *
     * Assertions:
     *
     * The change of the first field to one value is refused, and nothing changes. The refusal counts three assets: those that
     * have two values, without the one marked for purging. Once one of the Presets is deleted, no asset has two, and the field
     * goes to one value. The second field goes to one at once. A new value then replaces the one that an asset has. Back at
     * several values, a new one joins it. No change of a field writes the row of an asset or of a value.
     *
     * Edge cases:
     *
     * A save that leaves the number of values as it is writes only the field's own row. A text and a boolean field are refused
     * several values.
     */
    val fieldId = mood()
    val client = fields.add("Client", CustomFieldType.Keyword).persistedId
    val live = inEveryState {
      assets =>
        values.add(ids(assets*), fieldId, Seq("calm", "wild"))
        values.add(ids(assets.head), client, Seq("Acme"))
        values.add(ids(assets.last), client, Seq("Acme", "Zenith")): Unit
    }.head
    val single = insert()
    values.add(ids(single), fieldId, Seq("wild"))
    age(live, single)

    val before = rowsBesideFields
    intercept[ValidationException](testContext.saveField(fieldId)(_.copy(isMultiple = false))).errors.toMap shouldBe
      Map(Api.Field.CustomField.IS_MULTIPLE -> Const.Msg.Err.FIELD_HAS_SEVERAL_VALUES.format("3 assets have"))
    testContext.saveField(fieldId)(_.copy(isMultiple = true)).isMultiple shouldBe true
    rowsBesideFields shouldBe before

    testContext.saveField(fieldId)(deleting("calm", confirmed = 3))
    val narrowed = stored
    for (id <- List(fieldId, client)) testContext.saveField(id)(_.copy(isMultiple = false)).isMultiple shouldBe false
    fields.getAll.map(_.isMultiple) shouldBe List(false, false)
    stored shouldBe narrowed
    val once = rowsBesideFields
    testContext.saveField(client)(_.copy(isMultiple = false))
    rowsBesideFields shouldBe once

    values.add(ids(live), client, Seq("Zenith"))
    valuesOf(live) shouldBe List("Client" -> List("Zenith"), "Mood" -> List("wild"))
    age(live)
    val replaced = stored
    testContext.saveField(client)(_.copy(isMultiple = true)).isMultiple shouldBe true
    stored shouldBe replaced
    values.add(ids(live), client, Seq("Acme"))
    valuesOf(live) shouldBe List("Client" -> List("Acme", "Zenith"), "Mood" -> List("wild"))

    for (fieldType <- List(CustomFieldType.Text, CustomFieldType.Boolean))
      intercept[ValidationException] {
        testContext.saveField(fields.add(fieldType.dbValue, fieldType).persistedId)(_.copy(isMultiple = true))
      }
  }

  test("A value that is added while Presets are being turned on is a Preset or is refused") {

    /**
     * Setup:
     *
     * An asset with the value calm in a field, and another with none. Presets are turned on, and meanwhile the second asset is
     * given calm in another spelling, and then wild. In a second field like it, the second asset is first given wild, and Presets
     * are turned on before that is committed.
     *
     * Assertions:
     *
     * The add waits. Calm is then the Preset, and wild is refused. In the second field, turning Presets on waits. On PostgreSQL
     * it is refused, as it has not locked the second asset, and the field still takes any value. On SQLite wild is a Preset.
     *
     * Edge cases:
     *
     * In neither field is a value left without a Preset while the field uses them.
     */
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val List(mood, feeling) = List("Mood", "Feeling").map(fields.add(_, CustomFieldType.Keyword).persistedId): @unchecked
    for (fieldId <- List(mood, feeling)) values.add(ids(one), fieldId, Seq("calm"))

    contend(
      first = testContext.saveField(mood)(turningOn): Unit,
      second = {
        values.add(ids(two), mood, Seq("Calm")) shouldBe 1
        intercept[ValidationException](values.add(ids(two), mood, Seq("wild"))): Unit
      }
    )
    presetsOf(mood) shouldBe List("calm")
    valuesOf(two) shouldBe List("Mood" -> List("calm"))
    ownValues(mood) shouldBe 0

    val isPostgres = testApp.dataSourceType == Const.DbEngineName.POSTGRES
    contend(
      first = values.add(ids(two), feeling, Seq("wild")): Unit,
      second =
        if (isPostgres) intercept[FieldAssetsChangedException](testContext.saveField(feeling)(turningOn)).assetCount shouldBe 2
        else testContext.saveField(feeling)(turningOn): Unit
    )
    ownValues(feeling) shouldBe (if (isPostgres) 2 else 0)
    presetsOf(feeling) shouldBe (if (isPostgres) Nil else List("calm", "wild"))
  }

  test("No asset has two values when one is added while the Custom field goes from several to one") {

    /**
     * Setup:
     *
     * An asset with the value calm in each of two fields of several values. The first field goes to one value, and meanwhile the
     * asset is given wild in it. In the second field the asset is first given wild, and the field goes to one value before that
     * is committed.
     *
     * Assertions:
     *
     * The add waits, and wild then replaces calm. In the second field the change waits, and is refused, as the asset has two
     * values by then.
     */
    val asset = insert()
    val List(mood, feeling) = List("Mood", "Feeling").map(fields.add(_, CustomFieldType.Keyword).persistedId): @unchecked
    for (fieldId <- List(mood, feeling)) values.add(ids(asset), fieldId, Seq("calm"))

    contend(
      first = testContext.saveField(mood)(_.copy(isMultiple = false)): Unit,
      second = {
        values.add(ids(asset), mood, Seq("wild"))
        valuesOf(asset) should contain("Mood" -> List("wild")): Unit
      }
    )
    contendOutside(values.add(ids(asset), feeling, Seq("wild")): Unit) {
      intercept[ValidationException](testContext.saveField(feeling)(_.copy(isMultiple = false))): Unit
    }

    fields.getAll.map(field => field.name -> field.isMultiple) shouldBe List("Feeling" -> true, "Mood" -> false)
    valuesOf(asset) shouldBe List("Feeling" -> List("calm", "wild"), "Mood" -> List("wild"))
  }

  test("A delete is refused where another asset has the value by the time it holds the locks") {

    /**
     * Setup:
     *
     * An asset with a value in a field. One transaction takes the value from it and gives it to another asset. Meanwhile a second
     * one deletes the field, and confirms the one asset that it was shown.
     *
     * Assertions:
     *
     * The delete waits, and is refused although the number is still one, as it has not locked the other asset. The value stays.
     */
    // On SQLite the delete begins once the first transaction has ended, so it reads the other asset alone
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val List(one, two) = List.fill(2)(insert()): @unchecked
    val client = fields.add("Client", CustomFieldType.Keyword).persistedId
    values.add(ids(one), client, Seq("Acme"))

    contend(
      first = {
        values.clear(ids(one), client)
        values.add(ids(two), client, Seq("Acme")): Unit
      },
      second = intercept[FieldAssetsChangedException](fields.delete(client, confirmed = 1)).assetCount shouldBe 1
    )

    valuesOf(two) shouldBe List("Client" -> List("Acme"))
  }

  test("A delete of a Custom field or a Preset locks the assets that have a value in it before the field") {

    /**
     * Setup:
     *
     * An asset that is marked for purging has the Preset calm of a field. Its row is held as the last step of its purge holds it
     * before it deletes the values. Meanwhile the Preset is deleted, and then the field.
     *
     * Assertions:
     *
     * Each delete waits for the asset and does not hold the field yet: another transaction can lock the field before the asset is
     * let go. So no delete waits for the asset while it holds values that a purge waits for.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val asset = insert()
    val fieldId = mood()
    values.add(ids(asset), fieldId, Seq("calm", "wild"))
    markForPurging(asset)

    val deletes = List[() => Unit](
      () => testContext.saveField(fieldId)(deleting("calm")): Unit,
      () => fields.delete(fieldId, confirmed = 0)
    )
    for (delete <- deletes)
      whileHolding(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", asset.persistedId): Unit)(
        delete,
        ends(testApp.DAO.customField.lockWithKey(fieldId): Unit)
      )

    fields.getAll shouldBe empty
    rows("custom_field_value") shouldBe empty
  }
}
