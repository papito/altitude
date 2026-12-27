package altitude.core.models

import java.time.Instant
import java.time.LocalDateTime

case class SqlDebugEntry(
    number: Int,
    explainedAt: LocalDateTime,
    origin: Option[String],
    caller: Option[String],
    statement: String,
    runnable: Option[String],
    plan: String)
  extends BaseModel
  with NoId
  with NoDates

case class SqlDebugQuery(entry: SqlDebugEntry, lastRanAt: Instant)
