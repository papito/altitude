package altitude.core.unit

import altitude.test.TestFocus
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers._

import altitude.core.ValidationException
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldValue

@DoNotDiscover class FieldValueTests extends funsuite.AnyFunSuite with TestFocus {

  test("Each type reads its valid values and refuses the rest") {

    /**
     * Setup:
     *
     * For each type of Custom field, texts that are a value of the type and texts that are not.
     *
     * Assertions:
     *
     * A valid text is read as a value. Any other is refused with a validation error, a blank one by every type.
     *
     * Edge cases:
     *
     * The first and the last day that a date can be, a number of 15 digits on either side of the point, redundant zeros, which do
     * not count as digits, an international host, a host whose characters would turn into a path, one too long for its ASCII
     * form, and numbers of a million characters, which are refused without long work.
     */
    val million = 1000000
    val valid = Map(
      CustomFieldType.Keyword -> List("calm", "calm and quiet", "静か", "👨‍👩‍👧"),
      CustomFieldType.Text -> List("One line", "Two\nlines\tand a tab", "Two\r\nlines"),
      CustomFieldType.Date -> List("0001-01-01", "2024-02-29", "9999-12-31"),
      CustomFieldType.Number -> List(
        "0",
        "15",
        "+15",
        "-4.5",
        ".5",
        "999999999999999",
        "0.000000000000001",
        "12345678.1234567",
        "00000000000000015",
        "1.50000000000000000",
        "1." + "0" * million),
      CustomFieldType.Boolean -> List("true", "false"),
      CustomFieldType.Url -> List(
        "http://example.com",
        "HTTPS://Example.com:8443/a/b?c=d&e=%20#f",
        "http://localhost/",
        "http://[::1]:8080/",
        "https://user@münchen.de:8443/straße?q=ä")
    )
    val invalid = Map(
      CustomFieldType.Keyword -> List("two\nlines", "a\ttab", "a\u0000b", "a\u202eb", "\ufdfa" * 100),
      CustomFieldType.Text -> List("a\u0000b", "a\u001bb", "a\ud800b"),
      CustomFieldType.Date -> List(
        "2024-02-30",
        "2023-02-29",
        "0000-01-01",
        "-0001-01-01",
        "10000-01-01",
        "+10000-01-01",
        "2024-6-1",
        "2024-06-01T00:00",
        "today"),
      CustomFieldType.Number -> List(
        "1e5",
        "1E-5",
        "1234567890123456",
        "0.1234567890123456",
        "0.0000000000000001",
        "12345678.12345678",
        "NaN",
        "Infinity",
        "1,000",
        "1.2.3",
        "0x10",
        "1f",
        "١٥",
        "+",
        ".",
        "--1",
        "1" * million,
        "1" * million + "x"
      ),
      CustomFieldType.Boolean -> List("yes", "1", "null"),
      CustomFieldType.Url -> List(
        "javascript:alert(1)",
        "javascript://example.com/%0aalert(1)",
        "ftp://example.com/",
        "/photos/1",
        "//example.com/",
        "example.com",
        "http:example.com",
        "http://",
        "http:///photos",
        "http://user@/",
        "http://example.com:port/",
        "http://exa mple.com/",
        "http://münchen..de/",
        "http://℀.example.com/",
        "http://" + "中" * 1001 + "/",
        "http://example.com/\u202e"
      )
    )
    valid.keySet shouldBe CustomFieldType.values.toSet

    for (fieldType <- CustomFieldType.values) {
      for (text <- valid(fieldType)) {
        withClue(s"$fieldType [${text.take(50)}]: ") {
          noException should be thrownBy FieldValue.read(fieldType, text)
        }
      }
      for (text <- invalid(fieldType) ++ List("", " \n ")) {
        withClue(s"$fieldType [${text.take(50)}]: ") {
          intercept[ValidationException](FieldValue.read(fieldType, text)).errors should not be empty
        }
      }
    }
  }

