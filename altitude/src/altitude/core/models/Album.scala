package altitude.core.models

import java.time.LocalDateTime

import altitude.core.ValidationException
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given
import altitude.core.util.NameKey

object Album:
  given JsonCodec.ReadWriter[Album] = JsonCodec.macroRW
  given Conversion[ujson.Value, Album] = json => JsonCodec.read[Album](json)

case class Album(id: Option[String] = None, name: String, numOfAssets: Int = 0, createdAt: Option[LocalDateTime] = None)
  extends BaseModel:

  if name.isEmpty then throw ValidationException("Album name cannot be empty")

  val nameKey: String = NameKey.of(name)

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]
