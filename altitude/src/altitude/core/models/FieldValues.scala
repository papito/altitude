package altitude.core.models

/** The values that an asset has in one of the Custom fields, in the order they are shown */
case class FieldValues(field: CustomField, values: List[CustomFieldValue])
