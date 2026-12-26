package altitude.core.models

/**
 * What the dialog of a Custom field sends, to be saved whole. `presets` counts only with `hasPresets`. `confirmedUnused` is how
 * many Presets that no asset has the user was told will be lost with Presets turned off.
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
   * A Preset in the dialog's list. It names the stored one that it is (`presetId`) or, where the save turns Presets on, the value
   * that assets have and that becomes it (`valueInUse`). With neither it is new. `confirmed` is how many assets the user was told
   * will lose it, if it is deleted.
   */
  case class Row(
      text: String,
      presetId: Option[String] = None,
      valueInUse: Option[String] = None,
      isDeleted: Boolean = false,
      confirmed: Int = 0)
