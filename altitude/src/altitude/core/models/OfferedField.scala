package altitude.core.models

/**
 * A Custom field with the values that can be given by a drop: its Presets, or Yes and No. A field of another type without Presets
 * has none.
 */
case class OfferedField(field: CustomField, values: List[OfferedValue])

/** A value to give, with the number of assets in the results that have it. Its `id` is its Preset's, or its text. */
case class OfferedValue(id: String, value: FieldValue, numOfAssets: Int)
