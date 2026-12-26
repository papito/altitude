package altitude.core.models

import java.time.LocalDateTime

import altitude.core.ValidationException
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given
import altitude.core.util.NameKey

object Location:
  given JsonCodec.ReadWriter[Location] = JsonCodec.macroRW
  given Conversion[ujson.Value, Location] = json => JsonCodec.read[Location](json)

case class Location(
    id: Option[String] = None,
    name: String,
    kind: LocationKind,
    categoryId: Option[String] = None,
    latitude: Option[Double] = None,
    longitude: Option[Double] = None,
    isTriaged: Boolean = false,
    numOfAssets: Int = 0,
    categoryName: Option[String] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:

  if name.isEmpty then throw ValidationException("Location name cannot be empty")

  kind match
    case LocationKind.Category =>
      if categoryId.isDefined || latitude.isDefined || longitude.isDefined then
        throw ValidationException("A Category has no pin and no Category of its own")
    case LocationKind.Location =>
      if latitude.isEmpty || longitude.isEmpty then throw ValidationException("A Location needs a pin")

  // NaN fails every comparison, so `lat < -90 || lat > 90` would accept it
  if latitude.exists(lat => !(lat >= -90 && lat <= 90)) then throw ValidationException("Latitude must be between -90 and 90")
  if longitude.exists(lng => !(lng >= -180 && lng <= 180)) then
    throw ValidationException("Longitude must be between -180 and 180")

  val nameKey: String = NameKey.of(name)

  def namedPath: NamedPath = NamedPath(persistedId, categoryName.toList :+ name)

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]
