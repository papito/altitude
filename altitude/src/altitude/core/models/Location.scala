package altitude.core.models

import java.time.LocalDateTime

import altitude.core.ValidationException
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given
import altitude.core.util.NameKey

object Location:
  given JsonCodec.ReadWriter[Location] = JsonCodec.macroRW
  given Conversion[ujson.Value, Location] = json => JsonCodec.read[Location](json)

/**
 * A row of the `location` table: a category (a named container one level deep, with no pin and no assets) or a Location (a pin,
 * optionally under a category). Both kinds share one name pool per repository. An asset can be in any number of Locations.
 * `isTriaged` says whether the row, of either kind, is a Triaged Location (`CONTEXT.md`). `numOfAssets` and `categoryName` are
 * computed on read and never stored; `createdAt` is set by the database, unless the row is added again by an Undo.
 */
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

  // The comparisons are false for NaN, so it is rejected as out of range
  if latitude.exists(lat => !(lat >= -90 && lat <= 90)) then throw ValidationException("Latitude must be between -90 and 90")
  if longitude.exists(lng => !(lng >= -180 && lng <= 180)) then
    throw ValidationException("Longitude must be between -180 and 180")

  /** The key `location_01` keeps unique per repository, across both kinds */
  val nameKey: String = NameKey.of(name)

  /** `categoryName`, which only some reads set, then its name */
  def namedPath: NamedPath = NamedPath(persistedId, categoryName.toList :+ name)

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]
