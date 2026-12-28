package altitude.core.integration

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.util.Random

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.DuplicateException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldForm.Row
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldColor
import altitude.core.models.FieldValue

@DoNotDiscover class CustomFieldServiceTests(override val testApp: Altitude) extends CustomFields {

  /** The ID of a new field that uses Presets */
  private def fieldWithPresets(name: String, fieldType: CustomFieldType = CustomFieldType.Keyword): String =
    fields.add(name, fieldType, hasPresets = true).persistedId

  test("A new Custom field reads back with its options, or with the defaults of its type") {

    /**
     * Setup:
     *
     * A field of each type added with a name alone, and a number field added with a color, several values and Presets.
     *
     * Assertions:
     *
     * Each field is listed as it was added. Those with a name alone have no color and no Presets, and only the keyword field
     * takes several values. The number field has the options it was given.
     */
    val plain = CustomFieldType.values.toList.map(fieldType => fieldType -> fields.add(fieldType.dbValue, fieldType).persistedId)
    val rated = fields.add("Rating", CustomFieldType.Number, Some("teal"), isMultiple = Some(true), hasPresets = true).persistedId

    val listed = fields.getAll.map(field => field.persistedId -> field).toMap
    def optionsOf(field: CustomField) = (field.name, field.fieldType, field.color, field.isMultiple, field.hasPresets)

    listed should have size (plain.size + 1)
    for ((fieldType, id) <- plain) withClue(s"$fieldType: ") {
      optionsOf(listed(id)) shouldBe (fieldType.dbValue, fieldType, None, fieldType == CustomFieldType.Keyword, false)
    }
    optionsOf(listed(rated)) shouldBe ("Rating", CustomFieldType.Number, Some(FieldColor.Teal), true, true)
  }

  test("A Custom field refuses options that its type does not have, and an unknown color") {

    /**
     * Setup:
     *
     * Adds of a text field with a color, with Presets and with several values, of a boolean field and of a date field, each with
     * Presets and with several values, and of a field of each type with a color that is none of the eight. Then a text field, and
     * a red boolean field.
     *
     * Assertions:
     *
     * Each add is refused, and no field is stored. The text field cannot be given a color. The boolean field cannot be given an
     * unknown one, and stays red.
     *
     * Edge cases:
     *
     * The boolean field can be given another color, and none.
     */
    import CustomFieldType.{ Boolean as Bool, Date, Text }

    val refused = List(
      (Text, Some("red"), None, false),
      (Text, None, None, true),
      (Text, None, Some(true), false),
      (Bool, None, None, true),
      (Bool, None, Some(true), false),
      (Date, None, None, true),
      (Date, None, Some(true), false)
    ) ++ CustomFieldType.values.map((_, Some("mauve"), None, false))

    for ((fieldType, color, isMultiple, hasPresets) <- refused)
      withClue(s"$fieldType, $color, $isMultiple, $hasPresets: ") {
        intercept[ValidationException](fields.add("Mood", fieldType, color, isMultiple, hasPresets))
      }
    fields.getAll shouldBe empty

    val text = fields.add("Notes", Text).persistedId
    val approved = fields.add("Approved", Bool, Some("red")).persistedId
    def colors = fields.getAll.map(field => field.persistedId -> field.color).toMap

    intercept[ValidationException](testContext.saveField(text)(_.copy(color = Some("red"))))
    intercept[ValidationException](testContext.saveField(approved)(_.copy(color = Some("mauve"))))
    colors shouldBe Map(text -> None, approved -> Some(FieldColor.Red))

    testContext.saveField(approved)(_.copy(color = Some("blue")))
    colors(approved) shouldBe Some(FieldColor.Blue)
    testContext.saveField(approved)(_.copy(color = None))
    colors(approved) shouldBe None
  }

