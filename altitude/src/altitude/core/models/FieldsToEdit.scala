package altitude.core.models

/**
 * What the dialog that changes the values of many assets shows: how many assets it takes, how many of them a Stack hides, and the
 * Custom fields
 */
case class FieldsToEdit(count: Int, hidden: Int, fields: List[FieldToEdit])

/** A Custom field with the first values to pick from in it, and what the assets have there now */
case class FieldToEdit(field: CustomField, options: List[FieldValue], held: FieldTally)
