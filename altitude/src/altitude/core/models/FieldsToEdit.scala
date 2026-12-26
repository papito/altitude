package altitude.core.models

/**
 * What the dialog that changes the values of many assets shows: how many assets it takes, how many of them a Stack hides, and the
 * Custom fields
 */
case class FieldsToEdit(count: Int, hidden: Int, fields: List[FieldToEdit])

/**
 * A Custom field with its first Presets, or Yes and No, and what the assets have there now. The values of a keyword field without
 * Presets are read only once they are asked for, as finding them reads those of every asset.
 */
case class FieldToEdit(field: CustomField, options: List[FieldValue], held: FieldTally)
