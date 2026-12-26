package altitude.core.models

import com.ibm.icu.text.IDNA
import java.net.URI
import java.time.LocalDate
import java.util.Locale

import scala.util.Try

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.Validators
import altitude.core.util.DateRange
import altitude.core.util.NameKey
import altitude.core.util.SearchWords
import altitude.core.util.SortKey
import altitude.core.util.Util

/** A value of a Custom field, by the field's type. `FieldValue.read` makes one from text and holds it to the type's rules. */
enum FieldValue:
  case Keyword(value: String)
  case Text(value: String)
  case Date(value: LocalDate)
  case Number(value: BigDecimal)
  case Boolean(value: scala.Boolean)

  /** An address as it was typed, an international host and path included */
  case Url(value: String)

  /** Two values of a field are the same value when their keys are equal. A text has no key, as an asset has only one. */
  def key: Option[String] = this match
    case Keyword(value) => Some(NameKey.of(value))
    case Text(_) => None
    case Url(_) => href
    case Date(_) | Number(_) | Boolean(_) => Some(plain)

  /** The value as text, which `FieldValue.read` reads as the same value */
  def plain: String = this match
    case Keyword(value) => value
    case Text(value) => value
    case Date(value) => value.toString
    // SQLite gives a number back with a scale of its own
    case Number(value) => SettingType.plain(value)
    case Boolean(value) => value.toString
    case Url(value) => value

  /** The value as a page shows it: an address without its scheme, a day as "12 Mar 2026", a boolean as Yes or No */
  def shown: String = this match
    case Date(value) => Util.humanReadableShortDate(value)
    case Boolean(value) => if value then "Yes" else "No"
    case _ => searched

  /** What a link to a web address opens: the ASCII form that was validated, which starts with `http` or `https` */
  def href: Option[String] = this match
    case Url(value) => FieldValue.asciiUrl(value)
    case _ => None

  /** The text whose words a search finds the value by, if it looks for values of the type (`CustomFieldType.isSearched`) */
  def searched: String = this match
    case Url(value) => SearchWords.withoutScheme(value)
    case _ => plain

  // Kept, as a sort compares each value many times
  private lazy val sortKey: SortKey = SortKey.of(plain)

