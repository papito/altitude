package altitude.core

import scala.util.matching.Regex

import altitude.core.{ Const => C }
import altitude.core.util.NameKey
import altitude.core.util.Util

object Validators:
  private val emailRegex: Regex =
    """^[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$""".r
  private val uuidRegex: Regex = """^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""".r

  def isUuid(value: String): Boolean = uuidRegex.matches(value)

  def isEmail(value: String): Boolean = emailRegex.matches(value)

  def validName(name: String, field: String, maxLength: Int, minLength: Int = 0): String =
    val normalized = NameKey.normalized(name)
    val length = normalized.codePointCount(0, normalized.length)

    val error: Option[String] =
      if Util.holdsControlCharacter(normalized) then Some(C.Msg.Err.CONTROL_CHARACTERS)
      else if length < minLength then Some(C.Msg.Err.VALUE_TOO_SHORT.format(minLength))
      else if length > maxLength then Some(C.Msg.Err.VALUE_TOO_LONG.format(maxLength))
      else if !NameKey.keyFits(normalized) then Some(C.Msg.Err.NAME_KEY_TOO_LONG)
      else None

    error.foreach(message => throw refusal(field, message))
    normalized

  def validText(text: String, field: String, maxLength: Int): String =
    val normalized = NameKey.normalized(text).replace("\r\n", "\n").replace('\r', '\n')
    def isRefused(codePoint: Int) =
      (Character.isISOControl(codePoint) && codePoint != '\n' && codePoint != '\t') ||
        Character.getType(codePoint) == Character.SURROGATE

    if normalized.codePoints.anyMatch(isRefused) then throw refusal(field, C.Msg.Err.TEXT_CONTROL_CHARACTERS)
    if normalized.codePointCount(0, normalized.length) > maxLength then
      throw refusal(field, C.Msg.Err.VALUE_TOO_LONG.format(maxLength))
    normalized

  def refusal(field: String, message: String): ValidationException =
    val ex = ValidationException(message)
    ex.errors += (field -> message)
    ex

  case class ApiRequestValidator(
      required: List[String] = List(),
      maxLengths: Map[String, Int] = Map.empty,
      minLengths: Map[String, Int] = Map.empty,
      email: List[String] = List.empty,
      uuid: List[String] = List.empty):

    def validate(json: ujson.Obj): Unit =
      val ex: ValidationException = ValidationException()

      required.foreach {
        field =>
          if !json.obj.contains(field) || json(field).strOpt.forall(_.isEmpty) then
            ex.errors += (field -> C.Msg.Err.VALUE_REQUIRED)
      }

      maxLengths.foreach {
        case (field, maxLength) =>
          if json.obj.contains(field) && json(field).strOpt.exists(_.length > maxLength) then
            ex.errors += (field -> C.Msg.Err.VALUE_TOO_LONG.format(maxLength))
      }

      minLengths.foreach {
        case (field, minLength) =>
          if json.obj.contains(field) && json(field).strOpt.exists(_.length < minLength) then
            ex.errors += (field -> C.Msg.Err.VALUE_TOO_SHORT.format(minLength))
      }

      email.foreach {
        field =>
          if isStillValid(ex, field, json) && json.obj.contains(field) &&
            !emailRegex.matches(json(field).str)
          then ex.errors += (field -> C.Msg.Err.VALUE_NOT_AN_EMAIL)
      }

      uuid.foreach {
        field =>
          if isStillValid(ex, field, json) && !isUuid(json(field).str) then ex.errors += (field -> C.Msg.Err.VALUE_NOT_A_UUID)
      }

      ex.trigger()

    private def isStillValid(ex: ValidationException, field: String, json: ujson.Obj): Boolean =
      !ex.errors.contains(field) && json.obj.contains(field)
