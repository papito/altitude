package altitude.core.models

import altitude.core.util.JsonCodec

enum LocationKind(val dbValue: String):
  case Category extends LocationKind("category")
  case Location extends LocationKind("location")

object LocationKind:
  def fromDbValue(value: String): Option[LocationKind] = values.find(_.dbValue == value)

  given JsonCodec.ReadWriter[LocationKind] = JsonCodec
    .readwriter[String]
    .bimap(_.dbValue, value => fromDbValue(value).getOrElse(throw IllegalArgumentException(s"Unknown location kind: $value")))
