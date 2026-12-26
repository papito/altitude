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
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldColor
import altitude.core.service.CustomFieldService

@DoNotDiscover class CustomFieldServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private def fields: CustomFieldService = testApp.service.customField

  /** The ID of a new field that uses Presets */
  private def fieldWithPresets(name: String, fieldType: CustomFieldType = CustomFieldType.Keyword): String =
    fields.add(name, fieldType, hasPresets = true).persistedId

  /** The field's Presets as text, in their order */
  private def presetsOf(fieldId: String): List[String] = fields.getPresets(fieldId).map(_.value.plain)

  test("A new Custom field reads back with its options, or with the defaults of its type") {

    /**
     * Setup:
     *
     * A field of each type added with a name alone, and a date field added with a color, several values and Presets.
     *
     * Assertions:
     *
     * Each field is listed as it was added. Those with a name alone have no color and no Presets, and only the keyword field
     * takes several values. The date field has the options it was given.
     */
    val plain = CustomFieldType.values.toList.map(fieldType => fieldType -> fields.add(fieldType.dbValue, fieldType).persistedId)
    val dated = fields.add("Shot on", CustomFieldType.Date, Some("teal"), isMultiple = Some(true), hasPresets = true).persistedId

    val listed = fields.getAll.map(field => field.persistedId -> field).toMap
    def optionsOf(field: CustomField) = (field.name, field.fieldType, field.color, field.isMultiple, field.hasPresets)

    listed should have size (plain.size + 1)
    for ((fieldType, id) <- plain) withClue(s"$fieldType: ") {
      optionsOf(listed(id)) shouldBe (fieldType.dbValue, fieldType, None, fieldType == CustomFieldType.Keyword, false)
    }
    optionsOf(listed(dated)) shouldBe ("Shot on", CustomFieldType.Date, Some(FieldColor.Teal), true, true)
  }

  test("A Custom field refuses options that its type does not have, and an unknown color") {

    /**
     * Setup:
     *
     * Adds of a text field with a color, with Presets and with several values, of a boolean field with Presets and with several
     * values, and of a field of each type with a color that is none of the eight. Then a text field, and a red boolean field.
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
    import CustomFieldType.{ Boolean as Bool, Text }

    val refused = List(
      (Text, Some("red"), None, false),
      (Text, None, None, true),
      (Text, None, Some(true), false),
      (Bool, None, None, true),
      (Bool, None, Some(true), false)
    ) ++ CustomFieldType.values.map((_, Some("mauve"), None, false))

    for ((fieldType, color, isMultiple, hasPresets) <- refused)
      withClue(s"$fieldType, $color, $isMultiple, $hasPresets: ") {
        intercept[ValidationException](fields.add("Mood", fieldType, color, isMultiple, hasPresets))
      }
    fields.getAll shouldBe empty

    val text = fields.add("Notes", Text).persistedId
    val approved = fields.add("Approved", Bool, Some("red")).persistedId
    def colors = fields.getAll.map(field => field.persistedId -> field.color).toMap

    intercept[ValidationException](fields.recolor(text, Some("red")))
    intercept[ValidationException](fields.recolor(approved, Some("mauve")))
    colors shouldBe Map(text -> None, approved -> Some(FieldColor.Red))

    fields.recolor(approved, Some("blue"))
    colors(approved) shouldBe Some(FieldColor.Blue)
    fields.recolor(approved, None)
    colors(approved) shouldBe None
  }

  test("A Custom field's name cannot be blank or too long, or hold a control character") {

    /**
     * Setup:
     *
     * A field named with as many characters as a name may have, with spaces around them, and names that are empty, blank, one
     * character longer, and with a control character inside.
     *
     * Assertions:
     *
     * The field is stored without the spaces. Each of the other names is refused, both for a new field and as a new name for the
     * field, which keeps the name it has.
     */
    val longest = "é" * Api.Constraints.MAX_CUSTOM_FIELD_NAME_LENGTH
    val id = fields.add(s" $longest ", CustomFieldType.Text).persistedId

    for (name <- List("", " \t ", longest + "é", "Mo\u0007od")) withClue(s"[$name]: ") {
      intercept[ValidationException](fields.add(name, CustomFieldType.Text))
      intercept[ValidationException](fields.rename(id, name))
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
     * Mood can be renamed to its own name in capitals. A rename of an unknown field finds nothing.
     */
    fields.add("Caf\u00e9", CustomFieldType.Keyword)
    val mood = fields.add("Mood", CustomFieldType.Keyword).persistedId

    for (name <- List("CAF\u00c9", "Cafe\u0301")) withClue(s"[$name]: ") {
      intercept[DuplicateException](fields.add(name, CustomFieldType.Date))
      intercept[DuplicateException](fields.rename(mood, name))
    }
    fields.rename(mood, "MOOD")
    fields.getAll.map(_.name) shouldBe List("Caf\u00e9", "MOOD")
    intercept[NotFoundException](fields.rename("unknown", "Client"))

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

    fields.rename(renamed, TestContext.NATURAL_NAMES.head)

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
    val List(wild, calm, sad) = List("wild", "calm", "sad").map(fields.addPreset(mood, _).persistedId): @unchecked
    presetsOf(mood) shouldBe List("wild", "calm", "sad")

    fields.reorderPresets(mood, List(sad, wild, calm))
    presetsOf(mood) shouldBe List("sad", "wild", "calm")

    fields.addPreset(mood, "bright")
    fields.changePreset(mood, wild, "untamed")
    presetsOf(mood) shouldBe List("sad", "untamed", "calm", "bright")
  }

  test("An order of Presets that is not exactly the field's Presets is refused") {

    /**
     * Setup:
     *
     * A field with the Presets calm and wild, and another field with a Preset of its own.
     *
     * Assertions:
     *
     * An order that leaves a Preset out, one that names a Preset twice, and one that names the other field's Preset are refused,
     * and the Presets stay in their order.
     *
     * Edge cases:
     *
     * An order of as many IDs as there are Presets is refused too when it names one twice or the other field's.
     */
    val mood = fieldWithPresets("Mood")
    val calm = fields.addPreset(mood, "calm").persistedId
    val wild = fields.addPreset(mood, "wild").persistedId
    val foreign = fields.addPreset(fieldWithPresets("Client"), "Acme").persistedId

    val refused =
      List(Nil, List(wild), List(wild, wild), List(wild, calm, wild), List(wild, foreign), List(wild, calm, foreign))
    for (order <- refused) withClue(s"$order: ") {
      intercept[IllegalOperationException](fields.reorderPresets(mood, order))
    }
    presetsOf(mood) shouldBe List("calm", "wild")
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
     * The first Preset can be changed to the other spelling of its own value. A change of an unknown Preset finds nothing, and
     * neither does one of another field's.
     */
    val cases = List(
      (CustomFieldType.Keyword, "calm", "wild", "Calm", "two\nlines"),
      (CustomFieldType.Date, "0001-02-28", "2024-06-01", " 0001-02-28 ", "2023-02-30"),
      (CustomFieldType.Number, "0.00001", "-123456789012345", "0.000010", "1e5"),
      (CustomFieldType.Url, "https://example.com/a", "https://example.com/b", "HTTPS://EXAMPLE.com/a", "example.com")
    )
    val otherField = fieldWithPresets("Other")
    val otherPreset = fields.addPreset(otherField, "other").persistedId

    for ((fieldType, one, two, sameAsOne, invalid) <- cases) withClue(s"$fieldType: ") {
      val id = fieldWithPresets(fieldType.dbValue, fieldType)
      val first = fields.addPreset(id, one)
      val second = fields.addPreset(id, two)
      fields.getPresets(id).map(preset => preset.persistedId -> preset.value) shouldBe
        List(first, second).map(preset => preset.persistedId -> preset.value)
      presetsOf(id) shouldBe List(one, two)

      intercept[DuplicateException](fields.addPreset(id, sameAsOne))
      intercept[DuplicateException](fields.changePreset(id, second.persistedId, sameAsOne))
      intercept[ValidationException](fields.addPreset(id, invalid))
      intercept[ValidationException](fields.changePreset(id, second.persistedId, invalid))
      intercept[NotFoundException](fields.changePreset(id, "unknown", one))
      intercept[NotFoundException](fields.changePreset(id, otherPreset, one))
      presetsOf(id) shouldBe List(one, two)

      val respelled = fields.changePreset(id, first.persistedId, sameAsOne)
      presetsOf(id) shouldBe List(respelled.value.plain, two)
      respelled.value.key shouldBe first.value.key
    }
    presetsOf(otherField) shouldBe List("other")
  }

  test("A Preset cannot be added to a Custom field that does not use Presets") {

    /**
     * Setup:
     *
     * A keyword field added without Presets, and a text field, which can have none.
     *
     * Assertions:
     *
     * An add of a Preset to either is refused, and neither field has one.
     */
    for (fieldType <- List(CustomFieldType.Keyword, CustomFieldType.Text)) withClue(s"$fieldType: ") {
      val id = fields.add(fieldType.dbValue, fieldType).persistedId
      intercept[IllegalOperationException](fields.addPreset(id, "calm"))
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

    fields.getPresets(mood).map(preset => preset.value.plain -> preset.position) shouldBe
      List("calm" -> 0, "wild" -> 1, "sad" -> 2)
  }
}