  test("A value reads back in its plain form") {

    /**
     * Setup:
     *
     * Texts that spell a value with more than it needs, and a number with the scale that a database gave it.
     *
     * Assertions:
     *
     * The plain form has no spaces around it, no redundant zeros and no exponent. A keyword is in the composed form of its
     * characters, and a text has one kind of line break. A URL stays as it was typed.
     *
     * Edge cases:
     *
     * Zero has no sign, and a whole number keeps the zeros at its end.
     */
    val expected = List(
      (CustomFieldType.Keyword, "  Calm sea ", "Calm sea"),
      (CustomFieldType.Keyword, "e\u0301te\u0301", "\u00e9t\u00e9"),
      (CustomFieldType.Text, "\n One\r\nTwo\rThree \n", "One\nTwo\nThree"),
      (CustomFieldType.Date, " 0024-06-01 ", "0024-06-01"),
      (CustomFieldType.Number, "15.0", "15"),
      (CustomFieldType.Number, "4.50", "4.5"),
      (CustomFieldType.Number, "0.00001", "0.00001"),
      (CustomFieldType.Number, "-007.10", "-7.1"),
      (CustomFieldType.Number, "+100", "100"),
      (CustomFieldType.Number, "-0.0", "0"),
      (CustomFieldType.Number, "123456789012345", "123456789012345"),
      (CustomFieldType.Boolean, " false ", "false"),
      (CustomFieldType.Url, " https://München.de/Straße ", "https://München.de/Straße")
    )

    for ((fieldType, text, plain) <- expected) {
      withClue(s"$fieldType [$text]: ") {
        FieldValue.read(fieldType, text).plain shouldBe plain
      }
    }
    FieldValue.Number(BigDecimal("0.000010")).plain shouldBe "0.00001"
    FieldValue.Number(BigDecimal("1E+2")).plain shouldBe "100"
  }

  test("Two spellings of one value have one key") {

    /**
     * Setup:
     *
     * Pairs of texts that give the same value of their type, and pairs that give different values.
     *
     * Assertions:
     *
     * The keys of a pair are equal exactly when its texts give the same value. A text has no key.
     *
     * Edge cases:
     *
     * A number has one key whatever scale a database gives it. A host with "ß" is another host than the one with "ss", and the
     * path of a URL keeps its letter case.
     */
    def key(fieldType: CustomFieldType, text: String): Option[String] = FieldValue.read(fieldType, text).key

    val same = List(
      (CustomFieldType.Keyword, "Calm", "calm"),
      (CustomFieldType.Date, "2024-06-01", " 2024-06-01"),
      (CustomFieldType.Number, "4.5", "4.50"),
      (CustomFieldType.Number, "0", "-0"),
      (CustomFieldType.Boolean, "true", "true"),
      (CustomFieldType.Url, "https://münchen.de/straße", "HTTPS://XN--MNCHEN-3YA.de/stra%C3%9Fe")
    )
    val different = List(
      (CustomFieldType.Keyword, "Émile", "Emile"),
      (CustomFieldType.Date, "2024-06-01", "2024-06-02"),
      (CustomFieldType.Number, "4.5", "-4.5"),
      (CustomFieldType.Boolean, "true", "false"),
      (CustomFieldType.Url, "https://straße.de/", "https://strasse.de/"),
      (CustomFieldType.Url, "https://example.com/a", "https://example.com/A")
    )

    for ((fieldType, one, other) <- same) {
      withClue(s"$fieldType [$one] [$other]: ") {
        key(fieldType, one) should not be empty
        key(fieldType, one) shouldBe key(fieldType, other)
      }
    }
    for ((fieldType, one, other) <- different) {
      withClue(s"$fieldType [$one] [$other]: ") {
        key(fieldType, one) should not be key(fieldType, other)
      }
    }
    FieldValue.Number(BigDecimal("0.000010")).key shouldBe key(CustomFieldType.Number, "0.00001")
    key(CustomFieldType.Text, "calm") shouldBe None
  }

  test("Lengths are counted in characters, at the limit and one past it") {

    /**
     * Setup:
     *
     * Keywords and texts of a character that takes four bytes and two Java chars, and URLs whose path ends in a character that
     * takes six in the ASCII form.
     *
     * Assertions:
     *
     * A value of exactly the greatest length is read, and one with a character more is refused.
     *
     * Edge cases:
     *
     * A URL is measured in its ASCII form, though it is shorter as typed. Spaces around a value and the second character of a
     * Windows line break do not count.
     */
    val url = "https://example.com/"
    val atLimit = List(
      (CustomFieldType.Keyword, "😀" * 250),
      (CustomFieldType.Text, "😀" * 10000),
      (CustomFieldType.Text, "a" + "\r\n" * 9998 + "b"),
      (CustomFieldType.Url, url + "a" * (2048 - url.length)),
      (CustomFieldType.Url, url + "a" * (2048 - url.length - 6) + "é")
    )

    for ((fieldType, text) <- atLimit) {
      withClue(s"$fieldType [${text.take(50)}]: ") {
        noException should be thrownBy FieldValue.read(fieldType, s" $text ")
        intercept[ValidationException](FieldValue.read(fieldType, s"${text}a")).errors should not be empty
      }
    }
  }
}
