package altitude.core.util

import java.time.LocalDateTime
import java.time.OffsetDateTime

enum SortValue:
  case Text(value: String)
  case Num(value: Long)

  case Real(value: Double)

  case LocalTimestamp(value: LocalDateTime)

  case UtcInstant(value: OffsetDateTime)

  case Bytes(value: Array[Byte])
  case Null

  def bindValue: Any = this match
    case Text(value) => value
    case Num(value) => value
    case Real(value) => value
    case LocalTimestamp(value) => value
    case UtcInstant(value) => value
    case Bytes(value) => value
    case Null => throw IllegalStateException("A null sort value is compared with IS NULL, never bound")