  test("A Custom field's name cannot be blank or too long, or hold a control character") {

    /**
     * Setup:
     *
     * A field named with as many characters as a name may have, with spaces and invisible blanks around them, and names that are
     * empty, blank, one character longer, and with a control character inside.
     *
     * Assertions:
     *
     * The field is stored without the spaces. Each of the other names is refused, both for a new field and as a new name for the
     * field, which keeps the name it has.
     */
    val longest = "é" * Api.Constraints.MAX_CUSTOM_FIELD_NAME_LENGTH
    val id = fields.add(s" \u00a0$longest\u3000\u200b", CustomFieldType.Text).persistedId

    for (name <- List("", " \t ", "\u00a0\u3000", "\u200b", longest + "é", "Mo\u0007od")) withClue(s"[$name]: ") {
      intercept[ValidationException](fields.add(name, CustomFieldType.Text))
      intercept[ValidationException](testContext.saveField(id)(_.copy(name = name)))
    }
    fields.getAll.map(_.name) shouldBe List(longest)
  }

  test("Custom field names that differ only in case or encoding are duplicates in one Library") {

    /**
     * Setup:
     *
     * The fields Café and Mood in one Library, and a second Library.
     *
     * Assertions:
     *
     * Another field cannot be added as CAFÉ or as Café with a combining accent, nor can Mood be renamed to either. The second
     * Library can have a field of the name.
     *
     * Edge cases:
     *
     * Mood can be renamed to its own name in capitals.
     */
    fields.add("Caf\u00e9", CustomFieldType.Keyword)
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId

    for (name <- List("CAF\u00c9", "Cafe\u0301")) withClue(s"[$name]: ") {
      intercept[DuplicateException](fields.add(name, CustomFieldType.Date))
      intercept[DuplicateException](testContext.saveField(mood)(_.copy(name = name)))
    }
    testContext.saveField(mood)(_.copy(name = "MOOD"))
    fields.getAll.map(_.name) shouldBe List("Caf\u00e9", "MOOD")

    switchContextRepo(testContext.persistRepository())
    fields.add("caf\u00e9", CustomFieldType.Keyword)
    fields.getAll.map(_.name) shouldBe List("caf\u00e9")
  }

  test("Custom fields are listed in natural order of their names") {

    /**
     * Setup:
     *
     * Fields named after `NATURAL_NAMES`, added in random order, except the first, which is added as "zzz" and then renamed.
     *
     * Assertions:
     *
     * They are listed in natural order, the renamed one at the place of its new name.
     */
    val renamed = fields.add("zzz", CustomFieldType.Keyword).persistedId
    Random.shuffle(TestContext.NATURAL_NAMES.tail).foreach(fields.add(_, CustomFieldType.Keyword))

    testContext.saveField(renamed)(_.copy(name = TestContext.NATURAL_NAMES.head))

    fields.getAll.map(_.name) shouldBe TestContext.NATURAL_NAMES
  }

  test("New Presets go to the end of the list, and a new order is kept") {

    /**
     * Setup:
     *
     * A keyword field with the Presets wild, calm and sad, added in that order.
     *
     * Assertions:
     *
     * They are read in that order. After they are reordered to sad, wild, calm, they are read in the new order, and a Preset
     * added next is last.
     *
     * Edge cases:
     *
     * A Preset that is changed keeps its place.
     */
    val mood = fieldWithPresets("Mood")
    List("wild", "calm", "sad").foreach(fields.addPreset(mood, _))
    presetsOf(mood) shouldBe List("wild", "calm", "sad")

    testContext.saveField(mood) {
      form =>
        val List(wild, calm, sad) = form.presets: @unchecked
        form.copy(presets = List(sad, wild, calm))
    }
    presetsOf(mood) shouldBe List("sad", "wild", "calm")

    fields.addPreset(mood, "bright")
    testContext.saveField(mood)(renaming("wild", "untamed"))
    presetsOf(mood) shouldBe List("sad", "untamed", "calm", "bright")
  }

  test("A Preset that a form leaves out stays after the others, and one of another field is not found") {

    /**
     * Setup:
     *
     * A field with the Presets calm, wild and sad, and another field with a Preset of its own.
     *
     * Assertions:
     *
     * A save that lists sad alone puts it first, and leaves the others after it in their order. One that lists the other field's
     * Preset is refused, and the Presets stay as they are.
     */
    val mood = fieldWithPresets("Mood")
    List("calm", "wild", "sad").foreach(fields.addPreset(mood, _))
    val foreign = Row("Acme", presetId = fields.addPreset(fieldWithPresets("Client"), "Acme").id)

    testContext.saveField(mood)(form => form.copy(presets = form.presets.takeRight(1)))
    presetsOf(mood) shouldBe List("sad", "calm", "wild")

    intercept[NotFoundException](testContext.saveField(mood)(form => form.copy(presets = foreign :: form.presets)))
    presetsOf(mood) shouldBe List("sad", "calm", "wild")
  }

