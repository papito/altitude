package altitude.core.models

import java.time.LocalDateTime

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.FieldConst
import altitude.core.Validators
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given
import altitude.core.util.NameKey
import altitude.core.util.Util

object Repository:
  given JsonCodec.ReadWriter[Repository] = JsonCodec.macroRW
  given Conversion[ujson.Value, Repository] = json => JsonCodec.read[Repository](json)

  // Without (?U), Java's \s does not match a no-break space
  private val WHITESPACE = "(?U)\\s+".r

  def normalizedName(name: String): String =
    NameKey.normalized(WHITESPACE.split(name).filter(_.nonEmpty).mkString(" "))

  def validName(name: String): String =
    val normalized = normalizedName(name)
    val length = normalized.codePointCount(0, normalized.length)
    val (min, max) = (Api.Constraints.MIN_REPOSITORY_NAME_LENGTH, Api.Constraints.MAX_REPOSITORY_NAME_LENGTH)

    val error: Option[String] =
      if normalized.isEmpty then Some(C.Msg.Err.LIBRARY_NAME_REQUIRED)
      else if Util.holdsControlCharacter(normalized) then Some(C.Msg.Err.CONTROL_CHARACTERS)
      else if length < min then Some(C.Msg.Err.LIBRARY_NAME_TOO_SHORT.format(min))
      else if length > max then Some(C.Msg.Err.LIBRARY_NAME_TOO_LONG.format(max))
      else if !NameKey.keyFits(normalized) then Some(C.Msg.Err.NAME_KEY_TOO_LONG)
      else None

    error.foreach(message => throw Validators.refusal(FieldConst.Repository.NAME, message))
    normalized

case class Repository(
    id: Option[String] = None,
    name: String,
    rootFolderId: String,
    fileStoreType: String,
    fileStoreConfig: Map[String, String] = Map(),
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:

  val nameKey: String = NameKey.of(name)

  def storage: Option[Storage] = Storage.of(fileStoreType, fileStoreConfig)

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]

  override def toString: String = s"<repo> ${id.getOrElse("NO ID")}: $name"
