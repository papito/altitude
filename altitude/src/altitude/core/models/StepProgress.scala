package altitude.core.models

import java.time.LocalDateTime

/**
 * What the database keeps of a Migration step that has begun. A data step has its number of items as `total` and, once a batch is
 * saved, its own marker of the last item done as `position`. A script has neither.
 */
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