  test("A Preset is held to its field's type, and one that is the same value as another is a duplicate") {

    /**
     * Setup:
     *
     * A field with Presets of each type that can have them, with two Presets. For each, another spelling of the first one's
     * value, and a text that is no value of the type.
     *
     * Assertions:
     *
     * The Presets read back as they were given. The first one's other spelling is a duplicate, both as a new Preset and as a
     * change of the second one. The text that is not a value is refused both ways. The Presets stay as they are.
     *
     * Edge cases:
     *
     * The first Preset can be changed to the other spelling of its own value. A change of an unknown Preset finds nothing.
     */
    val cases = List(
      (CustomFieldType.Keyword, "calm", "wild", "Calm\u00a0", "two\nlines"),
      (CustomFieldType.Number, "0.00001", "-123456789012345", "0.000010", "1e5"),
      (CustomFieldType.Url, "https://example.com/a", "https://example.com/b", "HTTPS://EXAMPLE.com/a", "example.com")
    )
    for ((fieldType, one, two, sameAsOne, invalid) <- cases) withClue(s"$fieldType: ") {
      val id = fieldWithPresets(fieldType.dbValue, fieldType)
      val first = fields.addPreset(id, one)
      val second = fields.addPreset(id, two)
      testContext.getPresets(id).map(preset => preset.persistedId -> preset.value) shouldBe
        List(first, second).map(preset => preset.persistedId -> preset.value)
      presetsOf(id) shouldBe List(one, two)

      intercept[DuplicateException](fields.addPreset(id, sameAsOne))
      intercept[ValidationException](testContext.saveField(id)(renaming(two, sameAsOne)))
      intercept[ValidationException](fields.addPreset(id, invalid))
      intercept[ValidationException](testContext.saveField(id)(renaming(two, invalid)))
      intercept[NotFoundException] {
        testContext.saveField(id)(form => form.copy(presets = List(form.presets.head, Row(two, presetId = Some("unknown")))))
      }
      presetsOf(id) shouldBe List(one, two)

      testContext.saveField(id)(renaming(one, sameAsOne))
      val respelled = testContext.getPresets(id).head
      presetsOf(id) shouldBe List(FieldValue.read(fieldType, sameAsOne).plain, two)
      (respelled.persistedId, respelled.value.key) shouldBe (first.persistedId, first.value.key)
    }
  }

  test("A Preset cannot be added to a Custom field that does not use Presets") {

    /**
     * Setup:
     *
     * A boolean, a date and a text field, which can have no Presets, and a keyword field added without them.
     *
     * Assertions:
     *
     * An add of a Preset is refused for each, and no field has one.
     */
    import CustomFieldType.{ Boolean as Bool, Date, Keyword, Text }
    for (fieldType <- List(Bool, Date, Text, Keyword)) withClue(s"$fieldType: ") {
      val id = fields.add(fieldType.dbValue, fieldType).persistedId
      intercept[IllegalOperationException](fields.addPreset(id, "true"))
      presetsOf(id) shouldBe empty
    }
  }

  test("Presets added at the same time are never duplicates and never share a position") {

    /**
     * Setup:
     *
     * A field with Presets, to which two transactions add calm and Calm at the same time, and then two others add wild and sad.
     *
     * Assertions:
     *
     * Calm is refused as a duplicate, and calm is kept. The add of sad waits for the add of wild and takes the position after it.
     */
    val mood = fieldWithPresets("Mood")
    def add(text: String): Unit = fields.addPreset(mood, text): Unit

    intercept[DuplicateException](contend(first = add("calm"), second = add("Calm")))
    contend(first = add("wild"), second = add("sad"))

    testContext.getPresets(mood).map(preset => preset.value.plain -> preset.position) shouldBe
      List("calm" -> 0, "wild" -> 1, "sad" -> 2)
  }
}
