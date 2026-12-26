package altitude.core.models

case class CustomFieldValue(assetId: String, fieldId: String, value: FieldValue, presetId: Option[String])
  extends BaseModel
  with NoId
  with NoDates