object FieldValue:
  val YES_NO: List[FieldValue] = List(Boolean(true), Boolean(false))

  /** The natural order of the values of one field. A day is ordered by its text, which starts with the year. */
  given Ordering[FieldValue] =
    case (Number(one), Number(other)) => one.compare(other)
    case (one, other) => Ordering[SortKey].compare(one.sortKey, other.sortKey)

  // As browsers do, "ß" is kept apart from "ss". The ASCII rules refuse a host with a character that turns into "/" or "@"
  private val HOST_NAMES =
    IDNA.getUTS46Instance(IDNA.NONTRANSITIONAL_TO_ASCII | IDNA.USE_STD3_RULES | IDNA.CHECK_BIDI | IDNA.CHECK_CONTEXTJ)

  /**
   * The value that `text` gives a field of the type, without the blanks around it (`Util.withoutBlanksAround`), or a
   * `ValidationException`
   */
  def read(fieldType: CustomFieldType, text: String): FieldValue =
    val trimmed = Util.withoutBlanksAround(text)
    if trimmed.isEmpty then refuse(C.Msg.Err.VALUE_REQUIRED)

    fieldType match
      case CustomFieldType.Keyword =>
        // The rule on names lets these through
        if trimmed.codePoints.anyMatch(Util.isLineSeparator) then refuse(C.Msg.Err.CONTROL_CHARACTERS)
        Keyword(Validators.validName(trimmed, Api.Field.CustomField.VALUE, Api.Constraints.MAX_KEYWORD_LENGTH))
      case CustomFieldType.Text => Text(validText(trimmed))
      case CustomFieldType.Date =>
        val day = Try(LocalDate.parse(trimmed, DateRange.ISO_DAY)).toOption.filter(_.getYear > 0)
        Date(day.getOrElse(refuse(C.Msg.Err.DATE_INVALID)))
      case CustomFieldType.Number => Number(validNumber(trimmed))
      case CustomFieldType.Boolean => Boolean(trimmed.toBooleanOption.getOrElse(refuse(C.Msg.Err.CHOICE_UNKNOWN)))
      case CustomFieldType.Url => Url(validUrl(trimmed))

  private def validText(text: String): String =
    // A browser sends a line break as two characters, but it counts as one
    val normalized = NameKey.normalized(text).replace("\r\n", "\n").replace('\r', '\n')
    def isRefused(codePoint: Int) =
      (Character.isISOControl(codePoint) && codePoint != '\n' && codePoint != '\t') ||
        Character.getType(codePoint) == Character.SURROGATE

    if normalized.codePoints.anyMatch(isRefused) then refuse(C.Msg.Err.TEXT_CONTROL_CHARACTERS)
    requireLength(normalized, Api.Constraints.MAX_TEXT_LENGTH)
    normalized

  private def validNumber(text: String): BigDecimal =
    if !SettingType.PLAIN_DECIMAL.matches(text) then refuse(C.Msg.Err.NUMBER_INVALID)

    // Redundant zeros are dropped while the number is still text, as a BigDecimal of very many digits is slow to build
    val unpadded = text.dropWhile("+-0".contains(_))
    val digits = if unpadded.contains('.') then unpadded.reverse.dropWhile(_ == '0').reverse else unpadded
    if digits.count(_ != '.') > Api.Constraints.MAX_NUMBER_DIGITS then
      refuse(C.Msg.Err.NUMBER_TOO_LONG.format(Api.Constraints.MAX_NUMBER_DIGITS))

    val magnitude = BigDecimal(s"0$digits")
    if text.startsWith("-") then -magnitude else magnitude

  private def validUrl(text: String): String =
    val normalized = NameKey.normalized(text)
    if Util.holdsControlCharacter(normalized) then refuse(C.Msg.Err.CONTROL_CHARACTERS)
    requireLength(normalized, Api.Constraints.MAX_URL_LENGTH)
    requireLength(asciiUrl(normalized).getOrElse(refuse(C.Msg.Err.URL_INVALID)), Api.Constraints.MAX_URL_LENGTH)
    normalized

  /**
   * An absolute `http` or `https` address in ASCII, or nothing for any other text: the scheme and the host in lower case, an
   * international host in Punycode, and what else is not ASCII percent-encoded.
   */
  private def asciiUrl(text: String): Option[String] =
    for
      uri <- Try(URI(text)).toOption
      scheme <- Option(uri.getScheme).map(_.toLowerCase(Locale.ROOT))
      if scheme == "http" || scheme == "https"
      authority <- Option(uri.getRawAuthority)
      (user, address) = authority.splitAt(authority.lastIndexOf('@') + 1)
      (host, port) = address.span(_ != ':')
      asciiHost <- asciiHost(host)
      rest = text.drop(s"$scheme://$authority".length)
      ascii <- Try(URI(s"$scheme://$user$asciiHost$port$rest")).toOption
      if ascii.getHost != null
    yield ascii.toASCIIString

  private def asciiHost(host: String): Option[String] =
    if host.forall(_ < 128) then Some(host.toLowerCase(Locale.ROOT))
    else
      val info = IDNA.Info()
      // A label of over 1,000 characters throws; any other fault is in `info`
      Try(HOST_NAMES.nameToASCII(host, java.lang.StringBuilder(), info).toString).toOption.filterNot(_ => info.hasErrors)

  private def requireLength(text: String, maxLength: Int): Unit =
    if text.codePointCount(0, text.length) > maxLength then refuse(C.Msg.Err.VALUE_TOO_LONG.format(maxLength))

  private def refuse(message: String): Nothing = throw Validators.refusal(Api.Field.CustomField.VALUE, message)
