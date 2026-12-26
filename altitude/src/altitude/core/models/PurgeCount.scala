package altitude.core.models

import java.time.LocalDateTime

case class PurgeCount(count: Int, bound: PurgeBound)

case class PurgeBound(digest: String, recycledUpTo: LocalDateTime)
