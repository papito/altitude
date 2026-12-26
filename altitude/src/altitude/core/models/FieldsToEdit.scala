package altitude.core.models

case class FieldsToEdit(count: Int, hidden: Int, fields: List[FieldToEdit])

case class FieldToEdit(field: CustomField, options: List[FieldValue], held: FieldTally)
