package altitude.core.models

case class OfferedField(field: CustomField, values: List[OfferedValue])

case class OfferedValue(id: String, value: FieldValue, numOfAssets: Option[Int])
