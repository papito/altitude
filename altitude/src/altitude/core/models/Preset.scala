package altitude.core.models

import java.time.LocalDateTime

/** One of the values that a Custom field offers. `position` is its place in the order set for the field. */
case class Preset(
    id: Option[String] = None,
    fieldId: String,
    position: Int,
    value: FieldValue,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
