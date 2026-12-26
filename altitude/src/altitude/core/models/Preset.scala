package altitude.core.models

import java.time.LocalDateTime

case class Preset(
    id: Option[String] = None,
    fieldId: String,
    position: Int,
    value: FieldValue,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
