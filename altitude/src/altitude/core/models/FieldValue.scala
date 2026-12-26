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

enum FieldValue:
  case Keyword(value: String)
  case Text(value: String)
  case Date(value: LocalDate)
  case Number(value: BigDecimal)
  case Boolean(value: scala.Boolean)

  case Url(value: String)

  def key: Option[String] = this match
    case Keyword(value) => Some(NameKey.of(value))
    case Text(_) => None
    case Url(_) => href
    case Date(_) | Number(_) | Boolean(_) => Some(plain)

  def plain: String = this match
    case Keyword(value) => value
    case Text(value) => value
    case Date(value) => value.toString
    // SQLite can return a number with another scale than it was saved with, which would give equal numbers different keys
    case Number(value) => SettingType.plain(value)
    case Boolean(value) => value.toString
    case Url(value) => value

  def shown: String = this match
    case Date(value) => Util.humanReadableShortDate(value)
    case Boolean(value) => if value then "Yes" else "No"
    case _ => searched

  def href: Option[String] = this match
    case Url(value) => FieldValue.asciiUrl(value)
    case _ => None

  def searched: String = this match
    case Url(value) => SearchWords.withoutScheme(value)
    case _ => plain

  private lazy val sortKey: SortKey = SortKey.of(plain)

object FieldValue:
  val YES_NO: List[FieldValue] = List(Boolean(true), Boolean(false))

  given Ordering[FieldValue] =
    case (Number(one), Number(other)) => one.compare(other)
    case (one, other) => Ordering[SortKey].compare(one.sortKey, other.sortKey)

  // Without NONTRANSITIONAL_TO_ASCII, "ß" becomes "ss", which is another host than browsers open. Without USE_STD3_RULES, some
  // characters turn into "/" or "@", which changes the host.
  private val HOST_NAMES =
    IDNA.getUTS46Instance(IDNA.NONTRANSITIONAL_TO_ASCII | IDNA.USE_STD3_RULES | IDNA.CHECK_BIDI | IDNA.CHECK_CONTEXTJ)

  def read(fieldType: CustomFieldType, text: String): FieldValue =
    val trimmed = Util.withoutBlanksAround(text)
    if trimmed.isEmpty then refuse(C.Msg.Err.VALUE_REQUIRED)

    fieldType match
      case CustomFieldType.Keyword =>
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
    val normalized = NameKey.normalized(text).replace("\r\n", "\n").replace('\r', '\n')
    def isRefused(codePoint: Int) =
      (Character.isISOControl(codePoint) && codePoint != '\n' && codePoint != '\t') ||
        Character.getType(codePoint) == Character.SURROGATE

    if normalized.codePoints.anyMatch(isRefused) then refuse(C.Msg.Err.TEXT_CONTROL_CHARACTERS)
    requireLength(normalized, Api.Constraints.MAX_TEXT_LENGTH)
    normalized

  private def validNumber(text: String): BigDecimal =
    if !SettingType.PLAIN_DECIMAL.matches(text) then refuse(C.Msg.Err.NUMBER_INVALID)

    // Building a BigDecimal from very many digits takes seconds, so they are counted while still text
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
      // ICU4J reports faults in `info`, but throws for a label of over 1,000 characters
      Try(HOST_NAMES.nameToASCII(host, java.lang.StringBuilder(), info).toString).toOption.filterNot(_ => info.hasErrors)

  private def requireLength(text: String, maxLength: Int): Unit =
    if text.codePointCount(0, text.length) > maxLength then refuse(C.Msg.Err.VALUE_TOO_LONG.format(maxLength))

  private def refuse(message: String): Nothing = throw Validators.refusal(Api.Field.CustomField.VALUE, message)
