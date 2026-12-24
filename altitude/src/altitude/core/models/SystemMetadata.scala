package altitude.core.models

import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given

object SystemMetadata:
  given JsonCodec.ReadWriter[SystemMetadata] = JsonCodec.macroRW
  given Conversion[ujson.Value, SystemMetadata] = json => JsonCodec.read[SystemMetadata](json)

/** `upgradingTo` is the schema version that a Migration under way leads to */
case class SystemMetadata(version: Int, isInitialized: Boolean, upgradingTo: Option[Int])
  extends BaseModel
  with NoId
  with NoDates:
  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]

  override def toString: String =
    s"<system> version=$version, initialized=$isInitialized, upgradingTo=${upgradingTo.getOrElse("none")}"
