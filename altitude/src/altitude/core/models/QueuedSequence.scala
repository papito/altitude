package altitude.core.models

import java.time.LocalDateTime

case class QueuedSequence(
    sequenceId: String,
    members: Int,
    firstCapturedAt: Option[LocalDateTime],
    coverId: String,
    coverFileKey: String)
