package altitude.core.models

import java.time.LocalDateTime
import java.time.OffsetDateTime

final case class HistoryPosition(createdAt: LocalDateTime, entryId: String)

object HistoryPosition:
  given Ordering[HistoryPosition] = (one, other) =>
    val byTime = one.createdAt.compareTo(other.createdAt)
    if byTime != 0 then byTime else one.entryId.compareTo(other.entryId)

/** From the first instant on and until the second, which is left out */
final case class HistorySpan(from: Option[OffsetDateTime] = None, to: Option[OffsetDateTime] = None)

enum HistoryAuthor:
  case Account(id: String)
  case Scan
  case DailyJob
