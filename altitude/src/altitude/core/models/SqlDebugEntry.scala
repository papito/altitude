package altitude.core.models

import java.time.Instant
import java.time.LocalDateTime

/**
 * A query of the SQL explain log, with the database's plan for it. `explainedAt` is in the server's zone. `runnable` is the
 * statement with its bound values filled in, or None if it binds none.
 */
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

/** An entry of the SQL explain log, with the last run of its query since the server started. The plan is of the first run. */
case class SqlDebugQuery(entry: SqlDebugEntry, lastRanAt: Instant)
