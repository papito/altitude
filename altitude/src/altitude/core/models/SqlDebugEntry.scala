package altitude.core.models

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
