package altitude.core.models

/**
 * A Custom field as Asset detail shows it: the values that the asset has in it, in the order they are shown, and those that are
 * buttons to press, none for a field that is typed in or picked from.
 */
case class AssetField(field: CustomField, values: List[FieldValue], buttons: List[FieldValue])
