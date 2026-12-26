package altitude.core.models

import java.time.LocalDateTime

case class SequenceMembers(sequenceId: String, members: Int, firstCapturedAt: Option[LocalDateTime])
