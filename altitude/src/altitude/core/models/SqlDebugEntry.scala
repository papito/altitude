package altitude.core.models

import java.time.LocalDateTime

/**
 * A query of the SQL explain log, with the database's plan for it. `explainedAt` is in the server's zone. There is a `runnable`
 * form, the statement with its values in place, only where values are bound.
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
