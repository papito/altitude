package altitude.core.models

/**
 * What the dialog of a Custom field sends, to be saved whole. `presets` is ignored without `hasPresets`. `confirmedUnused` is how
 * many unused Presets the user was told will be deleted by turning Presets off.
 */
case class CustomFieldForm(
    name: String,
    color: Option[String] = None,
    isMultiple: Boolean = false,
    hasPresets: Boolean = false,
    presets: List[CustomFieldForm.Row] = Nil,
    confirmedUnused: Int = 0)

object CustomFieldForm:

  /**
   * A Preset in the dialog's list. It has the ID of a stored Preset (`presetId`) or, where the save turns Presets on, the value
   * in use that becomes the Preset (`valueInUse`). With neither, it is new. `confirmed` is how many assets the user was told will
   * lose it, if it is deleted.
   */
  case class Row(
      text: String,
      presetId: Option[String] = None,
      valueInUse: Option[String] = None,
      isDeleted: Boolean = false,
      confirmed: Int = 0)
