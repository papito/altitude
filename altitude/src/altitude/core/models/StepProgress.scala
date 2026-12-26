package altitude.core.models

import java.time.LocalDateTime

case class StepProgress(
    version: Int,
    key: String,
    position: Option[String],
    done: Int,
    total: Option[Int],
    startedAt: LocalDateTime,
    endedAt: Option[LocalDateTime])
  extends BaseModel
  with NoId
  with NoDates
