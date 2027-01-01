package altitude.core.models

import java.time.LocalDateTime

case class DatesToShift(timed: Int, dateOnly: Int, undated: Int, earliest: Option[LocalDateTime], hidden: Int = 0)
