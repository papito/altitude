package altitude.core.models

import java.time.LocalDateTime

/**
 * Of the assets of a date shift: how many have a capture date, how many have none and stay as they are, the earliest date, and
 * how many of the dated ones are `hidden` in the Stacks of the others
 */
case class DatesToShift(dated: Int, undated: Int, earliest: Option[LocalDateTime], hidden: Int = 0)
