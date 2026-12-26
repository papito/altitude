package altitude.core.models

/** A value that an asset has in a Custom field. `presetId` is the Preset's ID, or `None` for a value of the asset's own. */
case class CustomFieldValue(assetId: String, fieldId: String, value: FieldValue, presetId: Option[String])
  extends BaseModel
  with NoId
  with NoDates
