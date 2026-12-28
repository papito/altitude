package altitude.core.models

enum CustomFieldType(
    val dbValue: String,
    val label: String,
    val description: String,
    val canHaveColor: Boolean = true,
    val canHavePresets: Boolean = true,
    val canBeMultiple: Boolean = true,
    val isMultipleByDefault: Boolean = false,
    val isSearched: Boolean = false):
  case Keyword
    extends CustomFieldType("keyword", "Keyword", "A word or a short phrase", isMultipleByDefault = true, isSearched = true)
  case Text
    extends CustomFieldType(
      "text",
      "Text",
      "Notes, with line breaks",
      canHaveColor = false,
      canHavePresets = false,
      canBeMultiple = false,
      isSearched = true)
  case Date extends CustomFieldType("date", "Date", "A day, with no time", canHavePresets = false, canBeMultiple = false)
  case Number extends CustomFieldType("number", "Number", "Whole or with a fraction")
  case Boolean extends CustomFieldType("boolean", "Boolean", "Yes or no", canHavePresets = false, canBeMultiple = false)
  case Url extends CustomFieldType("url", "URL", "A web address", isSearched = true)

object CustomFieldType:
  def fromDbValue(value: String): Option[CustomFieldType] = values.find(_.dbValue == value)

  def ofStored(dbValue: String): CustomFieldType =
    fromDbValue(dbValue).getOrElse(throw IllegalStateException(s"Unknown Custom field type stored: $dbValue"))
