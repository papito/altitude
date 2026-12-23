package altitude.core.models

import java.time.LocalDateTime

/** Of the assets of a date shift: how many have a capture date, how many have none and stay as they are, and the earliest date */
case class DatesToShift(dated: Int, undated: Int, earliest: Option[LocalDateTime])
