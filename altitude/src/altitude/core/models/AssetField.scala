package altitude.core.models

/**
 * A Custom field as Asset detail shows it: the values that the asset has in it, in the order they are shown, and the values
 * offered as buttons, none for a field with an input.
 */
case class AssetField(field: CustomField, values: List[FieldValue], buttons: List[FieldValue])
